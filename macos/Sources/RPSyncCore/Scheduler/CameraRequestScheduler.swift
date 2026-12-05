import Foundation

/// Priorités, de la plus haute à la plus basse.
public enum Priority: Int, Sendable, Comparable, CaseIterable {
    case fullscreen, visible, prefetch, backup
    public static func < (a: Priority, b: Priority) -> Bool { a.rawValue < b.rawValue }
}

/// Vignettes, aperçus display, originaux : plafonds mesurés séparément.
public enum LoadClass: String, Sendable, CaseIterable, Codable { case small, medium, large }

public enum FailureKind: Sendable { case overload, client, other }

public enum BreakerState: Sendable { case closed, open }

public struct SchedulerStats: Sendable, Equatable {
    public var queued: [Priority: Int] = [:]
    public var inFlight: [LoadClass: Int] = [:]
    public var limits: [LoadClass: Int] = [:]
    public var effectiveSmallLimit = 1
    public var p50Ms: [LoadClass: Double] = [:]
    public var p95Ms: [LoadClass: Double] = [:]
    public var breaker = BreakerState.closed
    public var consecutiveFailures = 0
    public var backupPaused = false
}

/// Valeurs mémorisées par boîtier pour redémarrer au bon niveau.
public struct CameraProfile: Codable, Sendable, Equatable {
    public var smallLimit: Int, smallBaselineMs: Double?
    public var largeLimit: Int, largeBaselineMs: Double?
    public var mediumLimit: Int?, mediumBaselineMs: Double?

    public init(smallLimit: Int, smallBaselineMs: Double?, largeLimit: Int, largeBaselineMs: Double?,
                mediumLimit: Int? = nil, mediumBaselineMs: Double? = nil) {
        self.smallLimit = smallLimit; self.smallBaselineMs = smallBaselineMs
        self.largeLimit = largeLimit; self.largeBaselineMs = largeBaselineMs
        self.mediumLimit = mediumLimit; self.mediumBaselineMs = mediumBaselineMs
    }
}

/// File unique pour TOUTES les requêtes vers le boîtier : priorités strictes sans préemption,
/// annulation des requêtes en attente, concurrence adaptative par classe, nouvelles tentatives
/// avec backoff sur surcharge. Un original en cours réduit la concurrence des vignettes.
public actor CameraRequestScheduler {
    public typealias Sleep = @Sendable (Int64) async throws -> Void

    let config: SchedulerConfig
    let now: @Sendable () -> Int64
    let sleep: Sleep
    private let classify: @Sendable (Error) -> FailureKind
    private let jitter: @Sendable (Int64) -> Int64

    private struct Ticket { let id: Int, priority: Priority, cls: LoadClass, permit: CheckedContinuation<Void, Error> }
    private var seq = 0
    private var queue: [Ticket] = []
    private var inFlight: [LoadClass: Int] = [.small: 0, .medium: 0, .large: 0]
    private var ctl: [LoadClass: ConcurrencyController] = [:]
    var consecutiveFailures = 0
    public private(set) var stats = SchedulerStats()

    public init(config: SchedulerConfig = .standard,
                now: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) },
                sleep: @escaping Sleep = { try await Task.sleep(nanoseconds: UInt64($0) * 1_000_000) },
                classify: @escaping @Sendable (Error) -> FailureKind,
                jitter: @escaping @Sendable (Int64) -> Int64 = { Int64.random(in: 0...$0) },
                profile: CameraProfile? = nil) {
        self.config = config; self.now = now; self.sleep = sleep; self.classify = classify; self.jitter = jitter
        ctl = Self.controllers(config, now, profile)
        stats = Self.snapshot(ctl, inFlight, queue: [:])
    }

    public func reset(_ profile: CameraProfile?) { ctl = Self.controllers(config, now, profile); publish() }

    public func profile() -> CameraProfile {
        let s = ctl[.small]!, m = ctl[.medium]!, l = ctl[.large]!
        return CameraProfile(smallLimit: s.stableLimit, smallBaselineMs: s.baselineMs, largeLimit: l.stableLimit,
                             largeBaselineMs: l.baselineMs, mediumLimit: m.stableLimit, mediumBaselineMs: m.baselineMs)
    }

    /// Exécute `block` quand la file le permet ; `bytes` donne le poids de la réponse pour le débit.
    public func run<T: Sendable>(_ priority: Priority, _ cls: LoadClass, bytes: @Sendable (T) -> Int64 = { _ in 0 },
                                 _ block: @Sendable () async throws -> T) async throws -> T {
        var attempt = 0
        while true {
            try await acquire(priority, cls)
            let start = now()
            do {
                let r = try await block()
                release(cls, success: (start, now(), bytes(r)))
                return r
            } catch {
                if Task.isCancelled || error is CancellationError { release(cls); throw error }
                let kind = classify(error)
                release(cls, failure: kind)
                guard kind == .overload, attempt < config.maxRetries else { throw error }
                attempt += 1
                try await sleep(backoffDelay(attempt))
            }
        }
    }

    /// Backoff exponentiel avec « equal jitter ».
    func backoffDelay(_ attempt: Int) -> Int64 {
        let exp = Swift.min(config.retryBaseMs << Int64(Swift.min(attempt - 1, 16)), config.retryMaxMs)
        return exp / 2 + jitter(exp / 2)
    }

    private func acquire(_ priority: Priority, _ cls: LoadClass) async throws {
        try Task.checkCancellation()
        seq += 1
        let id = seq
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
                let t = Ticket(id: id, priority: priority, cls: cls, permit: c)
                let i = queue.firstIndex { $0.priority > priority } ?? queue.endIndex
                queue.insert(t, at: i)
                pump()
            }
        } onCancel: {
            Task { await self.cancelWaiting(id) }
        }
    }

    private func cancelWaiting(_ id: Int) {
        guard let i = queue.firstIndex(where: { $0.id == id }) else { return }
        queue.remove(at: i).permit.resume(throwing: CancellationError())
        publish()
    }

    private func release(_ cls: LoadClass, success: (Int64, Int64, Int64)? = nil, failure: FailureKind? = nil) {
        inFlight[cls, default: 1] -= 1
        if let (s, e, b) = success {
            consecutiveFailures = 0
            ctl[cls]!.onSuccess(startMs: s, endMs: e, bytes: b)
        }
        if failure == .overload {
            ctl[cls]!.onOverload()
            if cls == .large { ctl[.small]!.onOverload(); ctl[.medium]!.onOverload() }
            consecutiveFailures += 1
            onOverloadFailure()
        }
        pump()
    }

    /// Point d'extension du disjoncteur.
    func onOverloadFailure() {}

    func canGrant(_ t: Priority) -> Bool { true }

    private func effectiveLimit(_ cls: LoadClass) -> Int {
        cls == .small ? Swift.max(1, ctl[.small]!.limit - inFlight[.large]!) : ctl[cls]!.limit
    }

    func pump() {
        var i = 0
        while i < queue.count {
            let t = queue[i]
            if canGrant(t.priority), inFlight[t.cls]! < effectiveLimit(t.cls) {
                queue.remove(at: i); inFlight[t.cls]! += 1; t.permit.resume()
            } else { i += 1 }
        }
        publish()
    }

    func publish() {
        stats = Self.snapshot(ctl, inFlight, queue: Dictionary(grouping: queue, by: \.priority).mapValues(\.count))
        stats.effectiveSmallLimit = effectiveLimit(.small)
        stats.consecutiveFailures = consecutiveFailures
    }

    private static func controllers(_ c: SchedulerConfig, _ now: @escaping @Sendable () -> Int64,
                                    _ p: CameraProfile?) -> [LoadClass: ConcurrencyController] {
        [.small: ConcurrencyController(c, max: c.maxConcurrency, window: c.windowSize, now: now,
                                       initialLimit: p?.smallLimit ?? c.initialSmallLimit, baselineMs: p?.smallBaselineMs),
         .medium: ConcurrencyController(c, max: c.maxMediumConcurrency, window: c.mediumWindowSize, now: now,
                                        initialLimit: p?.mediumLimit ?? 1, baselineMs: p?.mediumBaselineMs),
         .large: ConcurrencyController(c, max: c.maxLargeConcurrency, window: c.largeWindowSize, now: now,
                                       initialLimit: p?.largeLimit ?? 1, baselineMs: p?.largeBaselineMs)]
    }

    private static func snapshot(_ ctl: [LoadClass: ConcurrencyController], _ inFlight: [LoadClass: Int],
                                 queue: [Priority: Int]) -> SchedulerStats {
        var s = SchedulerStats()
        s.queued = queue
        s.inFlight = inFlight
        s.limits = ctl.mapValues(\.limit)
        s.p50Ms = ctl.mapValues { $0.recentP50() }
        s.p95Ms = ctl.mapValues { $0.recentP95() }
        return s
    }
}
