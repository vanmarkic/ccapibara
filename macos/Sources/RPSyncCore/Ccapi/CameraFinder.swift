import Foundation
import Network

/// Trouve l'appareil quand l'adresse saisie ne répond pas : dernière adresse connue sur ce sous-réseau, puis balayage
/// (au plus un toutes les 30 s). L'adresse trouvée est mémorisée par sous-réseau. Lecture seule (TCP + `GET /ccapi`).
public final class CameraFinder: @unchecked Sendable {
    public typealias Connect = @Sendable (String, Int, Int) async -> Bool
    private let interfaces: @Sendable () -> [LocalInterface]
    private let store: KeyValueStore
    private let connect: Connect
    private let confirm: @Sendable (CameraTarget) async -> Bool
    private let now: @Sendable () -> Int64
    private let lock = NSLock()
    private var lastScan: Int64?

    public init(interfaces: @escaping @Sendable () -> [LocalInterface] = { NetworkHint.localInterfaces() },
                store: KeyValueStore,
                connect: @escaping Connect = TcpProbe.connect,
                confirm: @escaping @Sendable (CameraTarget) async -> Bool = CameraFinder.answersCcapi,
                now: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }) {
        self.interfaces = interfaces; self.store = store; self.connect = connect; self.confirm = confirm; self.now = now
    }

    private static func key(_ i: LocalInterface) -> String { "camera.lastAddress." + CameraLocator.subnetKey(i) }

    public func find(manual: CameraTarget?) async -> CameraTarget? {
        let lans = CameraLocator.scannable(interfaces())
        let port = manual?.port ?? 8080
        let remembered = lans.compactMap { i in lock.withLock { store.string(forKey: Self.key(i)) } }
        for c in CameraLocator.candidates(manual: manual?.id, remembered: remembered.first) + remembered.dropFirst() {
            if let t = CameraTarget(address: c), await confirm(t) { return t }
        }
        let allowed = lock.withLock { () -> Bool in
            let t = now()
            if let l = lastScan, t - l < 30_000 { return false }
            lastScan = t; return true
        }
        guard allowed else { return nil }
        let confirm = confirm
        for i in lans {
            if let h = await CameraLocator.find(hosts: CameraLocator.hosts(i), port: port, connect: connect,
                                                confirm: { await confirm(CameraTarget(host: $0, port: port)) }) {
                let t = CameraTarget(host: h, port: port)
                lock.withLock { store.set(t.id, forKey: Self.key(i)) }
                return t
            }
        }
        return nil
    }

    /// `GET /ccapi` répond 200 avec la liste des API CCAPI (« ver100 »…) : c'est bien un appareil Canon.
    @Sendable public static func answersCcapi(_ t: CameraTarget) async -> Bool {
        guard let url = URL(string: "http://\(t.id)/ccapi") else { return false }
        var r = URLRequest(url: url, timeoutInterval: 3)
        r.httpMethod = "GET"
        let cfg = URLSessionConfiguration.ephemeral
        cfg.waitsForConnectivity = false
        let s = URLSession(configuration: cfg)
        defer { s.finishTasksAndInvalidate() }
        guard let (d, resp) = try? await s.data(for: r), (resp as? HTTPURLResponse)?.statusCode == 200 else { return false }
        return String(decoding: d, as: UTF8.self).contains("\"ver1")
    }
}

/// Connexion TCP avec délai : le port est-il ouvert ?
public enum TcpProbe {
    @Sendable public static func connect(_ host: String, _ port: Int, _ timeoutMs: Int) async -> Bool {
        guard let p = NWEndpoint.Port(rawValue: UInt16(clamping: port)) else { return false }
        let c = NWConnection(host: NWEndpoint.Host(host), port: p, using: .tcp)
        let once = Once()
        return await withCheckedContinuation { k in
            let finish: @Sendable (Bool) -> Void = { ok in if once.take() { c.cancel(); k.resume(returning: ok) } }
            c.stateUpdateHandler = { s in
                switch s {
                case .ready: finish(true)
                case .failed, .cancelled, .waiting: finish(false)
                default: break
                }
            }
            c.start(queue: .global())
            DispatchQueue.global().asyncAfter(deadline: .now() + .milliseconds(timeoutMs)) { finish(false) }
        }
    }

    private final class Once: @unchecked Sendable {
        private let lock = NSLock(); private var done = false
        func take() -> Bool { lock.withLock { defer { done = true }; return !done } }
    }
}
