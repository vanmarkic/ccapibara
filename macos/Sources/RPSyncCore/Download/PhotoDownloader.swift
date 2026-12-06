import Foundation

/// Ce dont le téléchargement a besoin du boîtier (remplaçable en test).
public protocol OriginalSource: Sendable {
    func download(_ path: String, to part: URL, priority: Priority,
                  onProgress: @escaping @Sendable (Int64, Int64?) -> Void) async throws -> DownloadResult
}

extension CcapiClient: OriginalSource {}

public enum DownloadError: Error, Equatable, CustomStringConvertible {
    case notConnected, notOnCard
    case incomplete(written: Int64, expected: Int64)

    public var description: String {
        switch self {
        case .notConnected: "Boîtier déconnecté"
        case .notOnCard: "Fichier absent de la carte (carte retirée ou changée)"
        case .incomplete(let w, let e): "Téléchargement incomplet : \(w) / \(e) o"
        }
    }
}

/// Original → `{racine}/{YYYY-MM-DD}/{nom}`, écrit dans `{nom}.part` puis renommé si la taille correspond
/// (info CCAPI, sinon Content-Length). Reprise depuis le `.part`. Port de PhotoDownloader Android.
public actor PhotoDownloader {
    public typealias Progress = @Sendable (Int64, Int64?) -> Void

    public nonisolated let root: URL
    private let index: PhotoIndex
    private let source: OriginalSource
    private let isConnected: @Sendable () async -> Bool
    private let enrich: @Sendable (PhotoRecord) async -> PhotoRecord?
    private let today: @Sendable () -> String
    private var inFlight: [String: Task<PhotoRecord, Error>] = [:]

    public static var defaultRoot: URL {
        FileManager.default.urls(for: .picturesDirectory, in: .userDomainMask)[0].appendingPathComponent("EOS RP")
    }

    public init(index: PhotoIndex, source: OriginalSource, root: URL = PhotoDownloader.defaultRoot,
                isConnected: @escaping @Sendable () async -> Bool,
                enrich: @escaping @Sendable (PhotoRecord) async -> PhotoRecord?,
                today: @escaping @Sendable () -> String = { PhotoDownloader.localDay(Date()) }) {
        self.index = index; self.source = source; self.root = root
        self.isConnected = isConnected; self.enrich = enrich; self.today = today
    }

    public static func localDay(_ d: Date) -> String {
        let c = Calendar.current.dateComponents([.year, .month, .day], from: d)
        return String(format: "%04d-%02d-%02d", c.year!, c.month!, c.day!)
    }

    /// Vrai si l'original est sur ce Mac avec la taille enregistrée.
    public nonisolated func isLocal(_ p: PhotoRecord) -> Bool {
        guard let path = p.localPath,
              let size = (try? FileManager.default.attributesOfItem(atPath: path))?[.size] as? NSNumber else { return false }
        return p.localSize == nil || p.localSize == size.intValue
    }

    /// Garantit la présence locale ; une seule copie à la fois par fichier de la carte.
    public func ensureLocal(_ photo: PhotoRecord, priority: Priority, onProgress: @escaping Progress = { _, _ in }) async throws -> PhotoRecord {
        if let t = inFlight[photo.cardPath] { return try await t.value }
        let t = Task { try await self.download(photo, priority, onProgress) }
        inFlight[photo.cardPath] = t
        defer { inFlight[photo.cardPath] = nil }
        return try await t.value
    }

    /// Bouton « réessayer » : FAILED → état stable d'où l'échec est parti.
    @discardableResult
    public func retry(_ uid: String) throws -> PhotoRecord? {
        guard var p = try index.get(uid), p.state == .failed else { return try index.get(uid) }
        try transition(&p, .retry)
        return p
    }

    private func download(_ photo: PhotoRecord, _ priority: Priority, _ onProgress: @escaping Progress) async throws -> PhotoRecord {
        var p = try index.get(photo.uid) ?? index.byDir(photo.dir).first { $0.cardPath == photo.cardPath } ?? photo
        if isLocal(p) { return p }
        guard await isConnected() else { throw DownloadError.notConnected }
        guard p.onCard else { throw DownloadError.notOnCard }
        if PhotoKey.isProvisional(p.uid), let e = await enrich(p) { p = e }
        if [.uploading, .uploaded, .verified].contains(p.state) {
            // déjà envoyée sur kDrive : simple copie sur ce Mac, l'état de sauvegarde ne change pas
            let (path, written) = try await fetch(p, priority, onProgress)
            p.localPath = path; p.localSize = written; p.downloadedAt = Date(); p.updatedAt = Date()
            try index.upsert(p)
            return p
        }
        if p.state == .failed { p.snapshot = try PhotoStateMachine.next(p.snapshot, .retry) }
        if p.state != .discovered { p.state = .discovered }   // fichier local disparu : on refait
        try transition(&p, .startDownload)
        do {
            let (path, written) = try await fetch(p, priority, onProgress)
            p.localPath = path; p.localSize = written; p.downloadedAt = Date()
            try transition(&p, .downloadOk)
            return p
        } catch is CancellationError {
            try? transition(&p, .interrupted); throw CancellationError()
        } catch {
            try? transition(&p, .failure(Self.readable(error)))
            throw error
        }
    }

    /// `{racine}/{jour}/{nom}` via `.part`, renommé seulement si la taille correspond.
    private func fetch(_ p: PhotoRecord, _ priority: Priority, _ onProgress: @escaping Progress) async throws -> (String, Int) {
        let dir = root.appendingPathComponent(p.dayKey ?? today())
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let final = Self.freeName(in: dir, p.name)
        let part = final.appendingPathExtension("part")
        let r = try await source.download(p.cardPath, to: part, priority: priority, onProgress: onProgress)
        if let expected = p.size.map(Int64.init) ?? r.expected, expected != r.written {
            if r.written > expected { try? FileManager.default.removeItem(at: part) }
            throw DownloadError.incomplete(written: r.written, expected: expected)
        }
        try FileManager.default.moveItem(at: part, to: final)
        return (final.path, Int(r.written))
    }

    private func transition(_ p: inout PhotoRecord, _ e: StateEvent) throws {
        p.snapshot = try PhotoStateMachine.next(p.snapshot, e)
        p.updatedAt = Date()
        try index.upsert(p)
    }

    /// Premier nom libre (`IMG_1.JPG`, `IMG_1_1.JPG`…) : jamais d'écrasement d'un fichier existant.
    static func freeName(in dir: URL, _ name: String) -> URL {
        var attempt = 0
        while true {
            let u = dir.appendingPathComponent(RemotePathPlanner.candidate(name, attempt: attempt))
            if !FileManager.default.fileExists(atPath: u.path) { return u }
            attempt += 1
        }
    }

    static func readable(_ e: Error) -> String {
        switch e {
        case let d as DownloadError: d.description
        case CameraError.http(503): "Boîtier occupé (503)"
        case CameraError.http(404): "Fichier introuvable sur la carte (404)"
        case CameraError.http(let c): "Erreur boîtier HTTP \(c)"
        case CameraError.notConnected: "Boîtier déconnecté"
        case let u as URLError where u.code == .timedOut: "Délai dépassé (boîtier occupé ou Wi-Fi faible)"
        case let u as URLError: "Connexion au boîtier impossible (\(u.code.rawValue))"
        default: "\(e)"
        }
    }
}
