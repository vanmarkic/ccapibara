import Foundation

/// Destination configurée (mode « Directement vers kDrive »).
public struct BackupTarget: Sendable {
    public let dav: WebDavClient
    public let root: String
    public init(dav: WebDavClient, root: String) { self.dav = dav; self.root = root }
}

public struct BackupStatus: Equatable, Sendable {
    public enum Phase: Equatable, Sendable { case idle, downloading, uploading, blocked(String) }
    public var phase: Phase, done: Int, total: Int, current: String?
    public init(phase: Phase, done: Int, total: Int, current: String?) {
        self.phase = phase; self.done = done; self.total = total; self.current = current
    }
    public static let idle = BackupStatus(phase: .idle, done: 0, total: 0, current: nil)
}

/// File de backup (port des workers Android Sync + Upload) : copie depuis le boîtier en priorité
/// « backup » (en pause dès que l'utilisateur navigue), puis envoi WebDAV et vérification PROPFIND.
/// Une erreur fatale (401, 403, 507) arrête la file : réessayer ne servirait à rien.
public actor BackupQueue {
    private let index: PhotoIndex
    private let downloader: PhotoDownloader
    private let isConnected: @Sendable () async -> Bool
    private let target: @Sendable () async -> BackupTarget?
    private let today: @Sendable () -> String
    private let onStatus: @Sendable (BackupStatus) -> Void
    private var running = false, again = false
    private var dirsDone = Set<String>()

    public init(index: PhotoIndex, downloader: PhotoDownloader, isConnected: @escaping @Sendable () async -> Bool,
                target: @escaping @Sendable () async -> BackupTarget?,
                today: @escaping @Sendable () -> String = { PhotoDownloader.localDay(Date()) },
                onStatus: @escaping @Sendable (BackupStatus) -> Void = { _ in }) {
        self.index = index; self.downloader = downloader; self.isConnected = isConnected
        self.target = target; self.today = today; self.onStatus = onStatus
    }

    /// Un passage complet ; un appel pendant un passage en relance un autre à la fin.
    public func runOnce() async {
        if running { again = true; return }
        running = true
        defer { running = false }
        repeat {
            again = false
            guard await pass() else { return }
        } while again
        onStatus(.idle)
    }

    /// « Tout réessayer » : chaque échec repart de l'étape stable d'où il était parti.
    public func retryAllFailed() {
        for var p in (try? index.inState(.failed)) ?? [] {
            guard let n = try? PhotoStateMachine.next(p.snapshot, .retry) else { continue }
            p.snapshot = n; p.updatedAt = Date(); try? index.upsert(p)
        }
    }

    /// `false` si la file est bloquée (statut déjà publié).
    private func pass() async -> Bool {
        guard let t = await target() else { return true }
        if await isConnected() {
            let todo = ((try? index.inState(.discovered)) ?? []).filter(\.onCard)
            for (i, p) in todo.enumerated() {
                guard !Task.isCancelled, await isConnected() else { break }
                onStatus(BackupStatus(phase: .downloading, done: i, total: todo.count, current: p.name))
                do {
                    if try await adoptIfAlreadyRemote(t, p) { continue }   // déjà sur kDrive : aucune copie
                } catch let e as WebDavError where e.fatal {
                    onStatus(BackupStatus(phase: .blocked(Words.error(e.description)), done: i, total: todo.count, current: p.name))
                    return false
                } catch {}
                _ = try? await downloader.ensureLocal(p, priority: .backup)
            }
        }
        let todo = ((try? index.inState(.uploaded)) ?? []) + ((try? index.inState(.downloaded)) ?? [])
        for (i, p) in todo.enumerated() where !Task.isCancelled {
            onStatus(BackupStatus(phase: .uploading, done: i, total: todo.count, current: p.name))
            do {
                let done = p.state == .uploaded ? try await Self.verify(index: index, dav: t.dav, p) : try await upload(t, p)
                if done.state == .verified { dropTemporaryCopy(done) }
            } catch let e as WebDavError where e.fatal {
                onStatus(BackupStatus(phase: .blocked(Words.error(e.description)), done: i, total: todo.count, current: p.name))
                return false
            } catch {}
        }
        return true
    }

    /// Même chemin, même taille sur kDrive : sauvegardée (envoyée par l'autre client, ou plus tôt).
    private func adoptIfAlreadyRemote(_ t: BackupTarget, _ start: PhotoRecord) async throws -> Bool {
        var p = start
        guard !PhotoKey.isProvisional(p.uid), let size = p.size, let day = p.dayKey else { return false }
        let path = RemotePathPlanner.dir(root: t.root, day: day) + [p.name]
        guard let st = try await t.dav.propfind(path), !st.isDir, st.size == size else { return false }
        p.remotePath = RemotePathPlanner.join(path); p.verifiedAt = Date()
        try transition(&p, .alreadyRemote)
        return true
    }

    /// Le Mac ne garde pas les copies faites pour la sauvegarde (option A) ; celles de « Copier sur ce Mac » restent.
    private func dropTemporaryCopy(_ start: PhotoRecord) {
        var p = start
        guard let path = p.localPath, path.hasPrefix(downloader.root.path + "/") else { return }
        try? FileManager.default.removeItem(atPath: path)
        p.localPath = nil; p.localSize = nil; p.updatedAt = Date()
        try? index.upsert(p)
    }

    @discardableResult
    private func upload(_ t: BackupTarget, _ start: PhotoRecord) async throws -> PhotoRecord {
        var p = start
        try transition(&p, .startUpload)
        do {
            guard let path = p.localPath,
                  let size = (try? FileManager.default.attributesOfItem(atPath: path))?[.size] as? NSNumber
            else { throw CocoaError(.fileNoSuchFile, userInfo: [NSLocalizedDescriptionKey: "fichier local absent"]) }
            let dir = RemotePathPlanner.dir(root: t.root, day: p.dayKey ?? today())
            let key = dir.joined(separator: "/")
            if !dirsDone.contains(key) { try await t.dav.ensureDirs(dir); dirsDone.insert(key) }
            _ = try await t.dav.uploadNoOverwrite(
                dir: dir, fileName: p.name, file: URL(fileURLWithPath: path), size: size.intValue,
                mime: MediaTypes.mime(p.ext), previousPath: p.remotePath,
                persist: { full in p.remotePath = full; try index.upsert(p) })
            try transition(&p, .uploadOk)
            return try await Self.verify(index: index, dav: t.dav, p)
        } catch {
            if var cur = try? index.get(p.uid), cur.state == .uploading || cur.state == .uploaded {
                try? transition(&cur, .failure((error as? WebDavError)?.description ?? "\(error)"))
            }
            throw error
        }
    }

    /// PROPFIND Depth 0 : taille distante identique à la copie locale → VERIFIED, sinon retour à DOWNLOADED.
    @discardableResult
    static func verify(index: PhotoIndex, dav: WebDavClient, _ start: PhotoRecord) async throws -> PhotoRecord {
        var p = start
        guard let remote = p.remotePath else { return p }
        // copie locale si elle existe encore, sinon taille connue sur la carte (copie temporaire déjà supprimée)
        let local = p.localPath.flatMap { (try? FileManager.default.attributesOfItem(atPath: $0))?[.size] as? NSNumber }?.intValue
            ?? p.localSize ?? p.size
        let st = try await dav.propfind(remote.split(separator: "/").map(String.init))
        if let size = st?.size, size == local {
            p.verifiedAt = Date()
            p.snapshot = try PhotoStateMachine.next(p.snapshot, .verified)
        } else {
            p.snapshot = try PhotoStateMachine.next(p.snapshot, .verifyMismatch)
        }
        p.updatedAt = Date()
        try index.upsert(p)
        return p
    }

    private func transition(_ p: inout PhotoRecord, _ e: StateEvent) throws {
        p.snapshot = try PhotoStateMachine.next(p.snapshot, e)
        p.updatedAt = Date()
        try index.upsert(p)
    }
}
