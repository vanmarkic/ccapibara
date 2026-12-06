package com.ccapibara.rpsync.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.backup.MissingCredentialsException
import com.ccapibara.rpsync.data.backup.NoInternetException
import com.ccapibara.rpsync.data.backup.WebDavService
import com.ccapibara.rpsync.data.backup.targetFor
import com.ccapibara.rpsync.data.camera.CameraConnection
import com.ccapibara.rpsync.data.camera.CameraRepository
import com.ccapibara.rpsync.data.camera.CameraSource
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.data.usb.UsbConnection
import com.ccapibara.rpsync.data.webdav.WebDavException
import com.ccapibara.rpsync.domain.PhotoKey
import com.ccapibara.rpsync.domain.PhotoState
import com.ccapibara.rpsync.scheduler.Priority
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import java.io.File

/**
 * Sauvegarde automatique (mode « Directement vers kDrive ») : connexion à l'appareil (USB prioritaire, sinon Wi-Fi),
 * index, puis envoi EN FLUX de chaque photo voulue vers kDrive. Rien n'est écrit sur le téléphone.
 * Priorité BACKUP : en pause dès que l'utilisateur navigue dans la galerie.
 */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted ctx: Context, @Assisted params: WorkerParameters,
    private val settings: SettingsRepository,
    private val conn: CameraConnection,
    private val repo: CameraRepository,
    private val dao: PhotoDao,
    private val source: CameraSource,
    private val usb: UsbConnection,
    private val dav: WebDavService,
) : CoroutineWorker(ctx, params) {

    override suspend fun getForegroundInfo() = Notifications.progress(applicationContext, Notifications.ID_SYNC, "RP Sync", "Connexion à l'appareil photo…", 0, 0)

    override suspend fun doWork(): Result {
        val s = settings.current()
        if (!targetFor(s.mode).autoBackup) return Result.success()
        dao.resetUploading()
        val release = conn.acquire("sync"); val releaseEvents = repo.startEvents()
        try {
            runCatching { setForeground(getForegroundInfo()) }
            // USB branché : pas d'attente du Wi-Fi
            if (!usb.isConnected && !conn.awaitConnected(45_000)) { AppLog.i("Sync", "appareil injoignable"); return Result.success() }
            repo.refreshActive(Priority.BACKUP)
            if (!usb.isConnected) repo.enrichAll(Priority.BACKUP)
            return dav.open().use { sess -> coroutineScope { send(sess, this) } }
        } catch (e: MissingCredentialsException) {
            Notifications.alert(applicationContext, "Sauvegarde kDrive", "Compte kDrive non renseigné (Réglages)."); return Result.failure()
        } catch (e: NoInternetException) {
            // sur le Wi-Fi de l'appareil, Internet passe par le cellulaire, s'il est autorisé
            AppLog.i("Sync", e.message ?: ""); return Result.retry()
        } finally { releaseEvents(); release() }
    }

    private suspend fun send(sess: com.ccapibara.rpsync.data.backup.DavSession, scope: kotlinx.coroutines.CoroutineScope): Result {
        // UPLOADED non vérifiés (process tué entre PUT et PROPFIND) : simple revérification
        dao.inState(PhotoState.UPLOADED).forEach { p -> p.size?.let { runCatching { dav.verify(sess, p, it) } } }
        var done = 0; var errors = 0
        while (!isStopped) {
            val todo = (dao.wantedIn(PhotoState.DISCOVERED, 200) + dao.wantedIn(PhotoState.DOWNLOADED, 200))
                .filter { it.onCard && !PhotoKey.isProvisional(it.uid) }
            if (todo.isEmpty()) break
            val total = todo.size + done
            for (p in todo) {
                val t = source.active() ?: break
                if (isStopped) break
                runCatching { setForeground(Notifications.progress(applicationContext, Notifications.ID_SYNC, "Envoi vers kDrive", "${done + 1}/$total — ${p.name}", done, total)) }
                try { dav.uploadFromCamera(sess, p, t, scope); done++ }
                catch (e: CancellationException) { throw e }
                catch (e: WebDavException) {
                    if (e.fatal) { Notifications.alert(applicationContext, "Sauvegarde kDrive interrompue", e.reason); AppLog.e("Sync", "arrêt : ${e.reason}"); return Result.failure() }
                    errors++
                } catch (e: Exception) { errors++; AppLog.w("Sync", p.name, e) }
            }
            if (!source.isConnected) break
            repo.refreshActive(Priority.BACKUP)    // prises de vue faites pendant l'envoi
            if (errors > 0) break                   // pas de boucle sur un échec persistant
        }
        AppLog.i("Sync", "terminé : $done envoyées, $errors échecs")
        return if (errors > 0) Result.retry() else Result.success()
    }
}

/** Nettoyage : fichiers temporaires de partage / lecture vidéo oubliés. Rien d'autre n'est stocké. Rien n'est supprimé sur la carte. */
@HiltWorker
class CleanupWorker @AssistedInject constructor(
    @Assisted ctx: Context, @Assisted params: WorkerParameters,
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        File(applicationContext.cacheDir, "share").listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 3_600_000 }?.forEach { it.deleteRecursively() }
        return Result.success()
    }
}
