package com.ccapibara.rpsync.data.backup

import android.net.Uri
import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.data.media.LocalMediaStore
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

/** Interface commune aux trois modes de backup. */
interface BackupTarget {
    val mode: BackupMode
    /** Téléchargement automatique depuis le boîtier dès qu'il est joignable. */
    val autoDownload: Boolean
    /** Suppression locale automatique autorisée (upload confirmé). */
    val allowsLocalCleanup: Boolean
    /** Explication affichée dans l'UI. */
    val statusNote: String
}

object ManualTarget : BackupTarget {
    override val mode = BackupMode.MANUAL
    override val autoDownload = false
    override val allowsLocalCleanup = false
    override val statusNote = "Aucun backup automatique : sélectionnez des photos et partagez-les en « Original »."
}

object KDriveAppTarget : BackupTarget {
    override val mode = BackupMode.KDRIVE_APP
    override val autoDownload = true
    override val allowsLocalCleanup = false
    override val statusNote = "Backup délégué à l'app kDrive, non vérifié (sauf PROPFIND si identifiants WebDAV renseignés)."
}

object WebDavTarget : BackupTarget {
    override val mode = BackupMode.WEBDAV
    override val autoDownload = true
    override val allowsLocalCleanup = true
    override val statusNote = "Upload direct WebDAV, vérifié par PROPFIND. Désactivez la synchro kDrive sur ce dossier."
}

fun targetFor(mode: BackupMode): BackupTarget = when (mode) {
    BackupMode.MANUAL -> ManualTarget
    BackupMode.KDRIVE_APP -> KDriveAppTarget
    BackupMode.WEBDAV -> WebDavTarget
}

class MissingCredentialsException : IOException("identifiants kDrive non renseignés")
class NoInternetException(cell: Boolean) : IOException(if (cell) "aucun réseau Internet (Wi-Fi validé ou cellulaire)" else "aucun Wi-Fi avec Internet (cellulaire non autorisé)")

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
    private val local: LocalMediaStore,
) {
    fun hasCredentials(s: Settings) = s.kdriveId.isNotBlank() && s.kdriveEmail.isNotBlank() &&
        secrets.present.value[SecretStore.Key.KDRIVE_APP_PASSWORD] == true

    suspend fun open(): DavSession {
        val s = settings.current()
        val pw = secrets.get(SecretStore.Key.KDRIVE_APP_PASSWORD)
        if (s.kdriveId.isBlank() || s.kdriveEmail.isBlank() || pw.isNullOrEmpty()) throw MissingCredentialsException()
        val h = net.internetNetwork(s.allowCellularUpload) ?: throw NoInternetException(s.allowCellularUpload)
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
     * Upload d'un fichier DOWNLOADED (mode 2). Idempotent :
     *  - le chemin distant est persisté AVANT le PUT ;
     *  - si la cible existe déjà avec la même taille ET que c'est notre chemin persisté → reprise : UPLOADED ;
     *  - sinon collision → suffixe _1, _2… ; If-None-Match: * empêche tout écrasement.
     */
    suspend fun upload(sess: DavSession, p0: PhotoEntity, onProgress: (Long) -> Unit): PhotoEntity {
        var p = p0.transition(StateEvent.StartUpload); dao.upsert(p)
        try {
            val s = settings.current()
            val uri = Uri.parse(p.localUri ?: throw IOException("fichier local absent"))
            val size = local.size(uri) ?: throw IOException("fichier local supprimé")
            val dir = RemotePathPlanner.dir(s.remoteRoot, p.dayKey ?: LocalDate.now().toString())
            val key = dir.joinToString("/")
            if (key !in dirsDone) { sess.client.ensureDirs(dir); dirsDone += key }
            var attempt = 0
            while (true) {
                val name = RemotePathPlanner.candidate(p.name, attempt)
                val path = dir + name
                val full = RemotePathPlanner.join(path)
                val st = sess.client.propfind(path)
                if (st != null) {
                    if (st.size == size && p.remotePath == full) { AppLog.i("Upload", "${p.name} déjà présent (reprise)"); break }
                    attempt++; if (attempt > 50) throw IOException("trop de collisions pour ${p.name}"); continue
                }
                p = p.copy(remotePath = full); dao.upsert(p)
                val created = sess.client.put(path, size, MediaTypes.mime(p.ext), { local.open(uri) ?: throw IOException("lecture locale impossible") }, onProgress)
                if (created) break
                attempt++   // 412 : apparu entre-temps, on suffixe
            }
            p = p.transition(StateEvent.UploadOk); dao.upsert(p)
            return verify(sess, p, size)
        } catch (e: Exception) {
            val reason = (e as? WebDavException)?.let { "${it.code} : ${it.reason}" } ?: (e.message ?: e.javaClass.simpleName)
            dao.upsert((dao.get(p.uid) ?: p).let { if (it.state == PhotoState.UPLOADING || it.state == PhotoState.UPLOADED) it.transition(StateEvent.Failure(reason)) else it })
            throw e
        }
    }

    /** PROPFIND Depth 0 : taille distante identique → VERIFIED. */
    suspend fun verify(sess: DavSession, p: PhotoEntity, localSize: Long): PhotoEntity {
        val path = p.remotePath?.trim('/')?.split('/') ?: return p
        val st = sess.client.propfind(path)
        val next = if (st?.size == localSize) p.copy(verifiedAt = System.currentTimeMillis()).transition(StateEvent.Verified)
        else { AppLog.w("Verify", "${p.name} : distant=${st?.size} local=$localSize"); p.transition(StateEvent.VerifyMismatch) }
        dao.upsert(next); return next
    }

    /**
     * Mode 1 : vérifie la présence du fichier déposé par l'app kDrive (structure distante non connue :
     * on teste {dossier}/{nom} puis {dossier}/{YYYY-MM-DD}/{nom}). Aucun upload.
     */
    suspend fun verifyDelegated(sess: DavSession, p: PhotoEntity): Boolean {
        val s = settings.current()
        val base = s.kdriveAppRemoteFolder.split('/').filter { it.isNotBlank() }
        if (base.isEmpty()) return false
        val size = p.localUri?.let { local.size(Uri.parse(it)) } ?: p.localSize ?: return false
        for (cand in listOfNotNull(base + p.name, p.dayKey?.let { base + it + p.name })) {
            val st = sess.client.propfind(cand)
            if (st?.size == size) {
                dao.upsert(p.copy(remotePath = RemotePathPlanner.join(cand), verifiedAt = System.currentTimeMillis()).transition(StateEvent.Verified))
                return true
            }
        }
        return false
    }
}
