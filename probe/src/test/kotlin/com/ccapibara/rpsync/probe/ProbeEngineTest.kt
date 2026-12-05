package com.ccapibara.rpsync.probe

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * Teste la MÉCANIQUE de la sonde (découverte, parcours, pagination, arrêt sur 503, masquage).
 * Les formes JSON ci-dessous sont INVENTÉES : elles ne décrivent pas le vrai boîtier.
 */
class ProbeEngineTest {
    private val server = MockWebServer()
    private val inflight = AtomicInteger()
    private val c = "/ccapi/ver110/contents"
    private val files = (1..250).flatMap { i -> listOf("JPG", "CR3").map { "$c/sd/100CANON/IMG_%04d.$it".format(i) } }

    private fun json(s: String) = MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(s).build()

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = inflight.incrementAndGet()
                try {
                    val u = request.url; val p = u.encodedPath
                    if (n > 3 && u.queryParameter("kind") == "thumbnail") { Thread.sleep(20); return MockResponse.Builder().code(503).build() }
                    return when {
                        p == "/ccapi" -> json("""{"ver100":[{"path":"/ccapi/ver100/deviceinformation","get":true},{"path":"/ccapi/ver100/event/polling"}],"ver110":[{"path":"$c"}]}""")
                        p.endsWith("deviceinformation") -> json("""{"productname":"Mock","firmwareversion":"1.6.0","serialnumber":"123"}""")
                        p.endsWith("event/polling") -> json("{}")
                        p == c -> json("""{"path":["$c/sd"]}""")
                        p == "$c/sd" -> json("""{"path":["$c/sd/100CANON"]}""")
                        p == "$c/sd/100CANON" -> if (u.queryParameter("kind") == "number") json("""{"contentsnumber":500,"pagenumber":5}""")
                            else { val pg = u.queryParameter("page")?.toInt() ?: 1
                                json(Json.encodeToString(mapOf("path" to files.subList((pg - 1) * 100, pg * 100)))) }
                        p in files -> {
                            if (u.queryParameter("kind") == "info") json("""{"filesize":1000}""")
                            else { Thread.sleep(5); MockResponse.Builder().code(200).body(Buffer().write(ByteArray(if (u.queryParameter("kind") == null) 100_000 else 2_000))).build() }
                        }
                        else -> MockResponse.Builder().code(404).build()
                    }
                } finally { inflight.decrementAndGet() }
            }
        }
        server.start()
    }
    @After fun tearDown() { server.close() }

    @Test fun fullRunMechanics() = runBlocking {
        val dir: File = Files.createTempDirectory("probe").toFile()
        val logs = mutableListOf<String>()
        val e = ProbeEngine(OkHttpClient(), server.url("/"), dir,
            ProbeEngine.Config(maxConcurrency = 6, requestsPerStep = 12, pauseBetweenStepsMs = 0, recoveryTimeoutS = 5)) { logs += it }
        e.runAll()
        val report = e.writeReport().readText()

        assertEquals(500, e.files.size)                                   // pagination suivie
        assertEquals("Mock", e.model)
        val thumbRamp = e.ramps.filter { it.label == "thumbnail" }
        assertTrue("arrêt à la 1re erreur", thumbRamp.last().err > 0 && thumbRamp.dropLast(1).all { it.err == 0 })
        assertTrue(e.recoveries.any { it.first == "thumbnail" })
        assertTrue(e.ramps.any { it.label == "original" })
        assertTrue(File(dir, "ccapi-samples/json/ccapi_ver100_deviceinformation.json").readText().contains("<redacted>"))
        assertTrue(report.contains("## Montée en charge"))
        assertTrue(server.requestCount > 0)
        assertTrue(generateSequence { server.takeRequest(0, java.util.concurrent.TimeUnit.SECONDS) }.all { it.method == "GET" })
    }
}
