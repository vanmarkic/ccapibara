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
