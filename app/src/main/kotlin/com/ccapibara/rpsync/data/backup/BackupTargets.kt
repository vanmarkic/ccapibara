package com.ccapibara.rpsync.data.backup

import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.data.camera.CameraTransport
import com.ccapibara.rpsync.scheduler.Priority
import kotlinx.coroutines.CoroutineScope
import com.ccapibara.rpsync.data.net.HttpClients
import com.ccapibara.rpsync.data.net.NetHandle
import com.ccapibara.rpsync.data.net.NetworkProvider
import com.ccapibara.rpsync.data.settings.SecretStore
import com.ccapibara.rpsync.data.settings.Settings
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.data.webdav.WebDavClient
import com.ccapibara.rpsync.data.webdav.WebDavException
import com.ccapibara.rpsync.domain.BackupMode
import com.ccapibara.rpsync.domain.MediaTypes
import com.ccapibara.rpsync.domain.PhotoState
import com.ccapibara.rpsync.domain.RemotePathPlanner
import com.ccapibara.rpsync.domain.StateEvent
import java.io.IOException
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** Mode de sauvegarde. */
interface BackupTarget {
    val mode: BackupMode
    /** Envoi automatique vers kDrive dès que l'appareil est joignable. */
    val autoBackup: Boolean
    val statusNote: String
}

object ManualTarget : BackupTarget {
    override val mode = BackupMode.MANUAL
    override val autoBackup = false
    override val statusNote = "Aucun envoi automatique : sélectionnez des photos et partagez-les."
}

object WebDavTarget : BackupTarget {
    override val mode = BackupMode.WEBDAV
    override val autoBackup = true
    override val statusNote = "Envoi direct de l'appareil vers kDrive, vérifié ; rien n'est stocké sur le téléphone."
}

fun targetFor(mode: BackupMode): BackupTarget = when (mode) {
    BackupMode.MANUAL -> ManualTarget
    BackupMode.WEBDAV -> WebDavTarget
}

class MissingCredentialsException : IOException("identifiants kDrive non renseignés")
class NoInternetException(cell: Boolean, seen: String = "") : IOException(
    (if (cell) "aucun réseau Internet trouvé (Wi-Fi ou mobile)" else "aucun Wi-Fi avec Internet (données mobiles non autorisées)") +
        if (seen.isNotEmpty()) ". Réseaux vus : $seen" else "")

/** Session WebDAV routée sur un réseau Internet (jamais sur le Wi-Fi du boîtier). */
class DavSession(val client: WebDavClient, private val handle: NetHandle?) : AutoCloseable {
    override fun close() { handle?.release() }
}

@Singleton
class WebDavService @Inject constructor(
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    private val net: NetworkProvider,
    private val dao: PhotoDao,
) {
    fun hasCredentials(s: Settings) = s.kdriveId.isNotBlank() && s.kdriveEmail.isNotBlank() &&
        secrets.present.value[SecretStore.Key.KDRIVE_APP_PASSWORD] == true

    suspend fun open(): DavSession {
        val s = settings.current()
        val pw = secrets.get(SecretStore.Key.KDRIVE_APP_PASSWORD)
        if (s.kdriveId.isBlank() || s.kdriveEmail.isBlank() || pw.isNullOrEmpty()) throw MissingCredentialsException()
        val h = net.internetNetwork(s.allowCellularUpload) ?: throw NoInternetException(s.allowCellularUpload, net.diagnose())
        return DavSession(WebDavClient(HttpClients.internet(h.network), s.webDavUrl, s.kdriveEmail, pw), h)
    }

    /** « Tester la connexion » : PROPFIND sur la racine configurée. */
    suspend fun test(): String = open().use { sess ->
        val root = settings.current().remoteRoot.split('/').filter { it.isNotBlank() }
        val st = sess.client.propfind(root)
        if (st == null) "Connexion OK ; le dossier ${RemotePathPlanner.join(root)} n'existe pas encore (créé au 1er upload)."
        else "Connexion OK ; dossier racine trouvé."
    }

    private val dirsDone = HashSet<String>()

    /**
     * Envoi d'une photo en flux de l'appareil vers kDrive, sans fichier local. Idempotent :
     *  - kDrive est consulté AVANT de lire l'appareil : présent avec la même taille → adopté, rien n'est lu ni envoyé ;
     *  - le chemin distant est persisté avant le PUT ; collision de taille → suffixe _1, _2… ; jamais d'écrasement.
     * Exige la clé définitive (taille connue : Content-Length exact).
     */
    suspend fun uploadFromCamera(sess: DavSession, p0: PhotoEntity, transport: CameraTransport, scope: CoroutineScope, onProgress: (Long) -> Unit = {}): PhotoEntity {
        val size = p0.size ?: throw IOException("taille inconnue : clé provisoire")
        var p = p0.transition(StateEvent.StartUpload); dao.upsert(p)
        try {
            val s = settings.current()
            val dir = RemotePathPlanner.dir(s.remoteRoot, p.dayKey ?: LocalDate.now().toString())
            val key = dir.joinToString("/")
            if (key !in dirsDone) { sess.client.ensureDirs(dir); dirsDone += key }
            sess.client.uploadNoOverwrite(dir, p.name, size, MediaTypes.mime(p.ext), p.remotePath,
                persist = { full -> p = p.copy(remotePath = full); dao.upsert(p) },
                open = { CameraStream.open(scope, transport, p.cardPath, Priority.BACKUP, size) }, onProgress = onProgress)
            p = p.transition(StateEvent.UploadOk); dao.upsert(p)
            return verify(sess, p, size)
        } catch (e: Exception) {
            val reason = (e as? WebDavException)?.let { "${it.code} : ${it.reason}" } ?: (e.message ?: e.javaClass.simpleName)
            dao.upsert((dao.get(p.uid) ?: p).let { if (it.state == PhotoState.UPLOADING || it.state == PhotoState.UPLOADED) it.transition(StateEvent.Failure(reason)) else it })
            throw e
        }
    }

    suspend fun verify(sess: DavSession, p: PhotoEntity, size: Long): PhotoEntity {
        val path = p.remotePath?.trim('/')?.split('/') ?: return p
        val st = sess.client.propfind(path)
        val next = if (st?.size == size) p.copy(verifiedAt = System.currentTimeMillis()).transition(StateEvent.Verified)
        else { AppLog.w("Verify", "${p.name} : distant=${st?.size} attendu=$size"); p.transition(StateEvent.VerifyMismatch) }
        dao.upsert(next); return next
    }
}
