@testable import RPSyncCore
import XCTest

final class FakePtpCamera: PtpCamera, @unchecked Sendable {
    private let lock = NSLock()
    var content: [String: Data] = [:]
    private var _reads: [(Int64, Int64)] = []
    var reads: [(Int64, Int64)] { lock.withLock { _reads } }
    let model = "Canon EOS RP"

    func catalog() async throws -> [PtpFile] {
        content.keys.sorted().map { PtpFile(path: $0, size: content[$0]!.count, modified: "20261205T002538") }
    }
    func thumbnail(_ path: String) async throws -> Data { Data("thumb:\(path)".utf8) }
    func read(_ path: String, offset: Int64, length: Int64) async throws -> Data {
        lock.withLock { _reads.append((offset, length)) }
        guard let d = content[path] else { throw CameraError.http(404) }
        let a = Int(offset), b = min(d.count, Int(offset + length))
        return d.subdata(in: a..<b)
    }
}

final class PtpTransportTests: XCTestCase {
    private let cam = FakePtpCamera()
    private let body = Data((0..<10_000).map { UInt8($0 % 251) })

    override func setUp() {
        cam.content = ["sd/100CANON/IMG_1.JPG": body, "sd/100CANON/MVI_2.MP4": Data(count: 5), "sd/101CANON/IMG_3.JPG": Data(count: 7)]
    }

    private func transport(chunk: Int64 = 4_000) -> PtpTransport {
        PtpTransport(camera: cam, scheduler: CameraRequestScheduler(classify: classifyCameraError), chunk: chunk)
    }

    func testCatalogueAsNormalizedTree() async throws {
        let t = transport()
        let caps = try await t.discover()
        XCTAssertEqual(caps.contentsRoots, [""]); XCTAssertEqual(caps.model, "Canon EOS RP")
        let top = try await t.listDir("", priority: .visible)
        XCTAssertEqual(top.subdirs, ["sd"]); XCTAssertEqual(top.files, [])
        let sd = try await t.listDir("sd", priority: .visible)
        XCTAssertEqual(sd.subdirs, ["sd/100CANON", "sd/101CANON"])
        let dir = try await t.listDir("sd/100CANON", priority: .visible)
        XCTAssertEqual(dir.files, ["sd/100CANON/IMG_1.JPG", "sd/100CANON/MVI_2.MP4"])
        let n = try await t.count("sd/100CANON", priority: .visible)
        XCTAssertEqual(n, 2)
        let info = try await t.info("sd/100CANON/IMG_1.JPG", priority: .visible)
        XCTAssertEqual(info, FileInfo(size: 10_000, date: "20261205T002538", playtime: nil))
    }

    func testPreviewIsTheThumbnailForEveryFormat() async throws {
        let t = transport()
        let a = try await t.variant("sd/100CANON/IMG_1.JPG", .thumbnail, priority: .visible)
        let b = try await t.displayOrFallback("sd/100CANON/MVI_2.MP4", priority: .fullscreen)
        XCTAssertEqual(a, Data("thumb:sd/100CANON/IMG_1.JPG".utf8))
        XCTAssertEqual(b, Data("thumb:sd/100CANON/MVI_2.MP4".utf8))
    }

    func testDownloadInChunksAndResumeFromPart() async throws {
        let part = FileManager.default.temporaryDirectory.appendingPathComponent("ptp-\(UUID()).part")
        defer { try? FileManager.default.removeItem(at: part) }
        try body.prefix(3_000).write(to: part)
        let progress = Recorder<Int64>()
        let r = try await transport().download("sd/100CANON/IMG_1.JPG", to: part, priority: .backup) { n, _ in progress.add(n) }
        XCTAssertEqual(r, DownloadResult(written: 10_000, expected: 10_000, resumed: true))
        XCTAssertEqual(try Data(contentsOf: part), body)
        XCTAssertEqual(cam.reads.map(\.0), [3_000, 7_000], "reprise à 3 000, blocs de 4 000")
        XCTAssertEqual(progress.all.last, 10_000)
    }

    func testPartLargerThanFileRestartsFromZero() async throws {
        let part = FileManager.default.temporaryDirectory.appendingPathComponent("ptp-\(UUID()).part")
        defer { try? FileManager.default.removeItem(at: part) }
        try Data(count: 20_000).write(to: part)
        let r = try await transport(chunk: 100_000).download("sd/100CANON/IMG_1.JPG", to: part, priority: .backup) { _, _ in }
        XCTAssertFalse(r.resumed)
        XCTAssertEqual(try Data(contentsOf: part), body)
    }

    func testUnknownFile() async throws {
        let i = try await transport().info("sd/100CANON/NOPE.JPG", priority: .visible)
        XCTAssertNil(i)
    }
}
