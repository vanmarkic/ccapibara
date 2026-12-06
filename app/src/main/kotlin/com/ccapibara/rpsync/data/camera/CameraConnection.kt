package com.ccapibara.rpsync.data.camera

import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.net.HttpClients
import com.ccapibara.rpsync.data.net.NetHandle
import com.ccapibara.rpsync.data.net.NetworkProvider
import com.ccapibara.rpsync.data.settings.SecretStore
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.di.AppScope
import com.ccapibara.rpsync.scheduler.CameraRequestScheduler
import com.ccapibara.rpsync.scheduler.SchedulerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import javax.inject.Inject
import javax.inject.Singleton

sealed interface CameraState {
    data object Idle : CameraState
    data class Connecting(val step: String) : CameraState
    data class Connected(val host: String, val model: String?) : CameraState
    data class Reconnecting(val reason: String, val attempt: Int) : CameraState
}

/**
 * Connexion au boîtier, maintenue tant qu'au moins un utilisateur (galerie visible, synchro) la demande.
 * Reconnexion automatique avec backoff ; la perte de connexion ne vide rien (le cache reste affiché).
 */
@Singleton
class CameraConnection @Inject constructor(
    private val net: NetworkProvider,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    val scheduler: CameraRequestScheduler,
    @AppScope private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<CameraState>(CameraState.Idle)
    val state: StateFlow<CameraState> = _state.asStateFlow()

    @Volatile private var endpoint: CameraEndpoint? = null
    @Volatile var capabilities: Capabilities? = null; private set
    @Volatile var cameraId: String? = null; private set
    val ccapi = CcapiClient(scheduler) { endpoint }
    /** Fichiers de la carte en Wi-Fi, par chemin normalisé (première racine « contents » découverte). */
    val transport = WifiTransport(ccapi) { capabilities?.contentsRoots?.firstOrNull() }

    private var users = 0
    private var loop: Job? = null
    private var stopJob: Job? = null
    private val lock = Any()

    init { scheduler.healthCheck = { ccapi.ping() } }

    /** Demande la connexion ; appeler le résultat pour la relâcher. */
    fun acquire(who: String): () -> Unit {
        synchronized(lock) {
            users++; stopJob?.cancel()
            if (loop?.isActive != true) loop = scope.launch { runLoop() }
        }
        AppLog.d("Camera", "acquire $who → $users")
        var released = false
        return {
            synchronized(lock) {
                if (!released) {
                    released = true; users--
                    if (users == 0) stopJob = scope.launch { delay(20_000); synchronized(lock) { if (users == 0) loop?.cancel() } }
                }
            }
        }
    }

    suspend fun awaitConnected(timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) { state.first { it is CameraState.Connected } } != null

    val isConnected get() = state.value is CameraState.Connected

    private suspend fun runLoop() {
        var attempt = 0
        var handle: NetHandle? = null
        try {
            while (scope.isActive) {
                val s = settings.current()
                scheduler.config = SchedulerConfig(maxConcurrency = s.schedMaxConcurrency, lowLatencyFactor = s.schedLowFactor,
                    highLatencyFactor = s.schedHighFactor, breakerThreshold = s.schedBreakerThreshold)
                _state.value = if (attempt == 0) CameraState.Connecting("réseau Wi-Fi") else _state.value
                handle?.release()
                handle = net.cameraNetwork(s.cameraSsid.ifBlank { null }, secrets.get(SecretStore.Key.WIFI_PASSWORD))
                val host = s.cameraHost.ifBlank { handle?.gateway() ?: "" }
                if (handle == null || host.isBlank()) {
                    attempt++; _state.value = CameraState.Reconnecting(if (handle == null) "Wi-Fi du boîtier introuvable" else "IP du boîtier inconnue", attempt)
                    delay(backoff(attempt)); continue
                }
                _state.value = CameraState.Connecting("GET /ccapi sur $host")
                endpoint = CameraEndpoint(HttpClients.camera(handle.network, host),
                    HttpUrl.Builder().scheme("http").host(host).port(s.cameraPort).build())
                if (!ccapi.ping()) {
                    endpoint = null; attempt++
                    _state.value = CameraState.Reconnecting("le boîtier ne répond pas sur $host:${s.cameraPort}", attempt)
                    delay(backoff(attempt)); continue
                }
                cameraId = "$host:${s.cameraPort}"
                scheduler.reset(settings.cameraProfile(cameraId!!))
                scheduler.onReconnected()
                capabilities = runCatching { ccapi.discover() }.onFailure { AppLog.w("Camera", "découverte échouée", it) }.getOrNull()
                attempt = 0
                _state.value = CameraState.Connected(host, capabilities?.model)
                AppLog.i("Camera", "connecté à $host (${capabilities?.model ?: "modèle ?"})")

                // Surveillance : perte du réseau, ou boîtier muet (disjoncteur ouvert longtemps).
                // Keep-alive : ping régulier pour empêcher autopoweroff (30s) / displayoff (15s).
                var silent = 0
                var lastActivity = System.currentTimeMillis()
                while (scope.isActive) {
                    delay(5_000)
                    cameraId?.let { settings.saveCameraProfile(it, scheduler.profile()) }
                    if (handle.lost.value) break
                    if (scheduler.stats.value.breaker == com.ccapibara.rpsync.scheduler.BreakerState.OPEN) {
                        if (++silent >= 12) break
                    } else {
                        silent = 0
                        val now = System.currentTimeMillis()
                        val idle = scheduler.stats.value.inFlight.values.sum() == 0
                        if (idle && now - lastActivity >= scheduler.config.keepAliveIntervalMs) {
                            runCatching { ccapi.ping() }
                            lastActivity = now
                        } else if (!idle) {
                            lastActivity = now
                        }
                    }
                }
                endpoint = null; attempt = 1
                _state.value = CameraState.Reconnecting("connexion perdue", attempt)
                AppLog.w("Camera", "connexion perdue")
            }
        } finally {
            cameraId?.let { id -> runCatching { settings.saveCameraProfile(id, scheduler.profile()) } }
            endpoint = null; handle?.release()
            _state.value = CameraState.Idle
        }
    }

    private fun backoff(attempt: Int) = (1_000L shl (attempt - 1).coerceAtMost(5)).coerceAtMost(30_000)
}
