import Foundation

/// Passage vers LightCraft (Feature 8) : les originaux sont copiés, à la demande, dans
/// `~/Pictures/RP Sync → LightCraft/{jour}/{nom}`, dossier que LightCraft importe automatiquement.
/// Les copies restent sur place (LightCraft les référence) ; jamais d'écrasement ; aucune suppression.
public struct LightCraftHandoff: Sendable {
    public struct SizeMismatch: Error, CustomStringConvertible { public let description: String }

    public static var defaultFolder: URL {
        FileManager.default.urls(for: .picturesDirectory, in: .userDomainMask)[0].appendingPathComponent("RP Sync → LightCraft")
    }

    public let folder: URL
    public init(folder: URL = LightCraftHandoff.defaultFolder) { self.folder = folder }

    /// Réglages de la bibliothèque LightCraft par défaut (lecture seule).
    public static var defaultPrefs: URL {
        FileManager.default.urls(for: .picturesDirectory, in: .userDomainMask)[0].appendingPathComponent("LightCraft Library/prefs.json")
    }

    /// LightCraft importe-t-il déjà ce dossier automatiquement (`import.autoFolder`) ?
    public func isAutoImported(prefs: URL = LightCraftHandoff.defaultPrefs) -> Bool {
        guard let d = try? Data(contentsOf: prefs), let j = try? JSONSerialization.jsonObject(with: d) as? [String: Any],
              let imp = j["import"] as? [String: Any], let f = imp["autoFolder"] as? String else { return false }
        return URL(fileURLWithPath: f).standardizedFileURL.path == folder.standardizedFileURL.path
    }

    private static func size(_ u: URL) -> Int? { (try? FileManager.default.attributesOfItem(atPath: u.path))?[.size] as? Int }

    /// Copie l'original via `fetch` (qui écrit dans le `.part` donné) ; renvoie le fichier à ouvrir dans LightCraft.
    public func copy(day: String, name: String, size: Int?, fetch: (URL) async throws -> Void) async throws -> URL {
        let fm = FileManager.default, dir = folder.appendingPathComponent(day)
        try fm.createDirectory(at: dir, withIntermediateDirectories: true)
        var attempt = 0, dest = dir.appendingPathComponent(name)
        while fm.fileExists(atPath: dest.path) {
            if let s = size, Self.size(dest) == s { return dest }   // déjà copiée
            attempt += 1
            dest = dir.appendingPathComponent(RemotePathPlanner.candidate(name, attempt: attempt))
        }
        let part = dir.appendingPathComponent(dest.lastPathComponent + ".part")
        try? fm.removeItem(at: part)
        do {
            try await fetch(part)
            if let s = size, Self.size(part) != s {
                throw SizeMismatch(description: "copie incomplète de \(name) (\(Self.size(part) ?? 0) octets au lieu de \(s))")
            }
            try fm.moveItem(at: part, to: dest)
        } catch {
            try? fm.removeItem(at: part)
            throw error
        }
        return dest
    }
}

/// Retour automatique (Feature 8) : les exports `{base}_lc.jpg` / `_lc_N.jpg` posés dans le dossier de passage sont
/// envoyés sur kDrive dans le dossier du jour (nom du dossier parent), sans écrasement ; un fichier identique déjà présent
/// est adopté. Les envois faits sont mémorisés (chemin + taille + date). Rien n'est jamais supprimé.
public final class LightCraftReturn: @unchecked Sendable {
    public struct Result: Equatable, Sendable { public var sent: [String] = [], problem: String? }

    private let folder: URL
    private let store: KeyValueStore
    private let stableSeconds: TimeInterval
    private static let key = "lightcraft.sent"

    public init(folder: URL = LightCraftHandoff.defaultFolder, store: KeyValueStore, stableSeconds: TimeInterval = 5) {
        self.folder = folder; self.store = store; self.stableSeconds = stableSeconds
    }

    private var sent: Set<String> {
        get { Set((store.string(forKey: Self.key) ?? "").split(separator: "\n").map(String.init)) }
        set { store.set(newValue.sorted().joined(separator: "\n"), forKey: Self.key) }
    }

    /// Exports prêts à partir : (fichier, jour, empreinte).
    func pending() -> [(URL, String, String)] {
        let fm = FileManager.default, done = sent
        let days = ((try? fm.contentsOfDirectory(atPath: folder.path)) ?? []).filter { PhotoKey.dayKey($0) == $0 }.sorted()
        var out: [(URL, String, String)] = []
        for day in days {
            let dir = folder.appendingPathComponent(day)
            for name in ((try? fm.contentsOfDirectory(atPath: dir.path)) ?? []).sorted()
            where RemoteEdits.defaultLabel(name) != nil && RemoteEdits.original(of: name) != nil {
                let u = dir.appendingPathComponent(name)
                guard let a = try? fm.attributesOfItem(atPath: u.path), let size = a[.size] as? Int,
                      let m = a[.modificationDate] as? Date, Date().timeIntervalSince(m) >= stableSeconds else { continue }
                let print = "\(day)/\(name)|\(size)|\(Int(m.timeIntervalSince1970))"
                if !done.contains(print) { out.append((u, day, print)) }
            }
        }
        return out
    }

    public func scan(target: BackupTarget?) async -> Result {
        let todo = pending()
        guard !todo.isEmpty else { return Result() }
        guard let t = target else {
            return Result(problem: "kDrive n'est pas configuré : \(Words.count(todo.count, "export")) LightCraft en attente")
        }
        var r = Result()
        for (u, day, print) in todo {
            do {
                let size = (try FileManager.default.attributesOfItem(atPath: u.path)[.size] as? Int) ?? 0
                let dir = RemotePathPlanner.dir(root: t.root, day: day)
                try await t.dav.ensureDirs(dir)
                let path = try await t.dav.uploadNoOverwrite(dir: dir, fileName: u.lastPathComponent, file: u, size: size,
                                                             mime: "image/jpeg", previousPath: nil, persist: { _ in })
                var s = sent; s.insert(print); sent = s
                r.sent.append(path)
            } catch let e as WebDavError {
                r.problem = "Export LightCraft non envoyé (\(u.lastPathComponent)) : " + Words.error(e.description); break
            } catch {
                r.problem = "Export LightCraft non envoyé (\(u.lastPathComponent)) : " + Words.error(String(describing: error)); break
            }
        }
        return r
    }
}
