@testable import RPSyncCore
import XCTest

final class ToneIndexTests: XCTestCase {
    private func index() throws -> PhotoIndex {
        try PhotoIndex(path: FileManager.default.temporaryDirectory.appendingPathComponent("tone-\(UUID()).sqlite").path)
    }
    private let f = Features(mean: 0.2, p05: 0.01, p50: 0.18, p95: 0.6, clippedHigh: 0, clippedLow: 0.02)

    func testOffsetsAndExamplesRoundTrip() throws {
        let i = try index()
        XCTAssertNil(try i.tone("k:1"))
        try i.setTone("k:1", Offset(ev: 0.3, contrast: -0.1), manual: true, features: f)
        try i.setTone("r:/Photos/EOS RP/2026/2026-12-05/IMG_2.JPG", Offset(ev: 0.15), manual: false, features: f)
        let t = try XCTUnwrap(try i.tone("k:1"))
        XCTAssertEqual(t.offset, Offset(ev: 0.3, contrast: -0.1)); XCTAssertTrue(t.manual)
        XCTAssertEqual(t.features?.mean ?? -1, 0.2, accuracy: 1e-4)
        XCTAssertEqual(try i.examples().map(\.offset), [Offset(ev: 0.3, contrast: -0.1)], "seules les photos ajustées à la main apprennent")
    }

    func testAdoptingATrendShiftsEveryStoredOffset() throws {
        let i = try index()
        try i.setTone("a", Offset(ev: 0.3), manual: true, features: f)
        try i.setTone("b", Offset(ev: 0.1, contrast: 0.2), manual: false, features: nil)
        try i.shiftTones(by: Offset(ev: 0.3))
        XCTAssertEqual(try i.tone("a")?.offset.ev ?? 9, 0, accuracy: 1e-9)
        XCTAssertEqual(try i.tone("b")?.offset.ev ?? 9, -0.2, accuracy: 1e-9)
        XCTAssertEqual(try i.tone("b")?.offset.contrast ?? 9, 0.2, accuracy: 1e-9)
    }
}
