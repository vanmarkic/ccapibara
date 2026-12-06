import Foundation

/// Signature de retouche — portage À L'IDENTIQUE de `Signature.kt` (Android). Réglages RELATIFS (chaque photo est
/// d'abord mesurée par `AutoTone`) ; une photo n'a que des écarts (`Offset`) par-dessus.
public struct Signature: Equatable, Sendable {
    public var base: AutoTone.Params, enabled: Bool
    public init(base: AutoTone.Params = AutoTone.Params(), enabled: Bool = true) { self.base = base; self.enabled = enabled }
    public func apply(_ o: Offset) -> AutoTone.Params {
        var p = base
        p.ev = AutoTone.clamp(base.ev + o.ev, -1.0, 1.0); p.contrast = AutoTone.clamp(base.contrast + o.contrast, -1.0, 1.0)
        return p
    }
}

/// Écart d'une photo par rapport à la signature.
public struct Offset: Equatable, Sendable, Codable {
    public var ev: Double, contrast: Double
    public init(ev: Double = 0, contrast: Double = 0) { self.ev = ev; self.contrast = contrast }
    public var isZero: Bool { abs(ev) < 1e-9 && abs(contrast) < 1e-9 }
    public static func - (a: Offset, b: Offset) -> Offset { Offset(ev: a.ev - b.ev, contrast: a.contrast - b.contrast) }
}

/// Format v1 partagé Android ↔ macOS : {"version":1,"enabled":true,"strength":0.5,"ev":0.0,"contrast":0.0,"highlights":0.3}.
/// Champs manquants → défauts ; champs inconnus ignorés ; version inconnue refusée (nil), jamais devinée.
public enum SignatureCodec {
    private struct V1: Codable {
        var version: Int?, enabled: Bool?, strength: Double?, ev: Double?, contrast: Double?, highlights: Double?
    }

    public static func encode(_ s: Signature) -> String {
        func n(_ x: Double) -> String { x == x.rounded() ? String(format: "%.1f", x) : "\(x)" }
        return "{\"version\":1,\"enabled\":\(s.enabled),\"strength\":\(n(s.base.strength)),\"ev\":\(n(s.base.ev)),"
            + "\"contrast\":\(n(s.base.contrast)),\"highlights\":\(n(s.base.highlights))}"
    }

    public static func decode(_ text: String?) -> Signature? {
        guard let t = text, let v = try? JSONDecoder().decode(V1.self, from: Data(t.utf8)), (v.version ?? 1) == 1 else { return nil }
        let d = AutoTone.Params()
        return Signature(base: AutoTone.Params(strength: v.strength ?? d.strength, ev: v.ev ?? d.ev,
                                               contrast: v.contrast ?? d.contrast, highlights: v.highlights ?? d.highlights),
                         enabled: v.enabled ?? true)
    }
}

/// Mesures d'une scène (sur la vignette) : moyenne, percentiles 5/50/95 %, parts brûlée et bouchée.
public struct Features: Equatable, Sendable {
    public let mean, p05, p50, p95, clippedHigh, clippedLow: Double
    public var vector: [Double] { [mean, p05, p50, p95, clippedHigh, clippedLow] }
    public func distance(_ o: Features) -> Double { zip(vector, o.vector).reduce(0) { $0 + ($1.0 - $1.1) * ($1.0 - $1.1) }.squareRoot() }
    public func encode() -> String { vector.map { String(format: "%.4f", locale: Locale(identifier: "en_US_POSIX"), $0) }.joined(separator: ";") }

    public static func decode(_ s: String?) -> Features? {
        guard let v = s?.split(separator: ";").compactMap({ Double($0) }), v.count == 6 else { return nil }
        return Features(mean: v[0], p05: v[1], p50: v[2], p95: v[3], clippedHigh: v[4], clippedLow: v[5])
    }

    public static func of(_ pixels: [UInt32]) -> Features {
        var hist = [Int](repeating: 0, count: 256)
        for c in pixels { hist[AutoTone.luma(c)] += 1 }
        let n = Swift.max(pixels.count, 1)
        func pct(_ p: Double) -> Double {
            var acc = 0
            for v in 0...255 { acc += hist[v]; if Double(acc) > Double(n) * p { return Double(v) / 255.0 } }
            return 1
        }
        let mean = Double((0...255).reduce(0) { $0 + $1 * hist[$1] }) / (255.0 * Double(n))
        return Features(mean: mean, p05: pct(0.05), p50: pct(0.5), p95: pct(0.95),
                        clippedHigh: Double(hist[250...255].reduce(0, +)) / Double(n),
                        clippedLow: Double(hist[0...5].reduce(0, +)) / Double(n))
    }
}

/// Une photo ajustée à la main : sa scène et l'écart choisi.
public struct Example: Equatable, Sendable {
    public let features: Features, offset: Offset
    public init(features: Features, offset: Offset) { self.features = features; self.offset = offset }
}

/// Apprentissage contextuel : plus proches voisins pondérés avec rappel vers zéro ; tendance globale seulement si la même
/// correction se retrouve dans au moins deux familles de scènes. Rien n'est appliqué sans validation.
public struct Learner: Sendable {
    public let k: Int, sigma: Double, lambda: Double
    public init(k: Int = 7, sigma: Double = 0.15, lambda: Double = 1.0) { self.k = k; self.sigma = sigma; self.lambda = lambda }

    public func suggest(_ f: Features, _ examples: [Example]) -> Offset? {
        guard !examples.isEmpty else { return nil }
        let near = examples.map { ($0, $0.features.distance(f)) }.enumerated()
            .sorted { $0.element.1 != $1.element.1 ? $0.element.1 < $1.element.1 : $0.offset < $1.offset }.prefix(k).map(\.element)
        var sw = 0.0, ev = 0.0, ct = 0.0
        for (e, d) in near { let w = exp(-(d * d) / (sigma * sigma)); sw += w; ev += w * e.offset.ev; ct += w * e.offset.contrast }
        let o = Offset(ev: Self.round(ev / (sw + lambda)), contrast: Self.round(ct / (sw + lambda)))
        return abs(o.ev) >= 0.05 || abs(o.contrast) >= 0.05 ? o : nil
    }

    public func globalTrend(_ examples: [Example], minPerBin: Int = 3) -> Offset? {
        var order: [Int] = [], groups: [Int: [Example]] = [:]
        for e in examples {
            let b = e.features.mean < 0.35 ? 0 : e.features.mean > 0.65 ? 2 : 1
            if groups[b] == nil { order.append(b) }
            groups[b, default: []].append(e)
        }
        let bins = order.map { groups[$0]! }.filter { $0.count >= minPerBin }
        guard bins.count >= 2 else { return nil }
        func trend(_ sel: (Offset) -> Double, _ minAbs: Double, _ maxSpread: Double) -> Double {
            let means = bins.map { b in b.map { sel($0.offset) }.reduce(0, +) / Double(b.count) }
            let sameSign = means.allSatisfy { $0 > 0 } || means.allSatisfy { $0 < 0 }
            guard sameSign, means.allSatisfy({ abs($0) >= minAbs }), means.max()! - means.min()! <= maxSpread else { return 0 }
            return Self.round(means.reduce(0, +) / Double(means.count))
        }
        let t = Offset(ev: trend({ $0.ev }, 0.15, 0.15), contrast: trend({ $0.contrast }, 0.1, 0.15))
        return t.isZero ? nil : t
    }

    /// `(x * 100).roundToInt() / 100.0` de Kotlin.
    static func round(_ x: Double) -> Double { Double(AutoTone.round(x * 100)) / 100.0 }

    /// Adopter une tendance : la base se déplace, l'écart de la photo est recalé d'autant (rendu inchangé).
    public static func adopt(_ sig: Signature, trend: Offset, photo: Offset) -> (Signature, Offset) {
        var s = sig
        s.base.ev = sig.base.ev + trend.ev; s.base.contrast = sig.base.contrast + trend.contrast
        return (s, photo - trend)
    }
}

/// Point de départ de la baguette et écart à mémoriser (relatif à la signature, comme Android).
public enum WandStart {
    public static func params(signature: Signature, stored: Offset?) -> AutoTone.Params {
        signature.enabled ? signature.apply(stored ?? Offset()) : AutoTone.Params()
    }

    public static func offset(of p: AutoTone.Params, signature: Signature) -> Offset {
        let base = signature.enabled ? signature.base : AutoTone.Params()
        return Offset(ev: Learner.round(p.ev - base.ev), contrast: Learner.round(p.contrast - base.contrast))
    }
}
