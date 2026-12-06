import Foundation
import ImageIO

/// Libellé d'une version, dans l'EXIF `ImageDescription` (contrat Android 0.6) :
/// `{"rpsync":1,"label":"Signature +0,30 IL","strength":0.5,"ev":0.3,"contrast":0.0,"highlights":0.3}`
/// (réglages effectifs). Les `_auto.jpg` d'Android 0.5 n'en ont pas : « Retouchée ».
public enum EditLabel {
    private struct V1: Decodable { let rpsync: Int; let label: String? }

    public static func parse(_ description: String?) -> String? {
        guard let d = description, let v = try? JSONDecoder().decode(V1.self, from: Data(d.utf8)), v.rpsync == 1 else { return nil }
        return v.label.flatMap { $0.isEmpty ? nil : $0 }
    }

    public static func describe(label: String, params p: AutoTone.Params) -> String {
        func n(_ x: Double) -> String { x == x.rounded() ? String(format: "%.1f", x) : "\(x)" }
        let l = String(data: try! JSONEncoder().encode(label), encoding: .utf8)!
        return "{\"rpsync\":1,\"label\":\(l),\"strength\":\(n(p.strength)),\"ev\":\(n(p.ev)),\"contrast\":\(n(p.contrast)),\"highlights\":\(n(p.highlights))}"
    }

    /// `ImageDescription` lue dans le début d'un JPEG (les ~64 premiers Ko suffisent : l'EXIF est en tête).
    public static func description(inPrefix data: Data) -> String? {
        guard let src = CGImageSourceCreateWithData(data as CFData, nil),
              let props = CGImageSourceCopyPropertiesAtIndex(src, 0, nil) as? [CFString: Any],
              let tiff = props[kCGImagePropertyTIFFDictionary] as? [CFString: Any] else { return nil }
        return tiff[kCGImagePropertyTIFFImageDescription] as? String
    }
}
