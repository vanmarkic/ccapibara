@testable import RPSyncCore
import XCTest

final class CcapiClientTests: XCTestCase {
    private let dir = "/ccapi/ver100/contents/sd/100CANON"

    override func setUp() {
        let dir = self.dir
        StubCamera.install { req in
            let path = req.url!.path, kind = URLComponents(url: req.url!, resolvingAgainstBaseURL: false)?
                .queryItems?.first { $0.name == "kind" }?.value
            switch (path, kind) {
            case ("/ccapi", nil): return .init(body: StubCamera.sample("ccapi.json"))
            case ("/ccapi/ver100/deviceinformation", nil): return .init(body: StubCamera.sample("deviceinformation.json"))
            case (dir, nil): return .init(body: StubCamera.sample("contents-sd-100CANON.json"))
            case (dir, "number"): return .init(body: StubCamera.sample("contents-kind-number.json"))
            case ("\(dir)/IMG_4739.JPG", "info"): return .init(body: StubCamera.sample("file-info.json"))
            case (_, "thumbnail") where path.hasPrefix(dir): return .init(body: Data(count: 11_000))
            case (_, "display") where path.hasPrefix(dir) && path.hasSuffix(".JPG"): return .init(body: Data(count: 250_000))
            case (_, "display") where path.hasPrefix(dir) && path.hasSuffix(".MP4"): return .init(status: 400, body: Data(#"{"message":"Invalid parameter"}"#.utf8))
            case ("/busy", _): return .init(status: 503, body: Data(#"{"message":"Device busy"}"#.utf8))
            default: return .init(status: 404)
            }
        }
    }

    private func client(connected: Bool = true) -> CcapiClient {
        let scheduler = CameraRequestScheduler(config: SchedulerConfig(retryBaseMs: 1, retryMaxMs: 2), classify: classifyCameraError)
        let ep = CameraEndpoint(session: StubCamera.session(), base: URL(string: "http://192.168.0.244:8080")!)
        return CcapiClient(scheduler: scheduler) { connected ? ep : nil }
    }

    func testPingAndDiscovery() async throws {
        let c = client()
        let ok = await c.ping()
        XCTAssertTrue(ok)
        let caps = try await c.discover()
        XCTAssertEqual(caps.contentsRoots, ["/ccapi/ver100/contents"])
        XCTAssertEqual(caps.pollingPath, "/ccapi/ver100/event/polling")
        XCTAssertEqual(caps.model, "Canon EOS RP")
    }

    func testListingFilesAndCount() async throws {
        let l = try await client().listDir(dir)
        XCTAssertEqual(l.files.count, 41)
        XCTAssertEqual(l.count, 41)
        XCTAssertTrue(l.subdirs.isEmpty)
        let n = try await client().count(dir, priority: .prefetch)
        XCTAssertEqual(n, 41)
        let missing = try await client().count("/ccapi/ver100/contents/sd/999CANON", priority: .prefetch)
        XCTAssertNil(missing, "dossier inconnu : pas de compte, on reliste")
    }

    func testFileInfo() async throws {
        let i = try await client().info("\(dir)/IMG_4739.JPG")
        XCTAssertEqual(i?.size, 3_372_215)
        XCTAssertEqual(i?.date, "Sat, 05 Dec 2026 00:25:38 GMT")
        XCTAssertNil(i?.playtime)
    }

    func testMp4DisplayFallsBackToThumbnailAndIsRemembered() async throws {
        let c = client()
        let a = try await c.displayOrFallback("\(dir)/MVI_4738.MP4", priority: .fullscreen)
        XCTAssertEqual(a.count, 11_000)
        let before = StubCamera.requests.count
        _ = try await c.displayOrFallback("\(dir)/MVI_4737.MP4", priority: .fullscreen)
        XCTAssertEqual(StubCamera.requests.count - before, 1, "display MP4 connu comme non supporté : seule la vignette part")
        let jpg = try await c.displayOrFallback("\(dir)/IMG_4739.JPG", priority: .fullscreen)
        XCTAssertEqual(jpg.count, 250_000)
    }

    func testMissingFileIsNotRetried() async {
        let c = client()
        do { _ = try await c.variant("/gone.JPG", .display, priority: .visible); XCTFail() } catch let e as CameraError {
            XCTAssertEqual(e, .http(404))
        } catch { XCTFail("\(error)") }
        XCTAssertEqual(StubCamera.requests.count, 1)
        let other = try? await c.variant("\(dir)/IMG_4739.JPG", .display, priority: .visible)
        XCTAssertEqual(other?.count, 250_000, "un 404 ne rend pas le format « non supporté »")
    }

    func testBusyCameraIsRetried() async {
        _ = try? await client().variant("/busy", .thumbnail, priority: .visible)
        XCTAssertEqual(StubCamera.requests.count, 4, "1 + 3 nouvelles tentatives sur 503")
    }

    func testNotConnected() async {
        do { _ = try await client(connected: false).listDir(dir); XCTFail() } catch {
            XCTAssertEqual(error as? CameraError, .notConnected)
        }
    }

    func testOnlyGetRequestsAreSent() async throws {
        let c = client()
        _ = try await c.discover(); _ = try await c.listDir(dir); _ = try await c.info("\(dir)/IMG_4739.JPG")
        _ = try await c.displayOrFallback("\(dir)/MVI_4738.MP4", priority: .visible)
        XCTAssertFalse(StubCamera.requests.isEmpty)
        XCTAssertEqual(Set(StubCamera.requests.map { $0.httpMethod ?? "GET" }), ["GET"])
    }
}
