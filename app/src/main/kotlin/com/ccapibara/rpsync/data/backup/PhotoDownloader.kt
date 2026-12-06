package com.ccapibara.rpsync.data.backup

import android.net.Uri
import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.camera.NotConnectedException
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.data.media.LocalMediaStore
import com.ccapibara.rpsync.domain.PhotoState
import com.ccapibara.rpsync.domain.PhotoStateMachine
import com.ccapibara.rpsync.domain.StateEvent
import com.ccapibara.rpsync.domain.StateSnapshot
import com.ccapibara.rpsync.scheduler.Priority
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Applique une transition de la machine à états sur une ligne Room. */
fun PhotoEntity.transition(e: StateEvent): PhotoEntity {
    val n = PhotoStateMachine.next(StateSnapshot(state, attempts, lastError, failedFrom), e)
    return copy(state = n.state, attempts = n.attempts, lastError = n.lastError, failedFrom = n.failedFrom, updatedAt = System.currentTimeMillis())
}

/**
 * Original lisible par une autre app (partage, lecteur vidéo), SANS stockage durable sur le téléphone :
 *  - copie faite par une version d'avant la 0.4, si elle existe encore ;
 *  - sinon fichier TEMPORAIRE dans cache/share/orig, effacé au lancement suivant et après 1 h (CleanupWorker).
 * Ne change jamais l'état de sauvegarde de la photo.
 */
@Singleton
class PhotoDownloader @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val ctx: android.content.Context,
    private val source: com.ccapibara.rpsync.data.camera.CameraSource,
    private val local: LocalMediaStore,
    private val dav: WebDavService,
) {
    private val locks = ConcurrentHashMap<String, Mutex>()
    data class Temp(val uri: Uri, val file: java.io.File?)

    private fun legacy(p: PhotoEntity): Uri? = p.localUri?.takeIf { p.localDeletedAt == null }?.let(Uri::parse)?.takeIf { local.size(it) != null }

    suspend fun temporary(p: PhotoEntity, priority: Priority, onProgress: (Long, Long?) -> Unit = { _, _ -> }): Temp =
        locks.getOrPut(p.cardPath) { Mutex() }.withLock {
            legacy(p)?.let { return@withLock Temp(it, null) }
            val dir = java.io.File(ctx.cacheDir, "share/orig/" + p.uid.replace(Regex("[^A-Za-z0-9_-]"), "_")).apply { mkdirs() }
            val file = java.io.File(dir, p.name)
            if (file.isFile && (p.size == null || file.length() == p.size)) return@withLock Temp(uriOf(file), file)
            val t = source.active() ?: throw NotConnectedException()
            if (!p.onCard) throw java.io.IOException("fichier absent de la carte (carte retirée ou changée)")
            val part = java.io.File(dir, p.name + ".part")
            try {
                val r = part.outputStream().buffered().use { out -> t.download(p.cardPath, out, priority, onProgress) }
                val expected = p.size ?: r.contentLength
                if (expected != null && part.length() != expected) throw java.io.IOException("lecture incomplète : ${part.length()} / $expected o")
                if (!part.renameTo(file)) throw java.io.IOException("fichier temporaire non créé")
            } catch (e: Exception) { part.delete(); throw e }
            AppLog.i("Temp", "${p.name} : copie temporaire (${file.length() / 1024} Ko)")
            Temp(uriOf(file), file)
        }

    /** Version retouchée (sur kDrive seulement) → fichier temporaire, pour le partage. */
    suspend fun temporaryEdit(e: com.ccapibara.rpsync.data.db.EditEntity): Temp {
        val dir = java.io.File(ctx.cacheDir, "share/orig/edit-${e.id}").apply { mkdirs() }
        val file = java.io.File(dir, e.remotePath.substringAfterLast('/'))
        if (file.isFile && file.length() > 0) return Temp(uriOf(file), file)
        val bytes = dav.open().use { it.client.get(e.remotePath.trim('/').split('/'), maxBytes = 128L shl 20) }
            ?: throw java.io.IOException("version retouchée introuvable sur kDrive")
        val part = java.io.File(dir, file.name + ".part"); part.writeBytes(bytes)
        if (!part.renameTo(file)) throw java.io.IOException("fichier temporaire non créé")
        return Temp(uriOf(file), file)
    }

    private fun uriOf(f: java.io.File) = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)

    companion object {
        fun readable(e: Throwable): String = when (e) {
            is NotConnectedException -> "Appareil photo non connecté"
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
