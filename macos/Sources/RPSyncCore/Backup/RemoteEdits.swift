import Foundation

/// Versions retouchées (Android ou Mac) : `{base}_auto.jpg` (baguette) ou `{base}_sig.jpg` (signature, Android 0.6),
/// ou `{base}_lc.jpg` (export LightCraft, décision 2026-12-07), avec `_N` quand l'envoi sans écrasement a ajouté un suffixe. Ce sont des versions de l'original `{base}.*` du même dossier jour.
public enum RemoteEdits {
    /// Base de l'original pour un nom de retouche ; nil si ce n'est pas une retouche.
    public static func original(of name: String) -> String? {
        guard ["JPG", "JPEG"].contains(PhotoKey.ext(name)) else { return nil }
        let stem = PhotoKey.baseName(name)
        guard let m = stem.firstMatch(of: #/^(.+)_(?:auto|sig|lc)(?:_(\d+))?$/#) else { return nil }
        return String(m.1)
    }

    private static func kind(_ name: String) -> (String, Int)? {
        guard let m = PhotoKey.baseName(name).firstMatch(of: #/_(auto|sig|lc)(?:_(\d+))?$/#) else { return nil }
        return (String(m.1), m.2.flatMap { Int($0) } ?? 0)
    }

    /// Ordre : `_auto`, `_sig`, `_lc`, chacun par numéro.
    private static func rank(_ name: String) -> (Int, Int) {
        guard let (k, n) = kind(name) else { return (9, 0) }
        return (["auto", "sig", "lc"].firstIndex(of: k) ?? 9, n)
    }

    /// Libellé quand l'EXIF n'en donne pas : « LightCraft » pour ses exports ; nil sinon (« Retouchée »).
    public static func defaultLabel(_ name: String) -> String? { kind(name)?.0 == "lc" ? "LightCraft" : nil }

    /// Photos de la grille (retouches rattachées retirées, orphelines gardées) et retouches par chemin d'original.
    public static func group(_ all: [RemotePhoto]) -> (photos: [RemotePhoto], edits: [String: [RemotePhoto]]) {
        var originals: [String: [RemotePhoto]] = [:]   // « jour/base » → originaux
        for p in all where original(of: p.name) == nil { originals[p.day + "/" + PhotoKey.baseName(p.name), default: []].append(p) }
        var edits: [String: [RemotePhoto]] = [:], attached = Set<String>()
        for e in all {
            guard let base = original(of: e.name), let os = originals[e.day + "/" + base] else { continue }
            attached.insert(e.path)
            for o in os { edits[o.path, default: []].append(e) }
        }
        for k in edits.keys { edits[k]!.sort { rank($0.name) < rank($1.name) } }
        return (all.filter { !attached.contains($0.path) }, edits)
    }

    /// Retouches indexées par « jour/nom de l'original », pour les photos de l'appareil déjà sauvegardées.
    public static func byDayAndName(_ all: [RemotePhoto]) -> [String: [RemotePhoto]] {
        let g = group(all)
        var out: [String: [RemotePhoto]] = [:]
        for p in g.photos { if let e = g.edits[p.path] { out[p.day + "/" + p.name] = e } }
        return out
    }

    /// « 2026-12-05/IMG_1.JPG » depuis un chemin distant `…/{jour}/{nom}`.
    public static func dayAndName(remotePath: String?) -> String? {
        guard let parts = remotePath?.split(separator: "/"), parts.count >= 2 else { return nil }
        return parts.suffix(2).joined(separator: "/")
    }
}
