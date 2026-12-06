package com.ccapibara.rpsync.data.usb

import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.domain.CardPath
import com.ccapibara.rpsync.domain.PhotoKey

/**
 * Écrit dans l'index les fichiers vus en USB. En PTP, taille et date sont connues tout de suite :
 * la clé est définitive d'emblée (même clé qu'en Wi-Fi, contrat v2). Renvoie le nombre de nouvelles lignes.
 */
object UsbIndex {
    /** Même fichier à l'arrondi près (CaptureDate de la 0.3.0) ; une carte réutilisée diffère de bien plus. */
    fun closeDates(a: String?, b: String): Boolean = runCatching {
        kotlin.math.abs(java.time.Duration.between(java.time.LocalDateTime.parse(a), java.time.LocalDateTime.parse(b)).seconds) <= 2
    }.getOrDefault(false)

    suspend fun apply(dao: PhotoDao, files: List<UsbFile>, wanted: (ext: String) -> Boolean): Int {
        var added = 0
        for (f in files) {
            val uid = PhotoKey.final(f.norm, f.size, f.date)
            val existing = dao.get(uid)
            if (existing != null) { if (!existing.onCard || existing.cardPath != f.norm) dao.upsert(existing.copy(onCard = true, cardPath = f.norm)); continue }
            val ext = PhotoKey.extension(f.norm)
            val row = PhotoEntity(uid = uid, cardPath = f.norm, name = f.name, ext = ext, dir = CardPath.dir(f.norm),
                size = f.size, captureDate = f.date, dayKey = PhotoKey.dayKey(f.date), sortKey = f.date + "|" + f.norm, wanted = wanted(ext))
            // ligne provisoire (Wi-Fi), ou ligne créée par la 0.3.0 avec CaptureDate (±1 s) : même fichier, on la reclé
            val stale = dao.get(PhotoKey.provisional(f.norm))
                ?: dao.byPath(f.norm).firstOrNull { it.size == f.size && closeDates(it.captureDate, f.date) }
            if (stale != null) dao.rekey(stale, stale.copy(uid = uid, size = f.size, captureDate = f.date, dayKey = row.dayKey, sortKey = row.sortKey, onCard = true))
            else { dao.upsert(row); added++ }
        }
        // fichiers absents d'un dossier listé : plus sur la carte (on ne conclut rien des dossiers non listés)
        val seen = files.map { it.norm }.toSet()
        for (dir in files.map { CardPath.dir(it.norm) }.toSet())
            dao.byDir(dir).filter { it.onCard && it.cardPath !in seen }.forEach { dao.upsert(it.copy(onCard = false)) }
        return added
    }
}
