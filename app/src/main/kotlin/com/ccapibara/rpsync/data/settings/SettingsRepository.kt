package com.ccapibara.rpsync.data.settings

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ccapibara.rpsync.domain.BackupMode
import com.ccapibara.rpsync.scheduler.CameraProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore by preferencesDataStore("settings")

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val context: Context) {
    private object K {
        val mode = stringPreferencesKey("mode")
        val localFolder = stringPreferencesKey("localFolder")
        val jpg = booleanPreferencesKey("jpg"); val raw = booleanPreferencesKey("raw"); val video = booleanPreferencesKey("video")
        val host = stringPreferencesKey("host"); val port = intPreferencesKey("port"); val ssid = stringPreferencesKey("ssid")
        val kid = stringPreferencesKey("kdriveId"); val email = stringPreferencesKey("email")
        val root = stringPreferencesKey("root"); val appFolder = stringPreferencesKey("appFolder")
        val del = booleanPreferencesKey("del"); val delDays = intPreferencesKey("delDays"); val cell = booleanPreferencesKey("cell")
        val sMax = intPreferencesKey("sMax"); val sLow = doublePreferencesKey("sLow"); val sHigh = doublePreferencesKey("sHigh")
        val sBrk = intPreferencesKey("sBrk")
        val grid = intPreferencesKey("gridColumns")
        val signature = stringPreferencesKey("signature")
        val sigEtag = stringPreferencesKey("signatureEtag")
        val sigDirty = booleanPreferencesKey("signatureDirty")
        // profil scheduler par boîtier
        fun profile(cam: String) = stringPreferencesKey("profile:$cam")
        fun lastHost(subnet: String) = stringPreferencesKey("lasthost:$subnet")
    }

    val settings: Flow<Settings> = context.dataStore.data.map { it.toSettings() }
    suspend fun current(): Settings = settings.first()

    private fun Preferences.toSettings(): Settings {
        val d = Settings()
        return Settings(
            mode = this[K.mode]?.let { runCatching { BackupMode.valueOf(it) }.getOrNull() } ?: d.mode,
            localFolder = this[K.localFolder] ?: d.localFolder,
            backupJpg = this[K.jpg] ?: d.backupJpg, backupRaw = this[K.raw] ?: d.backupRaw, backupVideo = this[K.video] ?: d.backupVideo,
            cameraHost = this[K.host] ?: d.cameraHost, cameraPort = this[K.port] ?: d.cameraPort, cameraSsid = this[K.ssid] ?: d.cameraSsid,
            kdriveId = this[K.kid] ?: d.kdriveId, kdriveEmail = this[K.email] ?: d.kdriveEmail,
            remoteRoot = this[K.root] ?: d.remoteRoot, kdriveAppRemoteFolder = this[K.appFolder] ?: d.kdriveAppRemoteFolder,
            deleteLocalAfterVerified = this[K.del] ?: d.deleteLocalAfterVerified, deleteAfterDays = this[K.delDays] ?: d.deleteAfterDays,
            allowCellularUpload = this[K.cell] ?: d.allowCellularUpload,
            schedMaxConcurrency = this[K.sMax] ?: d.schedMaxConcurrency, schedLowFactor = this[K.sLow] ?: d.schedLowFactor,
            schedHighFactor = this[K.sHigh] ?: d.schedHighFactor, schedBreakerThreshold = this[K.sBrk] ?: d.schedBreakerThreshold,
            gridColumns = this[K.grid] ?: d.gridColumns,
            signatureJson = this[K.signature] ?: d.signatureJson,
            signatureEtag = this[K.sigEtag], signatureDirty = this[K.sigDirty] ?: false,
        )
    }

    suspend fun update(f: (Settings) -> Settings) {
        context.dataStore.edit { p ->
            val s = f(p.toSettings())
            p[K.mode] = s.mode.name; p[K.localFolder] = s.localFolder.trim().trim('/')
            p[K.jpg] = s.backupJpg; p[K.raw] = s.backupRaw; p[K.video] = s.backupVideo
            p[K.host] = s.cameraHost.trim(); p[K.port] = s.cameraPort; p[K.ssid] = s.cameraSsid
            p[K.kid] = s.kdriveId.trim(); p[K.email] = s.kdriveEmail.trim()
            p[K.root] = s.remoteRoot; p[K.appFolder] = s.kdriveAppRemoteFolder
            p[K.del] = s.deleteLocalAfterVerified; p[K.delDays] = s.deleteAfterDays; p[K.cell] = s.allowCellularUpload
            p[K.sMax] = s.schedMaxConcurrency; p[K.sLow] = s.schedLowFactor; p[K.sHigh] = s.schedHighFactor; p[K.sBrk] = s.schedBreakerThreshold; p[K.grid] = s.gridColumns; s.signatureJson?.let { p[K.signature] = it }
            if (s.signatureEtag != null) p[K.sigEtag] = s.signatureEtag else p.remove(K.sigEtag); p[K.sigDirty] = s.signatureDirty
        }
    }

    /** Dernière adresse de l'appareil qui a répondu sur ce sous-réseau. */
    suspend fun lastHost(subnet: String): String? = context.dataStore.data.first()[K.lastHost(subnet)]
    suspend fun saveLastHost(subnet: String, host: String) { context.dataStore.edit { it[K.lastHost(subnet)] = host } }

    suspend fun cameraProfile(cameraId: String): CameraProfile? = context.dataStore.data.first()[K.profile(cameraId)]?.let {
        val p = it.split(';'); runCatching {
            CameraProfile(p[0].toInt(), p[1].toDoubleOrNull(), p[2].toInt(), p[3].toDoubleOrNull(),
                p.getOrNull(4)?.toIntOrNull(), p.getOrNull(5)?.toDoubleOrNull())
        }.getOrNull()
    }

    suspend fun saveCameraProfile(cameraId: String, p: CameraProfile) {
        context.dataStore.edit { it[K.profile(cameraId)] = "${p.smallLimit};${p.smallBaselineMs ?: ""};${p.largeLimit};${p.largeBaselineMs ?: ""};${p.mediumLimit ?: ""};${p.mediumBaselineMs ?: ""}" }
    }
}
