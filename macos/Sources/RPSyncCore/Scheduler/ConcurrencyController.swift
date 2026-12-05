/// Réglages du scheduler, calibrés sur EOS RP firmware 1.6.0 (docs/ccapi-benchmarks-probe.md) :
/// vignettes plafond 5 (départ 2), aperçus 2, originaux 1 (503 dès 2 requêtes simultanées).
/// Seuils de latence relatifs à la meilleure p50 observée (baseline), avec un plancher absolu.
public struct SchedulerConfig: Sendable, Equatable {
    public var maxConcurrency = 5
    public var initialSmallLimit = 2
    public var maxMediumConcurrency = 2
    public var maxLargeConcurrency = 1
    public var windowSize = 20
    public var mediumWindowSize = 8
    public var largeWindowSize = 4
    public var stabilityMs: Int64 = 10_000          // délai après un recul avant de remonter
    public var lowLatencyFactor = 1.5               // p50 < base × f → on peut monter
    public var highLatencyFactor = 3.0              // p95 > max(base × f, plancher) → recul
    public var highLatencyFloorMs = 250.0           // la gigue Wi-Fi seule dépasse base × 3 sur ~30 ms
    public var minThroughputGain = 0.10
    public var plateauReprobeMs: Int64 = 5 * 60_000
    public var breakerThreshold = 5
    public var breakerProbeInitialMs: Int64 = 1_000
    public var breakerProbeMaxMs: Int64 = 30_000
    public var maxRetries = 3
    public var retryBaseMs: Int64 = 500
    public var retryMaxMs: Int64 = 8_000
    public var backupIdleMs: Int64 = 5_000
    public var keepAliveIntervalMs: Int64 = 20_000  // avant autopoweroff (30 s) et displayoff (15 s)
}

public extension SchedulerConfig {
    static let standard = SchedulerConfig()
}

/// Concurrence adaptative d'UNE classe de charge : montée +1, plateau, recul ÷2.
/// Type valeur sans verrou : muté uniquement depuis l'acteur du scheduler.
public struct ConcurrencyController: Sendable {
    private let cfg: SchedulerConfig
    private let max: Int
    private let window: Int
    private let now: @Sendable () -> Int64

    public private(set) var limit: Int
    public private(set) var baselineMs: Double?
    public private(set) var plateauLimit: Int?
    public private(set) var errors = 0
    public private(set) var successes = 0
    private var plateauAt: Int64 = 0
    private var lastBackoffAt = Int64.min / 2
    private var samples: [Sample] = []
    private var throughputAt: [Int: Double] = [:]
    private var p50At: [Int: Double] = [:]
    private var recent: [Double] = []

    private struct Sample: Sendable { let start: Int64, end: Int64, latency: Double, bytes: Int64 }

    public init(_ cfg: SchedulerConfig, max: Int, window: Int, now: @escaping @Sendable () -> Int64,
                initialLimit: Int = 1, baselineMs: Double? = nil) {
        self.cfg = cfg; self.max = max; self.window = window; self.now = now
        self.limit = Swift.min(Swift.max(initialLimit, 1), max)
        self.baselineMs = baselineMs
    }

    /// Concurrence stable à mémoriser pour la prochaine connexion.
    public var stableLimit: Int { plateauLimit ?? limit }

    public mutating func onSuccess(startMs: Int64, endMs: Int64, bytes: Int64) {
        successes += 1
        let lat = Double(endMs - startMs)
        recent.append(lat); if recent.count > 50 { recent.removeFirst() }
        samples.append(Sample(start: startMs, end: endMs, latency: lat, bytes: bytes))
        guard samples.count >= window else { return }

        let sorted = samples.map(\.latency).sorted()
        let p50 = Self.pct(sorted, 0.5), p95 = Self.pct(sorted, 0.95)
        let base = Swift.min(baselineMs ?? p50, p50)
        baselineMs = base
        let span = Double(Swift.max(samples.last!.end - samples.map(\.start).min()!, 1))
        let totalBytes = samples.reduce(Int64(0)) { $0 + $1.bytes }
        let thr = totalBytes > 0 ? Double(totalBytes) * 1000 / span : Double(samples.count) * 1000 / span
        samples.removeAll()

        if p95 > Swift.max(base * cfg.highLatencyFactor, cfg.highLatencyFloorMs) { backoff(); return }
        throughputAt[limit] = thr; p50At[limit] = p50

        if limit > 1, let prevThr = throughputAt[limit - 1] {
            let gain = (thr - prevThr) / prevThr
            let slower = p50 > (p50At[limit - 1] ?? 0)
            if gain < cfg.minThroughputGain && slower {
                setLimit(limit - 1); plateauLimit = limit; plateauAt = now(); return
            }
        }
        let plateauExpired = plateauLimit == nil || now() - plateauAt >= cfg.plateauReprobeMs
        if p50 < base * cfg.lowLatencyFactor, now() - lastBackoffAt >= cfg.stabilityMs, limit < max, plateauExpired {
            if plateauLimit != nil { plateauLimit = nil; throughputAt.removeAll(); p50At.removeAll() }
            setLimit(limit + 1)
        }
    }

    /// Timeout, 503, connexion refusée ou coupée.
    public mutating func onOverload() { errors += 1; backoff() }

    /// Override manuel (débogage) ou reprise prudente après le disjoncteur.
    public mutating func force(_ l: Int) { setLimit(l); plateauLimit = nil }

    public func recentP50() -> Double { Self.pct(recent.sorted(), 0.5) }
    public func recentP95() -> Double { Self.pct(recent.sorted(), 0.95) }

    private mutating func backoff() {
        setLimit(Swift.max(1, limit / 2)); lastBackoffAt = now()
        throughputAt.removeAll(); p50At.removeAll(); plateauLimit = nil
    }

    private mutating func setLimit(_ l: Int) { limit = Swift.min(Swift.max(l, 1), max); samples.removeAll() }

    static func pct(_ sorted: [Double], _ p: Double) -> Double {
        sorted.isEmpty ? 0 : sorted[Int(Double(sorted.count - 1) * p)]
    }
}
