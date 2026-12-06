import Foundation

/// Libellés « humains » de l'interface (repris de l'app Android) : ni sigles, ni états internes,
/// ni codes HTTP, ni chemins /ccapi.
public enum Words {
    private static let fr = Locale(identifier: "fr_FR")

    private static func formatter(_ pattern: String) -> DateFormatter {
        let f = DateFormatter()
        f.locale = fr; f.timeZone = TimeZone(identifier: "UTC"); f.dateFormat = pattern
        return f
    }
    private static let iso = formatter("yyyy-MM-dd")
    private static let dayNoYear = formatter("EEEE d MMMM")
    private static let dayYear = formatter("EEEE d MMMM yyyy")
    private static let sortable = formatter("yyyy-MM-dd'T'HH:mm:ss")
    private static let full = formatter("EEEE d MMMM yyyy 'à' HH:mm")

    /// « Aujourd'hui », « Hier », « Jeudi 3 décembre » (+ année si autre année).
    public static func day(_ dayKey: String?, today: Date = Date()) -> String {
        guard let dayKey, let d = iso.date(from: dayKey) else { return "Date inconnue" }
        var local = Calendar(identifier: .gregorian)
        local.timeZone = .current
        let t = local.dateComponents([.year, .month, .day], from: today)
        guard let todayKey = iso.date(from: String(format: "%04d-%02d-%02d", t.year!, t.month!, t.day!)) else { return dayKey }
        switch todayKey.timeIntervalSince(d) {
        case 0: return "Aujourd'hui"
        case 86_400: return "Hier"
        default:
            let s = (dayKey.prefix(4) == String(t.year!) ? dayNoYear : dayYear).string(from: d)
            return s.prefix(1).uppercased() + s.dropFirst()
        }
    }

    /// « Vendredi 4 décembre 2026 à 14:32 » (heure telle qu'écrite par le boîtier), ou nil.
    public static func captured(_ captureDate: String?) -> String? {
        guard let s = PhotoKey.sortableDate(captureDate), let d = sortable.date(from: s) else { return nil }
        let t = full.string(from: d)
        return t.prefix(1).uppercased() + t.dropFirst()
    }

    public static func size(_ bytes: Int?) -> String? {
        guard let b = bytes, b > 0 else { return nil }
        if b < 1_000_000 { return "\(b / 1000) Ko" }
        return String(format: "%.1f Mo", locale: fr, Double(b) / 1_000_000)
    }

    /// Écart de retouche lisible : « +0,30 IL, contraste −0,10 ».
    public static func offset(_ o: Offset) -> String {
        func n(_ x: Double) -> String {
            (x < 0 ? "−" : "+") + String(format: "%.2f", abs(x)).replacingOccurrences(of: ".", with: ",")
        }
        var parts: [String] = []
        if abs(o.ev) >= 0.005 { parts.append(n(o.ev) + " IL") }
        if abs(o.contrast) >= 0.005 { parts.append("contraste " + n(o.contrast)) }
        return parts.joined(separator: ", ")
    }

    /// Libellés du sélecteur de version en plein écran.
    /// `labels` : libellé lu dans l'EXIF de chaque version (nil : « Retouchée », « Retouchée 2 »…).
    public static func versions(labels: [String?]) -> [String] {
        ["Original"] + labels.enumerated().map { i, l in l ?? (i == 0 ? "Retouchée" : "Retouchée \(i + 1)") }
    }

    public static func count(_ n: Int, _ kind: String = "photo") -> String { n <= 1 ? "\(n) \(kind)" : "\(n) \(kind)s" }

    public static func connection(_ s: ConnectionState) -> String {
        switch s {
        case .idle: "Hors connexion"
        case .connecting: "Connexion à l'appareil photo…"
        case .connected(let host, let model): (model.map { "Connecté — \($0)" } ?? "Connecté") + " (\(host))"
        case .reconnecting(let reason, _): "Reconnexion… (\(reason))"
        case .usb(let model): "Connecté en USB" + (model.map { " — \($0)" } ?? "")
        }
    }

    /// Où se trouve l'élément, en une phrase : répond à « est-ce en sécurité ? ».
    public static func `where`(_ p: PhotoRecord, mode: BackupMode, onMac: Bool = false) -> String {
        switch p.state {
        case .failed: "Problème : " + error(p.lastError)
        case .verified:
            switch (onMac, p.onCard) {
            case (true, true): "Sauvegardée sur kDrive (vérifiée), sur ce Mac et sur l'appareil photo"
            case (true, false): "Sauvegardée sur kDrive (vérifiée) et sur ce Mac"
            case (false, true): "Sauvegardée sur kDrive (vérifiée) et sur l'appareil photo"
            case (false, false): "Sauvegardée sur kDrive (vérifiée)"
            }
        case .uploading, .uploaded: "Sur ce Mac · envoi vers kDrive en cours"
        case .downloading: "Copie depuis l'appareil photo en cours"
        case .downloaded: mode == .webdav ? "Sur ce Mac · pas encore envoyée sur kDrive" : "Sur ce Mac et l'appareil photo · pas de copie en ligne"
        case .discovered: "Seulement sur l'appareil photo"
        }
    }

    /// Message d'erreur stocké (technique) → phrase compréhensible.
    public static func error(_ raw: String?) -> String {
        guard let raw, !raw.trimmingCharacters(in: .whitespaces).isEmpty else { return "erreur inconnue" }
        let e = raw.lowercased()
        func has(_ words: String...) -> Bool { words.contains { e.contains($0) } }
        if has("503", "busy", "occupé") { return "l'appareil photo était occupé" }
        if has("404", "introuvable", "absent de la carte") { return "le fichier n'est plus sur la carte" }
        if has("incomplet") { return "le téléchargement a été interrompu" }
        if has("déconnecté", "timeout", "délai", "connexion", "connect") { return "la connexion avec l'appareil photo a été perdue" }
        if has("401", "403") { return "kDrive a refusé l'identifiant ou le mot de passe" }
        if has("507", "quota") { return "kDrive est plein" }
        if has("espace", "space") { return "plus de place sur ce Mac" }
        return "erreur inattendue"
    }

    /// Résumé « où sont mes photos », une ligne par situation non vide.
    public static func summary(_ c: [PhotoState: Int]) -> [String] {
        let n = { (s: [PhotoState]) in s.reduce(0) { $0 + (c[$1] ?? 0) } }
        let lines: [(Int, String)] = [
            (n([.discovered, .downloading]), "seulement sur l'appareil photo"),
            (n([.downloaded, .uploading, .uploaded]), "sur ce Mac, pas encore sur kDrive"),
            (n([.verified]), "sauvegardées sur kDrive (vérifiées)"),
            (n([.failed]), "avec un problème"),
        ]
        let out = lines.filter { $0.0 > 0 }.map { k, text in
            "\(count(k)) " + (k == 1 ? text.replacingOccurrences(of: "sauvegardées", with: "sauvegardée").replacingOccurrences(of: "vérifiées", with: "vérifiée") : text)
        }
        return out.isEmpty ? ["Aucune photo pour l'instant"] : out
    }

    public static func status(_ s: BackupStatus) -> String {
        let pos = "\(s.done + 1) sur \(s.total)" + (s.current.map { " — \($0)" } ?? "")
        switch s.phase {
        case .idle: return "Sauvegarde à jour"
        case .downloading: return "Copie depuis l'appareil photo : " + pos
        case .uploading: return "Envoi vers kDrive : " + pos
        case .blocked(let why): return "Sauvegarde arrêtée : " + why
        }
    }

    public static func isVideo(_ r: PhotoRecord) -> Bool { MediaTypes.kind(r.ext) == .video }
}

/// Un jour de la galerie : titre lisible et photos, les plus récentes d'abord.
public struct GallerySection: Identifiable, Sendable {
    public let id: String
    public let title: String
    public let subtitle: String
    public let photos: [PhotoRecord]

    /// Plus récentes d'abord dans chaque jour ; jours inconnus en dernier.
    public static func build(_ records: [PhotoRecord], today: Date = Date()) -> [GallerySection] {
        var order: [String] = [], groups: [String: [PhotoRecord]] = [:]
        for r in records.sorted(by: { ($0.sortKey, $0.cardPath) > ($1.sortKey, $1.cardPath) }) {
            let k = r.dayKey ?? "~"
            if groups[k] == nil { order.append(k) }
            groups[k, default: []].append(r)
        }
        return order.sorted { a, b in a == "~" ? false : b == "~" ? true : a > b }.map { k in
            let ps = groups[k]!
            let videos = ps.filter(Words.isVideo).count, photos = ps.count - videos
            let sub = [photos > 0 ? Words.count(photos) : nil, videos > 0 ? Words.count(videos, "vidéo") : nil].compactMap { $0 }
            return GallerySection(id: k, title: Words.day(k == "~" ? nil : k, today: today),
                                  subtitle: sub.joined(separator: " · "), photos: ps)
        }
    }
}

/// Photo voisine en plein écran : nil au bord (les boutons ← → sont alors masqués).
public enum ViewerNavigation {
    public static func step(_ current: Int, count: Int, by delta: Int) -> Int? {
        let n = current + delta
        return (0..<count).contains(n) ? n : nil
    }
}
