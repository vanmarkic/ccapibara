@testable import RPSyncCore
import XCTest

final class PhotoIndexTests: XCTestCase {
    private var index: PhotoIndex!
    private let t0 = Date(timeIntervalSince1970: 1_700_000_000)

    override func setUpWithError() throws { index = try PhotoIndex(path: ":memory:") }

    private func rec(_ path: String, size: Int? = 1000, date: String? = "2025:06:01 10:00:00") -> PhotoRecord {
        PhotoRecord.fromCard(path: path, size: size, captureDate: date, now: t0)
    }

    func testFromCardBuildsFinalOrProvisionalKey() {
        let f = rec("/ccapi/ver110/contents/sd/100CANON/IMG_0001.JPG")
        XCTAssertEqual(f.uid, PhotoKey.final(f.cardPath, size: 1000, date: "2025:06:01 10:00:00"))
        XCTAssertEqual(f.name, "IMG_0001.JPG"); XCTAssertEqual(f.ext, "JPG")
        XCTAssertEqual(f.dir, "/ccapi/ver110/contents/sd/100CANON"); XCTAssertEqual(f.dayKey, "2025-06-01")
        XCTAssertEqual(f.state, .discovered); XCTAssertTrue(f.onCard)
        let p = rec("/sd/100CANON/IMG_0002.JPG", size: nil, date: nil)
        XCTAssertTrue(PhotoKey.isProvisional(p.uid)); XCTAssertNil(p.dayKey)
        XCTAssertEqual(p.sortKey, "~|" + p.cardPath)
        XCTAssertEqual(f.sortKey, "2025-06-01T10:00:00|" + f.cardPath)
    }

    func testRoundTripKeepsEveryField() throws {
        var r = rec("/sd/100CANON/IMG_0001.JPG")
        r.state = .failed; r.attempts = 2; r.lastError = "507"; r.failedFrom = .downloaded
        r.localPath = "/tmp/x.jpg"; r.localSize = 1000; r.downloadedAt = t0; r.remotePath = "/EOS RP/x.jpg"
        r.verifiedAt = t0; r.thumbCached = true; r.onCard = false
        try index.upsert(r)
        XCTAssertEqual(try index.get(r.uid), r)
        XCTAssertNil(try index.get("k:absent"))
    }

    func testSubSecondDatesRoundTripExactly() throws {
        var r = rec("/sd/A/IMG_9.JPG"); r.downloadedAt = Date(); r.updatedAt = Date()
        try index.upsert(r)
        XCTAssertEqual(try index.get(r.uid), r)
    }

    func testInsertIgnoreKeepsExistingRow() throws {
        var r = rec("/sd/A/IMG_1.JPG"); r.state = .downloaded
        XCTAssertTrue(try index.insertIgnore(r))
        XCTAssertFalse(try index.insertIgnore(rec("/sd/A/IMG_1.JPG")))
        XCTAssertEqual(try index.get(r.uid)?.state, .downloaded)
    }

    func testAllSortedNewestFirstThenPathDesc() throws {
        try index.upsert(rec("/sd/A/IMG_1.JPG", date: "2025:06:01 10:00:00"))
        try index.upsert(rec("/sd/A/IMG_2.JPG", date: "2025:06:02 10:00:00"))
        try index.upsert(rec("/sd/A/IMG_3.JPG", date: "2025:06:01 10:00:00"))
        XCTAssertEqual(try index.all().map(\.name), ["IMG_2.JPG", "IMG_3.JPG", "IMG_1.JPG"])
    }

    func testQueriesByDirStateAndProvisional() throws {
        var d = rec("/sd/A/IMG_1.JPG"); d.state = .downloaded
        try index.upsert(d)
        try index.upsert(rec("/sd/B/IMG_2.JPG"))
        try index.upsert(rec("/sd/B/IMG_3.JPG", size: nil, date: nil))
        XCTAssertEqual(try index.byDir("/sd/B").count, 2)
        XCTAssertEqual(try index.inState(.downloaded).map(\.name), ["IMG_1.JPG"])
        XCTAssertEqual(try index.provisional(limit: 10).map(\.name), ["IMG_3.JPG"])
        XCTAssertEqual(try index.counts(), [.downloaded: 1, .discovered: 2])
    }

    func testFailedNewestUpdateFirst() throws {
        var a = rec("/sd/A/1.JPG"); a.state = .failed; a.updatedAt = t0
        var b = rec("/sd/A/2.JPG"); b.state = .failed; b.updatedAt = t0.addingTimeInterval(5)
        try index.upsert(a); try index.upsert(b); try index.upsert(rec("/sd/A/3.JPG"))
        XCTAssertEqual(try index.failed().map(\.name), ["2.JPG", "1.JPG"])
    }

    func testFlagsAndOnCard() throws {
        let r = rec("/sd/A/1.JPG"); try index.upsert(r)
        try index.markThumb(r.uid); try index.markPreview(r.uid)
        try index.setOnCard(dir: "/sd/A", false)
        let g = try XCTUnwrap(index.get(r.uid))
        XCTAssertTrue(g.thumbCached); XCTAssertTrue(g.previewCached); XCTAssertFalse(g.onCard)
    }

    func testResetTransientStatesAfterCrash() throws {
        var a = rec("/sd/A/1.JPG"); a.state = .downloading
        var b = rec("/sd/A/2.JPG"); b.state = .uploading
        var c = rec("/sd/A/3.JPG"); c.state = .uploaded
        for x in [a, b, c] { try index.upsert(x) }
        try index.resetTransient()
        XCTAssertEqual(try index.get(a.uid)?.state, .discovered)
        XCTAssertEqual(try index.get(b.uid)?.state, .downloaded)
        XCTAssertEqual(try index.get(c.uid)?.state, .uploaded)
    }

    func testRekeyReplacesProvisionalRow() throws {
        let old = rec("/sd/A/1.JPG", size: nil, date: nil); try index.upsert(old)
        let new = rec("/sd/A/1.JPG")
        XCTAssertEqual(try index.rekey(old: old, new: new), new)
        XCTAssertNil(try index.get(old.uid)); XCTAssertEqual(try index.get(new.uid), new)
    }

    func testRekeyMergesIntoExistingFinalRow() throws {
        var existing = rec("/sd/A/1.JPG"); existing.state = .verified; existing.onCard = false
        try index.upsert(existing)
        let old = rec("/sd/B/1.JPG", size: nil, date: nil); try index.upsert(old)
        var new = rec("/sd/A/1.JPG"); new.cardPath = "/sd/B/1.JPG"
        let merged = try index.rekey(old: old, new: new)
        XCTAssertEqual(merged.state, .verified); XCTAssertTrue(merged.onCard); XCTAssertEqual(merged.cardPath, "/sd/B/1.JPG")
        XCTAssertNil(try index.get(old.uid)); XCTAssertEqual(try index.get(existing.uid), merged)
    }

    func testDirsUpsertAndRead() throws {
        XCTAssertNil(try index.dir("/sd/A"))
        try index.upsertDir(DirRecord(path: "/sd/A", fileCount: 3, signature: "abc", listedAt: t0))
        try index.upsertDir(DirRecord(path: "/sd/A", fileCount: 4, signature: "def", listedAt: t0))
        XCTAssertEqual(try index.dir("/sd/A"), DirRecord(path: "/sd/A", fileCount: 4, signature: "def", listedAt: t0))
    }

    func testMigrationRecomputesKeysAndMergesDuplicates() throws {
        let path = FileManager.default.temporaryDirectory.appendingPathComponent("idx-\(UUID()).sqlite").path
        defer { try? FileManager.default.removeItem(atPath: path) }
        let wifiPath = "/ccapi/ver100/contents/sd/100CANON/IMG_1.JPG"
        do {
            let idx = try PhotoIndex(path: path)
            var old = rec(wifiPath, size: 100, date: "Sat, 05 Dec 2026 00:25:38 GMT")
            old.uid = "k:ancienne-cle"; old.state = .verified; old.remotePath = "/Photos/EOS RP/2026/2026-12-05/IMG_1.JPG"
            try idx.upsert(old)
            var twin = old; twin.uid = "k:autre-ancienne"; twin.state = .discovered   // même photo, ancienne clé différente
            try idx.upsert(twin)
            var prov = rec("/ccapi/ver100/contents/sd/100CANON/IMG_2.JPG", size: nil, date: nil); prov.uid = "p:ancienne"
            try idx.upsert(prov)
            try idx.setSchemaVersion(0)
        }
        let idx = try PhotoIndex(path: path)
        let finalKey = PhotoKey.final("sd/100CANON/IMG_1.JPG", size: 100, date: "20261205T002538")
        let rows = try idx.all()
        XCTAssertEqual(rows.count, 2)
        let one = try XCTUnwrap(idx.get(finalKey))
        XCTAssertEqual(one.state, .verified, "l'état le plus avancé est conservé")
        XCTAssertEqual(one.remotePath, "/Photos/EOS RP/2026/2026-12-05/IMG_1.JPG")
        XCTAssertNotNil(try idx.get(PhotoKey.provisional("sd/100CANON/IMG_2.JPG")))
        XCTAssertEqual(Set(idx.migratedKeys.map(\.old)), ["k:ancienne-cle", "k:autre-ancienne", "p:ancienne"])
        XCTAssertTrue(try PhotoIndex(path: path).migratedKeys.isEmpty, "migration faite une seule fois")
    }

    func testMigrationV2StoresNormalizedPathsKeepingKeys() throws {
        let path = FileManager.default.temporaryDirectory.appendingPathComponent("idx-\(UUID()).sqlite").path
        defer { try? FileManager.default.removeItem(atPath: path) }
        let r = rec("/ccapi/ver100/contents/sd/100CANON/IMG_1.JPG")
        do {
            let idx = try PhotoIndex(path: path)
            try idx.upsert(r)
            try idx.upsertDir(DirRecord(path: "/ccapi/ver100/contents/sd/100CANON", fileCount: 1, signature: "x", listedAt: t0))
            try idx.setSchemaVersion(1)
        }
        let idx = try PhotoIndex(path: path)
        let m = try XCTUnwrap(idx.get(r.uid), "clé inchangée")
        XCTAssertEqual(m.cardPath, "sd/100CANON/IMG_1.JPG")
        XCTAssertEqual(m.dir, "sd/100CANON")
        XCTAssertNil(try idx.dir("/ccapi/ver100/contents/sd/100CANON"), "dossiers relistés au prochain passage")
    }

    func testPersistsAcrossReopen() throws {
        let path = FileManager.default.temporaryDirectory.appendingPathComponent("idx-\(UUID()).sqlite").path
        defer { try? FileManager.default.removeItem(atPath: path) }
        let r = rec("/sd/A/1.JPG")
        try PhotoIndex(path: path).upsert(r)
        XCTAssertEqual(try PhotoIndex(path: path).get(r.uid), r)
    }
}
