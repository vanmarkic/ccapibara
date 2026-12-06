package com.ccapibara.rpsync.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.backup.PhotoDownloader
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.data.media.JpegSource
import com.ccapibara.rpsync.data.media.LocalMediaStore
import com.ccapibara.rpsync.data.media.PreviewResolver
import com.ccapibara.rpsync.domain.MediaKind
import com.ccapibara.rpsync.domain.MediaTypes
import com.ccapibara.rpsync.domain.SharePreset
import com.ccapibara.rpsync.scheduler.Priority
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

data class ShareItem(val uri: Uri, val mime: String)
data class ShareProgress(val done: Int, val total: Int, val current: String, val bytes: Long = 0, val bytesTotal: Long? = null)
data class Prepared(val items: List<ShareItem>, val skipped: List<String>)

@Singleton
class ShareRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: PhotoDao,
    private val downloader: PhotoDownloader,
    private val previews: PreviewResolver,
    private val local: LocalMediaStore,
    private val settings: com.ccapibara.rpsync.data.settings.SettingsRepository,
    private val wand: com.ccapibara.rpsync.data.media.Wand,
) {
    private val derivedDir get() = File(context.cacheDir, "share/derived").apply { mkdirs() }

    /**
     * Prépare tous les fichiers AVANT d'ouvrir le sélecteur. Annulable (annulation de la coroutine).
     * Original : copie TEMPORAIRE depuis l'appareil (effacée après 1 h / au lancement). Presets : JPEG redimensionné, temporaire aussi.
     */
    suspend fun prepare(uids: List<String>, preset: SharePreset, stripGps: Boolean, progress: (ShareProgress) -> Unit): Prepared {
        val photos = dao.getAll(uids).sortedBy { uids.indexOf(it.uid) }
        val items = mutableListOf<ShareItem>(); val skipped = mutableListOf<String>()
        if (preset != SharePreset.Original) derivedDir.listFiles()?.forEach { it.delete() }
        photos.forEachIndexed { i, p0 ->
            coroutineContext.ensureActive()
            progress(ShareProgress(i, photos.size, p0.name))
            val edit = p0.shareEditId?.takeIf { it > 0 }?.let { dao.edit(it) }
            // version par défaut (shareEditId null) : avec la signature du photographe + l'écart de la photo ; -1 = original brut
            val sig = com.ccapibara.rpsync.domain.signature.SignatureCodec.decode(settings.current().signatureJson) ?: com.ccapibara.rpsync.domain.signature.Signature()
            val tone = sig.takeIf { it.enabled && p0.shareEditId == null && MediaTypes.kind(p0.ext) == MediaKind.JPEG }
                ?.apply(com.ccapibara.rpsync.domain.signature.Offset(p0.adjEv, p0.adjContrast))
            if (tone != null && preset == SharePreset.Original) {
                val f = wand.renderOriginal(p0, tone, suffix = "")
                items += ShareItem(FileProvider.getUriForFile(context, "${context.packageName}.files", f), "image/jpeg")
                return@forEachIndexed
            }
            if (edit != null) {   // version retouchée choisie pour le partage (sur kDrive seulement)
                val t = downloader.temporaryEdit(edit)
                if (preset == SharePreset.Original) items += ShareItem(t.uri, "image/jpeg")
                else {
                    val out = File(derivedDir, edit.remotePath.substringAfterLast('/').substringBeforeLast('.') + "_${preset.label.filter { it.isLetterOrDigit() }}.jpg")
                    withContext(Dispatchers.Default) { ImageProcessor.process({ t.file!!.inputStream() }, preset, stripGps, out) }
                    items += ShareItem(FileProvider.getUriForFile(context, "${context.packageName}.files", out), "image/jpeg")
                }
                return@forEachIndexed
            }
            if (preset == SharePreset.Original || MediaTypes.kind(p0.ext) == MediaKind.VIDEO) {
                val t = downloader.temporary(p0, Priority.PREFETCH) { b, tot -> progress(ShareProgress(i, photos.size, p0.name, b, tot)) }
                items += ShareItem(t.uri, MediaTypes.mime(p0.ext))
            } else {
                val src = sourceFor(p0) { b, t -> progress(ShareProgress(i, photos.size, p0.name, b, t)) }
                if (src == null) { skipped += p0.name; return@forEachIndexed }
                val out = File(derivedDir, p0.name.substringBeforeLast('.') + "_${preset.label.filter { it.isLetterOrDigit() }}.jpg")
                withContext(Dispatchers.Default) {
                    ImageProcessor.process({ open(src) }, preset, stripGps, out, tone)
                }
                items += ShareItem(FileProvider.getUriForFile(context, "${context.packageName}.files", out), "image/jpeg")
            }
        }
        progress(ShareProgress(photos.size, photos.size, ""))
        if (preset == SharePreset.Original) dao.markShared(photos.map { it.uid }, System.currentTimeMillis())
        return Prepared(items, skipped)
    }

    /** JPEG source pour un preset : JPG → original (téléchargé si besoin) ; CR3 → jumeau / embarqué / display. */
    private suspend fun sourceFor(p: PhotoEntity, onProgress: (Long, Long?) -> Unit): JpegSource? = when (MediaTypes.kind(p.ext)) {
        MediaKind.JPEG -> {
            val l = runCatching { downloader.temporary(p, Priority.PREFETCH, onProgress) }.getOrNull()
            l?.let { it.file?.let { f -> JpegSource.FileSrc(f, "original (temporaire)") } ?: JpegSource.UriSrc(it.uri, "original") }
                ?: previews.best(p, allowNetwork = true, Priority.PREFETCH)
        }
        MediaKind.RAW -> {
            val twin = previews.twin(p)
            val t = twin?.let { runCatching { downloader.temporary(it, Priority.PREFETCH, onProgress) }.getOrNull() }
            t?.let { it.file?.let { f -> JpegSource.FileSrc(f, "JPG jumeau (temporaire)") } ?: JpegSource.UriSrc(it.uri, "JPG jumeau") }
                ?: previews.best(p, allowNetwork = true, Priority.PREFETCH)
        }
        else -> null
    }

    private fun open(src: JpegSource) = when (src) {
        is JpegSource.FileSrc -> src.file.inputStream()
        is JpegSource.UriSrc -> local.open(src.uri) ?: error("lecture impossible")
        is JpegSource.BytesSrc -> src.bytes.inputStream()
    }

    companion object {
        /** ACTION_SEND(_MULTIPLE), type global cohérent, ClipData + permission de lecture. */
        fun intent(items: List<ShareItem>): Intent {
            val type = MediaTypes.globalType(items.map { it.mime })
            val i = if (items.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, items[0].uri)
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(items.map { it.uri }))
            i.type = type
            // CR3 : MIME image/x-canon-cr3, repli application/octet-stream pour les apps qui ne le connaissent pas
            val mimes = items.map { it.mime }.distinct().let { if (MediaTypes.CR3_MIME in it) it + "application/octet-stream" else it }
            val clip = ClipData("photos", mimes.toTypedArray(), ClipData.Item(items[0].uri))
            items.drop(1).forEach { clip.addItem(ClipData.Item(it.uri)) }
            i.clipData = clip
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            AppLog.i("Share", "${items.size} fichiers, type=$type")
            return Intent.createChooser(i, "Partager ${items.size} fichier(s)").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
