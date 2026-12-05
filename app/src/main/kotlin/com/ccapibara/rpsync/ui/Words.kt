package com.ccapibara.rpsync.ui

import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.domain.BackupMode
import com.ccapibara.rpsync.domain.MediaKind
import com.ccapibara.rpsync.domain.MediaTypes
import com.ccapibara.rpsync.domain.PhotoKey
import com.ccapibara.rpsync.domain.PhotoState
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Libellés « humains » de l'interface : ni sigles, ni états internes, ni codes HTTP.
 * Issu du test utilisateur synthétique (docs/ux-test-2026-12-05.md) : dates ISO, « DOWNLOADED »,
 * « HTTP 503 » et chemins /ccapi étaient incompris des trois testeurs.
 */
object Words {
    private val FR = Locale.FRANCE
    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM", FR)
    private val DAY_Y = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", FR)
    private val FULL = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy 'à' HH:mm", FR)

    /** « Aujourd'hui », « Hier », « jeudi 3 décembre » (+ année si autre année). */
    fun day(dayKey: String?, today: LocalDate = LocalDate.now()): String {
        val d = dayKey?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return "Date inconnue"
        return when (d) {
            today -> "Aujourd'hui"
            today.minusDays(1) -> "Hier"
            else -> (if (d.year == today.year) DAY else DAY_Y).format(d).replaceFirstChar { it.titlecase(FR) }
        }
    }

    /** « jeudi 4 décembre 2026 à 14:32 », ou null si la date de prise de vue est inconnue. */
    fun captured(captureDate: String?): String? = PhotoKey.sortableDate(captureDate)
        ?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
        ?.let { FULL.format(it).replaceFirstChar { c -> c.titlecase(FR) } }

    fun count(n: Int, kind: String = "photo") = if (n <= 1) "$n $kind" else "$n ${kind}s"

    fun size(bytes: Long?): String? = bytes?.takeIf { it > 0 }?.let {
        if (it < 1_000_000) "%d Ko".format(FR, it / 1000) else "%.1f Mo".format(FR, it / 1_000_000.0)
    }

    fun isVideo(p: PhotoEntity) = MediaTypes.kind(p.ext) == MediaKind.VIDEO
    fun isRaw(p: PhotoEntity) = MediaTypes.kind(p.ext) == MediaKind.RAW

    /** Où se trouve l'élément, en une phrase : répond à « est-ce en sécurité ? ». */
    fun where(p: PhotoEntity, mode: BackupMode): String = when (p.state) {
        PhotoState.FAILED -> "Problème : " + error(p.lastError)
        PhotoState.VERIFIED -> "Sauvegardée sur kDrive (vérifié) et sur l'appareil photo"
        PhotoState.UPLOADING, PhotoState.UPLOADED -> "Sur ce téléphone · envoi vers kDrive en cours"
        PhotoState.DOWNLOADING -> "Copie depuis l'appareil photo en cours"
        PhotoState.DOWNLOADED -> when {
            p.localDeletedAt != null -> "Sur l'appareil photo seulement (copie du téléphone libérée)"
            mode == BackupMode.KDRIVE_APP -> "Sur ce téléphone · l'app kDrive doit l'envoyer (non vérifiable ici)"
            mode == BackupMode.WEBDAV -> "Sur ce téléphone · pas encore envoyée sur kDrive"
            else -> "Sur ce téléphone et l'appareil photo · pas de copie en ligne"
        }
        PhotoState.DISCOVERED -> "Seulement sur l'appareil photo"
    }

    /** Message d'erreur stocké (technique) → phrase compréhensible. */
    fun error(raw: String?): String {
        val e = raw.orEmpty().lowercase()
        return when {
            raw.isNullOrBlank() -> "erreur inconnue"
            "503" in e || "busy" in e || "occupé" in e -> "l'appareil photo était occupé"
            "404" in e || "introuvable" in e || "absent de la carte" in e -> "le fichier n'est plus sur la carte"
            "déconnecté" in e || "timeout" in e || "délai" in e || "connexion" in e || "connect" in e -> "la connexion avec l'appareil photo a été perdue"
            "401" in e || "403" in e -> "kDrive a refusé l'identifiant ou le mot de passe"
            "507" in e || "quota" in e -> "kDrive est plein"
            "espace" in e || "space" in e -> "plus de place sur le téléphone"
            else -> "erreur inattendue"
        }
    }

    /** Ce que fera « Réessayer », selon la connexion. */
    fun retryHint(connected: Boolean) =
        if (connected) "Nouvel essai lancé." else "Nouvel essai dès que l'appareil photo sera connecté."

    fun mode(m: BackupMode) = when (m) {
        BackupMode.MANUAL -> "Manuel"
        BackupMode.KDRIVE_APP -> "Avec l'app kDrive"
        BackupMode.WEBDAV -> "Directement vers kDrive"
    }
}
