package com.ccapibara.rpsync.work

import android.content.Context
import android.net.Uri
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.backup.MissingCredentialsException
import com.ccapibara.rpsync.data.backup.NoInternetException
import com.ccapibara.rpsync.data.backup.PhotoDownloader
import com.ccapibara.rpsync.data.backup.WebDavService
import com.ccapibara.rpsync.data.backup.targetFor
import com.ccapibara.rpsync.data.camera.CameraConnection
import com.ccapibara.rpsync.data.camera.CameraRepository
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.media.LocalMediaStore
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.data.webdav.WebDavException
import com.ccapibara.rpsync.domain.BackupMode
import com.ccapibara.rpsync.domain.PhotoState
import com.ccapibara.rpsync.scheduler.Priority
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * Synchro automatique (modes 1 et 2) : connexion au boîtier, index incrémental, téléchargement des
 * fichiers voulus (priorité BACKUP : en pause dès que l'utilisateur navigue dans la galerie).
 */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted ctx: Context, @Assisted params: WorkerParameters,
    private val settings: SettingsRepository,
    private val conn: CameraConnection,
    private val repo: CameraRepository,
    private val downloader: PhotoDownloader,
    private val dao: PhotoDao,
    private val source: com.ccapibara.rpsync.data.camera.CameraSource,
    private val usb: com.ccapibara.rpsync.data.usb.UsbConnection,
) : CoroutineWorker(ctx, params) {

    override suspend fun getForegroundInfo() = Notifications.progress(applicationContext, Notifications.ID_SYNC, "RP Sync", "Connexion au boîtier…", 0, 0)

    override suspend fun doWork(): Result {
        val s = settings.current()
        val target = targetFor(s.mode)
        if (!target.autoDownload) return Result.success()
        dao.resetDownloading()
        val release = conn.acquire("sync"); val releaseEvents = repo.startEvents()
        try {
            runCatching { setForeground(getForegroundInfo()) }
            // USB branché : pas d'attente du Wi-Fi
            if (!usb.isConnected && !conn.awaitConnected(45_000)) { AppLog.i("Sync", "boîtier injoignable"); return Result.success() }
            repo.refreshActive(Priority.BACKUP)
            if (!usb.isConnected) repo.enrichAll(Priority.BACKUP)
            var done = 0; var failed = 0
            while (!isStopped) {
                val todo = dao.wantedIn(PhotoState.DISCOVERED, 200).filter { it.onCard }
                if (todo.isEmpty()) break
                val total = todo.size + done
                for (p in todo) {
                    if (isStopped || !source.isConnected) break
                    runCatching { setForeground(Notifications.progress(applicationContext, Notifications.ID_SYNC, "Téléchargement depuis le boîtier", "${done + 1}/$total — ${p.name}", done, total)) }
                    try { downloader.ensureLocal(p, Priority.BACKUP); done++ }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { failed++ }
                }
                if (!source.isConnected) break
                repo.refreshActive(Priority.BACKUP)    // prises de vue faites pendant la synchro
            }
            AppLog.i("Sync", "terminé : $done téléchargés, $failed échecs")
            if (s.mode == BackupMode.WEBDAV) WorkScheduling.enqueueUpload(applicationContext, s.allowCellularUpload)
            if (s.mode == BackupMode.KDRIVE_APP) WorkScheduling.enqueueVerify(applicationContext)
            return Result.success()
        } finally { releaseEvents(); release() }
    }
}

/** Mode 2 : upload WebDAV + vérification. */
@HiltWorker
class UploadWorker @AssistedInject constructor(
    @Assisted ctx: Context, @Assisted params: WorkerParameters,
    private val settings: SettingsRepository,
    private val dav: WebDavService,
    private val dao: PhotoDao,
    private val local: LocalMediaStore,
) : CoroutineWorker(ctx, params) {

    override suspend fun getForegroundInfo() = Notifications.progress(applicationContext, Notifications.ID_UPLOAD, "RP Sync", "Envoi vers kDrive…", 0, 0)

    override suspend fun doWork(): Result {
        if (settings.current().mode != BackupMode.WEBDAV) return Result.success()
        dao.resetUploading()
        // les UPLOADED non vérifiés (process tué entre PUT et PROPFIND) sont revérifiés
        val todo = dao.inState(PhotoState.UPLOADED) + dao.wantedIn(PhotoState.DOWNLOADED, 1000)
        if (todo.isEmpty()) return Result.success()
        return try {
            dav.open().use { sess ->
                var done = 0; var errors = 0
                for (p in todo) {
                    if (isStopped) break
                    runCatching { setForeground(Notifications.progress(applicationContext, Notifications.ID_UPLOAD, "Envoi vers kDrive", "${done + 1}/${todo.size} — ${p.name}", done, todo.size)) }
                    try {
                        if (p.state == PhotoState.UPLOADED) dav.verify(sess, p, p.localUri?.let { local.size(Uri.parse(it)) } ?: p.localSize ?: -1)
                        else dav.upload(sess, p) { }
                        done++
                    } catch (e: WebDavException) {
                        if (e.fatal) {
                            Notifications.alert(applicationContext, "Backup kDrive interrompu", e.reason)
                            AppLog.e("Upload", "arrêt : ${e.reason}"); return Result.failure()
                        }
                        errors++
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { errors++; AppLog.w("Upload", p.name, e) }
                }
                if (errors > 0) Result.retry() else Result.success()
            }
        } catch (e: MissingCredentialsException) {
            Notifications.alert(applicationContext, "Backup kDrive", "Identifiants WebDAV manquants (réglages)."); Result.failure()
        } catch (e: NoInternetException) { AppLog.i("Upload", e.message ?: ""); Result.retry() }
    }
}

/** Mode 1 : vérification optionnelle par PROPFIND, jamais d'upload. */
@HiltWorker
class VerifyWorker @AssistedInject constructor(
    @Assisted ctx: Context, @Assisted params: WorkerParameters,
    private val settings: SettingsRepository,
    private val dav: WebDavService,
    private val dao: PhotoDao,
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val s = settings.current()
        if (s.mode != BackupMode.KDRIVE_APP || !dav.hasCredentials(s) || s.kdriveAppRemoteFolder.isBlank()) return Result.success()
        val todo = dao.inState(PhotoState.DOWNLOADED)
        if (todo.isEmpty()) return Result.success()
        return try {
            dav.open().use { sess -> var ok = 0; todo.forEach { if (dav.verifyDelegated(sess, it)) ok++ }; AppLog.i("Verify", "$ok/${todo.size} confirmés sur kDrive") }
            Result.success()
        } catch (e: WebDavException) { if (e.fatal) Result.failure() else Result.retry() }
        catch (e: Exception) { Result.retry() }
    }
}

/**
 * Nettoyage quotidien : originaux locaux VERIFIED depuis plus de N jours (mode 2 uniquement),
 * fichiers dérivés de partage. Les vignettes sont conservées. Rien n'est jamais supprimé sur la carte.
 */
@HiltWorker
class CleanupWorker @AssistedInject constructor(
    @Assisted ctx: Context, @Assisted params: WorkerParameters,
    private val settings: SettingsRepository,
    private val dao: PhotoDao,
    private val local: LocalMediaStore,
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        File(applicationContext.cacheDir, "share").listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 3_600_000 }?.forEach { it.deleteRecursively() }
        val s = settings.current()
        if (!targetFor(s.mode).allowsLocalCleanup || !s.deleteLocalAfterVerified) return Result.success()
        val limit = System.currentTimeMillis() - s.deleteAfterDays * 86_400_000L
        var n = 0
        for (p in dao.inState(PhotoState.VERIFIED)) {
            val at = p.verifiedAt ?: continue
            if (at > limit || p.localUri == null || p.localDeletedAt != null) continue
            if (local.delete(Uri.parse(p.localUri)) || local.size(Uri.parse(p.localUri)) == null) {
                dao.upsert(p.copy(localDeletedAt = System.currentTimeMillis())); n++
            }
        }
        if (n > 0) AppLog.i("Cleanup", "$n originaux locaux supprimés (sauvegardés et vérifiés)")
        return Result.success()
    }
}
