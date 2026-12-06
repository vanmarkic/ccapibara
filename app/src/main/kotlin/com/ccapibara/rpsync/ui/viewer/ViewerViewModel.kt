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
import com.ccapibara.rpsync.data.media.ThumbCache
import com.ccapibara.rpsync.data.media.Wand
import com.ccapibara.rpsync.domain.AutoTone
import com.ccapibara.rpsync.domain.signature.Example
import com.ccapibara.rpsync.domain.signature.Features
import com.ccapibara.rpsync.domain.signature.Learner
import com.ccapibara.rpsync.domain.signature.Offset
import com.ccapibara.rpsync.domain.signature.Signature
import com.ccapibara.rpsync.domain.signature.SignatureCodec
import kotlin.math.roundToInt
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

    // ---------------------------------------------------------------- signature de retouche
    val signature: StateFlow<Signature> = settings.settings.map { SignatureCodec.decode(it.signatureJson) ?: Signature() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Signature())
    /** Bascule globale : voir les originaux sans signature. */
    val showOriginal = kotlinx.coroutines.flow.MutableStateFlow(false)
    fun toggleOriginal() { showOriginal.value = !showOriginal.value }
    val saving = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())
    private val bases = android.util.LruCache<String, Wand.Base>(6)
    private val rendered = android.util.LruCache<String, Wand.Preview>(12)
    private val learner = Learner()

    private suspend fun bytesOf(p: PhotoEntity, src: JpegSource?): ByteArray? = when (src) {
        is JpegSource.BytesSrc -> src.bytes
        is JpegSource.FileSrc -> withContext(Dispatchers.IO) { src.file.readBytes() }
        is JpegSource.UriSrc -> withContext(Dispatchers.IO) { local.open(src.uri)?.use { it.readBytes() } }
        null -> null
    } ?: thumbs.file(p.uid, ThumbCache.Kind.THUMB).takeIf { it.isFile }?.let { withContext(Dispatchers.IO) { it.readBytes() } }

    private suspend fun base(p: PhotoEntity, src: JpegSource?): Wand.Base? {
        val key = p.uid + ":" + (src?.label ?: "vignette")
        bases.get(key)?.let { return it }
        val b = bytesOf(p, src)?.let { runCatching { wand.decode(it) }.getOrNull() } ?: return null
        bases.put(key, b)
        if (p.features == null) dao.setFeatures(p.uid, Features.of(b.px).encode())   // mesures de scène pour l'apprentissage
        return b
    }

    fun effective(p: PhotoEntity): AutoTone.Params = signature.value.apply(Offset(p.adjEv, p.adjContrast))

    /** Aperçu signé (mémoire) : base décodée une fois, rendu avec signature + écart de la photo. null = pas de signature. */
    suspend fun signed(p: PhotoEntity, src: JpegSource?): Wand.Preview? {
        if (!signature.value.enabled) return null
        val params = effective(p)
        val key = "${p.uid}:${src?.label}:$params"
        rendered.get(key)?.let { return it }
        val b = base(p, src) ?: return null
        return wand.render(b, params).also { rendered.put(key, it) }
    }

    /** Réglage fin de la photo, relatif à la signature (enregistré tout de suite ; exemple pour l'apprentissage). */
    fun adjust(p: PhotoEntity, dEv: Double = 0.0, dContrast: Double = 0.0) = viewModelScope.launch {
        val ev = ((p.adjEv + dEv) * 100).roundToInt() / 100.0; val c = ((p.adjContrast + dContrast) * 100).roundToInt() / 100.0
        dao.setAdjustment(p.uid, ev.coerceIn(-1.0, 1.0), c.coerceIn(-1.0, 1.0), adjusted = !(Offset(ev, c).isZero))
    }
    fun resetAdjustment(p: PhotoEntity) = viewModelScope.launch { dao.setAdjustment(p.uid, 0.0, 0.0, adjusted = false) }

    /** Suggestion apprise sur tes photos semblables (null si rien de probant ou photo déjà réglée). */
    suspend fun suggestion(p: PhotoEntity): Offset? {
        if (p.adjusted) return null
        val f = Features.decode(p.features ?: dao.get(p.uid)?.features) ?: return null
        val ex = dao.examples().filter { it.uid != p.uid }.mapNotNull { e -> Features.decode(e.features)?.let { Example(it, Offset(e.adjEv, e.adjContrast)) } }
        return learner.suggest(f, ex)
    }
    fun applySuggestion(p: PhotoEntity, o: Offset) = viewModelScope.launch { dao.setAdjustment(p.uid, o.ev, o.contrast, adjusted = true) }

    /** Enregistre la version signée (signature + écart) en pleine résolution sur kDrive, à côté de l'original. */
    fun saveVersion(p: PhotoEntity) = viewModelScope.launch {
        val preview = signed(p, preview(p)) ?: run { messages.tryEmit("Aperçu indisponible : connectez l'appareil ou attendez la sauvegarde kDrive."); return@launch }
        saving.value = saving.value + p.uid
        messages.tryEmit("Application de ta signature à l'original en pleine résolution…")
        val o = Offset(p.adjEv, p.adjContrast)
        val label = "Signature" + (if (o.isZero) "" else " %+.2f IL".format(java.util.Locale.FRANCE, o.ev)) + (if (o.contrast != 0.0) " · contraste %+.2f".format(java.util.Locale.FRANCE, o.contrast) else "")
        runCatching { wand.saveToKdrive(p, preview.curve, Wand.description(label, effective(p))) }
            .onSuccess { path ->
                val id = dao.insertEdit(com.ccapibara.rpsync.data.db.EditEntity(photoUid = p.uid, remotePath = path, label = label))
                dao.setShareEdit(p.uid, id)
                messages.tryEmit("Enregistrée sur kDrive (${path.substringAfterLast('/')}), choisie pour le partage")
            }
            .onFailure { e -> messages.tryEmit("Envoi impossible : " + (if (e is com.ccapibara.rpsync.data.backup.MissingCredentialsException) "compte kDrive non renseigné (Réglages)" else Words.error(PhotoDownloader.readable(e)))) }
        saving.value = saving.value - p.uid
    }

    /** Versions retouchées par photo, et choix de la version affichée/partagée. */
    val edits: StateFlow<Map<String, List<com.ccapibara.rpsync.data.db.EditEntity>>> = dao.observeAllEdits()
        .map { l -> l.groupBy { it.photoUid } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    fun chooseVersion(p: PhotoEntity, editId: Long?) = viewModelScope.launch {
        dao.setShareEdit(p.uid, editId)
        messages.tryEmit(when (editId) { null -> "Ta signature sera appliquée au partage"; -1L -> "Original brut choisi pour le partage"; else -> "Version enregistrée choisie pour le partage" })
    }
    suspend fun editPreview(id: Long): JpegSource? = if (id <= 0) null else dao.edit(id)?.let { resolver.edit(it) }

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
