import Foundation

/// Vignette JPEG intégrée au segment EXIF (APP1) d'un JPG : lisible dans les premiers Ko du fichier,
/// sans télécharger l'image entière (vue kDrive). RP : ~11 Ko, 160×120, avant l'octet 30 000.
public enum EmbeddedThumbnail {
    public static func jpeg(in head: Data) -> Data? {
        let b = [UInt8](head)
        guard b.count > 4, b[0] == 0xFF, b[1] == 0xD8 else { return nil }
        var i = 2
        while i + 4 <= b.count, b[i] == 0xFF {
            let marker = b[i + 1]
            if marker == 0xDA || marker == 0xD9 { return nil }          // début des données de l'image : pas de vignette
            let length = Int(b[i + 2]) << 8 | Int(b[i + 3])
            let start = i + 4, end = i + 2 + length
            if marker == 0xE1, let t = innerJPEG(b, start, min(end, b.count)) { return t }
            i = end
        }
        return nil
    }

    /// Premier JPEG complet (FFD8…FFD9) dans le segment ; nil s'il est tronqué.
    private static func innerJPEG(_ b: [UInt8], _ from: Int, _ to: Int) -> Data? {
        var s = from
        while s + 1 < to, !(b[s] == 0xFF && b[s + 1] == 0xD8) { s += 1 }
        guard s + 1 < to else { return nil }
        var e = s + 2
        while e + 1 < to, !(b[e] == 0xFF && b[e + 1] == 0xD9) { e += 1 }
        guard e + 1 < to else { return nil }
        return Data(b[s...(e + 1)])
    }
}
