package com.ccapibara.rpsync.data.usb

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.ccapibara.rpsync.data.db.AppDatabase
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.domain.PhotoKey
import com.ccapibara.rpsync.domain.PhotoState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UsbIndexTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val dao = db.photos()
    @After fun close() = db.close()

    private val img = UsbFile(7, "sd/100CANON/IMG_4739.JPG", 3372215, "2026-12-05T00:25:38", "IMG_4739.JPG")
    private val key = "k:cc2befb42e5378eeb82b350975d0cf83"

    @Test fun new_file_gets_final_key_directly() = runBlocking {
        assertEquals(1, UsbIndex.apply(dao, listOf(img)) { true })
        val p = dao.get(key)!!
        assertEquals("sd/100CANON/IMG_4739.JPG", p.cardPath); assertEquals("sd/100CANON", p.dir)
        assertEquals("2026-12-05", p.dayKey); assertEquals("2026-12-05T00:25:38|sd/100CANON/IMG_4739.JPG", p.sortKey)
        assertEquals(PhotoState.DISCOVERED, p.state); assertTrue(p.wanted)
        assertEquals(0, UsbIndex.apply(dao, listOf(img)) { true })   // idempotent
    }

    @Test fun photo_seen_in_wifi_is_the_same_row_in_usb() = runBlocking {
        dao.upsert(PhotoEntity(uid = key, cardPath = img.norm, name = img.name, ext = "JPG", dir = "sd/100CANON", size = img.size,
            captureDate = img.date, sortKey = "x", state = PhotoState.VERIFIED, remotePath = "/Photos/a.JPG", onCard = false))
        assertEquals(0, UsbIndex.apply(dao, listOf(img)) { true })
        val p = dao.get(key)!!
        assertEquals(PhotoState.VERIFIED, p.state); assertEquals("/Photos/a.JPG", p.remotePath); assertTrue(p.onCard)
    }

    @Test fun provisional_wifi_row_is_rekeyed_not_duplicated() = runBlocking {
        dao.upsert(PhotoEntity(uid = PhotoKey.provisional(img.norm), cardPath = img.norm, name = img.name, ext = "JPG", dir = "sd/100CANON", sortKey = "~"))
        UsbIndex.apply(dao, listOf(img)) { true }
        assertEquals(1, dao.byPath(img.norm).size); assertEquals(key, dao.byPath(img.norm).single().uid)
    }

    /** Ligne créée par la 0.3.0 avec CaptureDate (00:25:37) : reclée, pas dupliquée. */
    @Test fun row_from_capture_date_is_rekeyed_not_duplicated() = runBlocking {
        val old = PhotoKey.final(img.norm, img.size, "2026-12-05T00:25:37")
        dao.upsert(PhotoEntity(uid = old, cardPath = img.norm, name = img.name, ext = "JPG", dir = "sd/100CANON", size = img.size,
            captureDate = "2026-12-05T00:25:37", sortKey = "x", state = PhotoState.DOWNLOADED, localUri = "content://1"))
        assertEquals(0, UsbIndex.apply(dao, listOf(img)) { true })
        val rows = dao.byPath(img.norm)
        assertEquals(1, rows.size); assertEquals(key, rows.single().uid); assertEquals("content://1", rows.single().localUri)
    }

    @Test fun reused_card_number_is_a_new_photo() = runBlocking {
        dao.upsert(PhotoEntity(uid = PhotoKey.final(img.norm, img.size, "2025-03-01T10:00:00"), cardPath = img.norm, name = img.name,
            ext = "JPG", dir = "sd/100CANON", size = img.size, captureDate = "2025-03-01T10:00:00", sortKey = "x"))
        assertEquals(1, UsbIndex.apply(dao, listOf(img)) { true })
        assertEquals(2, dao.byPath(img.norm).size)
    }

    @Test fun file_gone_from_listed_folder_is_marked_off_card() = runBlocking {
        UsbIndex.apply(dao, listOf(img)) { true }
        UsbIndex.apply(dao, emptyList()) { true }                  // dossier absent du listing : on ne conclut rien
        assertTrue(dao.get(key)!!.onCard)
        val other = UsbFile(8, "sd/100CANON/IMG_4740.JPG", 10, "2026-12-05T00:26:00", "IMG_4740.JPG")
        UsbIndex.apply(dao, listOf(other)) { true }                 // dossier listé sans IMG_4739
        assertFalse(dao.get(key)!!.onCard)
    }
}
