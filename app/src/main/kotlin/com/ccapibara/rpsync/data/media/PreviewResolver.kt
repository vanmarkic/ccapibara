package com.ccapibara.rpsync.data.media

import android.net.Uri
import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.core.Diagnostics
import com.ccapibara.rpsync.data.camera.CameraConnection
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.domain.MediaKind
import com.ccapibara.rpsync.domain.MediaTypes
import com.ccapibara.rpsync.domain.PhotoKey
import com.ccapibara.rpsync.scheduler.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Une source JPEG décodable par Android : octets en mémoire, fichier (vignette, temporaire) ou URI (copie d'avant 0.4). */
sealed interface JpegSource {
    data class FileSrc(val file: File, val origin: String) : JpegSource
    data class UriSrc(val uri: Uri, val origin: String) : JpegSource
    class BytesSrc(val bytes: ByteArray, val origin: String) : JpegSource
    val label: String get() = when (this) { is FileSrc -> origin; is UriSrc -> origin; is BytesSrc -> origin }
}

/**
 * Meilleur JPEG disponible pour l'affichage plein écran et le partage redimensionné.
 * JPG : original local > aperçu display (cache, puis boîtier).
 * CR3 (Android ne le décode pas) : 1. JPG jumeau ; 2. JPEG embarqué du CR3 local ; 3. display CCAPI.
 * L'original n'est JAMAIS téléchargé pour un simple aperçu, et aucun aperçu n'est écrit sur le téléphone :
 * ils restent en MÉMOIRE (les ~24 derniers), seules les vignettes ont un cache disque.
 */
@Singleton
class PreviewResolver @Inject constructor(
    private val dao: PhotoDao,
    private val cache: ThumbCache,
    private val local: LocalMediaStore,
    private val source: com.ccapibara.rpsync.data.camera.CameraSource,
    private val diag: Diagnostics,
    private val dav: com.ccapibara.rpsync.data.backup.WebDavService,
) {
    suspend fun twin(p: PhotoEntity): PhotoEntity? = dao.byDir(p.dir).firstOrNull {
        it.uid != p.uid && PhotoKey.baseName(it.cardPath).equals(PhotoKey.baseName(p.cardPath), true) &&
            MediaTypes.kind(it.ext) == MediaKind.JPEG && (p.captureDate == null || it.captureDate == null || it.captureDate == p.captureDate)
    }

    private fun localUri(p: PhotoEntity) = p.localUri?.takeIf { p.localDeletedAt == null }?.let(Uri::parse)?.takeIf { local.size(it) != null }

    /** [allowNetwork] : autoriser une requête au boîtier (display). */
    suspend fun best(p: PhotoEntity, allowNetwork: Boolean, priority: Priority = Priority.FULLSCREEN): JpegSource? = withContext(Dispatchers.IO) {
        when (MediaTypes.kind(p.ext)) {
            MediaKind.JPEG -> localUri(p)?.let { JpegSource.UriSrc(it, "original local") } ?: display(p, allowNetwork, priority)
                ?: if (allowNetwork) fromKdrive(p) else null
            MediaKind.RAW -> {
                val tw = twin(p)
                tw?.let { localUri(it) }?.let { return@withContext JpegSource.UriSrc(it, "JPG jumeau") }
                embedded(p)?.let { return@withContext it }
                tw?.let { display(it, false, priority) }
                    ?: display(p, allowNetwork, priority)
                    ?: tw?.let { display(it, allowNetwork, priority) }
                    ?: tw?.takeIf { allowNetwork }?.let { fromKdrive(it) }   // CR3 trop lourd : on prend le JPG jumeau sur kDrive
            }
            MediaKind.VIDEO, MediaKind.OTHER ->
                if (cache.has(p.uid, ThumbCache.Kind.THUMB)) JpegSource.FileSrc(cache.file(p.uid, ThumbCache.Kind.THUMB), "vignette") else null
        }
    }

    private val memory = android.util.LruCache<String, ByteArray>(24)

    private suspend fun display(p: PhotoEntity, allowNetwork: Boolean, priority: Priority): JpegSource? {
        memory.get(p.uid)?.let { return JpegSource.BytesSrc(it, "aperçu de l'appareil") }
        if (!allowNetwork || !source.isConnected || !p.onCard) return null
        return runCatching {
            val t = source.active() ?: throw com.ccapibara.rpsync.data.camera.NotConnectedException()
            // aperçu de l'appareil : son propre EXIF seulement (il peut être déjà droit) ; USB = vignette → sens de l'original
            val raw = t.preview(p.cardPath, priority)
            val b = withContext(Dispatchers.Default) { Orient.fix(raw, if (t.label == "USB") p.orientation else 0) }
            memory.put(p.uid, b)
            diag.record("preview.${t.label}.${p.ext}", "OK (${b.size / 1024} Ko)")
            JpegSource.BytesSrc(b, if (t.label == "USB") "vignette agrandie (USB)" else "aperçu de l'appareil")
        }.onFailure { diag.record("preview.${p.ext}", "échec : ${it.message?.take(80)}") }.getOrNull()
    }

    /**
     * Appareil injoignable : l'original sauvegardé sur kDrive est lu en WebDAV, réduit à ~2048 px en MÉMOIRE
     * (≈ 300 Ko gardés, l'original de ~3 Mo est relâché aussitôt). Rien sur disque.
     */
    /** Aperçu d'une version retouchée (kDrive, réduit en mémoire). */
    suspend fun edit(e: com.ccapibara.rpsync.data.db.EditEntity): JpegSource? = withContext(Dispatchers.IO) {
        memory.get("v:" + e.id)?.let { return@withContext JpegSource.BytesSrc(it, "version retouchée") }
        runCatching {
            dav.open().use { it.client.get(e.remotePath.trim('/').split('/')) }?.let { Downscale.jpeg(it) }
                ?.also { memory.put("v:" + e.id, it) }?.let { JpegSource.BytesSrc(it, "version retouchée") }
        }.getOrNull()
    }

    private suspend fun fromKdrive(p: PhotoEntity): JpegSource? {
        memory.get("d:" + p.uid)?.let { return JpegSource.BytesSrc(it, "aperçu depuis kDrive") }
        val path = p.remotePath?.trim('/')?.split('/') ?: return null
        return runCatching {
            dav.open().use { sess -> sess.client.get(path) }?.let { Downscale.jpeg(it) }?.let { small ->
                memory.put("d:" + p.uid, small); diag.record("preview.kdrive", "OK (${small.size / 1024} Ko)")
                JpegSource.BytesSrc(small, "aperçu depuis kDrive")
            }
        }.onFailure { diag.record("preview.kdrive", "échec : ${it.message?.take(80)}") }.getOrNull()
    }

    private fun embedded(p: PhotoEntity): JpegSource? {
        memory.get("e:" + p.uid)?.let { return JpegSource.BytesSrc(it, "JPEG embarqué du CR3") }
        val uri = localUri(p) ?: return null   // seulement pour une copie d'avant la 0.4
        return runCatching {
            local.pfd(uri)?.use { pfd ->
                java.io.FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                    val src = Cr3Preview.ChannelSource(ch)
                    val slice = Cr3Preview.find(src)
                    val bytes = slice?.let { src.read(it.offset, it.length.toInt()) }
                    diag.record("cr3.embedded", slice?.let { "${it.quality} (${it.length / 1024} Ko)" } ?: "aucun JPEG trouvé")
                    bytes?.let { memory.put("e:" + p.uid, it); JpegSource.BytesSrc(it, "JPEG embarqué du CR3 (${slice.quality})") }
                }
            }
        }.onFailure { AppLog.w("Preview", "extraction CR3 ${p.name}", it) }.getOrNull()
    }
}
