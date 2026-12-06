package com.ccapibara.rpsync

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.crossfade
import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.media.ThumbnailLoader
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.di.AppScope
import com.ccapibara.rpsync.work.Notifications
import com.ccapibara.rpsync.work.WorkScheduling
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class RpSyncApp : Application(), Configuration.Provider, SingletonImageLoader.Factory {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var thumbs: ThumbnailLoader
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var usb: com.ccapibara.rpsync.data.usb.UsbConnection
    @Inject @AppScope lateinit var scope: CoroutineScope

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        usb.start()   // appareil déjà branché au lancement + écoute du débranchement
        // rien de durable sur le téléphone : fichiers temporaires de partage et anciens aperçus effacés
        java.io.File(cacheDir, "share").deleteRecursively()
        com.ccapibara.rpsync.data.media.ThumbCache(this).purgeNonThumbs()
        AppLog.init(this)
        Notifications.createChannels(this)
        scope.launch {
            settings.settings.map { it.mode to it.allowCellularUpload }.distinctUntilChanged().collect { (mode, cell) ->
                WorkScheduling.applyMode(this@RpSyncApp, mode, cell)
            }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components { add(thumbs.Factory()) }
        .crossfade(false)
        .build()
}
