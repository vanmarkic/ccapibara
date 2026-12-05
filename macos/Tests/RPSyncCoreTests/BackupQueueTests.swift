@testable import RPSyncCore
import XCTest

final class BackupQueueTests: XCTestCase {
    private var root: URL!
    private var index: PhotoIndex!
    private let originals = FakeOriginals()
    private let statuses = Recorder<BackupStatus>()
    private var connected = true
    private var mode = BackupMode.webdav

    override func setUpWithError() throws {
        FakeDav.reset()
        root = FileManager.default.temporaryDirectory.appendingPathComponent("bq-\(UUID())")
        index = try PhotoIndex(path: ":memory:")
        for n in 1...2 {
            originals.set("/sd/A/IMG_\(n).JPG", Data(repeating: UInt8(n), count: 1_000 * n))
            try index.upsert(PhotoRecord.fromCard(path: "/sd/A/IMG_\(n).JPG", size: 1_000 * n, captureDate: "2026:12:01 10:0\(n):00"))
        }
    }
    override func tearDown() { try? FileManager.default.removeItem(at: root) }

    private func queue() -> BackupQueue {
        let c = connected, m = mode, statuses = statuses
        let dl = PhotoDownloader(index: index, source: originals, root: root, isConnected: { c }, enrich: { _ in nil })
        let dav = WebDavClient(session: FakeDav.session(), base: URL(string: "https://1.connect.kdrive.infomaniak.com")!,
                               user: "me", password: "pw")
        return BackupQueue(index: index, downloader: dl, isConnected: { c },
                           target: { m == .webdav ? BackupTarget(dav: dav, root: "/Photos") : nil },
                           today: { "2026-12-06" }, onStatus: { statuses.add($0) })
    }

    private func row(_ n: Int) throws -> PhotoRecord { try XCTUnwrap(index.all().first { $0.name == "IMG_\(n).JPG" }) }

    func testWebDavPassDownloadsUploadsAndVerifies() async throws {
        await queue().runOnce()
        for n in 1...2 {
            let r = try row(n)
            XCTAssertEqual(r.state, .verified, r.lastError ?? "")
            XCTAssertEqual(r.remotePath, "/Photos/EOS RP/2026/2026-12-01/IMG_\(n).JPG")
            XCTAssertNotNil(r.verifiedAt)
            XCTAssertEqual(FakeDav.files[r.remotePath!], 1_000 * n)
        }
        XCTAssertEqual(statuses.all.last, BackupStatus(phase: .idle, done: 0, total: 0, current: nil))
        XCTAssertTrue(statuses.all.contains { $0.phase == .uploading && $0.total == 2 })
    }

    func testManualModeDoesNothing() async throws {
        mode = .manual
        await queue().runOnce()
        XCTAssertEqual(try row(1).state, .discovered)
        XCTAssertTrue(originals.starts.isEmpty)
    }

    func testDisconnectedStillUploadsWhatIsLocal() async throws {
        await queue().runOnce()   // tout est vérifié
        var r = try row(1); r.state = .downloaded; r.remotePath = nil; r.verifiedAt = nil; try index.upsert(r)
        FakeDav.files = [:]; FakeDav.dirs = ["/"]
        var d = try row(2); d.state = .discovered; d.localPath = nil; try index.upsert(d)
        connected = false
        await queue().runOnce()
        XCTAssertEqual(try row(1).state, .verified)
        XCTAssertEqual(try row(2).state, .discovered)
    }

    func testUploadedButUnverifiedIsVerifiedWithoutNewPut() async throws {
        await queue().runOnce()
        var r = try row(1); r.state = .uploaded; r.verifiedAt = nil; try index.upsert(r)
        let puts = FakeDav.puts.count
        await queue().runOnce()
        XCTAssertEqual(try row(1).state, .verified)
        XCTAssertEqual(FakeDav.puts.count, puts)
    }

    func testRemoteSizeMismatchGoesBackToDownloaded() async throws {
        await queue().runOnce()
        var r = try row(1); r.state = .uploaded; try index.upsert(r)
        FakeDav.files[r.remotePath!] = 7
        try await BackupQueue.verify(index: index, dav: WebDavClient(session: FakeDav.session(),
            base: URL(string: "https://1.connect.kdrive.infomaniak.com")!, user: "me", password: "pw"), r)
        XCTAssertEqual(try row(1).state, .downloaded)
    }

    func testFatalErrorStopsWithReadableReasonAndRetryWorks() async throws {
        FakeDav.forceCode = 401
        await queue().runOnce()
        let s = try XCTUnwrap(statuses.all.last)
        XCTAssertEqual(s.phase, .blocked("kDrive a refusé l'identifiant ou le mot de passe"))
        XCTAssertEqual(try row(1).state, .failed)
        XCTAssertEqual(try row(1).failedFrom, .downloaded)
        XCTAssertEqual(try row(2).state, .downloaded, "arrêt au premier échec fatal")
        FakeDav.forceCode = nil
        let q = queue()
        await q.retryAllFailed()
        await q.runOnce()
        XCTAssertEqual(try row(1).state, .verified)
        XCTAssertEqual(try row(2).state, .verified)
    }
}
