package com.ccapibara.rpsync.scheduler

/**
 * Réglages du scheduler. Les seuils de latence sont RELATIFS à la latence de référence
 * (baseline = meilleure p50 observée), mesurée en direct sur le boîtier.
 * Plafonds calibrés sur EOS RP, firmware 1.6.0 (docs/ccapi-benchmarks-probe.md, sonde Android, 24 requêtes
 * par palier, un seul passage : ordres de grandeur, pas des valeurs statistiquement établies) :
 *  - vignettes : débit max à 5, p95 ×8 et effondrement du débit à 8 → plafond 5, départ à 2 ;
 *  - aperçus (display ~250 Ko) : meilleur débit à 2, p50 ×5 au-delà de 5 → plafond 2 ;
 *  - originaux : 503 dès 2 requêtes simultanées → 1 strict.
 * Les multiplicateurs de latence restent provisoires.
 */
data class SchedulerConfig(
    val maxConcurrency: Int = 5,
    val initialSmallLimit: Int = 2,
    val maxMediumConcurrency: Int = 2,
    val maxLargeConcurrency: Int = 1,
    val windowSize: Int = 20,
    val mediumWindowSize: Int = 8,
    val largeWindowSize: Int = 4,
    val lowLatencyFactor: Double = 1.5,     // p50 < baseline × f → on peut monter
    val highLatencyFactor: Double = 3.0,    // p95 > max(baseline × f, plancher) → recul
    // Plancher absolu : sur ~30 ms de base, la gigue Wi-Fi seule dépasse ×4 (p95 188 ms observé à 4 sans erreur).
    val highLatencyFloorMs: Double = 250.0,
    val minThroughputGain: Double = 0.10,   // gain marginal minimal pour justifier un palier
    val stabilityMs: Long = 10_000,         // délai après un recul avant de remonter
    val plateauReprobeMs: Long = 5 * 60_000,
    val breakerThreshold: Int = 5,
    val breakerProbeInitialMs: Long = 1_000,
    val breakerProbeMaxMs: Long = 30_000,
    val maxRetries: Int = 3,
    val retryBaseMs: Long = 500,
    val retryMaxMs: Long = 8_000,
    val backupIdleMs: Long = 5_000,
    val keepAliveIntervalMs: Long = 20_000, // ping avant autopoweroff (30s) / displayoff (15s)
    val prefetchMinScreens: Int = 1,
    val prefetchMaxScreens: Int = 4,
)

/**
 * Contrôle de concurrence pour UNE classe de charge (petites requêtes ou originaux).
 * Montée +1, plateau (retour au palier précédent), recul ÷2 — cf. cahier des charges.
 * Pur (horloge injectée), non thread-safe : appelé sous le verrou du scheduler.
 */
class ConcurrencyController(
    private val cfg: SchedulerConfig,
    private val max: Int,
    private val window: Int,
    private val now: () -> Long,
    initialLimit: Int = 1,
    baselineMs: Double? = null,
) {
    var limit = initialLimit.coerceIn(1, max); private set
    var baselineMs: Double? = baselineMs; private set
    var plateauLimit: Int? = null; private set
    private var plateauAt = 0L
    private var lastBackoffAt = Long.MIN_VALUE / 2
    private val samples = ArrayDeque<Sample>()
    private val throughputAt = mutableMapOf<Int, Double>()
    private val p50At = mutableMapOf<Int, Double>()
    private val recent = ArrayDeque<Double>()   // latences récentes, toutes concurrences (stats)
    var errors = 0L; private set
    var successes = 0L; private set

    private data class Sample(val start: Long, val end: Long, val latency: Double, val bytes: Long)

    /** Concurrence stable à mémoriser pour la prochaine connexion. */
    val stableLimit get() = plateauLimit ?: limit

    fun onSuccess(startMs: Long, endMs: Long, bytes: Long) {
        successes++
        val lat = (endMs - startMs).toDouble()
        recent.addLast(lat); if (recent.size > 50) recent.removeFirst()
        samples.addLast(Sample(startMs, endMs, lat, bytes))
        if (samples.size < window) return

        val sorted = samples.map { it.latency }.sorted()
        val p50 = pct(sorted, .5); val p95 = pct(sorted, .95)
        baselineMs = minOf(baselineMs ?: p50, p50)
        val base = baselineMs!!
        val span = (samples.last().end - samples.minOf { it.start }).coerceAtLeast(1)
        val totalBytes = samples.sumOf { it.bytes }
        val thr = if (totalBytes > 0) totalBytes * 1000.0 / span else samples.size * 1000.0 / span
        samples.clear()

        if (p95 > maxOf(base * cfg.highLatencyFactor, cfg.highLatencyFloorMs)) { backoff(); return }
        throughputAt[limit] = thr; p50At[limit] = p50

        val prevThr = throughputAt[limit - 1]
        if (limit > 1 && prevThr != null && (thr - prevThr) / prevThr < cfg.minThroughputGain &&
            p50 > (p50At[limit - 1] ?: 0.0)) {
            setLimit(limit - 1); plateauLimit = limit; plateauAt = now(); return
        }
        val plateauExpired = plateauLimit == null || now() - plateauAt >= cfg.plateauReprobeMs
        if (p50 < base * cfg.lowLatencyFactor && now() - lastBackoffAt >= cfg.stabilityMs && limit < max && plateauExpired) {
            if (plateauLimit != null) { plateauLimit = null; throughputAt.clear(); p50At.clear() }
            setLimit(limit + 1)
        }
    }

    /** Timeout, 503, erreur de connexion, « device busy ». */
    fun onOverload() { errors++; backoff() }

    private fun backoff() {
        setLimit(maxOf(1, limit / 2)); lastBackoffAt = now()
        throughputAt.clear(); p50At.clear(); plateauLimit = null
    }

    private fun setLimit(l: Int) { limit = l.coerceIn(1, max); samples.clear() }

    fun recentP50() = pct(recent.sorted(), .5)
    fun recentP95() = pct(recent.sorted(), .95)

    /** Override manuel (écran de debug). */
    fun force(limit: Int) { setLimit(limit); plateauLimit = null }

    companion object {
        fun pct(sorted: List<Double>, p: Double) = if (sorted.isEmpty()) 0.0 else sorted[((sorted.size - 1) * p).toInt()]
    }
}
