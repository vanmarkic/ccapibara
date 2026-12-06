package com.ccapibara.rpsync.data.camera

import com.ccapibara.rpsync.domain.CardPath
import com.ccapibara.rpsync.scheduler.Priority
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Accès aux fichiers de la carte, indépendamment du transport (Wi-Fi CCAPI ou USB PTP).
 * Tous les chemins sont NORMALISÉS (« sd/100CANON/IMG_4739.JPG », cf. [CardPath]). Lecture seule.
 */
interface CameraTransport {
    val label: String
    suspend fun thumbnail(norm: String, priority: Priority): ByteArray
    /** Aperçu plein écran : grand aperçu si le transport en a un, sinon la vignette. */
    suspend fun preview(norm: String, priority: Priority): ByteArray
    suspend fun download(norm: String, out: OutputStream, priority: Priority, onProgress: (Long, Long?) -> Unit, resumeFrom: Long = 0): DownloadResult
}

/** Wi-Fi : chemin normalisé → chemin CCAPI sous la racine « …/contents » découverte. */
class WifiTransport(private val ccapi: CcapiClient, private val contentsRoot: () -> String?) : CameraTransport {
    override val label = "Wi-Fi"
    fun address(norm: String) = CardPath.toCcapi(contentsRoot() ?: throw NotConnectedException(), norm)
    override suspend fun thumbnail(norm: String, priority: Priority) = ccapi.variant(address(norm), Variant.THUMBNAIL, priority)
    override suspend fun preview(norm: String, priority: Priority) = ccapi.displayOrFallback(address(norm), priority)
    override suspend fun download(norm: String, out: OutputStream, priority: Priority, onProgress: (Long, Long?) -> Unit, resumeFrom: Long) =
        ccapi.download(address(norm), out, priority, onProgress, resumeFrom)
}

/** Transport actif. L'USB, quand il existera, passera avant le Wi-Fi. */
@Singleton
class CameraSource @Inject constructor(private val wifi: CameraConnection) {
    fun active(): CameraTransport? = if (wifi.isConnected) wifi.transport else null
    val isConnected get() = active() != null
}
