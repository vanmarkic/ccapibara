import CryptoKit
import Foundation

/// Ce dont l'indexation a besoin du boîtier (remplaçable en test).
public protocol CardSource: Sendable {
    func count(_ dir: String, priority: Priority) async throws -> Int?
    func listDir(_ dir: String, priority: Priority) async throws -> DirListing
    func info(_ path: String, priority: Priority) async throws -> FileInfo?
}

extension CcapiClient: CardSource {}

/// Index de la carte, mis à jour de façon incrémentale (port de CameraRepository Android) :
///  - dossier dont le nombre de fichiers n'a pas changé : non relisté ;
///  - fichier nouveau : ligne provisoire, puis enrichie (?kind=info) → clé définitive ;
///  - fichier disparu d'un dossier (carte formatée, numérotation remise à zéro) : tout le dossier
///    est ré-identifié, pour qu'un même nom ne soit jamais confondu avec une ancienne photo.
public actor CardIndexer {
    private let index: PhotoIndex
    private let source: CardSource
    private let now: @Sendable () -> Date
    private let onRekey: @Sendable (String, String) -> Void

    public init(index: PhotoIndex, source: CardSource, now: @escaping @Sendable () -> Date = { Date() },
                onRekey: @escaping @Sendable (_ old: String, _ new: String) -> Void = { _, _ in }) {
        self.index = index; self.source = source; self.now = now; self.onRekey = onRekey
    }

    /// Parcourt la carte depuis `roots` ; renvoie les chemins des nouvelles prises.
    @discardableResult
    public func refresh(roots: [String], priority: Priority = .prefetch) async throws -> [String] {
        var queue = roots, seen = Set<String>(), fresh: [String] = []
        while !queue.isEmpty, seen.count < 500 {
            let dir = queue.removeFirst()
            guard seen.insert(dir).inserted else { continue }
            let known = try index.dir(dir)
            if let known, known.fileCount > 0, try await source.count(dir, priority: priority) == known.fileCount { continue }
            let l = try await source.listDir(dir, priority: priority)
            queue += l.subdirs
            if !l.files.isEmpty || known != nil { fresh += try apply(dir, l) }
        }
        return fresh
    }

    private func apply(_ dir: String, _ l: DirListing) throws -> [String] {
        let rows = try index.byDir(dir)
        let listed = Set(l.files)
        let cardChanged = rows.contains { $0.onCard && !listed.contains($0.cardPath) }
        if cardChanged { try index.setOnCard(dir: dir, false) }
        let byPath = Dictionary(grouping: rows, by: \.cardPath)
        var fresh: [String] = []
        for p in l.files {
            let existing = byPath[p]
            if let existing, !cardChanged {
                for var r in existing where !r.onCard { r.onCard = true; try index.upsert(r) }
                continue
            }
            let inserted = try index.insertIgnore(PhotoRecord.fromCard(path: p, size: nil, captureDate: nil, now: now()))
            if inserted && existing == nil { fresh.append(p) }
        }
        try index.upsertDir(DirRecord(path: dir, fileCount: l.count ?? l.files.count, signature: Self.signature(l.files), listedAt: now()))
        return fresh
    }

    static func signature(_ files: [String]) -> String {
        SHA256.hash(data: Data(files.sorted().joined(separator: "\n").utf8)).prefix(12).map { String(format: "%02x", $0) }.joined()
    }

    /// Remplace les clés provisoires par la clé chemin + taille + date (une requête info par fichier).
    public func enrichAll(priority: Priority = .prefetch) async {
        var tried = Set<String>()
        while !Task.isCancelled {
            guard let batch = try? index.provisional(limit: 50).filter({ !tried.contains($0.uid) }), !batch.isEmpty else { return }
            var progressed = false
            for p in batch {
                tried.insert(p.uid)
                if await enrich(p, priority: priority) != nil { progressed = true }
            }
            if !progressed { return }   // ?kind=info non supporté : on garde les clés provisoires
        }
    }

    @discardableResult
    public func enrich(_ p: PhotoRecord, priority: Priority) async -> PhotoRecord? {
        guard PhotoKey.isProvisional(p.uid) else { return p }
        guard let info = try? await source.info(p.cardPath, priority: priority), let size = info.size, let date = info.date
        else { return nil }
        var n = PhotoRecord.fromCard(path: p.cardPath, size: size, captureDate: date, now: now())
        n.discoveredAt = p.discoveredAt; n.onCard = p.onCard
        n.state = p.state; n.thumbCached = p.thumbCached; n.previewCached = p.previewCached
        guard let merged = try? index.rekey(old: p, new: n) else { return nil }
        onRekey(p.uid, merged.uid)
        return merged
    }
}
