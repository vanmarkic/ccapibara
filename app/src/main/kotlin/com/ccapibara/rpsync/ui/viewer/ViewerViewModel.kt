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
    private val wand: com.ccapibara.rpsync.data.media.Wand,
    private val thumbs: com.ccapibara.rpsync.data.media.ThumbCache,
    private val resolver: PreviewResolver,
    private val local: LocalMediaStore,
    val conn: CameraConnection,
) : ViewModel() {
    val photos: StateFlow<List<PhotoEntity>> = dao.observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mode: StateFlow<BackupMode> = settings.settings.map { it.mode }.stateIn(viewModelScope, SharingStarted.Eagerly, BackupMode.MANUAL)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val shareCtl = ShareController(viewModelScope, share) { source.isConnected }

    /** Baguette magique, par photo : aperçu corrigé (mémoire), préréglage et exposition, avant/après, envoi en cours. */
    data class WandUi(
        val base: com.ccapibara.rpsync.data.media.Wand.Base, val preview: com.ccapibara.rpsync.data.media.Wand.Preview,
        val preset: String = "Auto", val params: com.ccapibara.rpsync.domain.AutoTone.Params = com.ccapibara.rpsync.domain.AutoTone.Params(),
        val after: Boolean = true, val saving: Boolean = false,
    )
    val wandUi = kotlinx.coroutines.flow.MutableStateFlow<Map<String, WandUi>>(emptyMap())
    private var renderJob: kotlinx.coroutines.Job? = null

    fun applyWand(p: PhotoEntity) = viewModelScope.launch {
        val bytes = when (val s = preview(p)) {
            is JpegSource.BytesSrc -> s.bytes
            is JpegSource.FileSrc -> withContext(Dispatchers.IO) { s.file.readBytes() }
            is JpegSource.UriSrc -> withContext(Dispatchers.IO) { local.open(s.uri)?.use { it.readBytes() } }
            null -> null
        } ?: thumbs.file(p.uid, com.ccapibara.rpsync.data.media.ThumbCache.Kind.THUMB).takeIf { it.isFile }?.let { withContext(Dispatchers.IO) { it.readBytes() } }
            ?: run { messages.tryEmit("Aperçu indisponible : connectez l'appareil ou attendez la sauvegarde kDrive."); return@launch }
        val base = runCatching { wand.decode(bytes) }.getOrNull() ?: run { messages.tryEmit("Correction impossible sur cette image."); return@launch }
        val params = com.ccapibara.rpsync.domain.AutoTone.Params()
        wandUi.value = wandUi.value + (p.uid to WandUi(base, wand.render(base, params), params = params))
    }

    /** Préréglage ou flèche : recalcul sur l'aperçu (le dernier réglage gagne, les calculs en retard sont annulés). */
    private fun tune(uid: String, f: (WandUi) -> WandUi) {
        val w = wandUi.value[uid] ?: return
        val next = f(w)
        wandUi.value = wandUi.value + (uid to next)
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            val r = wand.render(next.base, next.params)
            wandUi.value[uid]?.takeIf { it.params == next.params }?.let { wandUi.value = wandUi.value + (uid to it.copy(preview = r, after = true)) }
        }
    }
    fun wandPreset(uid: String, name: String) = tune(uid) { it.copy(preset = name, params = com.ccapibara.rpsync.domain.AutoTone.PRESETS.getValue(name)) }
    fun wandBrighter(uid: String) = tune(uid) { it.copy(params = it.params.brighter()) }
    fun wandDarker(uid: String) = tune(uid) { it.copy(params = it.params.darker()) }
    fun toggleWand(uid: String) { wandUi.value[uid]?.let { wandUi.value = wandUi.value + (uid to it.copy(after = !it.after)) } }
    fun dropWand(uid: String) { wandUi.value = wandUi.value - uid }
    fun saveWand(p: PhotoEntity) = viewModelScope.launch {
        val w = wandUi.value[p.uid] ?: return@launch
        wandUi.value = wandUi.value + (p.uid to w.copy(saving = true))
        messages.tryEmit("Correction de l'original en pleine résolution…")
        runCatching { wand.saveToKdrive(p, w.preview.curve) }
            .onSuccess { path ->
                val label = w.preset + if (w.params.ev != w.preset.let { com.ccapibara.rpsync.domain.AutoTone.PRESETS.getValue(it).ev }) " %+.2f IL".format(java.util.Locale.FRANCE, w.params.ev) else ""
                val id = dao.insertEdit(com.ccapibara.rpsync.data.db.EditEntity(photoUid = p.uid, remotePath = path, label = label))
                dao.setShareEdit(p.uid, id)   // la retouche qu'on vient de faire devient la version partagée
                messages.tryEmit("Enregistrée sur kDrive (${path.substringAfterLast('/')}), choisie pour le partage"); dropWand(p.uid)
            }
            .onFailure { e ->
                wandUi.value = wandUi.value + (p.uid to w.copy(saving = false))
                messages.tryEmit("Envoi impossible : " + (if (e is com.ccapibara.rpsync.data.backup.MissingCredentialsException) "compte kDrive non renseigné (Réglages)" else Words.error(PhotoDownloader.readable(e))))
            }
    }

    /** Versions retouchées par photo, et choix de la version affichée/partagée. */
    val edits: StateFlow<Map<String, List<com.ccapibara.rpsync.data.db.EditEntity>>> = dao.observeAllEdits()
        .map { l -> l.groupBy { it.photoUid } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    fun chooseVersion(p: PhotoEntity, editId: Long?) = viewModelScope.launch {
        dao.setShareEdit(p.uid, editId)
        messages.tryEmit(if (editId == null) "Original choisi pour le partage" else "Version retouchée choisie pour le partage")
    }
    suspend fun editPreview(id: Long): JpegSource? = dao.edit(id)?.let { resolver.edit(it) }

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
