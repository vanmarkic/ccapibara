package com.ccapibara.rpsync.ui

import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.domain.BackupMode
import com.ccapibara.rpsync.domain.PhotoState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class WordsTest {
    private val today = LocalDate.of(2026, 12, 5)

    @Test fun days_read_like_speech() {
        assertEquals("Aujourd'hui", Words.day("2026-12-05", today))
        assertEquals("Hier", Words.day("2026-12-04", today))
        assertEquals("Jeudi 3 décembre", Words.day("2026-12-03", today))
        assertEquals("Mercredi 3 décembre 2025", Words.day("2025-12-03", today))
        assertEquals("Date inconnue", Words.day(null, today))
    }

    @Test fun capture_time_from_real_ccapi_date() {
        assertEquals("Samedi 5 décembre 2026 à 18:34", Words.captured("Sat, 05 Dec 2026 18:34:06 GMT"))
        assertEquals(null, Words.captured(null))
    }

    @Test fun errors_never_leak_codes() {
        for (raw in listOf("HTTP 503 : Device busy", "Boîtier occupé (503)", "Fichier introuvable sur la carte (404)", "Boîtier déconnecté", "quota 507", null)) {
            val w = Words.error(raw)
            assertFalse(raw.toString(), Regex("\\d{3}|HTTP|DOWNLOAD|busy").containsMatchIn(w))
        }
        assertEquals("l'appareil photo était occupé", Words.error("HTTP 503 : Device busy"))
    }

    @Test fun where_answers_is_it_safe() {
        val p = PhotoEntity(uid = "k:1", cardPath = "/x/IMG_1.JPG", name = "IMG_1.JPG", ext = "JPG", dir = "/x", sortKey = "1")
        assertEquals("Seulement sur l'appareil photo", Words.where(p, BackupMode.MANUAL))
        assertEquals("Sur l'appareil photo · pas encore sur kDrive", Words.where(p, BackupMode.WEBDAV))
        for (st in PhotoState.entries) assertFalse(st.name, Words.where(p.copy(state = st), BackupMode.WEBDAV).contains("téléphone"))   // rien n'est stocké sur le téléphone
        assertTrue(Words.where(p.copy(state = PhotoState.VERIFIED), BackupMode.WEBDAV).contains("kDrive"))
        assertTrue(Words.where(p.copy(state = PhotoState.FAILED, lastError = "HTTP 503"), BackupMode.MANUAL).startsWith("Problème : l'appareil photo était occupé"))
    }

    @Test fun sizes_in_french() {
        assertEquals("2,8 Mo", Words.size(2_793_303))
        assertEquals("244 Ko", Words.size(244_383))
        assertEquals(null, Words.size(0))
    }
}
