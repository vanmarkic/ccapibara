@testable import RPSyncCore
import XCTest

/// Faux boîtier pour les originaux : reprend après les octets déjà présents dans le `.part`.
final class FakeOriginals: OriginalSource, @unchecked Sendable {
    private let lock = NSLock()
    private var _content: [String: Data] = [:]
    private var _starts: [Int] = []
    let gate = Gate()
    var gated = false
    var starts: [Int] { lock.withLock { _starts } }
    func set(_ path: String, _ d: Data) { lock.withLock { _content[path] = d } }

    func download(_ path: String, to part: URL, priority: Priority,
                  onProgress: @escaping @Sendable (Int64, Int64?) -> Void) async throws -> DownloadResult {
        if gated { await gate.wait() }
        let full = lock.withLock { _content[path] } ?? Data()
        let fm = FileManager.default
        if !fm.fileExists(atPath: part.path) { fm.createFile(atPath: part.path, contents: nil) }
        let have = (try? Data(contentsOf: part))?.count ?? 0
        lock.withLock { _starts.append(have) }
        let h = try FileHandle(forWritingTo: part); try h.seekToEnd()
        try h.write(contentsOf: full.subdata(in: min(have, full.count)..<full.count)); try h.close()
        onProgress(Int64(full.count), Int64(full.count))
        return DownloadResult(written: Int64(full.count), expected: Int64(full.count), resumed: have > 0)
    }
}

final class PhotoDownloaderTests: XCTestCase {
    private var root: URL!
    private var index: PhotoIndex!
    private let source = FakeOriginals()
    private let body = Data((0..<10_000).map { UInt8($0 % 251) })
    private var connected = true
    private let enriched = Recorder<String>()

    override func setUpWithError() throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("dl-\(UUID())")
        index = try PhotoIndex(path: ":memory:")
        source.set("/sd/A/IMG_1.JPG", body)
    }
    override func tearDownWithError() throws { try? FileManager.default.removeItem(at: root) }

    private func downloader() -> PhotoDownloader {
        let c = connected, enriched = enriched
        return PhotoDownloader(index: index, source: source, root: root, isConnected: { c },
                               enrich: { p in enriched.add(p.name); return nil }, today: { "2026-12-06" })
    }

    private func photo(size: Int? = 10_000, date: String? = "2026:12:01 10:00:00") throws -> PhotoRecord {
        let r = PhotoRecord.fromCard(path: "/sd/A/IMG_1.JPG", size: size, captureDate: date)
        try index.upsert(r); return r
    }

    private func file(_ rel: String) -> URL { root.appendingPathComponent(rel) }

    func testDownloadsIntoDayFolderAndRecordsIt() async throws {
        let r = try await downloader().ensureLocal(try photo(), priority: .fullscreen)
        XCTAssertEqual(r.state, .downloaded)
        XCTAssertEqual(r.localPath, file("2026-12-01/IMG_1.JPG").path)
        XCTAssertEqual(r.localSize, 10_000); XCTAssertNotNil(r.downloadedAt)
        XCTAssertEqual(try Data(contentsOf: file("2026-12-01/IMG_1.JPG")), body)
        XCTAssertFalse(FileManager.default.fileExists(atPath: file("2026-12-01/IMG_1.JPG.part").path))
        XCTAssertEqual(try index.get(r.uid), r)
    }

    func testCopyOfABackedUpPhotoKeepsItsBackupState() async throws {
        var p = try photo(); p.state = .verified; p.remotePath = "/Photos/EOS RP/2026/2026-12-01/IMG_1.JPG"; p.verifiedAt = Date()
        try index.upsert(p)
        let r = try await downloader().ensureLocal(p, priority: .fullscreen)
        XCTAssertEqual(r.state, .verified); XCTAssertEqual(r.remotePath, p.remotePath)
        XCTAssertEqual(r.localPath, file("2026-12-01/IMG_1.JPG").path)
        XCTAssertEqual(try index.get(p.uid)?.state, .verified)
    }

    func testResumesFromExistingPart() async throws {
        try FileManager.default.createDirectory(at: file("2026-12-01"), withIntermediateDirectories: true)
        try body.prefix(4_000).write(to: file("2026-12-01/IMG_1.JPG.part"))
        _ = try await downloader().ensureLocal(try photo(), priority: .backup)
        XCTAssertEqual(source.starts, [4_000])
        XCTAssertEqual(try Data(contentsOf: file("2026-12-01/IMG_1.JPG")), body)
    }

    func testSizeMismatchFailsKeepsPartAndRetryGoesBack() async throws {
        let p = try photo(size: 12_000)   // l'info annonce plus que ce qui arrive
        do { _ = try await downloader().ensureLocal(p, priority: .backup); XCTFail("doit échouer") } catch {}
        let f = try XCTUnwrap(index.get(p.uid))
        XCTAssertEqual(f.state, .failed); XCTAssertEqual(f.failedFrom, .discovered)
        XCTAssertTrue(f.lastError?.contains("incomplet") ?? false, f.lastError ?? "")
        XCTAssertFalse(FileManager.default.fileExists(atPath: file("2026-12-01/IMG_1.JPG").path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: file("2026-12-01/IMG_1.JPG.part").path))
        let r = try await downloader().retry(p.uid)
        XCTAssertEqual(r?.state, .discovered)
    }

    func testAlreadyLocalIsNotDownloadedAgain() async throws {
        let d = downloader()
        let p = try photo()
        _ = try await d.ensureLocal(p, priority: .backup)
        _ = try await d.ensureLocal(p, priority: .backup)
        XCTAssertEqual(source.starts.count, 1)
    }

    func testForeignFileWithSameNameGetsSuffix() async throws {
        try FileManager.default.createDirectory(at: file("2026-12-01"), withIntermediateDirectories: true)
        try Data([1, 2, 3]).write(to: file("2026-12-01/IMG_1.JPG"))
        let r = try await downloader().ensureLocal(try photo(), priority: .backup)
        XCTAssertEqual(r.localPath, file("2026-12-01/IMG_1_1.JPG").path)
        XCTAssertEqual(try Data(contentsOf: file("2026-12-01/IMG_1.JPG")), Data([1, 2, 3]))
    }

    func testRefusesWhenDisconnectedOrOffCard() async throws {
        connected = false
        let p = try photo()
        do { _ = try await downloader().ensureLocal(p, priority: .backup); XCTFail() } catch let e as DownloadError {
            XCTAssertEqual(e, .notConnected)
        }
        connected = true
        var off = p; off.onCard = false; try index.upsert(off)
        do { _ = try await downloader().ensureLocal(off, priority: .backup); XCTFail() } catch let e as DownloadError {
            XCTAssertEqual(e, .notOnCard)
        }
        XCTAssertEqual(try index.get(p.uid)?.state, .discovered)
    }

    func testConcurrentRequestsShareOneDownload() async throws {
        let d = downloader(), p = try photo()
        source.gated = true
        async let a = d.ensureLocal(p, priority: .fullscreen)
        async let b = d.ensureLocal(p, priority: .backup)
        await settle(); source.gate.open()
        let (x, y) = try await (a, b)
        XCTAssertEqual(x.localPath, y.localPath)
        XCTAssertEqual(source.starts.count, 1)
    }

    func testProvisionalIsEnrichedFirstAndUnknownDayUsesToday() async throws {
        let r = try await downloader().ensureLocal(try photo(size: nil, date: nil), priority: .backup)
        XCTAssertEqual(enriched.all, ["IMG_1.JPG"])
        XCTAssertEqual(r.localPath, file("2026-12-06/IMG_1.JPG").path)
    }
}
