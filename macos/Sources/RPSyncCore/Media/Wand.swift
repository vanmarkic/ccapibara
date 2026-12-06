import Foundation

/// Baguette (Feature 5) : la courbe choisie sur l'aperçu est appliquée à l'original pleine résolution, puis la retouche
/// est envoyée sur kDrive à côté de l'original en `{base}_auto.jpg` (`_auto_1`… si pris), sans jamais écraser.
/// L'original n'est jamais modifié ; le fichier temporaire est effacé, que l'envoi réussisse ou non. Aucun DELETE distant.
public enum Wand {
    public struct Unavailable: Error, CustomStringConvertible {
        public let description: String
        public init(description: String) { self.description = description }
    }

    public static func editName(for name: String) -> String { PhotoKey.baseName(name) + "_auto.jpg" }

    /// Original : sur l'appareil s'il répond, sinon sur kDrive.
    public static func original(camera: (@Sendable () async throws -> Data)?, remotePath: String?, dav: WebDavClient?) async throws -> Data {
        if let camera, let d = try? await camera() { return d }
        if let r = remotePath, let dav {
            return try await dav.get(r.split(separator: "/").map(String.init))
        }
        throw Unavailable(description: "original introuvable : appareil injoignable et photo pas encore sur kDrive")
    }

    /// Rend et envoie la retouche ; renvoie son chemin sur kDrive.
    /// `description` : EXIF `ImageDescription` (`EditLabel.describe`), pour que le téléphone affiche le libellé.
    public static func save(original: Data, name: String, day: String, curve: AutoTone.Curve,
                            target: BackupTarget, tempDir: URL, description: String? = nil) async throws -> String {
        let rendered = try ToneRenderer.render(original, curve: curve, description: description)
        let fm = FileManager.default
        try fm.createDirectory(at: tempDir, withIntermediateDirectories: true)
        let file = tempDir.appendingPathComponent(UUID().uuidString + ".jpg")
        defer { try? fm.removeItem(at: file) }
        try rendered.write(to: file)
        let dir = RemotePathPlanner.dir(root: target.root, day: day)
        try await target.dav.ensureDirs(dir)
        return try await target.dav.uploadNoOverwrite(dir: dir, fileName: editName(for: name), file: file, size: rendered.count,
                                                      mime: "image/jpeg", previousPath: nil, adoptSameSize: false, persist: { _ in })
    }
}
