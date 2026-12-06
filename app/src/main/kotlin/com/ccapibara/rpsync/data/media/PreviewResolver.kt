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

/** Une source JPEG décodable par Android : fichier de cache ou URI MediaStore. */
sealed interface JpegSource {
    data class FileSrc(val file: File, val origin: String) : JpegSource
    data class UriSrc(val uri: Uri, val origin: String) : JpegSource
    val label: String get() = when (this) { is FileSrc -> origin; is UriSrc -> origin }
}

/**
 * Meilleur JPEG disponible pour l'affichage plein écran et le partage redimensionné.
 * JPG : original local > aperçu display (cache, puis boîtier).
 * CR3 (Android ne le décode pas) : 1. JPG jumeau ; 2. JPEG embarqué du CR3 local ; 3. display CCAPI.
 * L'original n'est JAMAIS téléchargé pour un simple aperçu.
 */
@Singleton
class PreviewResolver @Inject constructor(
    private val dao: PhotoDao,
    private val cache: ThumbCache,
    private val local: LocalMediaStore,
    private val source: com.ccapibara.rpsync.data.camera.CameraSource,
    private val diag: Diagnostics,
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
            MediaKind.RAW -> {
                val tw = twin(p)
                tw?.let { localUri(it) }?.let { return@withContext JpegSource.UriSrc(it, "JPG jumeau") }
                embedded(p)?.let { return@withContext it }
                tw?.let { display(it, false, priority) }
                    ?: display(p, allowNetwork, priority)
                    ?: tw?.let { display(it, allowNetwork, priority) }
            }
            MediaKind.VIDEO, MediaKind.OTHER ->
                if (cache.has(p.uid, ThumbCache.Kind.THUMB)) JpegSource.FileSrc(cache.file(p.uid, ThumbCache.Kind.THUMB), "vignette") else null
        }
    }

    private suspend fun display(p: PhotoEntity, allowNetwork: Boolean, priority: Priority): JpegSource? {
        if (cache.has(p.uid, ThumbCache.Kind.DISPLAY)) return JpegSource.FileSrc(cache.file(p.uid, ThumbCache.Kind.DISPLAY), "aperçu boîtier (cache)")
        if (!allowNetwork || !source.isConnected || !p.onCard) return null
        return runCatching {
            val b = (source.active() ?: throw com.ccapibara.rpsync.data.camera.NotConnectedException()).preview(p.cardPath, priority)
            val f = cache.put(p.uid, ThumbCache.Kind.DISPLAY, b); dao.markPreview(p.uid)
            diag.record("ccapi.display.${p.ext}", "OK (${b.size / 1024} Ko)")
            JpegSource.FileSrc(f, "aperçu boîtier")
        }.onFailure { diag.record("ccapi.display.${p.ext}", "échec : ${it.message?.take(80)}") }.getOrNull()
    }

    private fun embedded(p: PhotoEntity): JpegSource? {
        if (cache.has(p.uid, ThumbCache.Kind.EMBEDDED)) return JpegSource.FileSrc(cache.file(p.uid, ThumbCache.Kind.EMBEDDED), "JPEG embarqué du CR3")
        val uri = localUri(p) ?: return null
        return runCatching {
            local.pfd(uri)?.use { pfd ->
                java.io.FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                    val src = Cr3Preview.ChannelSource(ch)
                    val slice = Cr3Preview.find(src)
                    val bytes = slice?.let { src.read(it.offset, it.length.toInt()) }
                    diag.record("cr3.embedded", slice?.let { "${it.quality} (${it.length / 1024} Ko)" } ?: "aucun JPEG trouvé")
                    bytes?.let { JpegSource.FileSrc(cache.put(p.uid, ThumbCache.Kind.EMBEDDED, it), "JPEG embarqué du CR3 (${slice.quality})") }
                }
            }
        }.onFailure { AppLog.w("Preview", "extraction CR3 ${p.name}", it) }.getOrNull()
    }
}
