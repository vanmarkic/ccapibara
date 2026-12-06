package com.ccapibara.rpsync.ui

import com.ccapibara.rpsync.ui.gallery.GridZoom
import org.junit.Assert.assertEquals
import org.junit.Test

class GridZoomTest {
    @Test fun spread_fingers_gives_bigger_thumbnails() {
        var s = 4 to 1f
        repeat(3) { s = GridZoom.step(s.first, s.second, 1.1f) }   // 1.331 cumulés
        assertEquals(3, s.first)
    }
    @Test fun pinch_gives_smaller_thumbnails_and_respects_limits() {
        assertEquals(5, GridZoom.step(4, 1f, 0.75f).first)
        assertEquals(8, GridZoom.step(8, 1f, 0.5f).first)
        assertEquals(2, GridZoom.step(2, 1f, 2f).first)
    }
    @Test fun small_jitter_does_nothing() {
        assertEquals(4 to 1.05f, GridZoom.step(4, 1f, 1.05f))
    }
}

class BytesKeyTest {
    /** Régression : la clé de cache ne dépendait que de la photo ; préréglages et versions n'étaient pas réaffichés. */
    @Test fun key_changes_with_content() {
        val a = ByteArray(1000) { it.toByte() }; val b = a.copyOf().also { it[500] = 7 }
        org.junit.Assert.assertNotEquals(com.ccapibara.rpsync.ui.viewer.bytesKey("w:1", a), com.ccapibara.rpsync.ui.viewer.bytesKey("w:1", b))
        assertEquals(com.ccapibara.rpsync.ui.viewer.bytesKey("w:1", a), com.ccapibara.rpsync.ui.viewer.bytesKey("w:1", a.copyOf()))
    }
}
