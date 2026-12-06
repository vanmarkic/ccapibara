@testable import RPSyncCore
import Foundation

/// Vecteurs de référence AutoTone partagés avec Android. Entrées décrites par formule (aucun générateur aléatoire),
/// pour être reconstruites à l'identique en Kotlin. Régénérer : RPSYNC_WRITE_GOLDEN=1 swift test --filter testGolden.
enum AutoToneGolden {
    struct Case: Codable { let name, input: String; let params: AutoTone.Params; let sampleStep, black, white: Int; let gamma: Double; let lut: [Int] }
    struct File: Codable { let version: Int; let about: String; let inputs: [String: String]; let cases: [Case] }

    static func gray(_ g: Int) -> UInt32 { 0xFF00_0000 | UInt32(g) << 16 | UInt32(g) << 8 | UInt32(g) }

    static func pixels(_ n: Int, _ f: (Int) -> UInt32) -> [UInt32] { (0..<n).map(f) }
    static func color(_ i: Int) -> UInt32 {
        let r = UInt32((i * 7919) % 256), g = UInt32((i * 911) % 200), b = UInt32((i * 1031) % 150)
        return 0xFF00_0000 | r << 16 | g << 8 | b
    }
    static func face(_ i: Int) -> UInt32 { gray(i % 10 == 0 ? 110 + (i * 31) % 41 : 5 + (i * 7919) % 56) }

    static var inputs: [(String, String, [UInt32])] {
        var out: [(String, String, [UInt32])] = []
        out.append(("dark", "n=20000 ; g(i)=5+(i*7919)%106 ; gris", pixels(20_000) { gray(5 + ($0 * 7919) % 106) }))
        out.append(("bright", "n=20000 ; g(i)=140+(i*7919)%113 ; gris", pixels(20_000) { gray(140 + ($0 * 7919) % 113) }))
        out.append(("full", "n=20000 ; g(i)=(i*7919)%256 ; gris", pixels(20_000) { gray(($0 * 7919) % 256) }))
        out.append(("face", "n=40000 ; g(i)= i%10==0 ? 110+(i*31)%41 : 5+(i*7919)%56 ; gris", pixels(40_000, face)))
        out.append(("color", "n=20000 ; r=(i*7919)%256, g=(i*911)%200, b=(i*1031)%150 ; alpha FF", pixels(20_000, color)))
        return out
    }

    static let params: [(String, AutoTone.Params)] = AutoTone.presets + [
        ("Extreme+", AutoTone.Params(ev: 1, contrast: 1, highlights: 0.75)),
        ("Extreme-", AutoTone.Params(ev: -1, contrast: -1, highlights: 0.75)),
        ("Auto+3", AutoTone.Params().brighter().brighter().brighter()),
    ]

    static func compute() -> File {
        var cases: [Case] = []
        for (name, _, px) in inputs {
            for (pn, p) in params {
                for step in pn == "Auto" ? [1, 4] : [1] {
                    let c = AutoTone.analyze(px, p, sampleStep: step)
                    cases.append(Case(name: "\(name)/\(pn)/step\(step)", input: name, params: p, sampleStep: step,
                                      black: c.black, white: c.white, gamma: c.gamma, lut: c.lut))
                }
            }
        }
        return File(version: 1,
                    about: "AutoTone : LUT attendues (Mac, Swift). Android doit retrouver chaque LUT à ±1 niveau près, black et white exacts. Pixel = ARGB 32 bits.",
                    inputs: Dictionary(uniqueKeysWithValues: inputs.map { ($0.0, $0.1) }), cases: cases)
    }

    static func encode(_ f: File) throws -> Data {
        let e = JSONEncoder(); e.outputFormatting = [.sortedKeys]
        return try e.encode(f)
    }
}
