package com.ccapibara.rpsync.ui.viewer

import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ccapibara.rpsync.data.camera.CameraConnection
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.data.media.JpegSource
import com.ccapibara.rpsync.data.media.LocalMediaStore
import com.ccapibara.rpsync.data.media.PreviewResolver
import android.content.Intent
import com.ccapibara.rpsync.data.backup.PhotoDownloader
import com.ccapibara.rpsync.data.backup.downloaderTransitionRetry
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.domain.BackupMode
import com.ccapibara.rpsync.domain.SharePreset
import com.ccapibara.rpsync.scheduler.Priority
import com.ccapibara.rpsync.share.ShareRepository
import com.ccapibara.rpsync.ui.Words
import com.ccapibara.rpsync.ui.share.ShareController
import com.ccapibara.rpsync.work.WorkScheduling
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class ExifSummary(val lines: List<Pair<String, String>>)

@HiltViewModel
class ViewerViewModel @Inject constructor(
    @ApplicationContext private val app: Context,
    private val dao: PhotoDao,
    share: ShareRepository,
    private val downloader: PhotoDownloader,
    private val settings: SettingsRepository,
    private val source: com.ccapibara.rpsync.data.camera.CameraSource,
    private val selectionStore: com.ccapibara.rpsync.ui.SelectionStore,
    private val resolver: PreviewResolver,
    private val local: LocalMediaStore,
    val conn: CameraConnection,
) : ViewModel() {
    val photos: StateFlow<List<PhotoEntity>> = dao.observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mode: StateFlow<BackupMode> = settings.settings.map { it.mode }.stateIn(viewModelScope, SharingStarted.Eagerly, BackupMode.MANUAL)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val shareCtl = ShareController(viewModelScope, share) { source.isConnected }

    val selection = selectionStore.uids
    fun toggleSelected(p: PhotoEntity) = selectionStore.toggle(p.uid)

    /** Sélection en cours → on partage la sélection ; sinon la photo affichée. */
    fun share(p: PhotoEntity) {
        val sel = selection.value
        val ps = if (sel.isEmpty()) listOf(p) else photos.value.filter { it.uid in sel }
        shareCtl.open(ps.map { it.uid }, ps.sumOf { it.size ?: 0L }.takeIf { it > 0 }, ps.any(Words::isRaw), ps.any(Words::isVideo))
    }
    fun onShareLaunched() { shareCtl.launched(); selectionStore.clear() }
    fun startShare(uids: List<String>, preset: SharePreset, gps: Boolean) = shareCtl.start(uids, preset, gps)

    fun retry(p: PhotoEntity) = viewModelScope.launch {
        dao.upsert(downloaderTransitionRetry(p))
        val s = settings.current()
        if (s.mode != BackupMode.MANUAL) WorkScheduling.enqueueSync(app)
        
        messages.tryEmit(Words.retryHint(source.isConnected))
    }

    /** Lecture vidéo : copie locale si besoin, puis lecteur du système. */
    fun play(p: PhotoEntity, launch: (Intent) -> Unit) = viewModelScope.launch {
        if (p.localUri == null && !source.isConnected) { messages.tryEmit("Vidéo sur l'appareil photo : connectez-le pour la lire."); return@launch }
        if (p.localUri == null) messages.tryEmit("Lecture de la vidéo sur l'appareil photo…")
        runCatching { downloader.temporary(p, Priority.FULLSCREEN) }   // fichier temporaire, effacé ensuite
            .onSuccess { t -> launch(Intent(Intent.ACTION_VIEW).setDataAndType(t.uri, "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            .onFailure { messages.tryEmit("Lecture impossible : " + Words.error(PhotoDownloader.readable(it))) }
    }

    suspend fun preview(p: PhotoEntity): JpegSource? = resolver.best(p, allowNetwork = true)

    suspend fun exif(src: JpegSource): ExifSummary? = withContext(Dispatchers.IO) {
        runCatching {
            val e = when (src) {
                is JpegSource.FileSrc -> ExifInterface(src.file)
                is JpegSource.UriSrc -> local.open(src.uri)?.use { ExifInterface(it) } ?: return@runCatching null
                is JpegSource.BytesSrc -> ExifInterface(src.bytes.inputStream())
            }
            fun a(t: String) = e.getAttribute(t)
            val l = mutableListOf<Pair<String, String>>()
            a(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { l += "Date" to it }
            a(ExifInterface.TAG_FOCAL_LENGTH)?.let { l += "Focale" to (e.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).let { f -> "%.0f mm".format(f) }) }
            e.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }?.let { l += "Ouverture" to "f/%.1f".format(it) }
            e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }?.let { l += "Vitesse" to (if (it < 1) "1/${Math.round(1 / it)} s" else "%.1f s".format(it)) }
            a(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { l += "ISO" to it }
            a(ExifInterface.TAG_LENS_MODEL)?.let { l += "Objectif" to it }
            ExifSummary(l)
        }.getOrNull()
    }
}
