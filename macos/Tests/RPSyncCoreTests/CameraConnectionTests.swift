@testable import RPSyncCore
import XCTest

final class FakeLink: CameraLink, @unchecked Sendable {
    private let lock = NSLock()
    private var _up = true, _pings = 0
    var up: Bool { get { lock.withLock { _up } } set { lock.withLock { _up = newValue } } }
    var pings: Int { lock.withLock { _pings } }
    func ping() async -> Bool { lock.withLock { _pings += 1; return _up } }
    func discover() async throws -> Capabilities { Capabilities(paths: [], contentsRoots: [], pollingPath: nil, model: "Canon EOS RP") }
}

final class CameraConnectionTests: XCTestCase {
    private let clock = TestClock()
    private let link = FakeLink()
    private let box = EndpointBox()
    private let states = Recorder<ConnectionState>()
    private let saved = Recorder<String>()
    private let target = CameraTarget(host: "192.168.0.244", port: 8080)
    private let connected = ConnectionState.connected(host: "192.168.0.244", model: "Canon EOS RP")
    private var scheduler: CameraRequestScheduler!

    private func connection(config: SchedulerConfig = .standard, target: CameraTarget?? = nil) -> CameraConnection {
        let clock = clock, states = states, saved = saved, t = target ?? self.target
        scheduler = CameraRequestScheduler(config: config, now: { clock.now }, sleep: { try await clock.sleep($0) },
                                           classify: { classifyForTests($0) }, jitter: { _ in 0 })
        return CameraConnection(scheduler: scheduler, link: link, endpoint: box, target: { t },
                                now: { clock.now }, sleep: { try await clock.sleep($0) },
                                saveProfile: { id, _ in saved.add(id) }, onState: { states.add($0) },
                                interfaces: { [LocalInterface(address: "192.168.0.10", netmask: "255.255.255.0")] })
    }

    func testConnectsAndPublishesEndpointAndModel() async {
        let c = connection()
        _ = await c.acquire(); await settle()
        XCTAssertEqual(states.all, [.connecting("GET /ccapi sur 192.168.0.244:8080"), connected])
        XCTAssertEqual(box.value?.base, URL(string: "http://192.168.0.244:8080"))
        let model = await c.capabilities?.model
        XCTAssertEqual(model, "Canon EOS RP")
    }

    func testSilentCameraRetriesWithExponentialBackoff() async {
        link.up = false
        let c = connection()
        _ = await c.acquire(); await settle()
        var s = await c.state
        XCTAssertEqual(s, .reconnecting(reason: "le boîtier ne répond pas sur 192.168.0.244:8080", attempt: 1))
        XCTAssertNil(box.value)
        await clock.advance(999); XCTAssertEqual(link.pings, 1)
        await clock.advance(1); XCTAssertEqual(link.pings, 2)
        await clock.advance(2000); XCTAssertEqual(link.pings, 3)
        link.up = true
        await clock.advance(4000)
        s = await c.state
        XCTAssertEqual(s, connected)
        XCTAssertNotNil(box.value)
    }

    func testReconnectUsesNewAddress() async {
        let current = Recorder<CameraTarget>(); current.add(target)
        let clock = clock
        scheduler = CameraRequestScheduler(now: { clock.now }, sleep: { try await clock.sleep($0) }, classify: { classifyForTests($0) })
        let c = CameraConnection(scheduler: scheduler, link: link, endpoint: box, target: { current.all.last },
                                 now: { clock.now }, sleep: { try await clock.sleep($0) })
        _ = await c.acquire(); await settle()
        current.add(CameraTarget(host: "10.0.0.9", port: 8080))
        await c.reconnect(); await settle()
        XCTAssertEqual(box.value?.base, URL(string: "http://10.0.0.9:8080"))
        let s = await c.state
        XCTAssertEqual(s, .connected(host: "10.0.0.9", model: "Canon EOS RP"))
    }

    func testTargetFromTypedAddress() {
        XCTAssertEqual(CameraTarget(address: "192.168.0.244:8080"), target)
        XCTAssertEqual(CameraTarget(address: " 192.168.0.12 "), CameraTarget(host: "192.168.0.12", port: 8080))
        XCTAssertEqual(CameraTarget(address: "http://10.0.0.5:9090/"), CameraTarget(host: "10.0.0.5", port: 9090))
        XCTAssertNil(CameraTarget(address: ""))
        XCTAssertNil(CameraTarget(address: "host:abc"))
    }

    func testBackoffIsCappedAt30s() {
        XCTAssertEqual(CameraConnection.backoff(1), 1000)
        XCTAssertEqual(CameraConnection.backoff(5), 16_000)
        XCTAssertEqual(CameraConnection.backoff(6), 30_000)
        XCTAssertEqual(CameraConnection.backoff(50), 30_000)
    }

    func testUnknownHostIsReported() async {
        let c = connection(target: .some(nil))
        _ = await c.acquire(); await settle()
        let s = await c.state
        XCTAssertEqual(s, .reconnecting(reason: "IP du boîtier inconnue", attempt: 1))
    }

    func testKeepAlivePingsEvery20sWhenIdleAndSavesProfile() async {
        _ = await connection().acquire(); await settle()
        XCTAssertEqual(link.pings, 1)
        await clock.advance(15_000); XCTAssertEqual(link.pings, 1)
        await clock.advance(5_000); XCTAssertEqual(link.pings, 2)
        await clock.advance(20_000); XCTAssertEqual(link.pings, 3)
        XCTAssertTrue(saved.all.contains("192.168.0.244:8080"))
    }

    func testTwoFailedKeepAlivesMeanConnectionLost() async {
        let c = connection()
        _ = await c.acquire(); await settle()
        link.up = false
        await clock.advance(20_000)
        var s = await c.state
        XCTAssertEqual(s, connected)
        await clock.advance(5_000)
        s = await c.state
        XCTAssertTrue(states.all.contains(.reconnecting(reason: "connexion perdue", attempt: 1)))
        XCTAssertNotEqual(s, connected)
        XCTAssertNil(box.value)
    }

    func testBreakerOpenForOneMinuteMeansConnectionLost() async {
        let c = connection(config: SchedulerConfig(breakerThreshold: 1, breakerProbeInitialMs: 120_000, maxRetries: 0))
        _ = await c.acquire(); await settle()
        _ = try? await scheduler.run(.fullscreen, .small) { () async throws -> Int in throw Overload() }
        let breaker = await scheduler.stats.breaker
        XCTAssertEqual(breaker, .open)
        await clock.advance(55_000)
        var s = await c.state
        XCTAssertEqual(s, connected)
        XCTAssertFalse(states.all.contains(.reconnecting(reason: "connexion perdue", attempt: 1)))
        await clock.advance(5_000)
        XCTAssertTrue(states.all.contains(.reconnecting(reason: "connexion perdue", attempt: 1)))
        s = await c.state
        XCTAssertEqual(s, connected)   // le boîtier répond : reconnexion immédiate, disjoncteur refermé
        let breakerAfter = await scheduler.stats.breaker
        XCTAssertEqual(breakerAfter, .closed)
    }

    func testLastReleaseStopsAfter20s() async {
        let c = connection()
        let release = await c.acquire(); await settle()
        release(); await settle()
        await clock.advance(19_999)
        var s = await c.state
        XCTAssertEqual(s, connected)
        await clock.advance(1)
        s = await c.state
        XCTAssertEqual(s, .idle)
        XCTAssertNil(box.value)
        let pings = link.pings
        await clock.advance(60_000); XCTAssertEqual(link.pings, pings)
    }

    func testReacquireBeforeDelayKeepsConnection() async {
        let c = connection()
        let release = await c.acquire(); await settle()
        release(); release(); await settle()   // double appel sans effet
        await clock.advance(10_000)
        _ = await c.acquire()
        await clock.advance(30_000)
        let s = await c.state
        XCTAssertEqual(s, connected)
        XCTAssertEqual(states.all.filter { $0 == .idle }, [])
    }
}
