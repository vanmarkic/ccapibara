@testable import RPSyncCore
import XCTest

final class LightCraftHandoffTests: XCTestCase {
    private var root: URL!
    private var h: LightCraftHandoff!
    private let body = Data((0..<5000).map { UInt8($0 % 251) })

    override func setUp() {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("lc-\(UUID())")
        h = LightCraftHandoff(folder: root)
    }
    override func tearDown() { try? FileManager.default.removeItem(at: root) }

    private func files(_ day: String) -> [String] {
        ((try? FileManager.default.contentsOfDirectory(atPath: root.appendingPathComponent(day).path)) ?? []).sorted()
    }

    func testCopiesIntoTheDayFolderThroughAPartFile() async throws {
        let seen = Recorder<String>()
        let u = try await h.copy(day: "2026-12-06", name: "IMG_4789.JPG", size: body.count) { part in
            seen.add(part.lastPathComponent); try self.body.write(to: part)
        }
        XCTAssertEqual(u.path, root.appendingPathComponent("2026-12-06/IMG_4789.JPG").path)
        XCTAssertEqual(try Data(contentsOf: u), body)
        XCTAssertEqual(seen.all, ["IMG_4789.JPG.part"])
        XCTAssertEqual(files("2026-12-06"), ["IMG_4789.JPG"])
    }

    func testSameSizeAlreadyThereIsKeptWithoutFetching() async throws {
        _ = try await h.copy(day: "2026-12-06", name: "IMG_1.JPG", size: body.count) { try self.body.write(to: $0) }
        let u = try await h.copy(day: "2026-12-06", name: "IMG_1.JPG", size: body.count) { _ in XCTFail("pas de nouvelle copie") }
        XCTAssertEqual(u.lastPathComponent, "IMG_1.JPG")
    }

    func testDifferentFileWithTheSameNameIsNeverOverwritten() async throws {
        try FileManager.default.createDirectory(at: root.appendingPathComponent("2026-12-06"), withIntermediateDirectories: true)
        try Data("autre".utf8).write(to: root.appendingPathComponent("2026-12-06/IMG_1.JPG"))
        let u = try await h.copy(day: "2026-12-06", name: "IMG_1.JPG", size: body.count) { try self.body.write(to: $0) }
        XCTAssertEqual(u.lastPathComponent, "IMG_1_1.JPG")
        XCTAssertEqual(try String(contentsOf: root.appendingPathComponent("2026-12-06/IMG_1.JPG"), encoding: .utf8), "autre")
    }

    func testWrongSizeFailsAndLeavesNoFile() async {
        do {
            _ = try await h.copy(day: "2026-12-06", name: "IMG_1.JPG", size: 9999) { try self.body.write(to: $0) }
            XCTFail("taille incorrecte")
        } catch {}
        XCTAssertEqual(files("2026-12-06"), [])
    }
}
