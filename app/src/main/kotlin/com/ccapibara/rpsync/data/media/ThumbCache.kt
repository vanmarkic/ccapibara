package com.ccapibara.rpsync.data.media

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cache disque persistant (hors cache système, donc jamais purgé par Android) des vignettes et aperçus,
 * clé = uid (chemin + taille + date). Conservé même après suppression locale des originaux.
 */
@Singleton
class ThumbCache @Inject constructor(@ApplicationContext context: Context) {
    /** THUMB : vignettes REDRESSÉES (dossier v2) ; LEGACY_THUMB : vignettes d'avant la 0.6.2, peut-être couchées. */
    enum class Kind(val dir: String) { THUMB("thumbs2"), LEGACY_THUMB("thumbs"), DISPLAY("previews"), EMBEDDED("embedded") }

    private val root = File(context.filesDir, "media-cache")
    init { Kind.entries.forEach { File(root, it.dir).mkdirs() } }

    private fun safe(uid: String) = uid.replace(Regex("[^A-Za-z0-9_-]"), "_")
    fun file(uid: String, kind: Kind) = File(File(root, kind.dir), safe(uid) + ".jpg")
    fun has(uid: String, kind: Kind) = file(uid, kind).let { it.isFile && it.length() > 0 }

    /** Écriture atomique : .part puis renommage. */
    fun put(uid: String, kind: Kind, bytes: ByteArray): File {
        val f = file(uid, kind); val tmp = File(f.parentFile, f.name + ".part")
        tmp.writeBytes(bytes); if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        return f
    }

    fun rename(oldUid: String, newUid: String) {
        if (oldUid == newUid) return
        Kind.entries.forEach { k -> val o = file(oldUid, k); if (o.exists()) { val n = file(newUid, k); if (!n.exists()) o.renameTo(n) else o.delete() } }
    }

    /** Depuis la 0.4, seules les vignettes restent sur le téléphone : aperçus et JPEG embarqués d'avant sont effacés. */
    fun purgeNonThumbs() = listOf(Kind.DISPLAY, Kind.EMBEDDED).forEach { File(root, it.dir).listFiles()?.forEach(File::delete) }

    fun sizeBytes() = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}
