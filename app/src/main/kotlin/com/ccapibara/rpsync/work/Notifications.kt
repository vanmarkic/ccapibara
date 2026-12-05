package com.ccapibara.rpsync.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import com.ccapibara.rpsync.ui.MainActivity

object Notifications {
    const val CH_SYNC = "sync"
    const val CH_ALERT = "alerts"
    const val ID_SYNC = 1001
    const val ID_UPLOAD = 1002
    const val ID_ALERT = 2001

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SYNC, "Transferts", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Erreurs de backup", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun open(ctx: Context) = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java)
        .putExtra("route", "status").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)

    fun progress(ctx: Context, id: Int, title: String, text: String, done: Int, total: Int): ForegroundInfo {
        val n = NotificationCompat.Builder(ctx, CH_SYNC).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title).setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(open(ctx))
            .setProgress(total.coerceAtLeast(0), done.coerceAtLeast(0), total <= 0).build()
        return ForegroundInfo(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    fun alert(ctx: Context, title: String, text: String) {
        val n = NotificationCompat.Builder(ctx, CH_ALERT).setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open(ctx)).setAutoCancel(true).build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(ID_ALERT, n) }
    }
}
