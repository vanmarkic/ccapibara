package com.ccapibara.rpsync.data.backup

import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.di.AppScope
import com.ccapibara.rpsync.domain.signature.SignatureCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Synchronise la signature avec signature.json sur kDrive (partagé avec le Mac).
 *  - lecture au premier plan : la version distante remplace la locale, sauf modification locale pas encore envoyée ;
 *  - écriture après chaque modification locale (marquée « à envoyer » jusqu'au succès, hors ligne compris).
 * Les écarts par photo et les exemples d'apprentissage restent locaux.
 */
@Singleton
class SignatureSync @Inject constructor(
    private val settings: SettingsRepository,
    private val dav: WebDavService,
    @AppScope private val scope: CoroutineScope,
) {
    private val lock = Mutex()
    private var lastPull = 0L

    /** Au retour au premier plan (au plus une fois par minute). */
    fun pullSoon() { if (System.currentTimeMillis() - lastPull > 60_000) { lastPull = System.currentTimeMillis(); scope.launch { sync() } } }

    /** Après une modification locale de la signature. */
    fun localChanged() = scope.launch { settings.update { it.copy(signatureDirty = true) }; sync() }

    suspend fun sync() = lock.withLock {
        val s = settings.current()
        if (!dav.hasCredentials(s)) return@withLock
        runCatching {
            dav.open().use { sess ->
                val f = SignatureFile(sess.client, s.remoteRoot)
                val local = SignatureCodec.decode(s.signatureJson)
                val remote = f.read()
                when {
                    s.signatureDirty || (remote == null && local != null) -> {
                        val etag = f.write(local ?: com.ccapibara.rpsync.domain.signature.Signature(), s.signatureEtag ?: remote?.etag)
                        settings.update { it.copy(signatureEtag = etag, signatureDirty = false) }
                        AppLog.i("Signature", "envoyée sur kDrive")
                    }
                    remote?.signature != null && remote.signature != local -> {
                        settings.update { it.copy(signatureJson = SignatureCodec.encode(remote.signature), signatureEtag = remote.etag) }
                        AppLog.i("Signature", "reçue de kDrive (Mac)")
                    }
                    remote != null && remote.signature == null -> AppLog.w("Signature", "signature.json d'un format inconnu : ignoré")
                    else -> {}
                }
            }
        }.onFailure { AppLog.w("Signature", "synchro impossible : ${it.message}") }
    }
}
