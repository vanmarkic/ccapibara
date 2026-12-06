package com.ccapibara.rpsync.data.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.mtp.MtpDevice
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.di.AppScope
import com.ccapibara.rpsync.domain.BackupMode
import com.ccapibara.rpsync.scheduler.CameraRequestScheduler
import com.ccapibara.rpsync.scheduler.SchedulerConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

sealed interface UsbState {
    data object None : UsbState
    data object WaitingPermission : UsbState
    data object Connecting : UsbState
    data class Connected(val model: String?, val files: Int) : UsbState
    data class Failed(val reason: String) : UsbState
}

/**
 * Appareil Canon branché en USB-C (USB Host + PTP). Prioritaire sur le Wi-Fi tant qu'il est connecté.
 * Autorisation : le filtre USB du manifeste fait proposer RP Sync au branchement (« toujours » = une seule fois) ;
 * sinon une demande explicite est faite. Lecture seule.
 */
@Singleton
class UsbConnection @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val dao: PhotoDao,
    private val settings: SettingsRepository,
    @AppScope private val scope: CoroutineScope,
) {
    private val usb = ctx.getSystemService(UsbManager::class.java)
    private val _state = MutableStateFlow<UsbState>(UsbState.None)
    val state: StateFlow<UsbState> = _state.asStateFlow()
    @Volatile var transport: UsbTransport? = null; private set
    private var device: UsbDevice? = null
    private var mtp: MtpDevice? = null
    // une transaction PTP à la fois : plafond 1 pour toutes les classes ; les priorités restent celles du Wi-Fi
    private val scheduler = CameraRequestScheduler(scope, SchedulerConfig(maxConcurrency = 1, initialSmallLimit = 1, maxMediumConcurrency = 1, maxLargeConcurrency = 1))
    val isConnected get() = _state.value is UsbState.Connected

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d = IntentCompat.getParcelableExtra(i, UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
            when (i.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED -> if (d.deviceName == device?.deviceName) close("débranché")
                ACTION_PERMISSION -> if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) open(d)
                    else _state.value = UsbState.Failed("Autorisation USB refusée")
            }
        }
    }

    fun start() {
        ContextCompat.registerReceiver(ctx, receiver, IntentFilter().apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED); addAction(ACTION_PERMISSION) },
            ContextCompat.RECEIVER_NOT_EXPORTED)
        usb.deviceList.values.firstOrNull(::isCanon)?.let(::onAttached)
    }

    /** Appelé au branchement (intent de l'activité) ou au démarrage. */
    fun onAttached(d: UsbDevice) {
        if (!isCanon(d) || isConnected) return
        if (usb.hasPermission(d)) open(d)
        else {
            _state.value = UsbState.WaitingPermission
            val pi = PendingIntent.getBroadcast(ctx, 0, Intent(ACTION_PERMISSION).setPackage(ctx.packageName), PendingIntent.FLAG_MUTABLE)
            usb.requestPermission(d, pi)
        }
    }

    private fun open(d: UsbDevice) = scope.launch {
        _state.value = UsbState.Connecting
        runCatching {
            val c = usb.openDevice(d) ?: error("ouverture USB impossible")
            val m = MtpDevice(d); if (!m.open(c)) { c.close(); error("session PTP refusée par l'appareil") }
            device = d; mtp = m
            val t = UsbTransport(MtpPtpSession(m), scheduler = scheduler); transport = t
            val n = refreshWith(t)
            _state.value = UsbState.Connected(m.deviceInfo?.model, n)
            AppLog.i("Usb", "connecté : ${m.deviceInfo?.model}, $n fichiers")
            if (com.ccapibara.rpsync.data.backup.targetFor(settings.current().mode).autoDownload) com.ccapibara.rpsync.work.WorkScheduling.enqueueSync(ctx)
        }.onFailure { e -> AppLog.w("Usb", "connexion échouée", e); close(e.message ?: "erreur USB") }
    }

    /** Relit la carte en USB ; renvoie le nombre de NOUVEAUX fichiers. */
    suspend fun refresh(): Int = transport?.let { refreshWith(it) } ?: 0

    private suspend fun refreshWith(t: UsbTransport): Int {
        val s = settings.current()
        val files = t.reindex()
        return UsbIndex.apply(dao, files) { ext -> s.mode != BackupMode.MANUAL && s.backsUp(ext) }
    }

    private fun close(reason: String) {
        transport = null; runCatching { mtp?.close() }; mtp = null; device = null
        _state.value = if (reason == "débranché") UsbState.None else UsbState.Failed(reason)
    }

    companion object {
        const val CANON_VENDOR_ID = 0x04A9
        private const val ACTION_PERMISSION = "com.ccapibara.rpsync.USB_PERMISSION"
        fun isCanon(d: UsbDevice) = d.vendorId == CANON_VENDOR_ID
    }
}
