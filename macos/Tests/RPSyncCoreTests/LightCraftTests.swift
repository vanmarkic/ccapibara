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

    func testDetectsWhetherLightCraftAutoImportsTheFolder() throws {
        let prefs = root.appendingPathComponent("prefs.json")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        try #"{"import":{"autoFolder":null,"autoCopy":false}}"#.write(to: prefs, atomically: true, encoding: .utf8)
        XCTAssertFalse(h.isAutoImported(prefs: prefs))
        let json = "{\"import\":{\"autoFolder\":\"\(root.path)/\"}}"
        try json.write(to: prefs, atomically: true, encoding: .utf8)
        XCTAssertTrue(h.isAutoImported(prefs: prefs))
        XCTAssertFalse(h.isAutoImported(prefs: root.appendingPathComponent("absent.json")))
    }

    func testWrongSizeFailsAndLeavesNoFile() async {
        do {
            _ = try await h.copy(day: "2026-12-06", name: "IMG_1.JPG", size: 9999) { try self.body.write(to: $0) }
            XCTFail("taille incorrecte")
        } catch {}
        XCTAssertEqual(files("2026-12-06"), [])
    }
}

final class LightCraftReturnTests: XCTestCase {
    private var root: URL!
    private let store = MemoryStore()
    private var target: BackupTarget!
    private let dir = "/Photos/EOS RP/2026/2026-12-06"
    private let old = Date().addingTimeInterval(-60)

    override func setUp() {
        FakeDav.reset()
        root = FileManager.default.temporaryDirectory.appendingPathComponent("lcr-\(UUID())")
        target = BackupTarget(dav: WebDavClient(session: FakeDav.session(), base: URL(string: "https://1.connect.kdrive.infomaniak.com")!,
                                                user: "me", password: "pw"), root: "/Photos")
    }
    override func tearDown() { try? FileManager.default.removeItem(at: root) }

    @discardableResult
    private func put(_ rel: String, _ d: Data = Data(repeating: 7, count: 300), at: Date? = nil) throws -> URL {
        let u = root.appendingPathComponent(rel)
        try FileManager.default.createDirectory(at: u.deletingLastPathComponent(), withIntermediateDirectories: true)
        try d.write(to: u)
        try FileManager.default.setAttributes([.modificationDate: at ?? old], ofItemAtPath: u.path)
        return u
    }
    private func ret() -> LightCraftReturn { LightCraftReturn(folder: root, store: store) }

    func testSendsOnlyStableLightCraftExportsFromDayFolders() async throws {
        try put("2026-12-06/IMG_1.JPG")                          // copie aller : pas un export
        try put("2026-12-06/IMG_1_lc.jpg")
        try put("2026-12-06/IMG_2_lc.jpg", at: Date())          // en cours d'écriture : attendre
        try put("2026-12-06/IMG_3_lc.jpg.part")
        try put("divers/IMG_4_lc.jpg")                           // dossier non daté : jour inconnu
        let r = await ret().scan(target: target)
        XCTAssertEqual(r.sent, ["\(dir)/IMG_1_lc.jpg"])
        XCTAssertNil(r.problem)
        XCTAssertEqual(FakeDav.puts.filter { $0.httpMethod == "PUT" }.count, 1)
        XCTAssertEqual(FakeDav.puts.last?.value(forHTTPHeaderField: "If-None-Match"), "*")
    }

    func testAlreadySentIsNotSentAgainButAChangedExportIs() async throws {
        let u = try put("2026-12-06/IMG_1_lc.jpg")
        _ = await ret().scan(target: target)
        let again = await ret().scan(target: target)
        XCTAssertEqual(again.sent, [])
        try put("2026-12-06/IMG_1_lc.jpg", Data(repeating: 8, count: 500))   // réexporté
        _ = u
        let changed = await ret().scan(target: target)
        XCTAssertEqual(changed.sent, ["\(dir)/IMG_1_lc_1.jpg"], "jamais d'écrasement")
    }

    func testOfflineKeepsTheExportPending() async throws {
        try put("2026-12-06/IMG_1_lc.jpg")
        let off = await ret().scan(target: nil)
        XCTAssertEqual(off.sent, []); XCTAssertNotNil(off.problem)
        FakeDav.forceCode = 507
        let full = await ret().scan(target: target)
        XCTAssertEqual(full.sent, []); XCTAssertNotNil(full.problem)
        FakeDav.forceCode = nil
        let ok = await ret().scan(target: target)
        XCTAssertEqual(ok.sent, ["\(dir)/IMG_1_lc.jpg"])
    }
}
