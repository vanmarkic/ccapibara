import Foundation

/// Tout ce que l'app demande au boîtier, quel que soit le lien (Wi-Fi CCAPI ou USB PTP).
public typealias CameraTransport = CameraLink & CardSource & PreviewSource & OriginalSource

/// Aiguillage vers le transport actif (USB prioritaire, choisi par la connexion) ; aucun : `notConnected`.
public final class TransportRouter: CameraTransport, @unchecked Sendable {
    private let lock = NSLock()
    private var _current: CameraTransport?
    public init() {}

    public var current: CameraTransport? {
        get { lock.withLock { _current } }
        set { lock.withLock { _current = newValue } }
    }

    private func active() throws -> CameraTransport {
        guard let t = current else { throw CameraError.notConnected }
        return t
    }

    public func ping() async -> Bool { await current?.ping() ?? false }
    public func discover() async throws -> Capabilities { try await active().discover() }
    public func count(_ dir: String, priority: Priority) async throws -> Int? { try await active().count(dir, priority: priority) }
    public func listDir(_ dir: String, priority: Priority) async throws -> DirListing { try await active().listDir(dir, priority: priority) }
    public func info(_ path: String, priority: Priority) async throws -> FileInfo? { try await active().info(path, priority: priority) }
    public func variant(_ path: String, _ v: Variant, priority: Priority) async throws -> Data {
        try await active().variant(path, v, priority: priority)
    }
    public func displayOrFallback(_ path: String, priority: Priority) async throws -> Data {
        try await active().displayOrFallback(path, priority: priority)
    }
    public func download(_ path: String, to part: URL, priority: Priority,
                         onProgress: @escaping @Sendable (Int64, Int64?) -> Void) async throws -> DownloadResult {
        try await active().download(path, to: part, priority: priority, onProgress: onProgress)
    }
}
