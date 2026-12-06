@testable import RPSyncCore
import XCTest

/// Mêmes propriétés que `AutoToneTest.kt` (Android) ; images de synthèse avec un générateur déterministe.
final class AutoToneTests: XCTestCase {
    struct Rng { var s: UInt64; mutating func next(_ lo: Int, _ hi: Int) -> Int {
        s = s &* 6364136223846793005 &+ 1442695040888963407; return lo + Int((s >> 33) % UInt64(hi - lo + 1)) } }
    static func gray(_ g: Int) -> UInt32 { 0xFF00_0000 | UInt32(g) << 16 | UInt32(g) << 8 | UInt32(g) }
    private func img(_ lo: Int, _ hi: Int, n: Int = 20_000, seed: UInt64 = 1) -> [UInt32] {
        var r = Rng(s: seed); return (0..<n).map { _ in Self.gray(r.next(lo, hi)) }
    }
    private func applied(_ px: [UInt32], _ c: AutoTone.Curve) -> [UInt32] { var p = px; AutoTone.apply(&p, c); return p }

    func testUnderexposedGetsLighterButGently() {
        let px = img(5, 110), before = AutoTone.meanLuma(px)
        let after = AutoTone.meanLuma(applied(px, AutoTone.analyze(px)))
        XCTAssertGreaterThan(after, before + 15); XCTAssertLessThan(after, 135)
    }

    func testOverexposedGetsDarkerButGently() {
        let px = img(140, 252), before = AutoTone.meanLuma(px)
        let after = AutoTone.meanLuma(applied(px, AutoTone.analyze(px)))
        XCTAssertLessThan(after, before - 10); XCTAssertGreaterThan(after, 110)
    }

    func testWellExposedIsAlmostUntouched() {
        let px = img(0, 255)
        let c = AutoTone.analyze(px, AutoTone.Params(highlights: 0))
        XCTAssertTrue(c.lut.enumerated().allSatisfy { abs($0.offset - $0.element) <= 8 })
        let a = AutoTone.analyze(px)
        XCTAssertTrue((0...150).allSatisfy { abs(a.lut[$0] - $0) <= 8 }); XCTAssertLessThan(a.lut[220], 220); XCTAssertEqual(a.lut[255], 255)
    }

    func testEveryPresetAndExtremeIsMonotonic() {
        let px = img(5, 200)
        let all = AutoTone.presets.map(\.1) + [AutoTone.Params(ev: 1, contrast: 1, highlights: 0.75), AutoTone.Params(ev: -1, contrast: -1, highlights: 0.75)]
        for p in all { let l = AutoTone.analyze(px, p).lut; XCTAssertTrue((1...255).allSatisfy { l[$0] >= l[$0 - 1] }, "\(p)") }
        XCTAssertEqual(AutoTone.presets.map(\.0), ["Auto", "Doux", "Ombres", "Contraste"])
    }

    func testSCurveAndInverseS() {
        let px = img(0, 255)
        let flat = AutoTone.analyze(px, AutoTone.Params(highlights: 0)).lut
        let s = AutoTone.analyze(px, AutoTone.Params(contrast: 0.5, highlights: 0)).lut
        let inv = AutoTone.analyze(px, AutoTone.Params(contrast: -0.5, highlights: 0)).lut
        XCTAssertTrue(s[64] < flat[64] && s[192] > flat[192]); XCTAssertTrue(inv[64] > flat[64] && inv[192] < flat[192])
    }

    func testArrowsMoveExposureAndAreBounded() {
        let px = img(30, 180), p = AutoTone.Params()
        func mean(_ q: AutoTone.Params) -> Double { AutoTone.meanLuma(applied(px, AutoTone.analyze(px, q))) }
        XCTAssertGreaterThan(mean(p.brighter()), mean(p) + 3); XCTAssertLessThan(mean(p.darker()), mean(p) - 3)
        var q = p; for _ in 0..<20 { q = q.brighter() }
        XCTAssertEqual(q.ev, 1, accuracy: 1e-9)
    }

    func testFaceInShadowIsNotBlown() {
        var r = Rng(s: 2)
        let px = (0..<40_000).map { i in Self.gray(i % 10 == 0 ? r.next(110, 150) : r.next(5, 60)) }
        func face(_ q: AutoTone.Params) -> Double {
            let c = AutoTone.analyze(px, q)
            let f = px.enumerated().filter { $0.offset % 10 == 0 }.map { Double(c.lut[Int($0.element & 0xFF)]) }
            return f.reduce(0, +) / Double(f.count)
        }
        let unprotected = face(AutoTone.Params(ev: 0.3, highlights: 0)), shadows = face(AutoTone.preset("Ombres")!)
        XCTAssertTrue(shadows < unprotected && shadows < 215, "\(shadows) vs \(unprotected)")
    }

    func testHuePreservedAlphaKept() {
        let c = AutoTone.analyze(img(20, 120))
        var px: [UInt32] = [0x8040_2010]; AutoTone.apply(&px, c)
        XCTAssertEqual(px[0] >> 24, 0x80)
        let r = px[0] >> 16 & 0xFF, g = px[0] >> 8 & 0xFF, b = px[0] & 0xFF
        XCTAssertTrue(r >= g && g >= b)
    }

    func testSameCurveOnPreviewAndOriginal() {
        let big = img(10, 100, n: 200_000), small = Array(big[0..<20_000])
        let cs = AutoTone.analyze(small), cb = AutoTone.analyze(big, sampleStep: 10)
        XCTAssertTrue(cs.lut.indices.allSatisfy { abs(cs.lut[$0] - cb.lut[$0]) <= 3 })
    }

    // MARK: - Vecteurs de référence partagés avec Android (docs/shared/autotone-golden.json)

    static let goldenURL = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        .appendingPathComponent("../../../docs/shared/autotone-golden.json").standardized

    func testGoldenVectorsMatch() throws {
        let fresh = AutoToneGolden.compute()
        if ProcessInfo.processInfo.environment["RPSYNC_WRITE_GOLDEN"] == "1" {
            try FileManager.default.createDirectory(at: Self.goldenURL.deletingLastPathComponent(), withIntermediateDirectories: true)
            try AutoToneGolden.encode(fresh).write(to: Self.goldenURL)
        }
        let stored = try JSONDecoder().decode(AutoToneGolden.File.self, from: Data(contentsOf: Self.goldenURL))
        XCTAssertEqual(stored.cases.count, fresh.cases.count)
        for (a, b) in zip(stored.cases, fresh.cases) {
            XCTAssertEqual(a.name, b.name)
            XCTAssertTrue(zip(a.lut, b.lut).allSatisfy { abs($0 - $1) <= 1 }, a.name)
            XCTAssertEqual(a.black, b.black, a.name); XCTAssertEqual(a.white, b.white, a.name)
        }
    }
}
