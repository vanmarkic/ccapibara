import Foundation

/// Vignettes et aperçus sur disque (`~/Library/Caches/RP Sync/{thumbnail,display}`), par clé de photo :
/// la galerie reste consultable hors connexion.
public struct MediaCache: Sendable {
    public let base: URL

    public init(base: URL = MediaCache.defaultBase) { self.base = base }

    public static var defaultBase: URL {
        FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("RP Sync")
    }

    public func url(_ uid: String, _ v: Variant) -> URL {
        base.appendingPathComponent(v.rawValue).appendingPathComponent(uid.replacingOccurrences(of: ":", with: "_") + ".jpg")
    }

    public func data(_ uid: String, _ v: Variant) -> Data? { try? Data(contentsOf: url(uid, v)) }

    public func store(_ data: Data, _ uid: String, _ v: Variant) throws {
        let u = url(uid, v)
        try FileManager.default.createDirectory(at: u.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: u, options: .atomic)
    }

    /// Clé provisoire devenue définitive : le fichier suit ; une copie déjà présente sous la nouvelle clé gagne.
    public func rename(_ old: String, _ new: String) {
        let fm = FileManager.default
        for v in [Variant.thumbnail, .display] {
            let from = url(old, v), to = url(new, v)
            guard fm.fileExists(atPath: from.path) else { continue }
            if fm.fileExists(atPath: to.path) { try? fm.removeItem(at: from) } else { try? fm.moveItem(at: from, to: to) }
        }
    }
}

/// Ce dont le chargeur a besoin du boîtier (remplaçable en test).
public protocol PreviewSource: Sendable {
    func variant(_ path: String, _ v: Variant, priority: Priority) async throws -> Data
    func displayOrFallback(_ path: String, priority: Priority) async throws -> Data
}

extension CcapiClient: PreviewSource {}

/// Cache d'abord, boîtier ensuite ; une seule requête par image même si plusieurs vues la demandent.
public actor PreviewLoader {
    public nonisolated let cache: MediaCache
    private let index: PhotoIndex
    private let source: PreviewSource
    private var inFlight: [String: Flight] = [:]

    public init(cache: MediaCache, index: PhotoIndex, source: PreviewSource) {
        self.cache = cache; self.index = index; self.source = source
    }

    public nonisolated func cachedThumbnail(_ r: PhotoRecord) -> Data? { cache.data(r.uid, .thumbnail) }
    public nonisolated func cachedDisplay(_ r: PhotoRecord) -> Data? { cache.data(r.uid, .display) }

    public func thumbnail(_ r: PhotoRecord, priority: Priority = .visible) async throws -> Data {
        let (src, path) = (source, r.cardPath)
        return try await load(r.uid, .thumbnail) { try await src.variant(path, .thumbnail, priority: priority) }
    }

    /// Aperçu plein écran ; vignette si le boîtier ne fournit pas de `display` (vidéos).
    public func display(_ r: PhotoRecord, priority: Priority = .fullscreen) async throws -> Data {
        let (src, path) = (source, r.cardPath)
        return try await load(r.uid, .display) { try await src.displayOrFallback(path, priority: priority) }
    }

    private func load(_ uid: String, _ v: Variant, _ fetch: @escaping @Sendable () async throws -> Data) async throws -> Data {
        if let d = cache.data(uid, v) { return d }
        let key = "\(v.rawValue)/\(uid)"
        var flight = inFlight[key] ?? Flight(task: Task { [cache, index] in
            let d = try await fetch()
            try Task.checkCancellation()
            try cache.store(d, uid, v)
            try? (v == .thumbnail ? index.markThumb(uid) : index.markPreview(uid))
            return d
        })
        flight.waiters += 1
        inFlight[key] = flight
        let t = flight.task
        defer { if inFlight[key]?.task == t { inFlight[key] = nil } }
        return try await withTaskCancellationHandler { try await t.value } onCancel: {
            Task { await self.abandon(key, t) }
        }
    }

    /// Plus personne n'attend cette image (vignette sortie de l'écran) : la requête quitte la file.
    private func abandon(_ key: String, _ t: Task<Data, Error>) {
        guard var f = inFlight[key], f.task == t else { return }
        f.waiters -= 1
        if f.waiters > 0 { inFlight[key] = f; return }
        inFlight[key] = nil
        t.cancel()
    }

    private struct Flight { let task: Task<Data, Error>; var waiters = 0 }
}
