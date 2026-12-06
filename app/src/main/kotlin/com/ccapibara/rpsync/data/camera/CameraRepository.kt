package com.ccapibara.rpsync.data.camera

import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.db.DirEntity
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.data.media.ThumbCache
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.di.AppScope
import com.ccapibara.rpsync.domain.BackupMode
import com.ccapibara.rpsync.domain.CardDate
import com.ccapibara.rpsync.domain.CardPath
import com.ccapibara.rpsync.domain.PhotoKey
import com.ccapibara.rpsync.scheduler.BreakerState
import com.ccapibara.rpsync.scheduler.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Index de la carte dans Room, mis à jour de façon incrémentale :
 *  - dossiers dont le nombre de fichiers n'a pas changé : non relistés ;
 *  - fichiers nouveaux : lignes provisoires, puis enrichies (?kind=info) → clé définitive ;
 *  - fichiers disparus d'un dossier (carte formatée / numérotation remise à zéro) : tout le dossier
 *    est ré-enrichi, pour qu'un même nom ne soit jamais confondu avec une ancienne photo.
 * Les lignes sont stockées avec le chemin NORMALISÉ (contrat de clé v2) ; les chemins CCAPI restent locaux à ce parcours.
 */
@Singleton
class CameraRepository @Inject constructor(
    private val conn: CameraConnection,
    private val dao: PhotoDao,
    private val settings: SettingsRepository,
    private val thumbs: ThumbCache,
    @AppScope private val scope: CoroutineScope,
    private val usb: com.ccapibara.rpsync.data.usb.UsbConnection,
) {
    /** Relit la carte par le transport actif (USB prioritaire) ; renvoie le nombre de nouveaux fichiers. */
    suspend fun refreshActive(priority: Priority = Priority.PREFETCH): Int =
        if (usb.isConnected) usb.refresh() else refreshIndex(priority)

    private val refreshLock = Mutex()
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing
    private val _newFiles = MutableSharedFlow<List<String>>(extraBufferCapacity = 16)
    /** Nouvelles prises de vue détectées (listing ou event polling). */
    val newFiles: SharedFlow<List<String>> = _newFiles

    suspend fun refreshIndex(priority: Priority = Priority.PREFETCH): Int = refreshLock.withLock {
        val caps = conn.capabilities ?: runCatching { conn.ccapi.discover() }.getOrNull() ?: return 0
        _refreshing.value = true
        var added = 0
        try {
            val queue = ArrayDeque(caps.contentsRoots); val seen = HashSet<String>()
            while (queue.isNotEmpty() && seen.size < 500) {
                val dir = queue.removeFirst(); if (!seen.add(dir)) continue
                val known = dao.dir(norm(dir))
                if (known != null && known.fileCount > 0) {
                    val c = conn.ccapi.count(dir, priority)
                    if (c != null && c == known.fileCount) continue      // inchangé
                }
                val l = conn.ccapi.listDir(dir, priority)
                queue.addAll(l.subdirs)
                if (l.files.isNotEmpty() || known != null) added += applyListing(dir, l)
            }
        } finally { _refreshing.value = false }
        AppLog.i("Index", "rafraîchi : $added nouveaux fichiers")
        enrichSoon()
        added
    }

    private fun norm(ccapiPath: String) = CardPath.fromCcapi(ccapiPath) ?: ccapiPath

    private suspend fun applyListing(ccapiDir: String, ccapiListing: DirListing): Int {
        val s = settings.current()
        val dir = norm(ccapiDir)
        val l = ccapiListing.copy(files = ccapiListing.files.map(::norm), subdirs = ccapiListing.subdirs.map(::norm))
        val rows = dao.byDir(dir)
        val listed = l.files.toSet()
        val previous = rows.filter { it.onCard }.map { it.cardPath }.toSet()
        val cardChanged = (previous - listed).isNotEmpty()
        if (cardChanged) {
            AppLog.w("Index", "$dir : fichiers disparus → ré-identification de tout le dossier")
            dao.setOnCardForDir(dir, false)
        }
        val byPath = rows.groupBy { it.cardPath }
        val fresh = mutableListOf<String>()
        for (p in l.files) {
            val existing = byPath[p]
            if (existing != null && !cardChanged) {
                existing.filter { !it.onCard }.forEach { dao.upsert(it.copy(onCard = true)) }
                continue
            }
            val ext = PhotoKey.extension(p)
            val inserted = dao.insertIgnore(PhotoEntity(
                uid = PhotoKey.provisional(p), cardPath = p, name = PhotoKey.fileName(p), ext = ext, dir = dir,
                sortKey = "~|$p", wanted = s.mode != BackupMode.MANUAL && s.backsUp(ext),
            ))
            if (inserted != -1L && existing == null) fresh += p
        }
        // fichiers absents de la carte (dossier listé)
        rows.filter { it.cardPath !in listed && it.onCard }.forEach { dao.upsert(it.copy(onCard = false)) }
        dao.upsertDir(DirEntity(dir, l.count ?: l.files.size, signature(l.files), System.currentTimeMillis()))
        if (fresh.isNotEmpty()) _newFiles.tryEmit(fresh)
        return fresh.size
    }

    private fun signature(files: List<String>) = MessageDigest.getInstance("SHA-256")
        .digest(files.sorted().joinToString("\n").toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    private var enrichJob: Job? = null
    fun enrichSoon() { if (enrichJob?.isActive != true) enrichJob = scope.launch { runCatching { enrichAll() } } }

    /** Remplace les clés provisoires par la clé chemin + taille + date (une requête info par fichier). */
    suspend fun enrichAll(priority: Priority = Priority.PREFETCH) {
        while (conn.isConnected) {
            val batch = dao.provisional(50); if (batch.isEmpty()) return
            var progressed = false
            for (p in batch) { if (enrich(p, priority) != null) progressed = true }
            if (!progressed) return   // ?kind=info non supporté : on garde les clés provisoires
        }
    }

    suspend fun enrich(p: PhotoEntity, priority: Priority): PhotoEntity? {
        if (!PhotoKey.isProvisional(p.uid)) return p
        val info = runCatching { conn.ccapi.info(conn.transport.address(p.cardPath), priority) }.getOrNull() ?: return null
        val size = info.size; val date = CardDate.fromCcapi(info.captureDate)
        if (size == null || date == null) {
            AppLog.w("Index", "info incomplète pour ${p.name} : ${info.raw.take(200)}"); return null
        }
        val uid = PhotoKey.final(p.cardPath, size, date)
        val day = PhotoKey.dayKey(date)
        val merged = dao.rekey(p, p.copy(uid = uid, size = size, captureDate = date, dayKey = day,
            sortKey = date + "|" + p.cardPath, updatedAt = System.currentTimeMillis()))
        thumbs.rename(p.uid, merged.uid)
        return merged
    }

    // ---------------------------------------------------------------- event polling

    private var eventsJob: Job? = null
    private var eventUsers = 0

    /** Polling actif seulement tant qu'une galerie ou une synchro le demande. */
    fun startEvents(): () -> Unit {
        synchronized(this) { eventUsers++; if (eventsJob?.isActive != true) eventsJob = scope.launch { eventLoop() } }
        var released = false
        return { synchronized(this) { if (!released) { released = true; if (--eventUsers == 0) eventsJob?.cancel() } } }
    }

    private suspend fun eventLoop() {
        while (scope.isActive) {
            val path = conn.capabilities?.pollingPath
            if (!conn.isConnected || path == null || conn.scheduler.stats.value.breaker == BreakerState.OPEN) { delay(2_000); continue }
            val t0 = System.currentTimeMillis()
            val r = runCatching { conn.ccapi.poll(path) }
            r.onSuccess { (media, nonEmpty) ->
                if (media.isNotEmpty()) { AppLog.i("Events", "nouvelles prises : $media"); refreshIndex(Priority.VISIBLE) }
                else if (nonEmpty) { /* autre événement : pas de relisting systématique */ }
            }.onFailure { delay(3_000) }
            // si l'endpoint répond immédiatement (pas de long poll), ne pas marteler le boîtier
            val dt = System.currentTimeMillis() - t0
            if (dt < 1_000) delay(1_000 - dt)
        }
    }
}
