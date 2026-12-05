package com.ccapibara.rpsync.scheduler

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.TreeSet
import kotlin.random.Random

/** Priorités, de la plus haute à la plus basse. */
enum class Priority { FULLSCREEN, VISIBLE, PREFETCH, BACKUP }

/** Profils de charge mesurés séparément : JSON/vignettes, aperçus (display), originaux. */
enum class LoadClass { SMALL, MEDIUM, LARGE }

enum class FailureKind { OVERLOAD, CLIENT, OTHER }

enum class BreakerState { CLOSED, OPEN }

data class SchedulerStats(
    val queued: Map<Priority, Int> = emptyMap(),
    val inFlight: Map<LoadClass, Int> = emptyMap(),
    val limits: Map<LoadClass, Int> = emptyMap(),
    val effectiveSmallLimit: Int = 1,
    val p50Ms: Map<LoadClass, Double> = emptyMap(),
    val p95Ms: Map<LoadClass, Double> = emptyMap(),
    val baselineMs: Map<LoadClass, Double?> = emptyMap(),
    val plateau: Map<LoadClass, Int?> = emptyMap(),
    val breaker: BreakerState = BreakerState.CLOSED,
    val consecutiveFailures: Int = 0,
    val errorRate: Double = 0.0,
    val backupPaused: Boolean = false,
    val prefetchScreens: Int = 1,
)

/** Valeurs mémorisées par boîtier pour démarrer au bon niveau. */
data class CameraProfile(
    val smallLimit: Int, val smallBaselineMs: Double?, val largeLimit: Int, val largeBaselineMs: Double?,
    val mediumLimit: Int? = null, val mediumBaselineMs: Double? = null,
)

/**
 * File unique pour TOUTES les requêtes CCAPI.
 *  - priorités strictes (une requête plus prioritaire passe devant, sans préemption des requêtes en cours) ;
 *  - annulation : une coroutine annulée en attente quitte la file (vignette sortie de l'écran) ;
 *  - concurrence adaptative par classe ; un original en cours réduit la concurrence des petites requêtes ;
 *  - backup (BACKUP) en pause pendant l'activité utilisateur, reprise après backupIdleMs ;
 *  - retry avec backoff exponentiel + jitter sur les erreurs de surcharge ;
 *  - disjoncteur : N échecs consécutifs → tout est suspendu, sonde à intervalle croissant, reprise de la file.
 */
class CameraRequestScheduler(
    private val scope: CoroutineScope,
    @Volatile var config: SchedulerConfig = SchedulerConfig(),
    private val now: () -> Long = System::currentTimeMillis,
    private val classify: (Throwable) -> FailureKind = { FailureKind.OVERLOAD },
    private val random: Random = Random.Default,
    profile: CameraProfile? = null,
) {
    /** Sonde légère (GET /ccapi) utilisée par le disjoncteur. */
    @Volatile var healthCheck: suspend () -> Boolean = { true }

    private val lock = Any()
    private var seq = 0L
    private val queue = TreeSet<Ticket>(compareBy<Ticket>({ it.priority.ordinal }, { it.seq }))
    private val inFlight = LoadClass.entries.associateWith { 0 }.toMutableMap()
    private val ctl = mutableMapOf<LoadClass, ConcurrencyController>()
    private var breaker = BreakerState.CLOSED
    private var consecutiveFailures = 0
    private var probeJob: Job? = null
    private var pausedUntil = 0L
    private var holds = 0
    private var resumeJob: Job? = null

    private val _stats = MutableStateFlow(SchedulerStats())
    val stats: StateFlow<SchedulerStats> = _stats.asStateFlow()

    init { reset(profile) }

    private class Ticket(val priority: Priority, val cls: LoadClass, val seq: Long) {
        val permit = CompletableDeferred<Unit>()
    }

    fun reset(profile: CameraProfile?) = synchronized(lock) {
        ctl[LoadClass.SMALL] = ConcurrencyController(config, config.maxConcurrency, config.windowSize, now,
            profile?.smallLimit ?: config.initialSmallLimit, profile?.smallBaselineMs)
        ctl[LoadClass.MEDIUM] = ConcurrencyController(config, config.maxMediumConcurrency, config.mediumWindowSize, now,
            profile?.mediumLimit ?: 1, profile?.mediumBaselineMs)
        ctl[LoadClass.LARGE] = ConcurrencyController(config, config.maxLargeConcurrency, config.largeWindowSize, now,
            profile?.largeLimit ?: 1, profile?.largeBaselineMs)
        publish()
    }

    fun profile(): CameraProfile = synchronized(lock) {
        val s = ctl.getValue(LoadClass.SMALL); val m = ctl.getValue(LoadClass.MEDIUM); val l = ctl.getValue(LoadClass.LARGE)
        CameraProfile(s.stableLimit, s.baselineMs, l.stableLimit, l.baselineMs, m.stableLimit, m.baselineMs)
    }

    /** Exécute [block] quand la file le permet. Mesure la latence ; [bytes] donne le poids de la réponse. */
    suspend fun <T> run(priority: Priority, cls: LoadClass, bytes: (T) -> Long = { 0L }, block: suspend () -> T): T {
        var attempt = 0
        while (true) {
            acquire(priority, cls)
            val start = now()
            val result = try {
                block()
            } catch (e: CancellationException) {
                release(cls); throw e
            } catch (e: Throwable) {
                val kind = classify(e)
                release(cls, failure = kind)
                if (kind == FailureKind.OVERLOAD && attempt < config.maxRetries) {
                    attempt++; delay(backoffDelay(attempt)); continue
                }
                throw e
            }
            release(cls, success = Triple(start, now(), runCatching { bytes(result) }.getOrDefault(0L)))
            return result
        }
    }

    fun backoffDelay(attempt: Int): Long {
        val exp = (config.retryBaseMs shl (attempt - 1).coerceAtMost(16)).coerceAtMost(config.retryMaxMs)
        return exp / 2 + random.nextLong(exp / 2 + 1)   // « equal jitter »
    }

    private suspend fun acquire(priority: Priority, cls: LoadClass) {
        val t = synchronized(lock) { Ticket(priority, cls, seq++).also { queue.add(it); pumpLocked() } }
        try {
            t.permit.await()
        } catch (e: CancellationException) {
            synchronized(lock) {
                if (!queue.remove(t) && t.permit.isCompleted) { inFlight[cls] = inFlight.getValue(cls) - 1; pumpLocked() }
                publish()
            }
            throw e
        }
    }

    private fun release(cls: LoadClass, success: Triple<Long, Long, Long>? = null, failure: FailureKind? = null) {
        synchronized(lock) {
            inFlight[cls] = inFlight.getValue(cls) - 1
            if (success != null) {
                consecutiveFailures = 0
                ctl.getValue(cls).onSuccess(success.first, success.second, success.third)
            }
            if (failure == FailureKind.OVERLOAD) {
                ctl.getValue(cls).onOverload()
                // un original en échec indique aussi une saturation pour les petites requêtes
                if (cls == LoadClass.LARGE) { ctl.getValue(LoadClass.SMALL).onOverload(); ctl.getValue(LoadClass.MEDIUM).onOverload() }
                consecutiveFailures++
                if (consecutiveFailures >= config.breakerThreshold && breaker == BreakerState.CLOSED) openBreaker()
            }
            pumpLocked()
        }
    }

    private fun effectiveLimit(cls: LoadClass): Int = when (cls) {
        LoadClass.LARGE, LoadClass.MEDIUM -> ctl.getValue(cls).limit
        // Un gros téléchargement en cours compte dans la charge : il réduit la concurrence des vignettes.
        LoadClass.SMALL -> maxOf(1, ctl.getValue(LoadClass.SMALL).limit - inFlight.getValue(LoadClass.LARGE))
    }

    private fun backupPausedLocked() = holds > 0 || now() < pausedUntil

    private fun pumpLocked() {
        if (breaker == BreakerState.OPEN) { publish(); return }
        val paused = backupPausedLocked()
        val it = queue.iterator()
        while (it.hasNext()) {
            val t = it.next()
            if (t.priority == Priority.BACKUP && paused) continue
            if (inFlight.getValue(t.cls) >= effectiveLimit(t.cls)) continue
            it.remove(); inFlight[t.cls] = inFlight.getValue(t.cls) + 1; t.permit.complete(Unit)
        }
        publish()
    }

    // ---------------------------------------------------------------- backup pause

    /** Défilement / changement de page : met le backup en pause pendant backupIdleMs. */
    fun notifyUserActivity() = synchronized(lock) {
        pausedUntil = now() + config.backupIdleMs
        resumeJob?.cancel()
        resumeJob = scope.launch { delay(config.backupIdleMs); synchronized(lock) { pumpLocked() } }
        publish()
    }

    /** Plein écran ouvert : backup suspendu tant que le maintien n'est pas relâché. */
    fun holdBackup(): () -> Unit {
        synchronized(lock) { holds++; publish() }
        var released = false
        return { synchronized(lock) { if (!released) { released = true; holds--; notifyUserActivity() } } }
    }

    // ---------------------------------------------------------------- disjoncteur

    private fun openBreaker() {
        breaker = BreakerState.OPEN
        probeJob?.cancel()
        probeJob = scope.launch {
            var interval = config.breakerProbeInitialMs
            while (isActive) {
                delay(interval)
                val ok = runCatching { healthCheck() }.getOrDefault(false)
                if (ok) { synchronized(lock) { closeBreakerLocked() }; return@launch }
                interval = (interval * 2).coerceAtMost(config.breakerProbeMaxMs)
            }
        }
        publish()
    }

    private fun closeBreakerLocked() {
        breaker = BreakerState.CLOSED; consecutiveFailures = 0
        ctl.values.forEach { it.force(1) }   // reprise prudente
        pumpLocked()
    }

    /** Reconnexion détectée par ailleurs : fermer le disjoncteur. */
    fun onReconnected() = synchronized(lock) { probeJob?.cancel(); if (breaker == BreakerState.OPEN) closeBreakerLocked() }

    fun forceLimit(cls: LoadClass, limit: Int) = synchronized(lock) { ctl.getValue(cls).force(limit); pumpLocked() }

    /** Profondeur de préchargement (en écrans), qui suit la marge du boîtier. */
    private fun prefetchScreensLocked(): Int {
        val c = ctl.getValue(LoadClass.SMALL)
        if (breaker == BreakerState.OPEN) return 0
        val base = c.baselineMs ?: return config.prefetchMinScreens
        val p50 = c.recentP50()
        val fast = p50 > 0 && p50 < base * config.lowLatencyFactor
        val ratio = c.limit.toDouble() / config.maxConcurrency
        val screens = config.prefetchMinScreens + ((config.prefetchMaxScreens - config.prefetchMinScreens) * ratio).toInt() + (if (fast) 1 else 0)
        return screens.coerceIn(config.prefetchMinScreens, config.prefetchMaxScreens)
    }

    fun prefetchScreens() = synchronized(lock) { prefetchScreensLocked() }

    private fun publish() {
        val all = ctl.values
        val total = all.sumOf { it.successes + it.errors }
        _stats.value = SchedulerStats(
            queued = queue.groupingBy { it.priority }.eachCount(),
            inFlight = inFlight.toMap(),
            limits = ctl.mapValues { it.value.limit },
            effectiveSmallLimit = effectiveLimit(LoadClass.SMALL),
            p50Ms = ctl.mapValues { it.value.recentP50() },
            p95Ms = ctl.mapValues { it.value.recentP95() },
            baselineMs = ctl.mapValues { it.value.baselineMs },
            plateau = ctl.mapValues { it.value.plateauLimit },
            breaker = breaker,
            consecutiveFailures = consecutiveFailures,
            errorRate = if (total == 0L) 0.0 else all.sumOf { it.errors }.toDouble() / total,
            backupPaused = backupPausedLocked(),
            prefetchScreens = prefetchScreensLocked(),
        )
    }
}
