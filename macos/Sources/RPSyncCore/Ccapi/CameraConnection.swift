import Foundation

public enum ConnectionState: Equatable, Sendable {
    case idle
    case connecting(String)
    case connected(host: String, model: String?)
    case reconnecting(reason: String, attempt: Int)
    /// Boîtier branché en USB-C (prioritaire ; le RP coupe alors son Wi-Fi).
    case usb(model: String?)

    public var isConnected: Bool {
        switch self { case .connected, .usb: true; default: false }
    }
}

public struct CameraTarget: Equatable, Sendable {
    public var host: String, port: Int
    public init(host: String, port: Int) { self.host = host; self.port = port }
    public var id: String { "\(host):\(port)" }

    public static let defaultAddress = "192.168.0.244:8080"

    /// Adresse saisie : « IP », « IP:port » ou « http://IP:port/ » ; port 8080 par défaut.
    public init?(address: String) {
        var a = address.trimmingCharacters(in: .whitespaces)
        if let r = a.range(of: "://") { a = String(a[r.upperBound...]) }
        a = a.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let parts = a.split(separator: ":", omittingEmptySubsequences: false)
        guard let h = parts.first, !h.isEmpty, parts.count <= 2 else { return nil }
        guard let port = parts.count == 2 ? Int(parts[1]) : 8080, (1...65535).contains(port) else { return nil }
        self.init(host: String(h), port: port)
    }
}

/// Ce dont la connexion a besoin du client CCAPI (remplaçable en test).
public protocol CameraLink: Sendable {
    func ping() async -> Bool
    func discover() async throws -> Capabilities
}

extension CcapiClient: CameraLink {}

/// Point d'accès courant, partagé entre la connexion (qui l'écrit) et le client CCAPI (qui le lit).
public final class EndpointBox: @unchecked Sendable {
    private let lock = NSLock()
    private var _value: CameraEndpoint?
    public init() {}
    public var value: CameraEndpoint? {
        get { lock.withLock { _value } }
        set { lock.withLock { _value = newValue } }
    }
}

public extension CameraEndpoint {
    /// Session dédiée au boîtier : timeouts courts, pas de cache ni d'attente de connectivité.
    static func local(_ t: CameraTarget) -> CameraEndpoint {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 15
        cfg.waitsForConnectivity = false
        cfg.httpMaximumConnectionsPerHost = 6
        return CameraEndpoint(session: URLSession(configuration: cfg), base: URL(string: "http://\(t.id)")!)
    }
}

/// Connexion au boîtier, maintenue tant qu'au moins un utilisateur la demande (port de l'app Android).
/// Reconnexion avec backoff ; la perte ne vide rien (la galerie en cache reste affichée).
/// Keep-alive toutes les 20 s au repos, contre autopoweroff (30 s) et displayoff (15 s).
public actor CameraConnection {
    public typealias Sleep = @Sendable (Int64) async throws -> Void

    public private(set) var state = ConnectionState.idle
    public private(set) var capabilities: Capabilities?

    private let scheduler: CameraRequestScheduler
    private let link: CameraLink
    private let box: EndpointBox
    private let target: @Sendable () async -> CameraTarget?
    private let makeEndpoint: @Sendable (CameraTarget) -> CameraEndpoint
    private let now: @Sendable () -> Int64
    private let sleep: Sleep
    private let loadProfile: @Sendable (String) -> CameraProfile?
    private let saveProfile: @Sendable (String, CameraProfile) -> Void
    private let onState: @Sendable (ConnectionState) -> Void

    private var users = 0
    private var loop: Task<Void, Never>?
    private var stopTask: Task<Void, Never>?
    private var generation = 0
    private let interfaces: @Sendable () -> [LocalInterface]
    private let locate: (@Sendable (CameraTarget?) async -> CameraTarget?)?

    public init(scheduler: CameraRequestScheduler, link: CameraLink, endpoint: EndpointBox,
                target: @escaping @Sendable () async -> CameraTarget?,
                makeEndpoint: @escaping @Sendable (CameraTarget) -> CameraEndpoint = { CameraEndpoint.local($0) },
                now: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) },
                sleep: @escaping Sleep = { try await Task.sleep(nanoseconds: UInt64($0) * 1_000_000) },
                loadProfile: @escaping @Sendable (String) -> CameraProfile? = { _ in nil },
                saveProfile: @escaping @Sendable (String, CameraProfile) -> Void = { _, _ in },
                onState: @escaping @Sendable (ConnectionState) -> Void = { _ in },
                interfaces: @escaping @Sendable () -> [LocalInterface] = { NetworkHint.localInterfaces() },
                locate: (@Sendable (CameraTarget?) async -> CameraTarget?)? = nil) {
        self.interfaces = interfaces; self.locate = locate
        self.scheduler = scheduler; self.link = link; self.box = endpoint; self.target = target
        self.makeEndpoint = makeEndpoint; self.now = now; self.sleep = sleep
        self.loadProfile = loadProfile; self.saveProfile = saveProfile; self.onState = onState
    }

    /// Demande la connexion ; appeler le résultat (une fois suffit) pour la relâcher.
    public func acquire() async -> @Sendable () -> Void {
        users += 1
        stopTask?.cancel(); stopTask = nil
        if loop == nil {
            generation += 1
            let gen = generation, link = link
            await scheduler.setHealthCheck { await link.ping() }
            loop = Task { await self.run(gen) }
        }
        let released = ReleaseFlag()
        return { if released.take() { Task { await self.release() } } }
    }

    /// Réglages changés : on repart de zéro avec la nouvelle adresse (sans effet si personne n'utilise la connexion).
    public func reconnect() {
        guard users > 0 else { return }
        loop?.cancel(); generation += 1
        box.value = nil
        let gen = generation
        loop = Task { await self.run(gen) }
    }

    private func release() {
        users -= 1
        guard users == 0 else { return }
        let sleep = sleep
        stopTask = Task {
            try? await sleep(20_000)
            if !Task.isCancelled { await self.stopIfUnused() }
        }
    }

    private func stopIfUnused() async {
        guard users == 0, let l = loop else { return }
        l.cancel(); loop = nil; generation += 1
        if let t = await target() { saveProfile(t.id, await scheduler.profile()) }
        box.value = nil
        publish(.idle)
    }

    static func backoff(_ attempt: Int) -> Int64 { Swift.min(1_000 << Int64(Swift.min(attempt - 1, 5)), 30_000) }

    private func current(_ gen: Int) -> Bool { gen == generation && !Task.isCancelled }

    private func publish(_ s: ConnectionState, _ gen: Int? = nil) {
        if let gen, !current(gen) { return }
        state = s; onState(s)
    }

    private func retry(_ gen: Int, _ reason: String, _ attempt: Int) async {
        box.value = nil
        publish(.reconnecting(reason: reason, attempt: attempt), gen)
        try? await sleep(Self.backoff(attempt))
    }

    private func run(_ gen: Int) async {
        var attempt = 0
        while current(gen) {
            let wanted = await target().flatMap { $0.host.isEmpty ? nil : $0 }
            var reached: CameraTarget?
            if let w = wanted {
                if attempt == 0 { publish(.connecting("GET /ccapi sur \(w.id)"), gen) }
                box.value = makeEndpoint(w)
                if await link.ping() { reached = w }
            }
            if reached == nil, let locate, current(gen) {
                if attempt == 0 && wanted == nil { publish(.connecting("recherche de l'appareil sur le réseau"), gen) }
                if let f = await locate(wanted), f != wanted {
                    box.value = makeEndpoint(f)
                    if await link.ping() { reached = f }
                }
            }
            guard let t = reached, current(gen) else {
                attempt += 1
                let why = wanted.map { w in NetworkHint.reason(host: w.host, interfaces: interfaces()) ?? "le boîtier ne répond pas sur \(w.id)" }
                    ?? (locate == nil ? "IP du boîtier inconnue" : "appareil introuvable sur le réseau local")
                await retry(gen, why, attempt); continue
            }
            await scheduler.reset(loadProfile(t.id))
            await scheduler.onReconnected()
            capabilities = try? await link.discover()
            attempt = 0
            publish(.connected(host: t.host, model: capabilities?.model), gen)
            await monitor(gen, t)
            guard current(gen) else { return }
            box.value = nil; attempt = 1
            publish(.reconnecting(reason: "connexion perdue", attempt: attempt), gen)
        }
    }

    /// Revient quand la connexion est perdue : disjoncteur ouvert 1 min, ou deux keep-alive ratés.
    private func monitor(_ gen: Int, _ t: CameraTarget) async {
        var silentTicks = 0, failedPings = 0
        var lastActivity = now()
        let interval = scheduler.config.keepAliveIntervalMs
        while current(gen) {
            try? await sleep(5_000)
            guard current(gen) else { return }
            saveProfile(t.id, await scheduler.profile())
            let stats = await scheduler.stats
            if stats.breaker == .open {
                silentTicks += 1
                if silentTicks >= 12 { return }
                continue
            }
            silentTicks = 0
            if stats.inFlight.values.reduce(0, +) > 0 { lastActivity = now(); failedPings = 0; continue }
            guard now() - lastActivity >= interval else { continue }
            if await link.ping() {
                lastActivity = now(); failedPings = 0
            } else {
                failedPings += 1
                if failedPings >= 2 { return }
            }
        }
    }
}

private final class ReleaseFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var done = false
    func take() -> Bool { lock.withLock { defer { done = true }; return !done } }
}
