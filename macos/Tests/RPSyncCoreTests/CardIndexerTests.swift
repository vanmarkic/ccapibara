@testable import RPSyncCore
import XCTest

final class FakeCard: CardSource, @unchecked Sendable {
    private let lock = NSLock()
    private var _dirs: [String: [String]] = [:]
    private var _infos: [String: FileInfo] = [:]
    private var _listed: [String] = []

    /// Dossier → fichiers ; « /r » contient les dossiers.
    func set(_ dir: String, _ files: [String]) { lock.withLock { _dirs[dir] = files.map { "\(dir)/\($0)" } } }
    func setInfo(_ path: String, size: Int, date: String) { lock.withLock { _infos[path] = FileInfo(size: size, date: date, playtime: nil) } }
    var listed: [String] { lock.withLock { _listed } }

    func count(_ dir: String, priority: Priority) async throws -> Int? { lock.withLock { _dirs[dir]?.count } }
    func listDir(_ dir: String, priority: Priority) async throws -> DirListing {
        lock.withLock {
            _listed.append(dir)
            if dir == "/r" { return DirListing(subdirs: _dirs.keys.filter { $0 != "/r" }.sorted(), files: [], count: nil) }
            let f = _dirs[dir] ?? []
            return DirListing(subdirs: [], files: f, count: f.count)
        }
    }
    func info(_ path: String, priority: Priority) async throws -> FileInfo? { lock.withLock { _infos[path] } }
}

final class CardIndexerTests: XCTestCase {
    private var index: PhotoIndex!
    private let card = FakeCard()
    private let renames = Recorder<String>()
    private var indexer: CardIndexer!

    override func setUpWithError() throws {
        index = try PhotoIndex(path: ":memory:")
        let renames = renames
        indexer = CardIndexer(index: index, source: card, onRekey: { old, new in renames.add("\(old)→\(new)") })
        card.set("/r", [])
    }

    private var dirA: String { "/r/100CANON" }

    func testFirstScanCreatesProvisionalRowsAndDirRecord() async throws {
        card.set(dirA, ["IMG_1.JPG", "IMG_2.CR3"])
        let fresh = try await indexer.refresh(roots: ["/r"])
        XCTAssertEqual(fresh, ["\(dirA)/IMG_1.JPG", "\(dirA)/IMG_2.CR3"])
        let rows = try index.byDir(dirA)
        XCTAssertEqual(rows.count, 2); XCTAssertTrue(rows.allSatisfy { PhotoKey.isProvisional($0.uid) && $0.onCard })
        XCTAssertEqual(try index.dir(dirA)?.fileCount, 2)
    }

    func testUnchangedDirIsNotRelisted() async throws {
        card.set(dirA, ["IMG_1.JPG"])
        _ = try await indexer.refresh(roots: ["/r"])
        let fresh = try await indexer.refresh(roots: ["/r"])
        XCTAssertEqual(fresh, [])
        XCTAssertEqual(card.listed.filter { $0 == dirA }.count, 1)
    }

    func testEnrichGivesFinalKeyDayAndSortKey() async throws {
        card.set(dirA, ["IMG_1.JPG", "IMG_2.JPG"])
        card.setInfo("\(dirA)/IMG_1.JPG", size: 100, date: "Sat, 05 Dec 2026 00:25:38 GMT")
        _ = try await indexer.refresh(roots: ["/r"])
        let old = try XCTUnwrap(index.byDir(dirA).first { $0.name == "IMG_1.JPG" })
        await indexer.enrichAll()   // IMG_2 sans info : reste provisoire, pas de boucle infinie
        let r = try XCTUnwrap(index.byDir(dirA).first { $0.name == "IMG_1.JPG" })
        XCTAssertEqual(r.uid, PhotoKey.final(r.cardPath, size: 100, date: "Sat, 05 Dec 2026 00:25:38 GMT"))
        XCTAssertEqual(r.dayKey, "2026-12-05"); XCTAssertEqual(r.size, 100)
        XCTAssertEqual(r.sortKey, "2026-12-05T00:25:38|\(dirA)/IMG_1.JPG")
        XCTAssertEqual(renames.all, ["\(old.uid)→\(r.uid)"])
        XCTAssertEqual(try index.provisional(limit: 10).map(\.name), ["IMG_2.JPG"])
    }

    func testVanishedFileReidentifiesWholeDir() async throws {
        card.set(dirA, ["IMG_1.JPG", "IMG_2.JPG"])
        card.setInfo("\(dirA)/IMG_1.JPG", size: 100, date: "2026:12:01 10:00:00")
        card.setInfo("\(dirA)/IMG_2.JPG", size: 200, date: "2026:12:01 10:01:00")
        _ = try await indexer.refresh(roots: ["/r"]); await indexer.enrichAll()
        var v = try XCTUnwrap(index.all().first { $0.name == "IMG_1.JPG" }); v.state = .verified; try index.upsert(v)

        card.set(dirA, ["IMG_1.JPG"])   // IMG_2 supprimée sur le boîtier
        let fresh = try await indexer.refresh(roots: ["/r"])
        XCTAssertEqual(fresh, [])   // ré-identification, pas une nouvelle prise
        XCTAssertEqual(try index.provisional(limit: 10).map(\.name), ["IMG_1.JPG"])
        await indexer.enrichAll()
        let rows = try index.byDir(dirA)
        XCTAssertEqual(rows.count, 2)   // même fichier ré-identifié : fusionné, pas dupliqué
        let one = try XCTUnwrap(rows.first { $0.name == "IMG_1.JPG" })
        XCTAssertEqual(one.state, .verified); XCTAssertTrue(one.onCard)
        XCTAssertFalse(try XCTUnwrap(rows.first { $0.name == "IMG_2.JPG" }).onCard)
    }

    func testRowBackOnCardIsFlaggedAgain() async throws {
        card.set(dirA, ["IMG_1.JPG"])
        _ = try await indexer.refresh(roots: ["/r"])
        try index.setOnCard(dir: dirA, false)
        card.set(dirA, ["IMG_1.JPG", "IMG_2.JPG"])
        let fresh = try await indexer.refresh(roots: ["/r"])
        XCTAssertEqual(fresh, ["\(dirA)/IMG_2.JPG"])
        XCTAssertTrue(try index.byDir(dirA).allSatisfy(\.onCard))
    }
}
