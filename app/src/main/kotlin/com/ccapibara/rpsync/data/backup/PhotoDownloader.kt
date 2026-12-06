package com.ccapibara.rpsync.data.backup

import android.net.Uri
import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.camera.CameraConnection
import com.ccapibara.rpsync.data.camera.CameraRepository
import com.ccapibara.rpsync.data.camera.NotConnectedException
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.data.media.LocalMediaStore
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.domain.PhotoKey
import com.ccapibara.rpsync.domain.PhotoState
import com.ccapibara.rpsync.domain.PhotoStateMachine
import com.ccapibara.rpsync.domain.StateEvent
import com.ccapibara.rpsync.domain.StateSnapshot
import com.ccapibara.rpsync.scheduler.Priority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Applique une transition de la machine à états sur une ligne Room. */
fun PhotoEntity.transition(e: StateEvent): PhotoEntity {
    val n = PhotoStateMachine.next(StateSnapshot(state, attempts, lastError, failedFrom), e)
    return copy(state = n.state, attempts = n.attempts, lastError = n.lastError, failedFrom = n.failedFrom, updatedAt = System.currentTimeMillis())
}

/**
 * Téléchargement d'un original vers le dossier local commun (backup automatique ET partage à la demande).
 * Écriture atomique (IS_PENDING), vérification de taille (info CCAPI, sinon Content-Length).
 */
@Singleton
class PhotoDownloader @Inject constructor(
    private val dao: PhotoDao,
    private val source: com.ccapibara.rpsync.data.camera.CameraSource,
    private val repo: CameraRepository,
    private val local: LocalMediaStore,
    private val settings: SettingsRepository,
) {
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** Vrai si l'original est présent sur le téléphone. */
    fun isLocal(p: PhotoEntity): Boolean = p.localUri != null && p.localDeletedAt == null &&
        local.size(Uri.parse(p.localUri)) != null

    /** Garantit la présence locale ; retourne la ligne à jour. */
    suspend fun ensureLocal(photo: PhotoEntity, priority: Priority, onProgress: (Long, Long?) -> Unit = { _, _ -> }): PhotoEntity {
        val lock = locks.getOrPut(photo.cardPath) { Mutex() }
        return lock.withLock {
            var p = dao.get(photo.uid) ?: dao.byPath(photo.cardPath).firstOrNull() ?: photo
            if (isLocal(p)) return@withLock p
            val transport = source.active() ?: throw NotConnectedException()
            if (!p.onCard) throw java.io.IOException("fichier absent de la carte (carte retirée ou changée)")
            // clé définitive avant d'écrire (dédoublonnage)
            if (PhotoKey.isProvisional(p.uid)) p = repo.enrich(p, priority) ?: p
            if (p.state == PhotoState.FAILED) p = p.transition(StateEvent.Retry)
            if (p.state != PhotoState.DISCOVERED) p = p.copy(state = PhotoState.DISCOVERED) // fichier local disparu : on refait
            p = p.transition(StateEvent.StartDownload); dao.upsert(p)
            try {
                val s = settings.current()
                val day = p.dayKey ?: LocalDate.now().toString()   // date inconnue : jour du téléchargement
                var announced: Long? = null
                val uri = local.write("${s.localFolder}/$day", p.name, p.ext, p.size) { out ->
                    val r = transport.download(p.cardPath, out, priority, onProgress)
                    announced = r.contentLength
                    if (r.contentLength != null && r.contentLength != r.written) throw java.io.IOException("téléchargement incomplet : ${r.written} / ${r.contentLength} o")
                    r.written
                }
                p = p.copy(localUri = uri.toString(), localSize = p.size ?: announced, downloadedAt = System.currentTimeMillis(),
                    localDeletedAt = null).transition(StateEvent.DownloadOk)
                dao.upsert(p)
                AppLog.i("Download", "${p.name} → $day")
                p
            } catch (e: CancellationException) {
                dao.upsert(p.transition(StateEvent.Interrupted)); throw e
            } catch (e: Exception) {
                val reason = readable(e)
                dao.upsert(p.transition(StateEvent.Failure(reason)))
                AppLog.w("Download", "${p.name} : $reason", e)
                throw e
            }
        }
    }

    companion object {
        fun readable(e: Throwable): String = when (e) {
            is NotConnectedException -> "Boîtier déconnecté"
            is java.net.SocketTimeoutException -> "Délai dépassé (boîtier occupé ou Wi-Fi faible)"
            is java.net.ConnectException -> "Connexion au boîtier impossible"
            is com.ccapibara.rpsync.data.net.CameraHttpException -> when (e.code) {
                503 -> "Boîtier occupé (503)"; 404 -> "Fichier introuvable sur la carte (404)"; else -> "Erreur boîtier HTTP ${e.code}"
            }
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}

/** Bouton « réessayer » : FAILED → état stable d'où l'échec est parti. */
fun downloaderTransitionRetry(p: PhotoEntity): PhotoEntity =
    if (p.state == PhotoState.FAILED) p.transition(StateEvent.Retry) else p
