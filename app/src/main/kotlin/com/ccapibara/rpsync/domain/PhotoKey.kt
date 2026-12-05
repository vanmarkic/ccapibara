package com.ccapibara.rpsync.domain

import java.security.MessageDigest

/**
 * Clé d'unicité : chemin sur la carte + taille + date de prise de vue.
 * Tant que taille/date ne sont pas connues (pas encore de ?kind=info), la clé est provisoire
 * (préfixe "p:") et sera remplacée par la clé définitive.
 */
object PhotoKey {
    fun provisional(cardPath: String) = "p:" + sha(cardPath)
    fun final(cardPath: String, size: Long, captureDate: String) = "k:" + sha("$cardPath|$size|$captureDate")
    fun isProvisional(uid: String) = uid.startsWith("p:")

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        .take(16).joinToString("") { "%02x".format(it) }

    private val DAY = Regex("""(\d{4})[-:/](\d{2})[-:/](\d{2})""")

    /** "YYYY-MM-DD" depuis une date de format inconnu (CCAPI non confirmée), ou null. */
    fun dayKey(date: String?): String? = date?.let { DAY.find(it) }?.let { m ->
        val (y, mo, d) = m.destructured; "$y-$mo-$d"
    }

    fun extension(path: String) = path.substringAfterLast('/').substringAfterLast('.', "").uppercase()
    fun fileName(path: String) = path.substringAfterLast('/')
    fun baseName(path: String) = fileName(path).substringBeforeLast('.')
}

enum class MediaKind { JPEG, RAW, VIDEO, OTHER }

object MediaTypes {
    const val CR3_MIME = "image/x-canon-cr3"
    fun kind(ext: String) = when (ext.uppercase()) {
        "JPG", "JPEG" -> MediaKind.JPEG
        "CR3", "CR2" -> MediaKind.RAW
        "MP4", "MOV" -> MediaKind.VIDEO
        else -> MediaKind.OTHER
    }
    fun mime(ext: String) = when (ext.uppercase()) {
        "JPG", "JPEG" -> "image/jpeg"
        "CR3" -> CR3_MIME
        "CR2" -> "image/x-canon-cr2"
        "MP4" -> "video/mp4"
        "MOV" -> "video/quicktime"
        "HIF", "HEIF", "HEIC" -> "image/heif"
        else -> "application/octet-stream"
    }

    /** Type global d'un partage multiple : identique, sinon "famille/*", sinon "*/*". */
    fun globalType(mimes: Collection<String>): String {
        val set = mimes.toSet()
        if (set.size == 1) return set.first()
        val families = set.map { it.substringBefore('/') }.toSet()
        return if (families.size == 1) families.first() + "/*" else "*/*"
    }
}
