package com.ccapibara.rpsync.data.backup

import com.ccapibara.rpsync.data.webdav.WebDavClient
import com.ccapibara.rpsync.domain.signature.Signature
import com.ccapibara.rpsync.domain.signature.SignatureCodec

/**
 * {racine}/EOS RP/.rpsync/signature.json, partagé avec le client macOS (format SignatureCodec v1).
 * Écriture conditionnelle : If-Match sur l'ETag connu, If-None-Match: * à la création ; 412 → relire et réappliquer
 * (la modification locale la plus récente l'emporte, sans écraser à l'aveugle une version jamais lue).
 */
class SignatureFile(private val client: WebDavClient, root: String) {
    val dir = root.split('/').filter { it.isNotBlank() } + listOf("EOS RP", ".rpsync")
    private val path = dir + "signature.json"

    data class Remote(val signature: Signature?, val text: String, val etag: String?)

    /** null si le fichier n'existe pas ; signature null si son format est inconnu (version future). */
    suspend fun read(): Remote? = client.getWithEtag(path)?.let { f -> f.bytes.decodeToString().let { Remote(SignatureCodec.decode(it), it, f.etag) } }

    /** Écrit [s] ; renvoie l'ETag obtenu (peut être null si le serveur n'en donne pas). */
    suspend fun write(s: Signature, knownEtag: String?): String? {
        client.ensureDirs(dir)
        val bytes = SignatureCodec.encode(s).toByteArray()
        var etag = knownEtag
        repeat(3) {
            if (client.putConditional(path, bytes, "application/json", etag)) return client.etag(path)
            etag = read()?.etag   // 412 : le Mac (ou une autre session) a écrit entre-temps → relire, puis réappliquer
        }
        throw java.io.IOException("signature.json : modifications concurrentes répétées")
    }
}
