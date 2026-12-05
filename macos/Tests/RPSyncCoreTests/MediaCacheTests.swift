@testable import RPSyncCore
import XCTest

final class FakePreviews: PreviewSource, @unchecked Sendable {
    private let lock = NSLock()
    private var _calls: [String] = []
    let gate = Gate()
    var gated = false
    private var _cancelled = 0
    var calls: [String] { lock.withLock { _calls } }
    var cancelledFetches: Int { lock.withLock { _cancelled } }

    func variant(_ path: String, _ v: Variant, priority: Priority) async throws -> Data {
        lock.withLock { _calls.append("\(v.rawValue) \(path) \(priority)") }
        if gated { await gate.wait(); if Task.isCancelled { lock.withLock { _cancelled += 1 }; throw CancellationError() } }
        return Data("\(v.rawValue):\(path)".utf8)
    }
    func displayOrFallback(_ path: String, priority: Priority) async throws -> Data {
        lock.withLock { _calls.append("display* \(path) \(priority)") }
        return Data("display:\(path)".utf8)
    }
}

final class MediaCacheTests: XCTestCase {
    private var dir: URL!
    private var cache: MediaCache!

    override func setUpWithError() throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("cache-\(UUID())")
        cache = MediaCache(base: dir)
    }
    override func tearDownWithError() throws { try? FileManager.default.removeItem(at: dir) }

    func testStoreReadAndRename() throws {
        XCTAssertNil(cache.data("p:abc", .thumbnail))
        try cache.store(Data([1, 2]), "p:abc", .thumbnail)
        XCTAssertEqual(cache.data("p:abc", .thumbnail), Data([1, 2]))
        XCTAssertNil(cache.data("p:abc", .display))
        XCTAssertFalse(cache.url("p:abc", .thumbnail).lastPathComponent.contains(":"))
        cache.rename("p:abc", "k:def")
        XCTAssertNil(cache.data("p:abc", .thumbnail))
        XCTAssertEqual(cache.data("k:def", .thumbnail), Data([1, 2]))
    }

    func testRenameKeepsExistingTarget() throws {
        try cache.store(Data([1]), "p:a", .thumbnail)
        try cache.store(Data([9]), "k:b", .thumbnail)
        cache.rename("p:a", "k:b")
        XCTAssertEqual(cache.data("k:b", .thumbnail), Data([9]))
        XCTAssertNil(cache.data("p:a", .thumbnail))
    }

    private func setup() throws -> (PreviewLoader, PhotoIndex, PhotoRecord, FakePreviews) {
        let index = try PhotoIndex(path: ":memory:")
        let r = PhotoRecord.fromCard(path: "/sd/A/IMG_1.JPG", size: 1, captureDate: "2026:12:01 10:00:00")
        try index.upsert(r)
        let src = FakePreviews()
        return (PreviewLoader(cache: cache, index: index, source: src), index, r, src)
    }

    func testThumbnailFetchedOnceThenServedFromDisk() async throws {
        let (loader, index, r, src) = try setup()
        let a = try await loader.thumbnail(r)
        let b = try await loader.thumbnail(r)
        XCTAssertEqual(a, b)
        XCTAssertEqual(src.calls, ["thumbnail /sd/A/IMG_1.JPG visible"])
        XCTAssertTrue(try XCTUnwrap(index.get(r.uid)).thumbCached)
    }

    func testConcurrentRequestsShareOneFetch() async throws {
        let (loader, _, r, src) = try setup()
        src.gated = true
        async let a = loader.thumbnail(r)
        async let b = loader.thumbnail(r)
        await settle()
        src.gate.open()
        let (x, y) = try await (a, b)
        XCTAssertEqual(x, y)
        XCTAssertEqual(src.calls.count, 1)
    }

    func testFetchCancelledWhenNobodyWaitsAnymore() async throws {
        let (loader, _, r, src) = try setup()
        src.gated = true
        let waiter = Task { try await loader.thumbnail(r) }
        await settle()
        waiter.cancel(); await settle()
        src.gate.open(); await settle()
        XCTAssertEqual(src.cancelledFetches, 1)
        XCTAssertNil(loader.cachedThumbnail(r))
        _ = try await loader.thumbnail(r)   // nouvelle demande : nouvelle requête
        XCTAssertEqual(src.calls.count, 2)
    }

    func testDisplayUsesFallbackAndFullscreenPriority() async throws {
        let (loader, index, r, src) = try setup()
        _ = try await loader.display(r)
        _ = try await loader.display(r)
        XCTAssertEqual(src.calls, ["display* /sd/A/IMG_1.JPG fullscreen"])
        XCTAssertTrue(try XCTUnwrap(index.get(r.uid)).previewCached)
    }

    func testCachedOnlyWorksOffline() async throws {
        let (loader, _, r, _) = try setup()
        XCTAssertNil(loader.cachedThumbnail(r))
        _ = try await loader.thumbnail(r)
        XCTAssertNotNil(loader.cachedThumbnail(r))
    }
}
