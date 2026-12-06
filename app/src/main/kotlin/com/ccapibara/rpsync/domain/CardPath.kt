package com.ccapibara.rpsync.domain

/**
 * Chemin normalisé d'un fichier sur la carte, indépendant du transport (contrat de clé v2, commun avec macOS).
 * Forme : « sd/100CANON/IMG_4739.JPG ». La carte est en minuscules ; dossiers et fichiers gardent leur casse.
 */
object CardPath {
    private val CCAPI = Regex("""^/ccapi/[^/]+/contents/([^/]+)(/.*)?$""")

    /** Chemin CCAPI → chemin normalisé ; un chemin déjà normalisé est rendu tel quel ; null si ce n'est pas un contenu. */
    fun fromCcapi(path: String): String? {
        if (!path.startsWith("/")) return path.takeIf { it.isNotEmpty() }
        val m = CCAPI.find(path) ?: return null
        return m.groupValues[1].lowercase() + m.groupValues[2]
    }

    /** Chemin normalisé → chemin CCAPI, sous la racine « …/contents » annoncée par le boîtier. */
    fun toCcapi(contentsRoot: String, norm: String) = contentsRoot.trimEnd('/') + "/" + norm

    /**
     * PTP : stockage n° [storageIndex] (0 = premier StorageID croissant → « sd », puis « sd2 »…),
     * [relative] = chemin depuis la racine du stockage. « DCIM/ » n'est retiré qu'en tête.
     */
    fun fromPtp(storageIndex: Int, relative: String): String {
        val card = if (storageIndex == 0) "sd" else "sd${storageIndex + 1}"
        val rel = relative.trimStart('/').let { if (it.startsWith("DCIM/")) it.removePrefix("DCIM/") else it }
        return "$card/$rel"
    }

    fun dir(norm: String) = norm.substringBeforeLast('/', "")
}

/** Date normalisée « YYYY-MM-DDTHH:MM:SS », heure telle qu'écrite par le boîtier (aucune conversion de fuseau). */
object CardDate {
    /** CCAPI `lastmodifieddate` (RFC 1123, « GMT » ignoré : c'est l'heure locale de prise de vue, vérifié sur RP). */
    fun fromCcapi(raw: String?): String? = PhotoKey.sortableDate(raw)?.takeIf { raw != null && Regex("""\d{2}:\d{2}:\d{2}""").containsMatchIn(raw) }

    private val PTP = Regex("""^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})""")

    /** PTP `CaptureDate` / `ModificationDate` « YYYYMMDDThhmmss[.s][Z|±hhmm] » : dixièmes et fuseau ignorés. */
    fun fromPtp(raw: String?): String? = raw?.trim()?.let { PTP.find(it) }?.destructured
        ?.let { (y, mo, d, h, mi, s) -> "$y-$mo-${d}T$h:$mi:$s" }
}
