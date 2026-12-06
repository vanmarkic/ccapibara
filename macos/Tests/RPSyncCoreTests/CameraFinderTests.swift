@testable import RPSyncCore
import XCTest

final class CameraFinderTests: XCTestCase {
    private let lan = LocalInterface(address: "192.168.1.9", netmask: "255.255.255.0")
    private let store = MemoryStore()
    private let clock = TestClock()
    private let connects = Recorder<String>()
    private let confirms = Recorder<String>()

    private func finder(camera: String?, open: Set<String> = []) -> CameraFinder {
        let connects = connects, confirms = confirms, clock = clock, lan = lan
        return CameraFinder(interfaces: { [lan, LocalInterface(address: "127.0.0.1", netmask: "255.0.0.0")] }, store: store,
                            connect: { h, _, _ in connects.add(h); return open.contains(h) || h == camera },
                            confirm: { t in confirms.add(t.id); return t.host == camera },
                            now: { clock.now })
    }

    func testScanFindsCameraAndRemembersItForThisSubnet() async {
        let f = finder(camera: "192.168.1.10", open: ["192.168.1.1"])
        let t = await f.find(manual: CameraTarget(address: "192.168.0.244:8080"))
        XCTAssertEqual(t, CameraTarget(host: "192.168.1.10", port: 8080))
        XCTAssertEqual(confirms.all, ["192.168.0.244:8080", "192.168.1.1:8080", "192.168.1.10:8080"])
        XCTAssertEqual(store.string(forKey: "camera.lastAddress.192.168.1.0/24"), "192.168.1.10:8080")
        XCTAssertEqual(connects.all.count, 253)
    }

    func testRememberedAddressTriedBeforeAnyScan() async {
        store.set("192.168.1.10:8080", forKey: "camera.lastAddress.192.168.1.0/24")
        let t = await finder(camera: "192.168.1.10").find(manual: nil)
        XCTAssertEqual(t?.host, "192.168.1.10")
        XCTAssertEqual(connects.all, [], "pas de balayage")
    }

    func testAtMostOneScanEvery30Seconds() async {
        let f = finder(camera: nil)
        _ = await f.find(manual: nil)
        _ = await f.find(manual: nil)
        XCTAssertEqual(connects.all.count, 253)
        await clock.advance(30_000)
        _ = await f.find(manual: nil)
        XCTAssertEqual(connects.all.count, 506)
    }

    func testCustomPortIsKeptForTheScan() async {
        let t = await finder(camera: "192.168.1.10").find(manual: CameraTarget(address: "192.168.0.244:8081"))
        XCTAssertEqual(t, CameraTarget(host: "192.168.1.10", port: 8081))
    }
}

final class CameraConnectionLocateTests: XCTestCase {
    func testUnreachableAddressFallsBackToTheLocatedOne() async {
        let link = FakeLink(), box = EndpointBox(), states = Recorder<ConnectionState>()
        let scheduler = CameraRequestScheduler(classify: classifyCameraError)
        link.up = false
        let found = CameraTarget(host: "192.168.1.10", port: 8080)
        let c = CameraConnection(scheduler: scheduler, link: link, endpoint: box,
                                 target: { CameraTarget(host: "192.168.0.244", port: 8080) },
                                 makeEndpoint: { t in
                                     link.up = t == found
                                     return CameraEndpoint(session: .shared, base: URL(string: "http://\(t.id)")!) },
                                 onState: { states.add($0) },
                                 locate: { manual in manual?.host == "192.168.0.244" ? found : nil })
        _ = await c.acquire()
        for _ in 0..<50 where !(states.all.last?.isConnected ?? false) { try? await Task.sleep(nanoseconds: 10_000_000) }
        XCTAssertEqual(states.all.last, .connected(host: "192.168.1.10", model: "Canon EOS RP"))
        XCTAssertEqual(box.value?.base, URL(string: "http://192.168.1.10:8080"))
    }
}
