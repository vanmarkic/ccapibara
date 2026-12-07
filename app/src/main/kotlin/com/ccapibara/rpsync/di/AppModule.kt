package com.ccapibara.rpsync.di

import android.content.Context
import androidx.room.Room
import com.ccapibara.rpsync.data.camera.classifyCameraError
import com.ccapibara.rpsync.data.db.AppDatabase
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.scheduler.CameraRequestScheduler
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier @Retention(AnnotationRetention.BINARY) annotation class AppScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton @AppScope
    fun appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides @Singleton
    fun db(@ApplicationContext ctx: Context): AppDatabase =
        Room.databaseBuilder(ctx, AppDatabase::class.java, "rpsync.db")
            .addMigrations(com.ccapibara.rpsync.data.db.Migrations.keyV2(com.ccapibara.rpsync.data.media.ThumbCache(ctx)::rename),
                com.ccapibara.rpsync.data.db.Migrations.EDITS_2_3, com.ccapibara.rpsync.data.db.Migrations.SIGNATURE_3_4,
                com.ccapibara.rpsync.data.db.Migrations.ORIENTATION_4_5)
            .build()

    @Provides fun photoDao(db: AppDatabase): PhotoDao = db.photos()

    @Provides @Singleton
    fun scheduler(@AppScope scope: CoroutineScope) = CameraRequestScheduler(scope, classify = ::classifyCameraError)
}
