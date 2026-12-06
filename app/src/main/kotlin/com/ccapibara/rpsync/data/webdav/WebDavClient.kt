package com.ccapibara.rpsync.data.webdav

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import java.io.IOException
import java.io.InputStream

class WebDavException(val code: Int, val reason: String) : IOException("WebDAV $code : $reason") {
    /** Erreur qui ne se résoudra pas seule : inutile de réessayer. */
    val fatal get() = code == 401 || code == 403 || code == 507
}

data class DavStat(val size: Long?, val isDir: Boolean)

/**
 * Client WebDAV minimal pour kDrive.
 * PUT : Content-Length exact, jamais de transfert chunked (kDrive refuse les tailles inconnues),
 * streaming depuis le fichier, If-None-Match: * pour ne jamais écraser.
 */
class WebDavClient(private val http: OkHttpClient, baseUrl: String, user: String, password: String) {
    private val base: HttpUrl = baseUrl.trimEnd('/').toHttpUrl()
    private val auth = Credentials.basic(user, password)

    fun url(segments: List<String>): HttpUrl = base.newBuilder().apply { segments.filter { it.isNotEmpty() }.forEach { addPathSegment(it) } }.build()
    private fun dirUrl(segments: List<String>) = url(segments).newBuilder().addPathSegment("").build()

    private val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:getcontentlength/><d:resourcetype/></d:prop></d:propfind>"""

    suspend fun propfind(segments: List<String>): DavStat? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url(segments)).header("Authorization", auth).header("Depth", "0")
            .method("PROPFIND", PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType())).build()
        http.newCall(req).execute().use { r ->
            when (r.code) {
                207, 200 -> parseStat(r.body.string())
                404 -> null
                else -> throw error(r.code)
            }
        }
    }

    suspend fun mkcol(segments: List<String>) = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(dirUrl(segments)).header("Authorization", auth).method("MKCOL", null).build()
        http.newCall(req).execute().use { r ->
            // 405 : la collection existe déjà
            if (r.code !in listOf(201, 200, 204, 405)) throw error(r.code)
        }
    }

    /** Crée chaque niveau manquant (MKCOL est non récursif). */
    suspend fun ensureDirs(segments: List<String>) {
        for (i in 1..segments.size) {
            val s = segments.subList(0, i)
            val st = propfind(s)
            if (st == null) mkcol(s) else if (!st.isDir) throw WebDavException(409, "${s.joinToString("/")} existe et n'est pas un dossier")
        }
    }

    /** Retourne true si créé, false si la cible existe déjà (412 : rien n'a été écrasé). */
    suspend fun put(segments: List<String>, size: Long, mime: String, open: () -> InputStream, onProgress: (Long) -> Unit = {}): Boolean =
        withContext(Dispatchers.IO) {
            val body = object : RequestBody() {
                override fun contentType(): MediaType = mime.toMediaType()
                override fun contentLength() = size
                override fun isOneShot() = true
                override fun writeTo(sink: BufferedSink) {
                    open().source().use { src ->
                        var total = 0L
                        while (true) {
                            val n = src.read(sink.buffer, 256 * 1024); if (n < 0) break
                            total += n; sink.emitCompleteSegments(); onProgress(total)
                        }
                        if (total != size) throw IOException("fichier local modifié : $total ≠ $size o")
                    }
                }
            }
            val req = Request.Builder().url(url(segments)).header("Authorization", auth).header("If-None-Match", "*").put(body).build()
            http.newCall(req).execute().use { r ->
                when (r.code) {
                    201, 204, 200 -> true
                    412 -> false
                    else -> throw error(r.code)
                }
            }
        }

    data class Fetched(val bytes: ByteArray, val etag: String?)

    /** Lit un petit fichier avec son ETag (null si absent). */
    suspend fun getWithEtag(segments: List<String>): Fetched? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url(segments)).header("Authorization", auth).get().build()
        http.newCall(req).execute().use { r ->
            when (r.code) { 200 -> Fetched(r.body.bytes(), r.header("ETag")); 404 -> null; else -> throw error(r.code) }
        }
    }

    /** ETag courant (HEAD), null si absent ou non fourni par le serveur. */
    suspend fun etag(segments: List<String>): String? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url(segments)).header("Authorization", auth).head().build()
        http.newCall(req).execute().use { r -> if (r.code == 200) r.header("ETag") else null }
    }

    /**
     * PUT conditionnel d'un petit fichier : [ifMatch] = ETag attendu (modification), sinon création seule
     * (If-None-Match: *). Renvoie false sur 412 : le fichier a changé entre-temps (ou existe déjà).
     */
    suspend fun putConditional(segments: List<String>, bytes: ByteArray, mime: String, ifMatch: String?): Boolean = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(url(segments)).header("Authorization", auth).put(bytes.toRequestBody(mime.toMediaType()))
        if (ifMatch != null) b.header("If-Match", ifMatch) else b.header("If-None-Match", "*")
        http.newCall(b.build()).execute().use { r ->
            when (r.code) { 200, 201, 204 -> true; 412 -> false; else -> throw error(r.code) }
        }
    }

    /** Lit un fichier distant en mémoire (null si absent) ; refuse au-delà de [maxBytes]. */
    suspend fun get(segments: List<String>, maxBytes: Long = 64L shl 20): ByteArray? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url(segments)).header("Authorization", auth).get().build()
        http.newCall(req).execute().use { r ->
            when (r.code) {
                200 -> { val n = r.body.contentLength(); if (n > maxBytes) throw IOException("fichier trop gros pour un aperçu : $n o"); r.body.bytes() }
                404 -> null
                else -> throw error(r.code)
            }
        }
    }

    /**
     * Upload sans jamais écraser, idempotent en reprise et entre clients (Android, macOS, réinstallation).
     * Un fichier déjà présent au chemin prévu avec la MÊME TAILLE est la même photo (même jour de prise de vue,
     * même nom, même taille, règle commune avec macOS) : il est adopté, sans PUT. Taille différente → suffixe _1, _2…
     * [previousPath] : chemin persisté lors d'une tentative précédente (informatif ; la règle de taille suffit).
     * [persist] est appelé avec le chemin retenu, avant tout PUT et aussi en cas d'adoption. Retourne le chemin final.
     */
    suspend fun uploadNoOverwrite(
        dir: List<String>, fileName: String, size: Long, mime: String, previousPath: String?,
        persist: suspend (String) -> Unit, open: () -> InputStream, onProgress: (Long) -> Unit = {},
    ): String {
        var attempt = 0
        while (true) {
            val name = com.ccapibara.rpsync.domain.RemotePathPlanner.candidate(fileName, attempt)
            val path = dir + name
            val full = com.ccapibara.rpsync.domain.RemotePathPlanner.join(path)
            val st = propfind(path)
            if (st != null) {
                if (st.size == size) { persist(full); return full }           // déjà là (reprise, autre client) : adopté
                attempt++; if (attempt > 50) throw IOException("trop de collisions pour $fileName"); continue
            }
            persist(full)
            if (put(path, size, mime, open, onProgress)) return full
            attempt++                                                          // 412 : apparu entre-temps
        }
    }

    private fun error(code: Int) = WebDavException(code, when (code) {
        401 -> "identifiants refusés : mot de passe d'application révoqué ou e-mail incorrect"
        403 -> "accès refusé (WebDAV réservé aux offres payantes ?)"
        404 -> "introuvable"
        409 -> "dossier parent manquant"
        411 -> "taille requise (Content-Length)"
        413 -> "fichier trop volumineux pour le serveur"
        423 -> "ressource verrouillée"
        507 -> "quota kDrive plein"
        in 500..599 -> "erreur serveur kDrive"
        else -> "erreur HTTP $code"
    })

    companion object {
        private val LEN = Regex("""<(?:[A-Za-z0-9]+:)?getcontentlength[^>]*>\s*(\d+)\s*<""")
        private val COLL = Regex("""<(?:[A-Za-z0-9]+:)?collection\s*/?>""")
        fun parseStat(xml: String) = DavStat(LEN.find(xml)?.groupValues?.get(1)?.toLong(), COLL.containsMatchIn(xml))
    }
}
