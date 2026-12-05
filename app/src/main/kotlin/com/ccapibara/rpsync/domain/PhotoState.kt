package com.ccapibara.rpsync.domain

/**
 * Machine à états d'un fichier.
 * DISCOVERED → DOWNLOADING → DOWNLOADED → UPLOADING → UPLOADED → VERIFIED, + FAILED.
 * FAILED mémorise l'étape où l'échec a eu lieu (failedFrom) pour reprendre au bon endroit.
 */
enum class PhotoState { DISCOVERED, DOWNLOADING, DOWNLOADED, UPLOADING, UPLOADED, VERIFIED, FAILED }

enum class BackupMode { MANUAL, KDRIVE_APP, WEBDAV }

data class StateSnapshot(
    val state: PhotoState,
    val attempts: Int = 0,
    val lastError: String? = null,
    val failedFrom: PhotoState? = null,
)

sealed interface StateEvent {
    data object StartDownload : StateEvent
    data object DownloadOk : StateEvent
    data object StartUpload : StateEvent
    data object UploadOk : StateEvent
    data object Verified : StateEvent
    /** Vérification distante négative (taille différente / absent) : on repart de DOWNLOADED. */
    data object VerifyMismatch : StateEvent
    data class Failure(val error: String) : StateEvent
    data object Retry : StateEvent
    /** Interruption (process tué) : un état transitoire revient à l'état stable précédent. */
    data object Interrupted : StateEvent
    /** Fichier local supprimé (nettoyage après VERIFIED) : l'état reste VERIFIED. */
}

class IllegalTransition(msg: String) : IllegalStateException(msg)

object PhotoStateMachine {
    fun next(s: StateSnapshot, e: StateEvent): StateSnapshot = when (e) {
        StateEvent.StartDownload -> s.require(PhotoState.DISCOVERED).copy(state = PhotoState.DOWNLOADING)
        StateEvent.DownloadOk -> s.require(PhotoState.DOWNLOADING).copy(state = PhotoState.DOWNLOADED, lastError = null)
        StateEvent.StartUpload -> s.require(PhotoState.DOWNLOADED).copy(state = PhotoState.UPLOADING)
        StateEvent.UploadOk -> s.require(PhotoState.UPLOADING).copy(state = PhotoState.UPLOADED, lastError = null)
        // Mode 1 : VERIFIED directement depuis DOWNLOADED (PROPFIND de contrôle, sans upload).
        StateEvent.Verified -> s.require(PhotoState.UPLOADED, PhotoState.DOWNLOADED).copy(state = PhotoState.VERIFIED, lastError = null)
        StateEvent.VerifyMismatch -> s.require(PhotoState.UPLOADED).copy(state = PhotoState.DOWNLOADED)
        is StateEvent.Failure -> {
            if (s.state == PhotoState.FAILED || s.state == PhotoState.VERIFIED) throw IllegalTransition("échec depuis ${s.state}")
            StateSnapshot(PhotoState.FAILED, s.attempts + 1, e.error, stableBefore(s.state))
        }
        StateEvent.Retry -> s.require(PhotoState.FAILED).copy(state = s.failedFrom ?: PhotoState.DISCOVERED)
        StateEvent.Interrupted -> s.copy(state = stableBefore(s.state))
    }

    /** État stable à partir duquel reprendre. */
    fun stableBefore(st: PhotoState) = when (st) {
        PhotoState.DOWNLOADING -> PhotoState.DISCOVERED
        PhotoState.UPLOADING -> PhotoState.DOWNLOADED
        else -> st
    }

    private fun StateSnapshot.require(vararg allowed: PhotoState): StateSnapshot {
        if (state !in allowed) throw IllegalTransition("$state → attendu ${allowed.joinToString()}")
        return this
    }

    /** L'état final attendu selon le mode (affichage / nettoyage). */
    fun isBackedUp(state: PhotoState, mode: BackupMode) = when (mode) {
        BackupMode.MANUAL -> false
        BackupMode.KDRIVE_APP -> state == PhotoState.VERIFIED
        BackupMode.WEBDAV -> state == PhotoState.VERIFIED
    }
}
