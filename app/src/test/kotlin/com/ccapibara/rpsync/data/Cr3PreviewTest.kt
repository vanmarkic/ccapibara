package com.ccapibara.rpsync.data

import com.ccapibara.rpsync.data.media.Cr3Preview
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * CR3 SYNTHÉTIQUE construit d'après la structure documentée (non vérifiée sur un fichier du RP) :
 * teste le parcours ISO-BMFF, pas la conformité à un vrai CR3.
 */
class Cr3PreviewTest {
    private fun box(type: String, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + payload.size).putInt(8 + payload.size).put(type.toByteArray(Charsets.ISO_8859_1)).put(payload).array()
    private fun cat(vararg b: ByteArray) = ByteArrayOutputStream().apply { b.forEach { write(it) } }.toByteArray()
    private fun jpeg(n: Int, tag: Byte) = ByteArray(n) { tag }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte(); it[n - 2] = 0xFF.toByte(); it[n - 1] = 0xD9.toByte() }

    private class Src(val b: ByteArray) : Cr3Preview.Source {
        override val size = b.size.toLong()
        override fun read(pos: Long, len: Int) = b.copyOfRange(pos.toInt(), minOf(b.size, pos.toInt() + len))
    }

    private fun build(withFull: Boolean): Pair<ByteArray, ByteArray> {
        val thumb = jpeg(100, 1); val prvw = jpeg(300, 2); val full = jpeg(1000, 3)
        val ftyp = box("ftyp", "crx ".toByteArray() + ByteArray(4))
        val canonUuid = box("uuid", ByteArray(16) + box("THMB", ByteArray(16) + thumb))
        // offsets calculés après coup : moov contient trak/mdia/minf/stbl/{stsz,co64}
        fun moov(offset: Long) = box("moov", cat(canonUuid,
            if (withFull) box("trak", box("mdia", box("minf", box("stbl", cat(
                box("stsz", ByteBuffer.allocate(12).putInt(0).putInt(full.size).putInt(1).array()),
                box("co64", ByteBuffer.allocate(16).putInt(0).putInt(1).putLong(offset).array())))))) else ByteArray(0)))
        val prvwUuid = box("uuid", ByteArray(16) + box("PRVW", ByteArray(12) + prvw))
        val head = cat(ftyp, moov(0), prvwUuid)
        val mdatHeader = 8
        val off = (head.size + mdatHeader).toLong()
        val file = cat(ftyp, moov(off), prvwUuid, box("mdat", full))
        return file to full
    }

    @Test fun finds_full_resolution_jpeg_in_first_track() {
        val (file, full) = build(withFull = true)
        val s = Cr3Preview.find(Src(file))!!
        assertEquals(Cr3Preview.Quality.FULL, s.quality)
        assertArrayEquals(full, Cr3Preview.extract(Src(file)))
    }

    @Test fun falls_back_to_prvw_then_thumb() {
        val (file, _) = build(withFull = false)
        assertEquals(Cr3Preview.Quality.PREVIEW, Cr3Preview.find(Src(file))!!.quality)
        assertEquals(Cr3Preview.Quality.THUMB, Cr3Preview.find(Src(file), Cr3Preview.Quality.THUMB)!!.quality)
    }

    @Test fun not_a_cr3() { assertNull(Cr3Preview.find(Src(ByteArray(64)))) }
}
