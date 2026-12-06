package com.ccapibara.rpsync.data.db

import com.ccapibara.rpsync.domain.PhotoState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyMigrationTest {
    private fun row(uid: String, path: String, size: Long? = 3372215, date: String? = "Sat, 05 Dec 2026 00:25:38 GMT",
                    state: PhotoState = PhotoState.DISCOVERED, localUri: String? = null, remotePath: String? = null) =
        KeyMigration.Row(uid, path, size, date, state, localUri, null, null, remotePath, null, null)

    @Test fun ccapi_row_gets_v2_key_path_and_date() {
        val plan = KeyMigration.plan(listOf(row("k:old", "/ccapi/ver100/contents/sd/100CANON/IMG_4739.JPG", state = PhotoState.VERIFIED, remotePath = "/Photos/x.JPG")))
        val t = plan.single()
        assertEquals("k:cc2befb42e5378eeb82b350975d0cf83", t.uid)   // valeur de référence partagée avec macOS
        assertEquals("k:old", t.keep)
        assertEquals("sd/100CANON/IMG_4739.JPG", t.cardPath)
        assertEquals("sd/100CANON", t.dir)
        assertEquals("2026-12-05T00:25:38", t.captureDate)
        assertEquals("2026-12-05", t.dayKey)
        assertEquals("2026-12-05T00:25:38|sd/100CANON/IMG_4739.JPG", t.sortKey)
        assertEquals("/Photos/x.JPG", t.remotePath)   // état et chemin distant conservés
    }

    @Test fun provisional_rows_stay_provisional_on_norm_path() {
        val t = KeyMigration.plan(listOf(row("p:old", "/ccapi/ver100/contents/sd/100CANON/IMG_4739.JPG", size = null, date = null))).single()
        assertEquals("p:fc5811642f5fbf3cd7dc3c45048efcec", t.uid)
        assertNull(t.captureDate)
        assertEquals("~|sd/100CANON/IMG_4739.JPG", t.sortKey)
    }

    @Test fun duplicates_merge_most_advanced_state_wins_and_fills_gaps() {
        val a = row("k:a", "/ccapi/ver100/contents/sd/100CANON/IMG_4739.JPG", state = PhotoState.DOWNLOADED, localUri = "content://1")
        val b = row("k:b", "/ccapi/ver100/contents/SD/100CANON/IMG_4739.JPG", state = PhotoState.VERIFIED, remotePath = "/Photos/x.JPG")
        val t = KeyMigration.plan(listOf(a, b)).single()
        assertEquals("k:b", t.keep); assertEquals(listOf("k:a"), t.drop)
        assertEquals(PhotoState.VERIFIED, t.state)
        assertEquals("content://1", t.localUri)        // complété depuis la ligne écartée
        assertEquals("/Photos/x.JPG", t.remotePath)
    }

    @Test fun already_migrated_is_stable() {
        val once = KeyMigration.plan(listOf(row("k:old", "/ccapi/ver100/contents/sd/100CANON/IMG_4739.JPG"))).single()
        val again = KeyMigration.plan(listOf(row(once.uid, once.cardPath, date = once.captureDate))).single()
        assertEquals(once.uid, again.uid); assertEquals(once.cardPath, again.cardPath); assertEquals(once.captureDate, again.captureDate)
    }

    @Test fun state_rank_order() {
        val order = listOf(PhotoState.DISCOVERED, PhotoState.FAILED, PhotoState.DOWNLOADING, PhotoState.DOWNLOADED,
            PhotoState.UPLOADING, PhotoState.UPLOADED, PhotoState.VERIFIED)
        assertEquals(order, order.shuffled(kotlin.random.Random(3)).sortedBy(KeyMigration::rank))
    }
}
