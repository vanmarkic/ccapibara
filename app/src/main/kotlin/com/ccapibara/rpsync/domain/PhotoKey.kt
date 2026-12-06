package com.ccapibara.rpsync.domain

import java.security.MessageDigest

/**
 * Clé d'unicité, contrat v2 commun avec macOS : "k:" + hex minuscule des 16 premiers octets de
 * SHA-256(UTF-8 de « cheminNormalisé|taille|dateNormalisée »), cf. [CardPath], [CardDate].
 * Tant que taille/date ne sont pas connues, la clé est provisoire : "p:" + même hachage du chemin normalisé.
 * Les appelants DOIVENT passer des valeurs normalisées.
 */
object PhotoKey {
    fun provisional(cardPath: String) = "p:" + sha(cardPath)
    fun final(cardPath: String, size: Long, captureDate: String) = "k:" + sha("$cardPath|$size|$captureDate")
    fun isProvisional(uid: String) = uid.startsWith("p:")

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        .take(16).joinToString("") { "%02x".format(it) }

    private val DAY = Regex("""(\d{4})[-:/](\d{2})[-:/](\d{2})""")

    /** "YYYY-MM-DD" depuis une date de format inconnu (CCAPI non confirmée), ou null. */
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val RFC1123_DAY = Regex("""\b(\d{1,2}) ([A-Za-z]{3}) (\d{4})\b""")

    /**
     * Jour de prise de vue « YYYY-MM-DD ». Accepte EXIF/ISO et le format réel de la CCAPI
     * `lastmodifieddate` = "Sat, 05 Dec 2026 00:25:38 GMT" (RFC 1123, docs/ccapi-samples/json/file-info.json).
     * Le jour est pris tel qu'écrit, sans conversion de fuseau : l'horloge du boîtier est vraisemblablement
     * l'heure locale étiquetée « GMT » (non vérifié).
     */
    fun dayKey(date: String?): String? {
        if (date == null) return null
        DAY.find(date)?.let { m -> val (y, mo, d) = m.destructured; return "$y-$mo-$d" }
        return RFC1123_DAY.find(date)?.let { m ->
            val (d, mon, y) = m.destructured
            val mi = MONTHS.indexOf(mon.lowercase()).takeIf { it >= 0 } ?: return null
            "%s-%02d-%02d".format(y, mi + 1, d.toInt())
        }
    }

    private val TIME = Regex("""(?<!\d)(\d{2}):(\d{2}):(\d{2})(?!\d)""")

    /** Date triable « YYYY-MM-DDTHH:MM:SS » (même règle de fuseau que [dayKey]) ; null si illisible. */
    fun sortableDate(date: String?): String? {
        val day = dayKey(date) ?: return null
        val t = TIME.find(date!!)?.destructured?.let { (h, m, s) -> "$h:$m:$s" } ?: "00:00:00"
        return "${day}T$t"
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
