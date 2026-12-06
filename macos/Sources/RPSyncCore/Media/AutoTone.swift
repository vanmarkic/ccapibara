import Foundation

/// « Baguette magique » — portage À L'IDENTIQUE de `AutoTone.kt` (Android). Correction légère de l'exposition sur
/// l'histogramme de luminance : niveaux (percentiles 0,5 / 99,5 %, étirés en partie, bornés), gamma vers 118,
/// courbe en S ou S inversé, épaule au-dessus de 60 %. Une LUT pour les trois canaux : teintes conservées.
/// Pixels ARGB (`UInt32`). Équivalence vérifiée par `docs/shared/autotone-golden.json`.
public enum AutoTone {
    public struct Params: Equatable, Sendable, Codable {
        public var strength = 0.5, ev = 0.0, contrast = 0.0, highlights = 0.3
        public init(strength: Double = 0.5, ev: Double = 0.0, contrast: Double = 0.0, highlights: Double = 0.3) {
            self.strength = strength; self.ev = ev; self.contrast = contrast; self.highlights = highlights
        }
        public func brighter() -> Params { var p = self; p.ev = Swift.min(ev + AutoTone.evStep, 1); return p }
        public func darker() -> Params { var p = self; p.ev = Swift.max(ev - AutoTone.evStep, -1); return p }
    }

    public static let evStep = 0.15

    public static let presets: [(String, Params)] = [
        ("Auto", Params()),
        ("Doux", Params(strength: 0.35, contrast: -0.35, highlights: 0.4)),
        ("Ombres", Params(strength: 0.5, ev: 0.3, contrast: -0.5, highlights: 0.6)),
        ("Contraste", Params(strength: 0.5, contrast: 0.4, highlights: 0.2)),
    ]
    public static func preset(_ name: String) -> Params? { presets.first { $0.0 == name }?.1 }

    public struct Curve: Equatable, Sendable {
        public let lut: [Int], black: Int, white: Int, gamma: Double
        public var isIdentity: Bool { lut.enumerated().allSatisfy { abs($0.offset - $0.element) <= 1 } }
    }

    @inline(__always) static func luma(_ c: UInt32) -> Int {
        (299 * Int(c >> 16 & 0xFF) + 587 * Int(c >> 8 & 0xFF) + 114 * Int(c & 0xFF)) / 1000
    }

    /// `Math.round` de Kotlin/Java : arrondi vers +∞ à mi-chemin.
    @inline(__always) static func round(_ x: Double) -> Int { Int((x + 0.5).rounded(.down)) }
    @inline(__always) static func clamp<T: Comparable>(_ x: T, _ lo: T, _ hi: T) -> T { Swift.min(Swift.max(x, lo), hi) }

    public static func analyze(_ pixels: [UInt32], _ params: Params = Params(), sampleStep: Int = 1) -> Curve {
        let strength = params.strength
        var hist = [Int](repeating: 0, count: 256), n = 0
        var i = 0
        while i < pixels.count { hist[luma(pixels[i])] += 1; n += 1; i += sampleStep }
        func pct(_ p: Double) -> Int {
            var acc = 0; let limit = Double(n) * p
            for v in 0...255 { acc += hist[v]; if Double(acc) > limit { return v } }
            return 255
        }
        let lo = pct(0.005), hi = pct(0.995)
        let black = clamp(round(Double(lo) * strength), 0, 40)
        let white = clamp(round(255 - Double(255 - hi) * strength), 200, 255)
        let range = Swift.max(white - black, 1)
        func stretch(_ v: Int) -> Double { clamp(Double(v - black) * 255.0 / Double(range), 0.0, 255.0) }
        var sum = 0.0
        for v in 0...255 { sum += Double(hist[v]) * stretch(v) }
        let mean = clamp(sum / Double(Swift.max(n, 1)), 1.0, 254.0)
        let target = mean + (118.0 - mean) * strength
        let autoGamma = clamp(Foundation.log(target / 255.0) / Foundation.log(mean / 255.0), 0.75, 1.35)
        let gamma = clamp(autoGamma * Foundation.pow(2.0, -params.ev), 0.5, 2.0)
        let k = clamp(params.contrast, -1.0, 1.0), h = clamp(params.highlights, 0.0, 0.75)
        let lut = (0...255).map { v -> Int in
            var x = Foundation.pow(stretch(v) / 255.0, gamma)
            x -= k * Foundation.sin(2 * Double.pi * x) / (2 * Double.pi)
            if x > shoulder { let d = (x - shoulder) / (1 - shoulder); x -= h * (1 - shoulder) * 4 * d * d * (1 - d) }
            return clamp(round(255.0 * x), 0, 255)
        }
        return Curve(lut: lut, black: black, white: white, gamma: gamma)
    }

    static let shoulder = 0.6

    public static func apply(_ pixels: inout [UInt32], _ c: Curve, from: Int = 0, to: Int? = nil) {
        let l = c.lut.map(UInt32.init)
        for k in from..<(to ?? pixels.count) {
            let p = pixels[k]
            pixels[k] = (p & 0xFF00_0000) | l[Int(p >> 16 & 0xFF)] << 16 | l[Int(p >> 8 & 0xFF)] << 8 | l[Int(p & 0xFF)]
        }
    }

    public static func meanLuma(_ pixels: [UInt32]) -> Double {
        Double(pixels.reduce(0) { $0 + luma($1) }) / Double(pixels.count)
    }
}
