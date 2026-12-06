import Foundation

public enum CameraError: Error, Equatable, Sendable {
    case notConnected
    /// Variante refusée par le boîtier pour ce type de fichier (ex. `display` d'un MP4).
    case unsupported(String)
    case http(Int)
}

public struct CameraEndpoint: Sendable {
    public let session: URLSession
    public let base: URL
    public init(session: URLSession, base: URL) { self.session = session; self.base = base }
}

public struct Capabilities: Sendable, Equatable {
    public let paths: [String], contentsRoots: [String], pollingPath: String?, model: String?
}

public struct DirListing: Sendable, Equatable {
    public let subdirs: [String], files: [String], count: Int?
}

public struct FileInfo: Sendable, Equatable {
    public let size: Int?, date: String?, playtime: Int?
}

public enum Variant: String, Sendable { case thumbnail, display }

/// Classement des erreurs pour le scheduler : seules les surcharges sont réessayées.
@Sendable public func classifyCameraError(_ e: Error) -> FailureKind {
    switch e {
    case CameraError.notConnected, CameraError.unsupported: return .client
    case CameraError.http(let code): return (400..<500).contains(code) ? .client : .overload
    case let u as URLError: return u.code == .cancelled ? .other : .overload
    default: return .other
    }
}

/// Accès CCAPI en lecture seule : chaque requête passe par la file unique du scheduler.
public actor CcapiClient {
    let scheduler: CameraRequestScheduler
    private let endpoint: @Sendable () -> CameraEndpoint?
    private var unsupported = Set<String>()

    public init(scheduler: CameraRequestScheduler, endpoint: @escaping @Sendable () -> CameraEndpoint?) {
        self.scheduler = scheduler; self.endpoint = endpoint
    }

    /// GET /ccapi hors file : test de connexion et sonde du disjoncteur.
    public func ping() async -> Bool {
        guard let e = endpoint() else { return false }
        return (try? await Self.get(e, CcapiRoutes.root)) != nil
    }

    public func discover() async throws -> Capabilities {
        let paths = CcapiJson.paths(try await json(CcapiRoutes.root, .fullscreen))
        let contents = paths.filter { $0.hasSuffix("/contents") }
        let polling = paths.last { $0.contains("event/polling") }
        var model: String?
        if let p = paths.first(where: { $0.contains("deviceinformation") }) {
            model = try? CcapiJson.findString(await json(p, .fullscreen), CcapiKeys.model)
        }
        return Capabilities(paths: paths, contentsRoots: contents, pollingPath: polling, model: model)
    }

    public func listDir(_ dir: String, priority: Priority = .prefetch) async throws -> DirListing {
        var children = CcapiJson.paths(try await json(dir, priority))
        var count: Int?
        if !unsupported.contains("count") {
            do {
                let n = try await json(CcapiRoutes.count(dir), priority)
                count = CcapiJson.findInt(n, CcapiKeys.contentsCount)
                if let pages = CcapiJson.findInt(n, CcapiKeys.pageCount), pages > 1 {
                    for p in 1...pages { children += CcapiJson.paths(try await json(CcapiRoutes.page(dir, p), priority)) }
                }
            } catch CameraError.http(400) { unsupported.insert("count") }
        }
        let unique = children.reduce(into: [String]()) { if !$0.contains($1) && $1 != dir { $0.append($1) } }
        return DirListing(subdirs: unique.filter { !CcapiJson.isMedia($0) && $0.hasPrefix(dir + "/") },
                          files: unique.filter(CcapiJson.isMedia), count: count)
    }

    /// Nombre de fichiers d'un dossier (`?kind=number`) ; nil si non supporté ou dossier absent.
    public func count(_ dir: String, priority: Priority = .prefetch) async throws -> Int? {
        if unsupported.contains("count") { return nil }
        do {
            return CcapiJson.findInt(try await json(CcapiRoutes.count(dir), priority), CcapiKeys.contentsCount)
        } catch CameraError.http(400) { unsupported.insert("count"); return nil } catch CameraError.http(404) { return nil }
    }

    public func info(_ path: String, priority: Priority = .prefetch) async throws -> FileInfo? {
        if unsupported.contains("info") { return nil }
        do {
            let j = try await json(CcapiRoutes.info(path), priority)
            return FileInfo(size: CcapiJson.findInt(j, CcapiKeys.size), date: CcapiJson.findString(j, CcapiKeys.date),
                            playtime: CcapiJson.findInt(j, CcapiKeys.playtime))
        } catch CameraError.http(400) { unsupported.insert("info"); return nil }
    }

    /// Vignette (classe small) ou aperçu display (classe medium).
    public func variant(_ path: String, _ v: Variant, priority: Priority) async throws -> Data {
        let key = "\(PhotoKey.ext(path))/\(v.rawValue)"
        if unsupported.contains(key) { throw CameraError.unsupported(key) }
        let e = try ep()
        let route = v == .thumbnail ? CcapiRoutes.thumbnail(path) : CcapiRoutes.display(path)
        do {
            return try await scheduler.run(priority, v == .thumbnail ? .small : .medium, bytes: { Int64($0.count) }) {
                try await Self.get(e, route)
            }
        } catch CameraError.http(400) {
            unsupported.insert(key)   // 400 = paramètre refusé pour ce format ; un 404 ne concerne qu'un fichier
            throw CameraError.unsupported(key)
        }
    }

    /// Aperçu display, ou vignette quand le boîtier n'en fournit pas (vidéos).
    public func displayOrFallback(_ path: String, priority: Priority) async throws -> Data {
        do { return try await variant(path, .display, priority: priority) } catch CameraError.unsupported {
            return try await variant(path, .thumbnail, priority: priority)
        }
    }

    func ep() throws -> CameraEndpoint {
        guard let e = endpoint() else { throw CameraError.notConnected }
        return e
    }

    private func json(_ path: String, _ priority: Priority) async throws -> Any {
        let e = try ep()
        let data = try await scheduler.run(priority, .small, bytes: { Int64($0.count) }) { try await Self.get(e, path) }
        return try CcapiJson.parse(data)
    }

    static func url(_ e: CameraEndpoint, _ path: String) -> URL {
        var base = e.base.absoluteString
        while base.hasSuffix("/") { base.removeLast() }
        return URL(string: base + path)!
    }

    private static func get(_ e: CameraEndpoint, _ path: String) async throws -> Data {
        var req = URLRequest(url: url(e, path), timeoutInterval: 15)
        req.httpMethod = "GET"
        let (data, resp) = try await e.session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else { throw CameraError.http(code) }
        return data
    }
}
