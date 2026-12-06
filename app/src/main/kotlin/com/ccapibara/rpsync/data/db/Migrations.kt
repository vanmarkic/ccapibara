package com.ccapibara.rpsync.data.db

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.ccapibara.rpsync.domain.PhotoState

object Migrations {
    /**
     * v1 → v2 : schéma inchangé ; clés recalculées selon le contrat v2 (chemin et date normalisés),
     * doublons fusionnés (état le plus avancé gagne, champs manquants complétés). La table `dirs`
     * est vidée : le prochain listing la reconstruit avec les chemins normalisés.
     * [renameCache] reçoit (ancienne clé, nouvelle clé) pour les vignettes ; appelé après la transaction.
     */
    fun keyV2(renameCache: (String, String) -> Unit) = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            val rows = mutableListOf<KeyMigration.Row>()
            db.query("SELECT uid, cardPath, size, captureDate, state, localUri, localSize, downloadedAt, remotePath, verifiedAt, sharedAt FROM photos").use { c ->
                fun long(i: Int) = if (c.isNull(i)) null else c.getLong(i)
                fun str(i: Int) = if (c.isNull(i)) null else c.getString(i)
                while (c.moveToNext()) rows += KeyMigration.Row(c.getString(0), c.getString(1), long(2), str(3),
                    PhotoState.valueOf(c.getString(4)), str(5), long(6), long(7), str(8), long(9), long(10))
            }
            val plan = KeyMigration.plan(rows)
            // deux passes (clé temporaire) : une nouvelle clé peut égaler l'ancienne clé d'une autre ligne
            for (t in plan) {
                t.drop.forEach { db.execSQL("DELETE FROM photos WHERE uid = ?", arrayOf(it)) }
                db.update("photos", SQLiteDatabase.CONFLICT_ABORT, ContentValues().apply {
                    put("uid", "m:" + t.uid); put("cardPath", t.cardPath); put("dir", t.dir); put("captureDate", t.captureDate)
                    put("dayKey", t.dayKey); put("sortKey", t.sortKey); put("state", t.state.name); put("size", t.size)
                    put("localUri", t.localUri); put("localSize", t.localSize); put("downloadedAt", t.downloadedAt)
                    put("remotePath", t.remotePath); put("verifiedAt", t.verifiedAt); put("sharedAt", t.sharedAt)
                }, "uid = ?", arrayOf(t.keep))
            }
            db.execSQL("UPDATE photos SET uid = substr(uid, 3) WHERE uid LIKE 'm:%'")
            db.execSQL("DELETE FROM dirs")
            plan.forEach { t -> (listOf(t.keep) + t.drop).forEach { old -> runCatching { renameCache(old, t.uid) } } }
        }
    }
}
