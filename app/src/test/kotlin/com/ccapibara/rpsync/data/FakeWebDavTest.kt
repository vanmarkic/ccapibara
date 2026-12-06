package com.ccapibara.rpsync.data

import com.ccapibara.rpsync.data.webdav.WebDavClient
import com.ccapibara.rpsync.data.webdav.WebDavException
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/**
 * Faux serveur WebDAV en mémoire : vérifie MKCOL / PUT / PROPFIND, l'absence de chunked,
 * le Content-Length exact, If-None-Match, et simule 401 / 507.
 */
class FakeWebDavTest {
    private val server = MockWebServer()
    private val files = ConcurrentHashMap<String, Long>()
    private val contents = ConcurrentHashMap<String, ByteArray>()
    private val etags = ConcurrentHashMap<String, String>()
    private var etagSeq = 0
    private val dirs = ConcurrentHashMap.newKeySet<String>().apply { add("/") }
    @Volatile private var forceCode: Int? = null
    val puts = mutableListOf<RecordedRequest>()

    private fun ms(code: Int, body: String = "") = MockResponse.Builder().code(code).body(body).build()

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                forceCode?.let { return ms(it) }
                val path = request.url.encodedPath.let { java.net.URLDecoder.decode(it, "UTF-8") }.trimEnd('/').ifEmpty { "/" }
                return when (request.method) {
                    "PROPFIND" -> when {
                        path in dirs -> ms(207, "<d:multistatus xmlns:d=\"DAV:\"><d:response><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response></d:multistatus>")
                        files.containsKey(path) -> ms(207, "<d:multistatus xmlns:d=\"DAV:\"><d:response><d:propstat><d:prop><d:getcontentlength>${files[path]}</d:getcontentlength><d:resourcetype/></d:prop></d:propstat></d:response></d:multistatus>")
                        else -> ms(404)
                    }
                    "MKCOL" -> {
                        val parent = path.substringBeforeLast('/').ifEmpty { "/" }
                        when { path in dirs -> ms(405); parent !in dirs -> ms(409); else -> { dirs += path; ms(201) } }
                    }
                    "PUT" -> {
                        synchronized(puts) { puts += request }
                        val parent = path.substringBeforeLast('/').ifEmpty { "/" }
                        when {
                            request.headers["Transfer-Encoding"] != null -> ms(411)
                            request.headers["Content-Length"] == null -> ms(411)
                            parent !in dirs -> ms(409)
                            files.containsKey(path) && request.headers["If-None-Match"] == "*" -> ms(412)
                            request.headers["If-Match"] != null && request.headers["If-Match"] != etags[path] -> ms(412)
                            else -> { files[path] = request.bodySize; request.body?.let { contents[path] = it.toByteArray() }
                                etags[path] = "\"v${++etagSeq}\""; ms(201) }
                        }
                    }
                    "GET" -> contents[path]?.let { MockResponse.Builder().code(200).setHeader("ETag", etags[path] ?: "").body(okio.Buffer().write(it)).build() } ?: ms(404)
                    "HEAD" -> if (contents.containsKey(path)) MockResponse.Builder().code(200).setHeader("ETag", etags[path] ?: "").build() else ms(404)
                    else -> ms(405)
                }
            }
        }
        server.start()
    }
    @After fun tearDown() { server.close() }

    private fun client() = WebDavClient(OkHttpClient(), server.url("/").toString(), "me@example.com", "app-password")
    private val dir = listOf("Photos", "EOS RP", "2026", "2026-11-01")

    @Test fun mkcol_put_propfind_with_exact_content_length_and_no_chunked() = runBlocking {
        val c = client(); c.ensureDirs(dir)
        val data = ByteArray(1_234_567) { it.toByte() }
        val full = c.uploadNoOverwrite(dir, "IMG_0001.CR3", data.size.toLong(), "image/x-canon-cr3", null, {}, { data.inputStream() })
        assertEquals("/Photos/EOS RP/2026/2026-11-01/IMG_0001.CR3", full)
        val put = puts.single()
        assertEquals("1234567", put.headers["Content-Length"])
        assertNull(put.headers["Transfer-Encoding"])
        assertEquals("*", put.headers["If-None-Match"])
        assertTrue(put.headers["Authorization"]!!.startsWith("Basic "))
        assertEquals(1_234_567L, c.propfind(dir + "IMG_0001.CR3")!!.size)
    }

    @Test fun never_overwrites_collision_gets_suffix() = runBlocking {
        val c = client(); c.ensureDirs(dir)
        files["/Photos/EOS RP/2026/2026-11-01/IMG_0001.JPG"] = 10   // une autre photo homonyme (compteur remis à zéro)
        val data = ByteArray(20)
        val full = c.uploadNoOverwrite(dir, "IMG_0001.JPG", 20, "image/jpeg", null, {}, { data.inputStream() })
        assertEquals("/Photos/EOS RP/2026/2026-11-01/IMG_0001_1.JPG", full)
        assertEquals(10L, files["/Photos/EOS RP/2026/2026-11-01/IMG_0001.JPG"])   // intact
    }

    /** Flux direct appareil → kDrive : Content-Length exact, aucun fichier local ; déjà présent → l'appareil n'est même pas lu. */
    @Test fun streams_camera_to_kdrive_and_checks_before_reading_camera() = runBlocking {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        val c = client(); c.ensureDirs(dir)
        val data = ByteArray(2_500_000) { it.toByte() }
        val cam = FakeTransport(data)
        val open = { com.ccapibara.rpsync.data.backup.CameraStream.open(scope, cam, "sd/100CANON/IMG_0009.JPG", com.ccapibara.rpsync.scheduler.Priority.BACKUP, data.size.toLong()) }
        val full = c.uploadNoOverwrite(dir, "IMG_0009.JPG", data.size.toLong(), "image/jpeg", null, {}, open)
        assertEquals(data.size.toLong(), files[full]); assertEquals(1, cam.reads)
        assertEquals(data.size.toString(), puts.last().headers["Content-Length"])
        puts.clear()
        val again = c.uploadNoOverwrite(dir, "IMG_0009.JPG", data.size.toLong(), "image/jpeg", null, {}, open)
        assertEquals(full, again); assertTrue(puts.isEmpty()); assertEquals("appareil non relu", 1, cam.reads)
    }

    /** Aperçu depuis kDrive quand l'appareil est éteint : lecture du fichier envoyé, null s'il n'existe pas. */
    @Test fun get_reads_back_uploaded_file() = runBlocking {
        val c = client(); c.ensureDirs(dir)
        val data = ByteArray(1234) { (it * 3).toByte() }
        val full = c.uploadNoOverwrite(dir, "IMG_0010.JPG", data.size.toLong(), "image/jpeg", null, {}, { data.inputStream() })
        org.junit.Assert.assertArrayEquals(data, c.get(full.trim('/').split('/')))
        assertNull(c.get(dir + "ABSENT.JPG"))
        assertTrue(runCatching { c.get(full.trim('/').split('/'), maxBytes = 100) }.isFailure)   // trop gros pour un aperçu
    }

    /** signature.json partagé avec le Mac : création, lecture, modification concurrente (412) puis réapplication. */
    @Test fun signature_file_round_trip_and_concurrent_write() = runBlocking {
        val c = client()
        val f = com.ccapibara.rpsync.data.backup.SignatureFile(c, "/Photos")
        assertNull(f.read())
        val s1 = com.ccapibara.rpsync.domain.signature.Signature(com.ccapibara.rpsync.domain.AutoTone.Params(ev = 0.2))
        val e1 = f.write(s1, null)
        assertEquals(s1, f.read()!!.signature); assertEquals(e1, f.read()!!.etag)
        // le Mac écrit entre-temps
        val mac = com.ccapibara.rpsync.domain.signature.Signature(com.ccapibara.rpsync.domain.AutoTone.Params(contrast = 0.4))
        c.putConditional(f.dir + "signature.json", com.ccapibara.rpsync.domain.signature.SignatureCodec.encode(mac).toByteArray(), "application/json", e1)
        // le téléphone écrit avec l'ancien ETag : 412, relecture, réapplication → sa modification (la plus récente) gagne
        val s2 = com.ccapibara.rpsync.domain.signature.Signature(com.ccapibara.rpsync.domain.AutoTone.Params(ev = -0.3))
        f.write(s2, e1)
        assertEquals(s2, f.read()!!.signature)
        // création concurrente : If-None-Match * refusé si le fichier existe déjà
        assertFalse(c.putConditional(f.dir + "signature.json", ByteArray(1), "application/json", null))
        // version future du format : lue comme inconnue, jamais devinée
        c.putConditional(f.dir + "signature.json", "{\"version\":2}".toByteArray(), "application/json", f.read()!!.etag)
        assertNull(f.read()!!.signature)
    }

    /** kDrive déjà alimenté par l'autre client (ou avant réinstallation) : même taille → adopté, aucun PUT. */
    @Test fun same_size_file_from_other_client_is_adopted_without_put() = runBlocking {
        val c = client(); c.ensureDirs(dir)
        files["/Photos/EOS RP/2026/2026-11-01/IMG_0003.JPG"] = 30
        puts.clear()
        var persisted: String? = null
        val full = c.uploadNoOverwrite(dir, "IMG_0003.JPG", 30, "image/jpeg", null, { persisted = it }, { ByteArray(30).inputStream() })
        assertEquals("/Photos/EOS RP/2026/2026-11-01/IMG_0003.JPG", full)
        assertEquals(full, persisted)                       // remotePath enregistré → vérification puis VERIFIED
        assertTrue("aucun PUT", puts.isEmpty())
        assertFalse(files.keys.any { it.contains("IMG_0003_1") })
    }

    @Test fun resume_after_crash_does_not_duplicate() = runBlocking {
        val c = client(); c.ensureDirs(dir)
        val data = ByteArray(50)
        var persisted: String? = null
        c.uploadNoOverwrite(dir, "IMG_0002.JPG", 50, "image/jpeg", null, { persisted = it }, { data.inputStream() })
        puts.clear()
        // le process a été tué après le PUT, avant la mise à jour de l'état : on relance
        val again = c.uploadNoOverwrite(dir, "IMG_0002.JPG", 50, "image/jpeg", persisted, {}, { data.inputStream() })
        assertEquals(persisted, again)
        assertTrue("aucun second PUT", puts.isEmpty())
        assertFalse(files.keys.any { it.contains("IMG_0002_1") })
    }

    @Test fun quota_full_507_is_fatal() = runBlocking {
        val c = client(); c.ensureDirs(dir); forceCode = 507
        val e = runCatching { c.uploadNoOverwrite(dir, "X.JPG", 1, "image/jpeg", null, {}, { ByteArray(1).inputStream() }) }.exceptionOrNull()
        assertTrue(e is WebDavException && e.code == 507 && e.fatal)
    }

    @Test fun revoked_password_401_is_fatal_with_readable_reason() = runBlocking {
        forceCode = 401
        val e = runCatching { client().propfind(listOf("Photos")) }.exceptionOrNull() as WebDavException
        assertTrue(e.fatal); assertTrue(e.reason.contains("mot de passe d'application"))
    }

    @Test fun local_file_changed_during_upload_is_detected() = runBlocking {
        val c = client(); c.ensureDirs(dir)
        val r = runCatching { c.uploadNoOverwrite(dir, "Y.JPG", 100, "image/jpeg", null, {}, { ByteArray(60).inputStream() }) }
        assertTrue(r.isFailure)
    }
}
