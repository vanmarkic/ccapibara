package com.ccapibara.rpsync.data.db

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.ccapibara.rpsync.data.media.ThumbCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Migration réelle d'une base v1 (clés v1) vers v2 : clés recalculées, doublon fusionné, cache renommé. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationKeyV2Test {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    private fun insert(db: androidx.sqlite.db.SupportSQLiteDatabase, uid: String, path: String, state: String, localUri: String?, remotePath: String?) =
        db.execSQL("""INSERT INTO photos (uid, cardPath, name, ext, dir, size, captureDate, dayKey, sortKey, state, attempts, onCard,
            localUri, remotePath, thumbCached, previewCached, wanted, discoveredAt, updatedAt)
            VALUES (?, ?, 'IMG_4739.JPG', 'JPG', '/ccapi/ver100/contents/sd/100CANON', 3372215, 'Sat, 05 Dec 2026 00:25:38 GMT', '2026-12-05',
            'Sat, 05 Dec 2026 00:25:38 GMT|x', ?, 0, 1, ?, ?, 1, 0, 1, 0, 0)""", arrayOf(uid, path, state, localUri, remotePath))

    @Test fun v1_rows_get_v2_keys_and_merge() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val cache = ThumbCache(ctx)
        cache.put("k:old1", ThumbCache.Kind.THUMB, byteArrayOf(1, 2, 3))
        helper.createDatabase("mig.db", 1).use { db ->
            insert(db, "k:old1", "/ccapi/ver100/contents/sd/100CANON/IMG_4739.JPG", "DOWNLOADED", "content://media/1", null)
            insert(db, "k:old2", "/ccapi/ver100/contents/SD/100CANON/IMG_4739.JPG", "VERIFIED", null, "/Photos/EOS RP/2026/2026-12-05/IMG_4739.JPG")
            db.execSQL("INSERT INTO dirs (path, fileCount, signature, listedAt) VALUES ('/ccapi/ver100/contents/sd/100CANON', 41, 's', 0)")
        }
        val db = helper.runMigrationsAndValidate("mig.db", 2, true, Migrations.keyV2(cache::rename))
        db.query("SELECT uid, cardPath, dir, captureDate, sortKey, state, localUri, remotePath FROM photos").use { c ->
            assertEquals(1, c.count); c.moveToFirst()
            assertEquals("k:cc2befb42e5378eeb82b350975d0cf83", c.getString(0))
            assertEquals("sd/100CANON/IMG_4739.JPG", c.getString(1))
            assertEquals("sd/100CANON", c.getString(2))
            assertEquals("2026-12-05T00:25:38", c.getString(3))
            assertEquals("2026-12-05T00:25:38|sd/100CANON/IMG_4739.JPG", c.getString(4))
            assertEquals("VERIFIED", c.getString(5))
            assertEquals("content://media/1", c.getString(6))
            assertEquals("/Photos/EOS RP/2026/2026-12-05/IMG_4739.JPG", c.getString(7))
        }
        db.query("SELECT COUNT(*) FROM dirs").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        assertTrue("vignette renommée", cache.has("k:cc2befb42e5378eeb82b350975d0cf83", ThumbCache.Kind.THUMB))
    }
}

/** v2 → v3 : table des retouches et version à partager ; les données existantes sont intactes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationEditsTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test fun v2_to_v3_keeps_rows_and_adds_edits() {
        helper.createDatabase("e.db", 2).use { db ->
            db.execSQL("""INSERT INTO photos (uid, cardPath, name, ext, dir, sortKey, state, attempts, onCard, thumbCached, previewCached, wanted, discoveredAt, updatedAt)
                VALUES ('k:1', 'sd/100CANON/IMG_1.JPG', 'IMG_1.JPG', 'JPG', 'sd/100CANON', 's', 'VERIFIED', 0, 1, 1, 0, 1, 0, 0)""")
        }
        val db = helper.runMigrationsAndValidate("e.db", 3, true, Migrations.EDITS_2_3)
        db.query("SELECT state, shareEditId FROM photos WHERE uid = 'k:1'").use { c -> c.moveToFirst(); assertEquals("VERIFIED", c.getString(0)); assertTrue(c.isNull(1)) }
        db.execSQL("INSERT INTO edits (photoUid, remotePath, label, createdAt) VALUES ('k:1', '/Photos/x_auto.jpg', 'Auto', 0)")
        db.query("SELECT COUNT(*) FROM edits").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
    }
}

/** v3 → v4 : écarts de signature à zéro par défaut ; lignes intactes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationSignatureTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test fun v3_to_v4_adds_zero_offsets() {
        helper.createDatabase("s.db", 3).use { db ->
            db.execSQL("""INSERT INTO photos (uid, cardPath, name, ext, dir, sortKey, state, attempts, onCard, thumbCached, previewCached, wanted, discoveredAt, updatedAt, shareEditId)
                VALUES ('k:1', 'sd/100CANON/IMG_1.JPG', 'IMG_1.JPG', 'JPG', 'sd/100CANON', 's', 'VERIFIED', 0, 1, 1, 0, 1, 0, 0, NULL)""")
        }
        val db = helper.runMigrationsAndValidate("s.db", 4, true, Migrations.SIGNATURE_3_4)
        db.query("SELECT state, adjEv, adjContrast, adjusted, features FROM photos").use { c ->
            c.moveToFirst(); assertEquals("VERIFIED", c.getString(0)); assertEquals(0.0, c.getDouble(1), 0.0); assertEquals(0, c.getInt(3)); assertTrue(c.isNull(4))
        }
    }
}

/** v4 → v5 : sens de prise de vue à 0 (« pas encore lu ») ; lignes intactes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationOrientationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test fun v4_to_v5_adds_unknown_orientation() {
        helper.createDatabase("o.db", 4).use { db ->
            db.execSQL("""INSERT INTO photos (uid, cardPath, name, ext, dir, sortKey, state, attempts, onCard, thumbCached, previewCached, wanted, discoveredAt, updatedAt, adjEv, adjContrast, adjusted)
                VALUES ('k:1', 'sd/100CANON/IMG_1.JPG', 'IMG_1.JPG', 'JPG', 'sd/100CANON', 's', 'VERIFIED', 0, 1, 1, 0, 1, 0, 0, 0.3, 0, 1)""")
        }
        val db = helper.runMigrationsAndValidate("o.db", 5, true, Migrations.ORIENTATION_4_5)
        db.query("SELECT orientation, adjEv FROM photos").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)); assertEquals(0.3, c.getDouble(1), 1e-9) }
    }
}
