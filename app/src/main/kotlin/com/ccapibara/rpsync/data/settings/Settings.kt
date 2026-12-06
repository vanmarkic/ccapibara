package com.ccapibara.rpsync.data.settings

import com.ccapibara.rpsync.domain.BackupMode

/** Réglages non secrets (DataStore). Les secrets passent par SecretStore. */
data class Settings(
    val mode: BackupMode = BackupMode.MANUAL,
    /** Dossier relatif dans le stockage partagé (MediaStore RELATIVE_PATH). */
    val localFolder: String = "Pictures/EOS RP",
    val backupJpg: Boolean = true,
    val backupRaw: Boolean = true,
    val backupVideo: Boolean = true,
    // Boîtier
    val cameraHost: String = "",
    val cameraPort: Int = 8080,          // HYPOTHÈSE à confirmer en phase 0
    val cameraSsid: String = "",
    // kDrive / WebDAV
    val kdriveId: String = "",
    val kdriveEmail: String = "",
    val remoteRoot: String = "/Photos",
    /** Mode 1 : dossier distant où l'app kDrive dépose la synchro photo (pour la vérification PROPFIND). */
    val kdriveAppRemoteFolder: String = "",
    val deleteLocalAfterVerified: Boolean = true,
    val deleteAfterDays: Int = 30,
    val allowCellularUpload: Boolean = false,
    // Scheduler (écran de debug)
    val schedMaxConcurrency: Int = 5,
    val schedLowFactor: Double = 1.5,
    val schedHighFactor: Double = 4.0,
    val schedBreakerThreshold: Int = 5,
    /** Colonnes de la galerie (pincer pour changer). */
    val gridColumns: Int = 4,
    /** Signature de retouche (format v1, cf. SignatureCodec) ; null = signature par défaut. */
    val signatureJson: String? = null,
    /** ETag de signature.json sur kDrive à la dernière synchro ; modification locale pas encore envoyée. */
    val signatureEtag: String? = null,
    val signatureDirty: Boolean = false,
) {
    val webDavUrl get() = if (kdriveId.isBlank()) "" else "https://${kdriveId.trim()}.connect.kdrive.infomaniak.com"
    fun backsUp(ext: String) = when (com.ccapibara.rpsync.domain.MediaTypes.kind(ext)) {
        com.ccapibara.rpsync.domain.MediaKind.JPEG -> backupJpg
        com.ccapibara.rpsync.domain.MediaKind.RAW -> backupRaw
        com.ccapibara.rpsync.domain.MediaKind.VIDEO -> backupVideo
        com.ccapibara.rpsync.domain.MediaKind.OTHER -> false
    }
}
