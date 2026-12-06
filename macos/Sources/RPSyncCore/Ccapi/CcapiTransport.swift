import Foundation

/// Transport Wi-Fi : traduit les chemins normalisés de l'index (« sd/100CANON/IMG_4739.JPG », racine « »)
/// en chemins CCAPI (« /ccapi/ver100/contents/sd/… ») et inversement. Même contrat que le transport USB.
public final class CcapiTransport: CameraTransport, @unchecked Sendable {
    public let client: CcapiClient
    private let lock = NSLock()
    private var root = "/ccapi/ver100/contents"

    public init(_ client: CcapiClient) { self.client = client }

    private func ccapi(_ path: String) -> String {
        let r = lock.withLock { root }
        return path.isEmpty ? r : r + "/" + path
    }

    private func normalized(_ ccapiPath: String) -> String {
        let r = lock.withLock { root } + "/"
        return ccapiPath.hasPrefix(r) ? String(ccapiPath.dropFirst(r.count)) : PhotoKey.normalizedPath(ccapiPath)
    }

    public func ping() async -> Bool { await client.ping() }

    public func discover() async throws -> Capabilities {
        let caps = try await client.discover()
        if let r = caps.contentsRoots.first { lock.withLock { root = r } }
        return Capabilities(paths: caps.paths, contentsRoots: caps.contentsRoots.isEmpty ? [] : [""],
                            pollingPath: caps.pollingPath, model: caps.model)
    }

    public func count(_ dir: String, priority: Priority) async throws -> Int? { try await client.count(ccapi(dir), priority: priority) }

    public func listDir(_ dir: String, priority: Priority) async throws -> DirListing {
        let l = try await client.listDir(ccapi(dir), priority: priority)
        return DirListing(subdirs: l.subdirs.map(normalized), files: l.files.map(normalized), count: l.count)
    }

    public func info(_ path: String, priority: Priority) async throws -> FileInfo? { try await client.info(ccapi(path), priority: priority) }

    public func variant(_ path: String, _ v: Variant, priority: Priority) async throws -> Data {
        try await client.variant(ccapi(path), v, priority: priority)
    }

    public func displayOrFallback(_ path: String, priority: Priority) async throws -> Data {
        try await client.displayOrFallback(ccapi(path), priority: priority)
    }

    public func download(_ path: String, to part: URL, priority: Priority,
                         onProgress: @escaping @Sendable (Int64, Int64?) -> Void) async throws -> DownloadResult {
        try await client.download(ccapi(path), to: part, priority: priority, onProgress: onProgress)
    }
}
