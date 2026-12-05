package com.ccapibara.rpsync.data.settings

import android.content.Context
import android.util.Base64
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Secrets (mot de passe d'application kDrive, mot de passe Wi-Fi du boîtier) chiffrés en AES-256-GCM
 * par Tink ; la clé Tink est elle-même chiffrée par une clé maîtresse de l'Android Keystore.
 */
@Singleton
class SecretStore @Inject constructor(@ApplicationContext private val context: Context) {
    enum class Key(val id: String) { KDRIVE_APP_PASSWORD("kdrive_pw"), WIFI_PASSWORD("wifi_pw") }

    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)
    private val aead: Aead by lazy {
        AeadConfig.register()
        AndroidKeysetManager.Builder()
            .withSharedPref(context, "tink_keyset", "tink_prefs")
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri("android-keystore://rpsync_master_key")
            .build().keysetHandle
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }
    private val _present = MutableStateFlow(Key.entries.associateWith { prefs.contains(it.id) })
    /** Présence (jamais la valeur) pour l'UI. */
    val present: StateFlow<Map<Key, Boolean>> = _present

    fun get(k: Key): String? = prefs.getString(k.id, null)?.let {
        runCatching { String(aead.decrypt(Base64.decode(it, Base64.NO_WRAP), k.id.toByteArray())) }.getOrNull()
    }

    fun put(k: Key, value: String?) {
        if (value.isNullOrEmpty()) prefs.edit().remove(k.id).apply()
        else prefs.edit().putString(k.id, Base64.encodeToString(aead.encrypt(value.toByteArray(), k.id.toByteArray()), Base64.NO_WRAP)).apply()
        _present.value = Key.entries.associateWith { prefs.contains(it.id) }
    }
}
