@testable import RPSyncCore
import XCTest

final class WandTests: XCTestCase {
    private let original = StubCameraSample.binary("IMG_4739.JPG")
    private var temp: URL!
    private var target: BackupTarget!
    private let dir = "/Photos/EOS RP/2026/2026-12-05"

    override func setUp() {
        FakeDav.reset()
        temp = FileManager.default.temporaryDirectory.appendingPathComponent("wand-\(UUID())")
        target = BackupTarget(dav: WebDavClient(session: FakeDav.session(), base: URL(string: "https://1.connect.kdrive.infomaniak.com")!,
                                                user: "me", password: "pw"), root: "/Photos")
    }
    override func tearDown() { try? FileManager.default.removeItem(at: temp) }

    private var curve: AutoTone.Curve { AutoTone.analyze(ToneRenderer.pixels(original, maxSide: 400)!.argb, AutoTone.Params(ev: 0.3)) }
    private var leftovers: [String] { (try? FileManager.default.contentsOfDirectory(atPath: temp.path)) ?? [] }

    func testSavesNextToTheOriginalWithoutOverwriting() async throws {
        let path = try await Wand.save(original: original, name: "IMG_4739.JPG", day: "2026-12-05", curve: curve, target: target, tempDir: temp)
        XCTAssertEqual(path, "\(dir)/IMG_4739_auto.jpg")
        XCTAssertEqual(FakeDav.puts.last?.value(forHTTPHeaderField: "If-None-Match"), "*")
        XCTAssertEqual(leftovers, [], "fichier temporaire effacé")
        XCTAssertFalse(FakeDav.puts.contains { $0.httpMethod == "DELETE" })
    }

    func testAnExistingEditIsNeverAdoptedEvenWithTheSameSize() async throws {
        let first = try await Wand.save(original: original, name: "IMG_4739.JPG", day: "2026-12-05", curve: curve, target: target, tempDir: temp)
        let second = try await Wand.save(original: original, name: "IMG_4739.JPG", day: "2026-12-05", curve: curve, target: target, tempDir: temp)
        XCTAssertEqual(first, "\(dir)/IMG_4739_auto.jpg")
        XCTAssertEqual(second, "\(dir)/IMG_4739_auto_1.jpg", "deux retouches : deux fichiers")
        XCTAssertEqual(RemoteEdits.original(of: "IMG_4739_auto_1.jpg"), "IMG_4739")
    }

    func testFailureStillRemovesTheTemporaryFile() async {
        FakeDav.forceCode = 507
        do {
            _ = try await Wand.save(original: original, name: "IMG_4739.JPG", day: "2026-12-05", curve: curve, target: target, tempDir: temp)
            XCTFail("quota plein : erreur attendue")
        } catch {}
        XCTAssertEqual(leftovers, [])
    }

    func testOriginalFromCameraElseKDrive() async throws {
        FakeDav.serve("\(dir)/IMG_4739.JPG", Data("depuis kDrive".utf8))
        let cam = try await Wand.original(camera: { Data("depuis l'appareil".utf8) }, remotePath: "\(dir)/IMG_4739.JPG", dav: target.dav)
        XCTAssertEqual(String(decoding: cam, as: UTF8.self), "depuis l'appareil")
        let kd = try await Wand.original(camera: { throw CameraError.http(503) }, remotePath: "\(dir)/IMG_4739.JPG", dav: target.dav)
        XCTAssertEqual(String(decoding: kd, as: UTF8.self), "depuis kDrive")
        do { _ = try await Wand.original(camera: nil, remotePath: nil, dav: target.dav); XCTFail() } catch let e as Wand.Unavailable {
            XCTAssertTrue(e.description.contains("introuvable"))
        }
    }
}
