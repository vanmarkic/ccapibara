@testable import RPSyncCore
import XCTest

/// L'index ne voit que des chemins normalisés (« sd/100CANON/IMG_4739.JPG ») ; l'adaptateur CCAPI traduit.
final class CcapiTransportTests: XCTestCase {
    private let root = "/ccapi/ver100/contents"

    override func setUp() {
        let root = root
        StubCamera.install { req in
            let path = req.url!.path, q = req.url!.query
            switch (path, q) {
            case ("/ccapi", nil): return .init(body: StubCamera.sample("ccapi.json"))
            case ("/ccapi/ver100/deviceinformation", nil): return .init(body: StubCamera.sample("deviceinformation.json"))
            case (root, nil): return .init(body: StubCamera.sample("contents.json"))
            case (root, "kind=number"): return .init(body: StubCamera.sample("ccapi_ver100_contents_kind_number.json"))
            case ("\(root)/sd", "kind=number"): return .init(body: StubCamera.sample("ccapi_ver100_contents_sd_kind_number.json"))
            case ("\(root)/sd", nil): return .init(body: StubCamera.sample("contents-sd.json"))
            case ("\(root)/sd/100CANON", nil): return .init(body: StubCamera.sample("contents-sd-100CANON.json"))
            case ("\(root)/sd/100CANON", "kind=number"): return .init(body: StubCamera.sample("contents-kind-number.json"))
            case ("\(root)/sd/100CANON/IMG_4739.JPG", "kind=info"): return .init(body: StubCamera.sample("file-info.json"))
            case ("\(root)/sd/100CANON/IMG_4739.JPG", "kind=thumbnail"): return .init(body: Data([0xFF, 0xD8, 1]))
            case ("\(root)/sd/100CANON/IMG_4739.JPG", nil): return .init(body: Data(count: 10))
            default: return .init(status: 404)
            }
        }
    }

    private func transport() -> CcapiTransport {
        let ep = CameraEndpoint(session: StubCamera.session(), base: URL(string: "http://192.168.0.244:8080")!)
        return CcapiTransport(CcapiClient(scheduler: CameraRequestScheduler(classify: classifyCameraError)) { ep })
    }

    func testDiscoverGivesTheCardRootAsEmptyPath() async throws {
        let caps = try await transport().discover()
        XCTAssertEqual(caps.contentsRoots, [""])
        XCTAssertEqual(caps.model, "Canon EOS RP")
    }

    func testListingsAreNormalized() async throws {
        let t = transport()
        _ = try await t.discover()
        let top = try await t.listDir("", priority: .visible)
        XCTAssertEqual(top.subdirs, ["sd"])
        let sd = try await t.listDir("sd", priority: .visible)
        XCTAssertEqual(sd.subdirs, ["sd/100CANON"])
        let dir = try await t.listDir("sd/100CANON", priority: .visible)
        XCTAssertTrue(dir.files.contains("sd/100CANON/IMG_4739.JPG"))
        XCTAssertTrue(dir.files.allSatisfy { $0.hasPrefix("sd/100CANON/") })
        let n = try await t.count("sd/100CANON", priority: .visible)
        XCTAssertEqual(n, 41)
    }

    func testFileRequestsAreTranslated() async throws {
        let t = transport()
        let info = try await t.info("sd/100CANON/IMG_4739.JPG", priority: .visible)
        XCTAssertEqual(info?.size, 3_372_215)
        let thumb = try await t.variant("sd/100CANON/IMG_4739.JPG", .thumbnail, priority: .visible)
        XCTAssertEqual(thumb, Data([0xFF, 0xD8, 1]))
        let part = FileManager.default.temporaryDirectory.appendingPathComponent("ct-\(UUID()).part")
        defer { try? FileManager.default.removeItem(at: part) }
        let r = try await t.download("sd/100CANON/IMG_4739.JPG", to: part, priority: .backup) { _, _ in }
        XCTAssertEqual(r.written, 10)
        XCTAssertEqual(StubCamera.requests.last?.url?.path, "\(root)/sd/100CANON/IMG_4739.JPG")
    }
}
