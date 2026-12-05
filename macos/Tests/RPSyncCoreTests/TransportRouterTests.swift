@testable import RPSyncCore
import XCTest

private struct NamedTransport: CameraTransport {
    let name: String
    func ping() async -> Bool { true }
    func discover() async throws -> Capabilities { Capabilities(paths: [], contentsRoots: [name], pollingPath: nil, model: name) }
    func count(_ dir: String, priority: Priority) async throws -> Int? { 1 }
    func listDir(_ dir: String, priority: Priority) async throws -> DirListing { DirListing(subdirs: [], files: ["\(name)/\(dir)"], count: 1) }
    func info(_ path: String, priority: Priority) async throws -> FileInfo? { FileInfo(size: 1, date: name, playtime: nil) }
    func variant(_ path: String, _ v: Variant, priority: Priority) async throws -> Data { Data(name.utf8) }
    func displayOrFallback(_ path: String, priority: Priority) async throws -> Data { Data((name + "-display").utf8) }
    func download(_ path: String, to part: URL, priority: Priority,
                  onProgress: @escaping @Sendable (Int64, Int64?) -> Void) async throws -> DownloadResult {
        DownloadResult(written: 1, expected: 1, resumed: false)
    }
}

final class TransportRouterTests: XCTestCase {
    func testForwardsToActiveTransportAndRefusesWhenNone() async throws {
        let r = TransportRouter()
        let off = await r.ping()
        XCTAssertFalse(off)
        do { _ = try await r.listDir("d", priority: .visible); XCTFail() } catch let e as CameraError { XCTAssertEqual(e, .notConnected) }
        r.current = NamedTransport(name: "usb")
        let l = try await r.listDir("d", priority: .visible)
        XCTAssertEqual(l.files, ["usb/d"])
        let d = try await r.displayOrFallback("p", priority: .fullscreen)
        XCTAssertEqual(d, Data("usb-display".utf8))
        r.current = NamedTransport(name: "wifi")
        let m = try await r.discover().model
        XCTAssertEqual(m, "wifi")
    }
}
