import CryptoKit
import Foundation

/// Clé d'unicité, indépendante du transport (Wi-Fi CCAPI ou USB PTP) : chemin normalisé sur la carte
/// + taille + date normalisée. Provisoire (« p: ») tant que taille et date ne sont pas connues.
/// Contrat partagé avec l'app Android (docs/macos/SPEC.md, Feature 3) : même calcul au bit près.
public enum PhotoKey {
    public static func provisional(_ cardPath: String) -> String { "p:" + hex(normalizedPath(cardPath)) }
    public static func final(_ cardPath: String, size: Int, date: String) -> String {
        "k:" + hex("\(normalizedPath(cardPath))|\(size)|\(sortableDate(date) ?? date)")
    }
    public static func isProvisional(_ uid: String) -> Bool { uid.hasPrefix("p:") }

    static func hex(_ s: String) -> String {
        SHA256.hash(data: Data(s.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
    }

    private static let ccapiPrefix = try! NSRegularExpression(pattern: #"^/?ccapi/ver\d+/contents/"#)

    /// `sd/100CANON/IMG_1.JPG` : sans préfixe de transport, `DCIM` retiré seulement en tête de la carte,
    /// nom de la carte en minuscules, casse des dossiers et fichiers inchangée (contrat v2).
    public static func normalizedPath(_ cardPath: String) -> String {
        let ns = cardPath as NSString
        let stripped = ccapiPrefix.stringByReplacingMatches(in: cardPath, range: NSRange(location: 0, length: ns.length), withTemplate: "")
        var parts = stripped.split(separator: "/").map(String.init)
        if parts.count > 1 && parts[1] == "DCIM" { parts.remove(at: 1) }
        if !parts.isEmpty { parts[0] = parts[0].lowercased() }
        return parts.joined(separator: "/")
    }

    private static let numeric = try! NSRegularExpression(pattern: #"(\d{4})[-:/](\d{2})[-:/](\d{2})"#)
    /// PTP `CaptureDate` : `YYYYMMDDThhmmss[.s][±zzzz]`.
    private static let ptp = try! NSRegularExpression(pattern: #"^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})"#)

    private static let rfc1123: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "GMT")
        f.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
        return f
    }()

    /// « YYYY-MM-DD » depuis une date EXIF, ISO ou RFC 1123 (`lastmodifieddate` de la CCAPI).
    /// RFC 1123 : jour tel qu'écrit par le boîtier, sans conversion de fuseau.
    public static func dayKey(_ date: String?) -> String? {
        guard let date else { return nil }
        let ns = date as NSString
        if let m = ptp.firstMatch(in: date, range: NSRange(location: 0, length: ns.length)) {
            return (1...3).map { ns.substring(with: m.range(at: $0)) }.joined(separator: "-")
        }
        if let m = numeric.firstMatch(in: date, range: NSRange(location: 0, length: ns.length)) {
            return (1...3).map { ns.substring(with: m.range(at: $0)) }.joined(separator: "-")
        }
        guard let d = rfc1123.date(from: date) else { return nil }
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = TimeZone(identifier: "GMT")!
        let c = cal.dateComponents([.year, .month, .day], from: d)
        return String(format: "%04d-%02d-%02d", c.year!, c.month!, c.day!)
    }

    private static let time = try! NSRegularExpression(pattern: #"(?<!\d)(\d{2}):(\d{2}):(\d{2})(?!\d)"#)

    /// « YYYY-MM-DDTHH:MM:SS », triable lexicographiquement (le jour de semaine RFC 1123 ne l'est pas).
    public static func sortableDate(_ date: String?) -> String? {
        guard let date, let day = dayKey(date) else { return nil }
        let ns = date as NSString
        if let m = ptp.firstMatch(in: date, range: NSRange(location: 0, length: ns.length)) {
            return day + "T" + (4...6).map { ns.substring(with: m.range(at: $0)) }.joined(separator: ":")
        }
        guard let m = time.firstMatch(in: date, range: NSRange(location: 0, length: ns.length)) else { return day + "T00:00:00" }
        return day + "T" + (1...3).map { ns.substring(with: m.range(at: $0)) }.joined(separator: ":")
    }

    public static func fileName(_ path: String) -> String { String(path.split(separator: "/").last ?? "") }
    public static func baseName(_ path: String) -> String {
        let n = fileName(path)
        guard let dot = n.lastIndex(of: "."), dot != n.startIndex else { return n }
        return String(n[..<dot])
    }
    public static func ext(_ path: String) -> String {
        let n = fileName(path)
        guard let dot = n.lastIndex(of: ".") else { return "" }
        return n[n.index(after: dot)...].uppercased()
    }
}

public enum MediaKind: String, Sendable { case jpeg, raw, video, other }

public enum MediaTypes {
    public static func kind(_ ext: String) -> MediaKind {
        switch ext.uppercased() {
        case "JPG", "JPEG": .jpeg
        case "CR3", "CR2": .raw
        case "MP4", "MOV": .video
        default: .other
        }
    }

    public static func mime(_ ext: String) -> String {
        switch ext.uppercased() {
        case "JPG", "JPEG": "image/jpeg"
        case "CR3": "image/x-canon-cr3"
        case "CR2": "image/x-canon-cr2"
        case "MP4": "video/mp4"
        case "MOV": "video/quicktime"
        case "HIF", "HEIF", "HEIC": "image/heif"
        default: "application/octet-stream"
        }
    }
}
