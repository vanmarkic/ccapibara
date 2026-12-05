@testable import RPSyncCore
import XCTest

final class CcapiDownloadTests: XCTestCase {
    private static let full = Data((0..<500_000).map { UInt8($0 % 251) })
    private var part: URL!

    override func setUp() {
        part = FileManager.default.temporaryDirectory.appendingPathComponent("rpsync-\(UUID().uuidString).part")
        let full = Self.full
        StubCamera.install { req in
            let range = req.value(forHTTPHeaderField: "Range")
            if req.url!.path.hasSuffix("IGNORES_RANGE.JPG") || range == nil { return .init(body: full) }
            let start = Int(range!.dropFirst("bytes=".count).dropLast())!
            return .init(status: 206, headers: ["Content-Range": "bytes \(start)-\(full.count - 1)/\(full.count)"],
                         body: full.subdata(in: start..<full.count))
        }
    }

    override func tearDown() { try? FileManager.default.removeItem(at: part) }

    private func client() -> CcapiClient {
        let ep = CameraEndpoint(session: StubCamera.session(), base: URL(string: "http://cam:8080")!)
        return CcapiClient(scheduler: CameraRequestScheduler(classify: classifyCameraError)) { ep }
    }

    func testFullDownload() async throws {
        let progress = Recorder<Int64>()
        let r = try await client().download("/sd/IMG_1.JPG", to: part, priority: .backup) { n, _ in progress.add(n) }
        XCTAssertEqual(r, DownloadResult(written: 500_000, expected: 500_000, resumed: false))
        XCTAssertEqual(try Data(contentsOf: part), Self.full)
        XCTAssertEqual(progress.all.last, 500_000)
        XCTAssertNil(StubCamera.requests.first?.value(forHTTPHeaderField: "Range"))
    }

    func testResumesFromPartialFile() async throws {
        try Self.full.prefix(100_000).write(to: part)
        let r = try await client().download("/sd/IMG_1.JPG", to: part, priority: .backup)
        XCTAssertEqual(StubCamera.requests.first?.value(forHTTPHeaderField: "Range"), "bytes=100000-")
        XCTAssertEqual(r, DownloadResult(written: 500_000, expected: 500_000, resumed: true))
        XCTAssertEqual(try Data(contentsOf: part), Self.full)
    }

    func testRangeIgnoredRestartsFromZero() async throws {
        try Data(repeating: 0xFF, count: 100_000).write(to: part)
        let r = try await client().download("/sd/IGNORES_RANGE.JPG", to: part, priority: .backup)
        XCTAssertEqual(r, DownloadResult(written: 500_000, expected: 500_000, resumed: false))
        XCTAssertEqual(try Data(contentsOf: part), Self.full, "pas de reste de l'ancien fichier")
    }
}
