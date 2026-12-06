package com.ccapibara.rpsync.data.db

import com.ccapibara.rpsync.domain.CardDate
import com.ccapibara.rpsync.domain.CardPath
import com.ccapibara.rpsync.domain.PhotoKey
import com.ccapibara.rpsync.domain.PhotoState

/**
 * Passage des clés v1 (chemin CCAPI brut + date brute) au contrat v2 commun avec macOS.
 * Pur : calcule un plan ; [Migrations.MIGRATION_1_2] l'applique. Idempotent.
 */
object KeyMigration {
    data class Row(
        val uid: String, val cardPath: String, val size: Long?, val captureDate: String?, val state: PhotoState,
        val localUri: String?, val localSize: Long?, val downloadedAt: Long?, val remotePath: String?, val verifiedAt: Long?, val sharedAt: Long?,
    )

    /** Ligne gardée [keep] (état le plus avancé), renommée en [uid] ; lignes [drop] fusionnées puis supprimées. */
    data class Target(
        val uid: String, val keep: String, val drop: List<String>, val cardPath: String, val dir: String,
        val captureDate: String?, val dayKey: String?, val sortKey: String, val state: PhotoState, val size: Long?,
        val localUri: String?, val localSize: Long?, val downloadedAt: Long?, val remotePath: String?, val verifiedAt: Long?, val sharedAt: Long?,
    )

    /** verified > uploaded > uploading > downloaded > downloading > failed > discovered (accord avec macOS). */
    fun rank(s: PhotoState) = when (s) {
        PhotoState.DISCOVERED -> 0; PhotoState.FAILED -> 1; PhotoState.DOWNLOADING -> 2; PhotoState.DOWNLOADED -> 3
        PhotoState.UPLOADING -> 4; PhotoState.UPLOADED -> 5; PhotoState.VERIFIED -> 6
    }

    fun plan(rows: List<Row>): List<Target> = rows.groupBy { newUid(it) }.map { (uid, group) ->
        val sorted = group.sortedByDescending { rank(it.state) }
        val keep = sorted.first()
        fun <T> first(f: (Row) -> T?) = sorted.firstNotNullOfOrNull(f)
        val path = norm(keep.cardPath)
        val date = first { CardDate.fromCcapi(it.captureDate) }
        Target(uid, keep.uid, sorted.drop(1).map { it.uid }, path, CardPath.dir(path), date, PhotoKey.dayKey(date),
            (date ?: "~") + "|" + path, keep.state, first { it.size },
            first { it.localUri }, first { it.localSize }, first { it.downloadedAt }, first { it.remotePath }, first { it.verifiedAt }, first { it.sharedAt })
    }

    private fun norm(p: String) = CardPath.fromCcapi(p) ?: p

    private fun newUid(r: Row): String {
        val date = CardDate.fromCcapi(r.captureDate)
        return if (r.size != null && date != null) PhotoKey.final(norm(r.cardPath), r.size, date) else PhotoKey.provisional(norm(r.cardPath))
    }
}
