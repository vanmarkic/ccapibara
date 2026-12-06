package com.ccapibara.rpsync.ui.gallery

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ccapibara.rpsync.data.backup.PhotoDownloader
import com.ccapibara.rpsync.data.backup.targetFor
import com.ccapibara.rpsync.data.camera.CameraConnection
import com.ccapibara.rpsync.data.camera.CameraRepository
import com.ccapibara.rpsync.data.camera.CameraState
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.data.media.ThumbRequest
import com.ccapibara.rpsync.data.media.ThumbnailLoader
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.domain.BackupMode
import com.ccapibara.rpsync.domain.SharePreset
import com.ccapibara.rpsync.scheduler.Priority
import com.ccapibara.rpsync.share.ShareProgress
import com.ccapibara.rpsync.share.ShareRepository
import com.ccapibara.rpsync.work.WorkScheduling
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface GalleryRow {
    data class Header(val day: String, val uids: List<String>) : GalleryRow
    data class Item(val photo: PhotoEntity) : GalleryRow
}

enum class Badge { ON_CAMERA, DOWNLOADING, LOCAL, BACKED_UP, UPLOADING, FAILED }

fun PhotoEntity.badge(mode: BackupMode): Badge = when {
    state == com.ccapibara.rpsync.domain.PhotoState.FAILED -> Badge.FAILED
    state == com.ccapibara.rpsync.domain.PhotoState.VERIFIED -> Badge.BACKED_UP
    state == com.ccapibara.rpsync.domain.PhotoState.UPLOADING || state == com.ccapibara.rpsync.domain.PhotoState.UPLOADED -> Badge.UPLOADING
    state == com.ccapibara.rpsync.domain.PhotoState.DOWNLOADING -> Badge.DOWNLOADING
    localUri != null && localDeletedAt == null -> Badge.LOCAL
    else -> Badge.ON_CAMERA
}

@HiltViewModel
class GalleryViewModel @Inject constructor(
    @ApplicationContext private val app: Context,
    private val dao: PhotoDao,
    val conn: CameraConnection,
    private val repo: CameraRepository,
    private val thumbs: ThumbnailLoader,
    private val share: ShareRepository,
    private val downloader: PhotoDownloader,
    private val settings: SettingsRepository,
    private val source: com.ccapibara.rpsync.data.camera.CameraSource,
    usb: com.ccapibara.rpsync.data.usb.UsbConnection,
    private val selectionStore: com.ccapibara.rpsync.ui.SelectionStore,
) : ViewModel() {
    val usbState = usb.state
    val mode: StateFlow<BackupMode> = settings.settings.map { it.mode }.stateIn(viewModelScope, SharingStarted.Eagerly, BackupMode.MANUAL)
    val cameraState: StateFlow<CameraState> = conn.state
    val signature: StateFlow<com.ccapibara.rpsync.domain.signature.Signature> = settings.settings
        .map { com.ccapibara.rpsync.domain.signature.SignatureCodec.decode(it.signatureJson) ?: com.ccapibara.rpsync.domain.signature.Signature() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, com.ccapibara.rpsync.domain.signature.Signature())
    /** Proposition d'évolution de la signature (tendance cohérente sur plusieurs familles de scènes). */
    val signatureTrend: StateFlow<com.ccapibara.rpsync.domain.signature.Offset?> = dao.observeExamples().map { ex ->
        com.ccapibara.rpsync.domain.signature.Learner().globalTrend(ex.mapNotNull { e ->
            com.ccapibara.rpsync.domain.signature.Features.decode(e.features)?.let { com.ccapibara.rpsync.domain.signature.Example(it, com.ccapibara.rpsync.domain.signature.Offset(e.adjEv, e.adjContrast)) } })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    /** Photos qui ont au moins une version retouchée (badge). */
    val editedUids: StateFlow<Set<String>> = dao.observeEditedUids().map { it.toSet() }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    val columns: StateFlow<Int> = settings.settings.map { it.gridColumns.coerceIn(GridZoom.MIN, GridZoom.MAX) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, GridZoom.DEFAULT)
    fun setColumns(n: Int) = viewModelScope.launch { settings.update { it.copy(gridColumns = n) } }
    val refreshing = repo.refreshing

    /** Résumé « où sont mes photos » affiché sur l'accueil (réponse directe à « est-ce en sécurité ? »). */
    val counts: StateFlow<Map<com.ccapibara.rpsync.domain.PhotoState, Int>> = dao.observeCounts().map { l -> l.associate { it.state to it.n } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Messages courts (snackbar) : retour visible des actions. */
    val messages = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)

    val rows: StateFlow<List<GalleryRow>> = dao.observeAll().map { list ->
        val out = ArrayList<GalleryRow>(list.size + 32)
        list.groupBy { it.dayKey ?: "Date inconnue" }.forEach { (day, ps) ->
            out += GalleryRow.Header(day, ps.map { it.uid }); ps.forEach { out += GalleryRow.Item(it) }
        }
        out
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val selection = selectionStore.uids
    val shareCtl = com.ccapibara.rpsync.ui.share.ShareController(viewModelScope, share) { source.isConnected }
    val shareUi = shareCtl.ui

    private var releaseCamera: (() -> Unit)? = null
    private var releaseEvents: (() -> Unit)? = null

    init {
        // à chaque connexion : index incrémental ; en mode automatique : synchro
        viewModelScope.launch {
            conn.state.filterIsInstance<CameraState.Connected>().collect {
                runCatching { repo.refreshIndex(Priority.VISIBLE) }
                if (targetFor(mode.value).autoBackup) WorkScheduling.enqueueSync(app)
            }
        }
    }

    /** Galerie visible : connexion + event polling. */
    fun onStart() { if (releaseCamera == null) { releaseCamera = conn.acquire("galerie"); releaseEvents = repo.startEvents() } }
    fun onStop() { releaseEvents?.invoke(); releaseCamera?.invoke(); releaseEvents = null; releaseCamera = null }
    override fun onCleared() { onStop() }

    fun refresh() = viewModelScope.launch {
        if (!source.isConnected) { messages.tryEmit("Appareil photo non connecté : branchez-le en USB-C, ou allumez son Wi-Fi et connectez-y le téléphone."); return@launch }
        val added = runCatching { repo.refreshActive(Priority.VISIBLE) }
        messages.tryEmit(added.fold({ n -> if (n > 0) "Carte relue : ${com.ccapibara.rpsync.ui.Words.count(n, "nouvelle photo")}" else "Carte relue : rien de nouveau" },
            { "La carte n'a pas pu être relue : " + com.ccapibara.rpsync.ui.Words.error(PhotoDownloader.readable(it)) }))
    }

    fun onScrolling(scrolling: Boolean) {
        thumbs.scrollIdle.value = !scrolling
        if (scrolling) conn.scheduler.notifyUserActivity()
    }

    private var prefetchJob: Job? = null
    /** Préchargement autour de la zone visible ; profondeur adaptative (scheduler). */
    fun prefetch(firstVisible: Int, lastVisible: Int, columns: Int) {
        prefetchJob?.cancel()
        // USB : une transaction à la fois, préchargement court ; Wi-Fi : profondeur adaptative
        val screens = if (source.active()?.label == "USB") 1 else conn.scheduler.prefetchScreens()
        if (screens == 0 || !source.isConnected) return
        val span = (lastVisible - firstVisible + 1).coerceAtLeast(columns)
        val r = rows.value
        val ahead = (lastVisible + 1 until minOf(r.size, lastVisible + 1 + span * screens))
        val behind = (maxOf(0, firstVisible - span) until firstVisible).reversed()
        val targets = (ahead + behind).mapNotNull { (r.getOrNull(it) as? GalleryRow.Item)?.photo }.filter { !it.thumbCached && it.onCard }
        prefetchJob = viewModelScope.launch { targets.forEach { thumbs.load(ThumbRequest(it.uid, it.cardPath, Priority.PREFETCH)) } }
    }

    fun toggle(uid: String) = selectionStore.toggle(uid)
    fun toggleDay(uids: List<String>) = selectionStore.toggleAll(uids)
    fun clearSelection() = selectionStore.clear()

    // ---------------------------------------------------------------- partage

    fun openShare() {
        val ps = rows.value.mapNotNull { (it as? GalleryRow.Item)?.photo }.filter { it.uid in selection.value }
        shareCtl.open(ps.map { it.uid }, ps.sumOf { it.size ?: 0L }.takeIf { b -> b > 0 },
            ps.any(com.ccapibara.rpsync.ui.Words::isRaw), ps.any(com.ccapibara.rpsync.ui.Words::isVideo))
    }
    fun startShare(uids: List<String>, preset: SharePreset, stripGps: Boolean) = shareCtl.start(uids, preset, stripGps)
    fun dismissShare() = shareCtl.dismiss()

    fun onShareLaunched() { shareCtl.launched(); selectionStore.clear() }
}
