/// /{racine}/EOS RP/{YYYY}/{YYYY-MM-DD}/{nom}, collisions suffixées, jamais d'écrasement.
public enum RemotePathPlanner {
    /// `{racine}/EOS RP` : dossier où l'app range les années.
    public static func base(root: String) -> [String] {
        root.split(separator: "/").map(String.init).filter { !$0.isEmpty } + ["EOS RP"]
    }

    public static func dir(root: String, day: String) -> [String] { base(root: root) + [String(day.prefix(4)), day] }

    public static func candidate(_ fileName: String, attempt: Int) -> String {
        guard attempt > 0 else { return fileName }
        guard let dot = fileName.lastIndex(of: "."), dot != fileName.startIndex else { return "\(fileName)_\(attempt)" }
        return "\(fileName[..<dot])_\(attempt)\(fileName[dot...])"
    }

    public static func join(_ segments: [String]) -> String { "/" + segments.joined(separator: "/") }
}
