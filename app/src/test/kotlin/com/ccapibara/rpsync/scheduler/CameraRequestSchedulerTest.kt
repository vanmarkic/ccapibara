package com.ccapibara.rpsync.scheduler

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class CameraRequestSchedulerTest {

    private fun TestScope.scheduler(cfg: SchedulerConfig = SchedulerConfig(initialSmallLimit = 1, highLatencyFloorMs = 0.0), profile: CameraProfile? = null) =
        CameraRequestScheduler(backgroundScope, cfg, { testScheduler.currentTime },
            classify = { if (it is IOException) FailureKind.OVERLOAD else FailureKind.CLIENT },
            random = Random(1), profile = profile)

    @Test fun priorities_are_respected() = runTest {
        val s = scheduler()               // concurrence 1
        val gate = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        launch { s.run(Priority.VISIBLE, LoadClass.SMALL) { gate.await(); order += "first" } }
        runCurrent()
        launch { s.run(Priority.BACKUP, LoadClass.SMALL) { order += "backup" } }
        launch { s.run(Priority.PREFETCH, LoadClass.SMALL) { order += "prefetch" } }
        launch { s.run(Priority.VISIBLE, LoadClass.SMALL) { order += "visible" } }
        launch { s.run(Priority.FULLSCREEN, LoadClass.SMALL) { order += "fullscreen" } }
        runCurrent(); gate.complete(Unit); advanceUntilIdle()
        assertEquals(listOf("first", "fullscreen", "visible", "prefetch", "backup"), order)
    }

    @Test fun cancelled_waiting_request_leaves_queue() = runTest {
        val s = scheduler()
        val gate = CompletableDeferred<Unit>()
        var ran = false
        launch { s.run(Priority.VISIBLE, LoadClass.SMALL) { gate.await() } }
        runCurrent()
        val offscreen = launch { s.run(Priority.VISIBLE, LoadClass.SMALL) { ran = true } }
        runCurrent()
        assertEquals(1, s.stats.value.queued[Priority.VISIBLE])
        offscreen.cancel(); runCurrent()
        assertEquals(null, s.stats.value.queued[Priority.VISIBLE])
        gate.complete(Unit); advanceUntilIdle()
        assertTrue(!ran)
        assertEquals(0, s.stats.value.inFlight[LoadClass.SMALL])
    }

    @Test fun backup_pauses_on_user_activity_then_resumes() = runTest {
        val s = scheduler(SchedulerConfig(initialSmallLimit = 1, highLatencyFloorMs = 0.0, backupIdleMs = 3000))
        s.notifyUserActivity()
        var done = false
        launch { s.run(Priority.BACKUP, LoadClass.LARGE) { done = true } }
        advanceTimeBy(2000); runCurrent()
        assertTrue("en pause", !done)
        assertTrue(s.stats.value.backupPaused)
        advanceTimeBy(1500); runCurrent()
        assertTrue("reprise après inactivité", done)
    }

    @Test fun hold_blocks_backup_but_not_fullscreen() = runTest {
        val s = scheduler(SchedulerConfig(initialSmallLimit = 1, highLatencyFloorMs = 0.0, backupIdleMs = 1000))
        val release = s.holdBackup()
        var backup = false; var full = false
        launch { s.run(Priority.BACKUP, LoadClass.LARGE) { backup = true } }
        launch { s.run(Priority.FULLSCREEN, LoadClass.SMALL) { full = true } }
        advanceTimeBy(60_000); runCurrent()
        assertTrue(full); assertTrue(!backup)
        release(); advanceTimeBy(1001); runCurrent()
        assertTrue(backup)
    }

    @Test fun ramps_up_while_fast_then_halves_on_overload() = runTest {
        val cfg = SchedulerConfig(initialSmallLimit = 1, highLatencyFloorMs = 0.0, windowSize = 4, stabilityMs = 0, maxConcurrency = 6, maxRetries = 0)
        val s = scheduler(cfg)
        // latence constante (pas de saturation) et débit qui croît avec la concurrence
        suspend fun batch(n: Int) = (1..n).map { async { s.run(Priority.VISIBLE, LoadClass.SMALL, { 1000L }) { delay(100) } } }.forEach { it.await() }
        repeat(6) { batch(24) }
        val reached = s.stats.value.limits.getValue(LoadClass.SMALL)
        assertTrue("monte au-delà de 1 (atteint $reached)", reached >= 3)
        runCatching { s.run(Priority.VISIBLE, LoadClass.SMALL) { throw IOException("503") } }
        assertEquals(maxOf(1, reached / 2), s.stats.value.limits.getValue(LoadClass.SMALL))
    }

    @Test fun plateau_when_throughput_stops_growing() = runTest {
        val cfg = SchedulerConfig(initialSmallLimit = 1, highLatencyFloorMs = 0.0, windowSize = 6, stabilityMs = 0, maxConcurrency = 6, lowLatencyFactor = 100.0, highLatencyFactor = 1000.0, maxRetries = 0)
        val s = scheduler(cfg)
        // Boîtier simulé : capacité de 2 requêtes ; au-delà, les requêtes se partagent le temps.
        var active = 0
        suspend fun req() = s.run(Priority.VISIBLE, LoadClass.SMALL, { 1000L }) {
            active++; delay(100L * maxOf(1, active - 1)); active--
        }
        repeat(20) { (1..12).map { async { req() } }.forEach { it.await() } }
        val st = s.stats.value
        assertTrue("plafonne sous le max (limite=${st.limits[LoadClass.SMALL]}, plateau=${st.plateau[LoadClass.SMALL]})",
            st.limits.getValue(LoadClass.SMALL) < 6)
    }

    @Test fun large_download_reduces_small_concurrency() = runTest {
        val s = scheduler(profile = CameraProfile(smallLimit = 4, smallBaselineMs = 50.0, largeLimit = 1, largeBaselineMs = 1000.0))
        val gate = CompletableDeferred<Unit>()
        launch { s.run(Priority.BACKUP, LoadClass.LARGE) { gate.await() } }
        runCurrent()
        assertEquals(3, s.stats.value.effectiveSmallLimit)
        gate.complete(Unit); runCurrent()
        assertEquals(4, s.stats.value.effectiveSmallLimit)
    }

    @Test fun retries_with_backoff_then_succeeds() = runTest {
        val s = scheduler(SchedulerConfig(initialSmallLimit = 1, highLatencyFloorMs = 0.0, maxRetries = 3, breakerThreshold = 10))
        var calls = 0
        val r = s.run(Priority.VISIBLE, LoadClass.SMALL) { calls++; if (calls < 3) throw IOException("timeout"); "ok" }
        assertEquals("ok", r); assertEquals(3, calls)
        assertTrue(testScheduler.currentTime > 0)
    }

    @Test fun client_errors_are_not_retried() = runTest {
        val s = scheduler()
        var calls = 0
        val r = runCatching { s.run(Priority.VISIBLE, LoadClass.SMALL) { calls++; throw IllegalStateException("404") } }
        assertTrue(r.isFailure); assertEquals(1, calls)
    }

    @Test fun breaker_opens_suspends_then_closes_and_resumes_queue() = runTest {
        val s = scheduler(SchedulerConfig(initialSmallLimit = 1, highLatencyFloorMs = 0.0, breakerThreshold = 3, maxRetries = 0, breakerProbeInitialMs = 1000))
        var healthy = false
        s.healthCheck = { healthy }
        repeat(3) { runCatching { s.run(Priority.VISIBLE, LoadClass.SMALL) { throw IOException("conn") } } }
        assertEquals(BreakerState.OPEN, s.stats.value.breaker)
        var done = false
        launch { s.run(Priority.VISIBLE, LoadClass.SMALL) { done = true } }
        advanceTimeBy(10_000); runCurrent()
        assertTrue("suspendu tant que le boîtier ne répond pas", !done)
        healthy = true
        advanceTimeBy(20_000); runCurrent()
        assertEquals(BreakerState.CLOSED, s.stats.value.breaker)
        assertTrue("la file reprend", done)
    }

    @Test fun profile_is_remembered() = runTest {
        val s = scheduler(profile = CameraProfile(3, 42.0, 2, 900.0))
        val p = s.profile()
        assertEquals(3, p.smallLimit); assertEquals(42.0, p.smallBaselineMs!!, 0.0)
    }

    /** Plafonds mesurés sur EOS RP : originaux 1 (503 à 2), aperçus 2, vignettes 5, sans débordement. */
    @Test fun calibrated_caps_hold_under_load() = runTest {
        val s = scheduler(SchedulerConfig(), CameraProfile(smallLimit = 99, smallBaselineMs = 30.0, largeLimit = 99, largeBaselineMs = 1000.0, mediumLimit = 99))
        val gate = CompletableDeferred<Unit>()
        val peak = mutableMapOf<LoadClass, Int>(); val cur = mutableMapOf<LoadClass, Int>()
        for (cls in LoadClass.entries.reversed()) repeat(10) {   // original lancé en premier
            launch { s.run(Priority.VISIBLE, cls) {
                cur[cls] = (cur[cls] ?: 0) + 1; peak[cls] = maxOf(peak[cls] ?: 0, cur[cls]!!)
                gate.await(); cur[cls] = cur[cls]!! - 1
            } }
        }
        runCurrent()
        assertEquals(1, peak[LoadClass.LARGE]); assertEquals(2, peak[LoadClass.MEDIUM])
        assertEquals(4, peak[LoadClass.SMALL])   // 5 − 1 original en cours
        gate.complete(Unit); advanceUntilIdle()
    }

    @Test fun fresh_camera_starts_thumbnails_at_two() = runTest {
        val st = scheduler(SchedulerConfig()).stats.value
        assertEquals(2, st.limits[LoadClass.SMALL]); assertEquals(1, st.limits[LoadClass.MEDIUM]); assertEquals(1, st.limits[LoadClass.LARGE])
    }
}
