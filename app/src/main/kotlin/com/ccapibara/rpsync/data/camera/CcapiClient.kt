package com.ccapibara.rpsync.data.camera

import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.net.CameraHttpException
import com.ccapibara.rpsync.scheduler.CameraRequestScheduler
import com.ccapibara.rpsync.scheduler.FailureKind
import com.ccapibara.rpsync.scheduler.LoadClass
import com.ccapibara.rpsync.scheduler.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class NotConnectedException : IOException("boîtier non connecté")
class UnsupportedVariantException(what: String) : IOException("non supporté par le boîtier : $what")

data class CameraEndpoint(val client: OkHttpClient, val base: HttpUrl)

data class Capabilities(val paths: Set<String>, val contentsRoots: List<String>, val pollingPath: String?, val model: String?)
data class DirListing(val subdirs: List<String>, val files: List<String>, val count: Int?)
data class FileInfo(val size: Long?, val captureDate: String?, val raw: String)
data class DownloadResult(val written: Long, val contentLength: Long?, val resumed: Boolean)

enum class Variant { THUMBNAIL, DISPLAY }

/** Classement des erreurs pour le scheduler. */
fun classifyCameraError(t: Throwable): FailureKind = when (t) {
    is NotConnectedException, is UnsupportedVariantException -> FailureKind.CLIENT
    is CameraHttpException -> when {
        t.code == 503 || t.message?.contains("busy", true) == true -> FailureKind.OVERLOAD
        t.code in 400..499 -> FailureKind.CLIENT
        else -> FailureKind.OVERLOAD
    }
    is IOException -> FailureKind.OVERLOAD   // timeouts, connexion refusée/coupée
    else -> FailureKind.OTHER
}

/** Accès CCAPI : chaque requête passe par la file unique du scheduler. */
/**
 * Codes qui signifient « requête non comprise par ce boîtier » (paramètre refusé : 400 vérifié sur RP pour
 * ?kind=display d'un MP4). Un 404 = fichier absent (carte changée) : propre au fichier, il ne doit PAS
 * désactiver la variante pour tout un format. 405/501 : hypothèse (méthode / fonction non implémentée).
 */
internal fun unsupportedCode(code: Int) = code == 400 || code == 405 || code == 501

class CcapiClient(
    private val scheduler: CameraRequestScheduler,
    private val endpoint: () -> CameraEndpoint?,
) {
    private val unsupported = ConcurrentHashMap.newKeySet<String>()

    private fun ep() = endpoint() ?: throw NotConnectedException()
    private fun url(e: CameraEndpoint, path: String) = (e.base.toString().trimEnd('/') + path).toHttpUrl()

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onResponse(call: Call, response: Response) { cont.resume(response) { _, _, _ -> response.close() } }
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
        })
    }

    private suspend fun getBytes(path: String): ByteArray {
        val e = ep()
        val r = e.client.newCall(Request.Builder().url(url(e, path)).build()).await()
        return r.use {
            if (!it.isSuccessful) throw CameraHttpException(it.code, it.body.string().take(200))
            withContext(Dispatchers.IO) { it.body.bytes() }
        }
    }

    private suspend fun json(path: String, priority: Priority): JsonElement {
        val b = scheduler.run(priority, LoadClass.SMALL, { it.size.toLong() }) { getBytes(path) }
        return Json.parseToJsonElement(b.decodeToString())
    }

    /** GET /ccapi sans passer par la file : sonde du disjoncteur et test de connexion. */
    suspend fun ping(): Boolean = runCatching {
        val e = endpoint() ?: return false
        e.client.newCall(Request.Builder().url(url(e, CcapiHypotheses.ROOT)).build()).await().use { it.isSuccessful }
    }.getOrDefault(false)

    suspend fun discover(): Capabilities {
        val root = json(CcapiHypotheses.ROOT, Priority.FULLSCREEN)
        val paths = CcapiJson.paths(root)
        val contents = paths.filter { it.trimEnd('/').endsWith("/contents") }
        val polling = paths.lastOrNull { it.contains("event/polling", true) }
        val model = paths.firstOrNull { it.contains("deviceinformation", true) }?.let { p ->
            runCatching { CcapiJson.findString(json(p, Priority.FULLSCREEN), CcapiHypotheses.MODEL_KEY) }.getOrNull()
        }
        AppLog.i("Ccapi", "découverte : ${paths.size} endpoints, contents=$contents, polling=$polling, modèle=$model")
        return Capabilities(paths, contents, polling, model)
    }

    suspend fun count(dir: String, priority: Priority = Priority.PREFETCH): Int? {
        if ("count" in unsupported) return null
        return try { CcapiJson.findLong(json(CcapiHypotheses.count(dir), priority), CcapiHypotheses.CONTENTS_COUNT_KEY)?.toInt() }
        catch (e: CameraHttpException) { if (unsupportedCode(e.code)) unsupported += "count"; null }
    }

    suspend fun listDir(dir: String, priority: Priority = Priority.PREFETCH): DirListing {
        val children = linkedSetOf<String>()
        children += CcapiJson.paths(json(dir, priority))
        var count: Int? = null
        if ("count" !in unsupported) {
            try {
                val el = json(CcapiHypotheses.count(dir), priority)
                count = CcapiJson.findLong(el, CcapiHypotheses.CONTENTS_COUNT_KEY)?.toInt()
                val pages = CcapiJson.findLong(el, CcapiHypotheses.PAGE_COUNT_KEY)?.toInt()
                if (pages != null && pages > 1) for (p in 1..pages) children += CcapiJson.paths(json(CcapiHypotheses.page(dir, p), priority))
            } catch (e: CameraHttpException) { if (unsupportedCode(e.code)) unsupported += "count" }
        }
        val files = children.filter { it != dir && CcapiJson.isMedia(it) }
        val subdirs = children.filter { it != dir && !CcapiJson.isMedia(it) && it.startsWith(dir.trimEnd('/') + "/") }
        return DirListing(subdirs, files, count)
    }

    suspend fun info(path: String, priority: Priority = Priority.PREFETCH): FileInfo? {
        if ("info" in unsupported) return null
        return try {
            val el = json(CcapiHypotheses.info(path), priority)
            FileInfo(CcapiJson.findLong(el, CcapiHypotheses.SIZE_KEY), CcapiJson.findString(el, CcapiHypotheses.DATE_KEY), el.toString())
        } catch (e: CameraHttpException) { if (unsupportedCode(e.code)) unsupported += "info"; null }
    }

    suspend fun variant(path: String, v: Variant, priority: Priority): ByteArray {
        val ext = path.substringAfterLast('.').uppercase()
        val key = "$ext/$v"
        if (key in unsupported) throw UnsupportedVariantException(key)
        val p = if (v == Variant.THUMBNAIL) CcapiHypotheses.thumbnail(path) else CcapiHypotheses.display(path)
        val cls = if (v == Variant.THUMBNAIL) LoadClass.SMALL else LoadClass.MEDIUM
        return try { scheduler.run(priority, cls, { it.size.toLong() }) { getBytes(p) } }
        catch (e: CameraHttpException) { if (unsupportedCode(e.code)) unsupported += key; throw e }
    }

    /** Premiers [n] octets de l'original (Range, vérifié sur RP : Accept-Ranges: bytes) : l'EXIF est en tête. */
    suspend fun head(path: String, n: Int, priority: Priority): ByteArray = scheduler.run(priority, LoadClass.SMALL, { it.size.toLong() }) {
        val e = ep()
        val r = e.client.newCall(Request.Builder().url(url(e, path)).header("Range", "bytes=0-${n - 1}").build()).await()
        r.use { resp ->
            if (!resp.isSuccessful) throw CameraHttpException(resp.code, resp.message)
            withContext(Dispatchers.IO) {   // si le Range est ignoré (200), on s'arrête quand même à n octets
                val src = resp.body.byteStream(); val buf = ByteArray(n); var k = 0
                while (k < n) { val m = src.read(buf, k, n - k); if (m < 0) break; k += m }
                buf.copyOf(k)
            }
        }
    }

    suspend fun displayOrFallback(path: String, priority: Priority): ByteArray =
        try { variant(path, Variant.DISPLAY, priority) }
        catch (_: UnsupportedVariantException) { variant(path, Variant.THUMBNAIL, priority) }
        catch (e: CameraHttpException) { variant(path, Variant.THUMBNAIL, priority) }

    /**
     * Télécharge l'original en streaming vers [out].
     * [resumeFrom] > 0 envoie un Range header ; le boîtier supporte Accept-Ranges: bytes.
     * Sur 206 : reprise honorée. Sur 200 avec Range envoyé : le serveur a ignoré le Range,
     * l'appelant doit repartir de zéro (resumed=false).
     */
    suspend fun download(path: String, out: OutputStream, priority: Priority, onProgress: (Long, Long?) -> Unit, resumeFrom: Long = 0): DownloadResult =
        scheduler.run(priority, LoadClass.LARGE, { it.written }) {
            val e = ep()
            val req = Request.Builder().url(url(e, path))
            if (resumeFrom > 0) req.header("Range", "bytes=$resumeFrom-")
            val r = e.client.newCall(req.build()).await()
            r.use { resp ->
                if (!resp.isSuccessful && resp.code != 206) throw CameraHttpException(resp.code, resp.message)
                val resumed = resp.code == 206
                val total = resp.body.contentLength().takeIf { it >= 0 }
                withContext(Dispatchers.IO) {
                    val src = resp.body.byteStream(); val buf = ByteArray(256 * 1024); var n = 0L; var last = 0L
                    try {
                        while (true) {
                            coroutineContext.ensureActive()
                            val k = src.read(buf); if (k < 0) break
                            out.write(buf, 0, k); n += k
                            if (n - last > 512 * 1024) { onProgress(n, total); last = n }
                        }
                    } catch (io: InterruptedIOException) { throw io }
                    onProgress(n, total); DownloadResult(n, total, resumed)
                }
            }
        }

    /**
     * Event polling : chemins de fichiers média présents dans la réponse.
     * Vérifié sur RP : réponse immédiate (~14 ms, pas de long poll), `{}` sans changement ;
     * `?timeout=immediately` → 400, donc jamais envoyé. Hors file : l'appelant espace les appels
     * (≥ 1 s), ce qui maintient aussi le boîtier éveillé (autopoweroff réglé à 30 s sur le boîtier testé).
     */
    suspend fun poll(pollingPath: String): Pair<List<String>, Boolean> {
        val b = getBytes(pollingPath)
        val el = runCatching { Json.parseToJsonElement(b.decodeToString()) }.getOrNull() ?: return emptyList<String>() to false
        val media = CcapiJson.paths(el).filter(CcapiJson::isMedia)
        val nonEmpty = el.toString().length > 2
        return media to nonEmpty
    }
}
