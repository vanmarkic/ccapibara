@testable import RPSyncCore
import XCTest

/// Mêmes cas que `SignatureTest.kt` (Android).
final class SignatureTests: XCTestCase {
    private func gray(_ lo: Int, _ hi: Int, n: Int = 4000, seed: UInt64 = 1) -> [UInt32] {
        var r = AutoToneTests.Rng(s: seed); return (0..<n).map { _ in AutoToneTests.gray(r.next(lo, hi)) }
    }

    private func examples(_ lo: Int, _ hi: Int, _ ev: Double, _ seeds: ClosedRange<UInt64>) -> [Example] {
        seeds.map { Example(features: Features.of(gray(lo, hi, seed: $0)), offset: Offset(ev: ev)) }
    }

    func testOffsetsAreRelativeToTheSignature() {
        let sig = Signature(base: AutoTone.Params(ev: 0.2, contrast: 0.3))
        let eff = sig.apply(Offset(ev: 0.15, contrast: -0.1))
        XCTAssertEqual(eff.ev, 0.35, accuracy: 1e-9); XCTAssertEqual(eff.contrast, 0.2, accuracy: 1e-9)
        var moved = sig; moved.base.ev = 0.5
        XCTAssertEqual(moved.apply(Offset(ev: 0.15)).ev, 0.65, accuracy: 1e-9)
        XCTAssertEqual(sig.apply(Offset(ev: 5)).ev, 1, accuracy: 1e-9)
    }

    func testJsonV1RoundTripAndTolerant() {
        let sig = Signature(base: AutoTone.Params(strength: 0.4, ev: -0.15, contrast: 0.25, highlights: 0.5), enabled: true)
        let json = SignatureCodec.encode(sig)
        XCTAssertTrue(json.contains("\"version\":1"), json)
        XCTAssertEqual(SignatureCodec.decode(json), sig)
        XCTAssertEqual(SignatureCodec.decode("{\"version\":1}"), Signature())
        XCTAssertEqual(SignatureCodec.decode("{\"version\":1,\"enabled\":false,\"futur\":3}")?.enabled, false)
        XCTAssertNil(SignatureCodec.decode("{\"version\":99}"))
        XCTAssertNil(SignatureCodec.decode("n'importe quoi"))
        XCTAssertNil(SignatureCodec.decode(nil))
    }

    func testAndroidJsonIsReadable() {
        let kotlin = #"{"version":1,"enabled":true,"strength":0.5,"ev":0.0,"contrast":0.0,"highlights":0.3}"#
        XCTAssertEqual(SignatureCodec.decode(kotlin), Signature())
    }

    func testFeaturesDescribeTheSceneKey() {
        let dark = Features.of(gray(0, 60)), bright = Features.of(gray(180, 255))
        XCTAssertTrue(dark.mean < 0.3 && bright.mean > 0.7)
        XCTAssertLessThan(dark.p95, bright.p05)
        XCTAssertGreaterThan(Features.of(gray(250, 255)).clippedHigh, 0.5)
        XCTAssertGreaterThan(Features.of(gray(0, 4)).clippedLow, 0.5)
        XCTAssertEqual(Features.decode(dark.encode())?.mean ?? -1, dark.mean, accuracy: 1e-4)
        XCTAssertNil(Features.decode("1;2"))
    }

    func testLearnerNeedsEvidenceThenFollowsContext() {
        let dark = Features.of(gray(0, 60)), bright = Features.of(gray(180, 255)), l = Learner()
        XCTAssertNil(l.suggest(dark, []))
        let ex = examples(0, 60, 0.4, 1...6) + examples(180, 255, -0.3, 1...6)
        let sd = l.suggest(dark, ex)!, sb = l.suggest(bright, ex)!
        XCTAssertTrue(sd.ev > 0.2 && sd.ev <= 0.4, "\(sd.ev)")
        XCTAssertTrue(sb.ev < -0.15 && sb.ev >= -0.3, "\(sb.ev)")
        XCTAssertNil(l.globalTrend(ex))
    }

    func testFewOrDistantExamplesShrinkToZero() {
        let l = Learner()
        let s = l.suggest(Features.of(gray(0, 60, seed: 9)), [Example(features: Features.of(gray(0, 60)), offset: Offset(ev: 0.6))])
        XCTAssertTrue(s == nil || s!.ev < 0.35)
        let far = l.suggest(Features.of(gray(200, 255)), examples(0, 50, 0.5, 1...6))
        XCTAssertTrue(far == nil || abs(far!.ev) < 0.1)
    }

    func testConsistentTrendEverywhereProposesABaseUpdate() throws {
        let l = Learner()
        let ex = examples(0, 60, 0.3, 1...5) + examples(100, 200, 0.25, 1...5) + examples(180, 255, 0.3, 1...5)
        let t = try XCTUnwrap(l.globalTrend(ex))
        XCTAssertEqual(t.ev, 0.3, accuracy: 0.06)
        let sig = Signature(), o = Offset(ev: 0.3, contrast: 0.1)
        let (sig2, o2) = Learner.adopt(sig, trend: t, photo: o)
        XCTAssertEqual(sig.apply(o).ev, sig2.apply(o2).ev, accuracy: 1e-9)
        XCTAssertEqual(sig.apply(o).contrast, sig2.apply(o2).contrast, accuracy: 1e-9)
    }

    func testWandStartsFromSignaturePlusPhotoOffsetAndRecordsTheDifference() {
        var sig = Signature(); sig.base.ev = 0.15; sig.base.contrast = -0.2
        let p = WandStart.params(signature: sig, stored: Offset(ev: 0.3))
        XCTAssertEqual(p.ev, 0.45, accuracy: 1e-9); XCTAssertEqual(p.contrast, -0.2, accuracy: 1e-9)
        XCTAssertEqual(WandStart.offset(of: p.brighter(), signature: sig), Offset(ev: 0.45, contrast: 0))
        sig.enabled = false
        XCTAssertEqual(WandStart.params(signature: sig, stored: Offset(ev: 0.3)), AutoTone.Params(), "signature désactivée : Auto d'origine")
        XCTAssertEqual(WandStart.offset(of: AutoTone.Params(ev: 0.3), signature: sig), Offset(ev: 0.3))
    }
}
