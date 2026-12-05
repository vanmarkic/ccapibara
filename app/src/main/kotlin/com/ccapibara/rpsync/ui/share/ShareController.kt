package com.ccapibara.rpsync.ui.share

import android.content.Intent
import com.ccapibara.rpsync.data.backup.PhotoDownloader
import com.ccapibara.rpsync.data.camera.NotConnectedException
import com.ccapibara.rpsync.domain.SharePreset
import com.ccapibara.rpsync.share.ShareProgress
import com.ccapibara.rpsync.share.ShareRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface ShareUi {
    data object Idle : ShareUi
    data class Choosing(val uids: List<String>, val bytes: Long?, val hasRaw: Boolean, val hasVideo: Boolean) : ShareUi
    data class Preparing(val p: ShareProgress) : ShareUi
    data class Ready(val intent: Intent, val skipped: List<String>) : ShareUi
    data class Error(val title: String, val hint: String?, val retry: (() -> Unit)?) : ShareUi
}

/** Partage partagé par la galerie (sélection) et le plein écran (une photo). */
class ShareController(
    private val scope: CoroutineScope,
    private val share: ShareRepository,
    private val connected: () -> Boolean,
) {
    private val _ui = MutableStateFlow<ShareUi>(ShareUi.Idle)
    val ui = _ui.asStateFlow()
    private var job: Job? = null

    fun open(uids: List<String>, bytes: Long?, hasRaw: Boolean, hasVideo: Boolean) {
        if (uids.isNotEmpty()) _ui.value = ShareUi.Choosing(uids, bytes, hasRaw, hasVideo)
    }

    fun dismiss() { job?.cancel(); _ui.value = ShareUi.Idle }

    fun start(uids: List<String>, preset: SharePreset, stripGps: Boolean) {
        job?.cancel()
        _ui.value = ShareUi.Preparing(ShareProgress(0, uids.size, ""))
        val again = { start(uids, preset, stripGps) }
        job = scope.launch {
            try {
                val prepared = share.prepare(uids, preset, stripGps) { _ui.value = ShareUi.Preparing(it) }
                _ui.value = if (prepared.items.isEmpty()) notReachable(again)
                else ShareUi.Ready(ShareRepository.intent(prepared.items), prepared.skipped)
            } catch (e: CancellationException) { throw e }
            catch (e: NotConnectedException) { _ui.value = notReachable(again) }
            catch (e: Exception) {
                _ui.value = ShareUi.Error("L'envoi n'a pas pu être préparé", com.ccapibara.rpsync.ui.Words.error(PhotoDownloader.readable(e))
                    .replaceFirstChar { it.uppercase() } + ".", again)
            }
        }
    }

    // Cas le plus fréquent d'échec : les photos ne sont encore que sur l'appareil photo, hors de portée.
    private fun notReachable(again: () -> Unit) = if (!connected()) ShareUi.Error(
        "Ces photos sont encore sur l'appareil photo",
        "Allumez l'appareil, activez son Wi-Fi et connectez-y le téléphone, puis réessayez.", again,
    ) else ShareUi.Error("Aucune de ces photos n'a pu être récupérée", "Réessayez dans un instant.", again)

    fun launched() { _ui.value = ShareUi.Idle }
}
