package com.ccapibara.rpsync.data

import com.ccapibara.rpsync.data.camera.CameraEndpoint
import com.ccapibara.rpsync.data.camera.CcapiClient
import com.ccapibara.rpsync.data.camera.CcapiHypotheses
import com.ccapibara.rpsync.data.camera.CcapiJson
import com.ccapibara.rpsync.data.camera.DownloadResult
import com.ccapibara.rpsync.data.camera.Variant
import com.ccapibara.rpsync.data.camera.classifyCameraError
import com.ccapibara.rpsync.scheduler.BreakerState
import com.ccapibara.rpsync.scheduler.CameraRequestScheduler
import com.ccapibara.rpsync.scheduler.LoadClass
import com.ccapibara.rpsync.scheduler.Priority
import com.ccapibara.rpsync.scheduler.SchedulerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Faux serveur CCAPI avec latence et erreurs injectées.
 * ATTENTION : les formes JSON ici ne servent qu'à exercer la mécanique (file, disjoncteur, coupures) ;
 * le parseur est générique et ne suppose aucun schéma. Le test « realSamples » rejoue
 * docs/ccapi-samples/ quand ils existeront (ignoré sinon).
 */
class CcapiClientTest {
    private val server = MockWebServer()
    private val mode = AtomicInteger(0) // 0 normal, 1 : 503 partout, 2 : coupure pendant le corps
    private lateinit var scope: CoroutineScope

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.url.encodedPath
                when (mode.get()) {
                    1 -> return MockResponse.Builder().code(503).body("{\"message\":\"Device busy\"}").build()
                }
                return when {
                    p.contains("GONE") -> MockResponse.Builder().code(404).body("{\"message\":\"Not found\"}").build()
                    p == "/ccapi" -> MockResponse.Builder().code(200).body("{\"x\":[{\"path\":\"/ccapi/verX/contents\"}]}").build()
                    p.endsWith(".JPG") && request.url.queryParameter("kind") == "thumbnail" ->
                        MockResponse.Builder().code(200).body(Buffer().write(ByteArray(8000))).headersDelay(30, TimeUnit.MILLISECONDS).build()
                    p.endsWith(".JPG") && mode.get() == 2 ->
                        MockResponse.Builder().code(200).body(Buffer().write(ByteArray(2_000_000))).onResponseBody(SocketEffect.ShutdownConnection).build()
                    p.endsWith(".JPG") -> {
                        val full = ByteArray(500_000) { (it % 256).toByte() }
                        val range = request.headers["Range"]
                        if (range != null && range.startsWith("bytes=")) {
                            val start = range.removePrefix("bytes=").removeSuffix("-").toLongOrNull()
                            if (start != null && start in 1 until full.size) {
                                val partial = full.copyOfRange(start.toInt(), full.size)
                                MockResponse.Builder().code(206)
                                    .setHeader("Content-Range", "bytes $start-${full.size - 1}/${full.size}")
                                    .body(Buffer().write(partial)).build()
                            } else MockResponse.Builder().code(200).body(Buffer().write(full)).build()
                        } else MockResponse.Builder().code(200).body(Buffer().write(full)).build()
                    }
                    p.endsWith(".MP4") && request.url.queryParameter("kind") == "thumbnail" ->
                        MockResponse.Builder().code(200).body(Buffer().write(ByteArray(4000))).build()
                    p.endsWith(".MP4") && request.url.queryParameter("kind") == "display" ->
                        MockResponse.Builder().code(400).body("{\"message\":\"Not supported\"}").build()
                    p.endsWith(".MP4") -> MockResponse.Builder().code(200).body(Buffer().write(ByteArray(12_000_000))).build()
                    p.endsWith(".MISSING") -> MockResponse.Builder().code(404).build()
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
    @After fun tearDown() { scope.cancel(); server.close() }

    private fun client(cfg: SchedulerConfig = SchedulerConfig()): Pair<CcapiClient, CameraRequestScheduler> {
        val sch = CameraRequestScheduler(scope, cfg, classify = ::classifyCameraError)
        val ep = CameraEndpoint(OkHttpClient(), server.url("/"))
        val c = CcapiClient(sch) { ep }
        sch.healthCheck = { c.ping() }
        return c to sch
    }

    /** Le transport Wi-Fi traduit le chemin normalisé en chemin CCAPI sous la racine découverte. */
    @Test fun wifi_transport_maps_norm_path_to_ccapi() = runBlocking {
        val (c, _) = client()
        val t = com.ccapibara.rpsync.data.camera.WifiTransport(c) { "/ccapi/verX/contents" }
        assertEquals("/ccapi/verX/contents/sd/100CANON/IMG_1.JPG", t.address("sd/100CANON/IMG_1.JPG"))
        assertEquals(8000, t.thumbnail("sd/100CANON/IMG_1.JPG", Priority.VISIBLE).size)
        val noRoot = com.ccapibara.rpsync.data.camera.WifiTransport(c) { null }
        assertTrue(runCatching { noRoot.address("sd/x.JPG") }.exceptionOrNull() is com.ccapibara.rpsync.data.camera.NotConnectedException)
    }

    /** Un fichier absent (404) ne doit pas désactiver les vignettes de tout le format. */
    @Test fun missing_file_does_not_disable_format() = runBlocking {
        val (c, _) = client()
        assertTrue(runCatching { c.variant("/sd/GONE.JPG", Variant.THUMBNAIL, Priority.VISIBLE) }.isFailure)
        assertEquals(8000, c.variant("/sd/IMG_1.JPG", Variant.THUMBNAIL, Priority.VISIBLE).size)
    }

    @Test fun discovery_reads_paths_generically() = runBlocking {
        val caps = client().first.discover()
        assertEquals(listOf("/ccapi/verX/contents"), caps.contentsRoots)
    }

    @Test fun download_streams_and_reports_size() = runBlocking {
        val out = ByteArrayOutputStream()
        val r = client().first.download("/sd/IMG_1.JPG", out, Priority.BACKUP, onProgress = { _, _ -> })
        assertEquals(500_000L, r.written); assertEquals(500_000L, r.contentLength); assertEquals(false, r.resumed)
        assertEquals(500_000, out.size())
    }

    @Test fun download_resume_returns_partial_content() = runBlocking {
        val out = ByteArrayOutputStream()
        val r = client().first.download("/sd/IMG_1.JPG", out, Priority.BACKUP, onProgress = { _, _ -> }, resumeFrom = 100_000)
        assertTrue("206 → resumed=true", r.resumed)
        assertEquals(400_000L, r.written)
        assertEquals(400_000, out.size())
    }

    @Test fun download_resume_ignored_detected() = runBlocking {
        // resumeFrom=0 is treated as no Range header → server returns 200
        val out = ByteArrayOutputStream()
        val r = client().first.download("/sd/IMG_1.JPG", out, Priority.BACKUP, onProgress = { _, _ -> }, resumeFrom = 0)
        assertFalse("no Range sent → resumed=false", r.resumed)
        assertEquals(500_000L, r.written)
    }

    @Test fun wifi_cut_during_download_fails_cleanly() = runBlocking {
        mode.set(2)
        val (c, sch) = client(SchedulerConfig(maxRetries = 0))
        val r = runCatching { c.download("/sd/IMG_1.JPG", ByteArrayOutputStream(), Priority.BACKUP, onProgress = { _, _ -> }) }
        assertTrue(r.isFailure)
        assertEquals(0, sch.stats.value.inFlight[LoadClass.LARGE])
    }

    @Test fun removed_card_404_is_not_retried() = runBlocking {
        val (c, _) = client()
        val before = server.requestCount
        assertTrue(runCatching { c.variant("/sd/IMG_1.MISSING", Variant.THUMBNAIL, Priority.VISIBLE) }.isFailure)
        assertEquals(1, server.requestCount - before)
    }

    @Test fun busy_camera_opens_breaker_queue_waits_then_resumes() = runBlocking {
        val (c, sch) = client(SchedulerConfig(maxRetries = 1, retryBaseMs = 10, breakerThreshold = 3, breakerProbeInitialMs = 50))
        mode.set(1)
        val pending = (1..3).map { i -> scope.async { runCatching { c.variant("/sd/IMG_$i.JPG", Variant.THUMBNAIL, Priority.VISIBLE).size } } }
        withTimeout(5_000) { while (sch.stats.value.breaker != BreakerState.OPEN) delay(10) }
        delay(300)
        assertEquals("disjoncteur ouvert tant que le boîtier est saturé", BreakerState.OPEN, sch.stats.value.breaker)
        mode.set(0)
        val results = withTimeout(10_000) { pending.awaitAll() }
        assertEquals(BreakerState.CLOSED, sch.stats.value.breaker)
        assertTrue("au moins une requête en attente a repris et abouti", results.any { it.getOrNull() == 8000 })
    }

    @Test fun offscreen_thumbnail_cancel_removes_from_queue() = runBlocking {
        val (c, sch) = client()                     // concurrence 1 au départ
        val jobs = (1..10).map { i -> scope.launch { runCatching { c.variant("/sd/IMG_$i.JPG", Variant.THUMBNAIL, Priority.VISIBLE) } } }
        delay(10)
        jobs.drop(1).forEach { it.cancel() }        // l'utilisateur a fait défiler
        jobs.forEach { it.join() }
        // 2 vignettes peuvent partir d'emblée (démarrage calibré à 2) + 1 au plus avant l'annulation : jamais les 10
        assertTrue("au plus 3 requêtes réellement envoyées, pas 10 (envoyées : ${server.requestCount})", server.requestCount <= 3)
        assertEquals(0, sch.stats.value.inFlight[LoadClass.SMALL])
    }

    @Test fun slow_camera_many_thumbnails_complete() = runBlocking {
        val (c, sch) = client(SchedulerConfig(windowSize = 5, stabilityMs = 0))
        (1..60).map { i -> async { c.variant("/sd/IMG_$i.JPG", Variant.THUMBNAIL, Priority.VISIBLE).size } }.awaitAll()
            .forEach { assertEquals(8000, it) }
        assertTrue(sch.stats.value.limits.getValue(LoadClass.SMALL) >= 1)
    }

    @Test fun displayOrFallback_returns_thumbnail_for_mp4() = runBlocking {
        val (c, _) = client()
        val b = c.displayOrFallback("/sd/MVI_1.MP4", Priority.VISIBLE)
        assertEquals("MP4 display 400 → fallback to thumbnail", 4000, b.size)
    }

    @Test fun displayOrFallback_returns_display_for_jpg() = runBlocking {
        val (c, _) = client()
        val b = c.displayOrFallback("/sd/IMG_1.JPG", Priority.VISIBLE)
        assertEquals("JPG display should return full display", 500_000, b.size)
    }

    @Test fun realSamples_are_parseable() {
        val dir = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/ccapi-samples/json") }.firstOrNull { it.isDirectory }
        assumeTrue("docs/ccapi-samples/json absent", dir != null && dir.listFiles()!!.isNotEmpty())

        val root = File(dir, "ccapi.json")
        assumeTrue(root.isFile)
        val paths = CcapiJson.paths(Json.parseToJsonElement(root.readText()))
        assertTrue("GET /ccapi réel doit annoncer des chemins", paths.isNotEmpty())

        val info = File(dir, "file-info.json")
        if (info.isFile) {
            val el = Json.parseToJsonElement(info.readText())
            assertNotNull("filesize doit être extractible", CcapiJson.findLong(el, CcapiHypotheses.SIZE_KEY))
            assertNotNull("lastmodifieddate doit être extractible", CcapiJson.findString(el, CcapiHypotheses.DATE_KEY))
        }

        val num = File(dir, "contents-kind-number.json")
        if (num.isFile) {
            val el = Json.parseToJsonElement(num.readText())
            assertNotNull("contentsnumber doit être extractible", CcapiJson.findLong(el, CcapiHypotheses.CONTENTS_COUNT_KEY))
            assertNotNull("pagenumber doit être extractible", CcapiJson.findLong(el, CcapiHypotheses.PAGE_COUNT_KEY))
        }

        val devInfo = File(dir, "deviceinformation.json")
        if (devInfo.isFile) {
            val el = Json.parseToJsonElement(devInfo.readText())
            val model = CcapiJson.findString(el, CcapiHypotheses.MODEL_KEY)
            assertNotNull("productname doit être extractible", model)
        }
    }
}
