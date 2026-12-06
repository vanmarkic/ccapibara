package com.ccapibara.rpsync.work

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.ccapibara.rpsync.domain.BackupMode
import java.util.concurrent.TimeUnit

object WorkScheduling {
    const val SYNC = "sync"; const val CLEANUP = "cleanup"

    fun enqueueSync(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniqueWork(SYNC, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<SyncWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
    }

    /** Planifications permanentes selon le mode (appelé au démarrage et au changement de mode). */
    fun applyMode(ctx: Context, mode: BackupMode, allowCellular: Boolean) {
        val wm = WorkManager.getInstance(ctx)
        wm.enqueueUniquePeriodicWork(CLEANUP, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<CleanupWorker>(1, TimeUnit.DAYS).build())
        // tâches d'avant la 0.4 (upload depuis une copie locale, vérification du mode app kDrive) : retirées
        listOf("upload", "verify", "verify-periodic").forEach(wm::cancelUniqueWork)
        if (mode == BackupMode.WEBDAV) enqueueSync(ctx)
        // Réveil quand un Wi-Fi apparaît (le boîtier peut-être) : PendingIntent, fonctionne en arrière-plan.
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val pi = PendingIntent.getBroadcast(ctx, 7, Intent(ctx, WifiAvailableReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        runCatching { cm.unregisterNetworkCallback(pi) }
        if (mode != BackupMode.MANUAL) runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), pi)
        }
    }
}

class WifiAvailableReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { WorkScheduling.enqueueSync(context) }
}
