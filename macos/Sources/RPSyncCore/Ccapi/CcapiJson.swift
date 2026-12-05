import Foundation

/// Champs CCAPI vérifiés sur EOS RP firmware 1.6.0 (docs/ccapi-samples/json).
public enum CcapiKeys {
    public static let size = "filesize"
    public static let date = "lastmodifieddate"
    public static let playtime = "playtime"
    public static let contentsCount = "contentsnumber"
    public static let pageCount = "pagenumber"
    public static let model = "productname"
}

/// Requêtes CCAPI, toutes en GET (aucune écriture ni suppression sur le boîtier).
public enum CcapiRoutes {
    public static let root = "/ccapi"
    public static func thumbnail(_ p: String) -> String { "\(p)?kind=thumbnail" }
    public static func display(_ p: String) -> String { "\(p)?kind=display" }
    public static func info(_ p: String) -> String { "\(p)?kind=info" }
    public static func count(_ dir: String) -> String { "\(dir)?kind=number" }
    public static func page(_ dir: String, _ n: Int) -> String { "\(dir)?page=\(n)" }
}

/// Lecture générique des réponses : les chemins sont toutes les chaînes « /ccapi/... » trouvées.
public enum CcapiJson {
    private static let absolute = try! NSRegularExpression(pattern: #"^https?://[^/]+(/ccapi/.*)$"#)
    private static let mediaExtensions: Set<String> = ["jpg", "jpeg", "cr3", "cr2", "mp4", "mov", "hif", "heic"]

    public static func parse(_ data: Data) throws -> Any {
        try JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed])
    }

    public static func paths(_ json: Any) -> [String] {
        var out: [String] = []
        var seen = Set<String>()
        func add(_ p: String) { if seen.insert(p).inserted { out.append(p) } }
        func walk(_ v: Any) {
            switch v {
            case let d as [String: Any]: d.keys.sorted().forEach { walk(d[$0]!) }
            case let a as [Any]: a.forEach(walk)
            case let s as String:
                if s.hasPrefix("/ccapi/") { add(s) } else if let m = absolute.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)),
                    let r = Range(m.range(at: 1), in: s) { add(String(s[r])) }
            default: break
            }
        }
        walk(json)
        return out
    }

    public static func isMedia(_ path: String) -> Bool {
        let name = path.split(separator: "?", maxSplits: 1).first.map(String.init) ?? path
        guard let dot = name.lastIndex(of: "."), !name[dot...].contains("/") else { return false }
        return mediaExtensions.contains(name[name.index(after: dot)...].lowercased())
    }

    public static func findInt(_ json: Any, _ key: String) -> Int? {
        find(json, key) { v in
            switch v {
            case let n as NSNumber: return n.intValue
            case let s as String: return Int(s)
            default: return nil
            }
        }
    }

    public static func findString(_ json: Any, _ key: String) -> String? {
        find(json, key) { $0 as? String }
    }

    private static func find<T>(_ json: Any, _ key: String, _ read: (Any) -> T?) -> T? {
        switch json {
        case let d as [String: Any]:
            if let hit = d.first(where: { $0.key.caseInsensitiveCompare(key) == .orderedSame }), let v = read(hit.value) { return v }
            for k in d.keys.sorted() { if let v = find(d[k]!, key, read) { return v } }
            return nil
        case let a as [Any]:
            for e in a { if let v = find(e, key, read) { return v } }
            return nil
        default:
            return nil
        }
    }
}
