package com.ccapibara.rpsync.data.usb

import com.ccapibara.rpsync.domain.PhotoKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.ZoneId

/** Faux appareil PTP : une arborescence DCIM, deux stockages, une vidéo > 4 Go. Dates = ModificationDate (contrat v3). */
class FakePtp(private val tz: ZoneId = ZoneId.of("Europe/Zurich")) : PtpSession {
    val objects = mutableMapOf<Int, PtpObject>()
    val content = mutableMapOf<Int, ByteArray>()
    val bigSizes = mutableMapOf<Int, Long>()
    var calls = 0
    private var next = 1
    fun millis(local: String) = LocalDateTime.parse(local).atZone(tz).toInstant().toEpochMilli()

    fun folder(storage: Int, parent: Int, name: String) = add(PtpObject(next, storage, parent, name, PtpObject.FORMAT_ASSOCIATION, 0, 0))
    fun file(storage: Int, parent: Int, name: String, bytes: ByteArray, local: String, size32: Long = bytes.size.toLong()) =
        add(PtpObject(next, storage, parent, name, 0x3801, size32, millis(local))).also { content[it] = bytes }
    private fun add(o: PtpObject): Int { objects[o.handle] = o.copy(handle = next); return next++ }

    override fun storageIds() = objects.values.map { it.storageId }.distinct().toIntArray()
    override fun objectHandles(storageId: Int) = objects.values.filter { it.storageId == storageId }.map { it.handle }.toIntArray()
    override fun objectInfo(handle: Int) = objects[handle].also { calls++ }
    override fun objectSizeLong(handle: Int) = bigSizes[handle] ?: -1L
    override fun thumbnail(handle: Int) = byteArrayOf(9, 9, handle.toByte())
    override fun partialObject(handle: Int, offset: Long, size: Int, buffer: ByteArray): Int {
        val c = content.getValue(handle); val n = minOf(size.toLong(), c.size - offset).toInt().coerceAtLeast(0)
        System.arraycopy(c, offset.toInt(), buffer, 0, n); return n
    }
}

class UsbScanTest {
    private val tz = ZoneId.of("Europe/Zurich")

    private fun camera(): Pair<FakePtp, Int> {
        val f = FakePtp(tz)
        // stockage 0x00020001 créé d'abord : le tri par StorageID doit quand même donner « sd » à 0x00010001
        val s2dcim = f.folder(0x00020001, 0, "DCIM"); val s2dir = f.folder(0x00020001, s2dcim, "100CANON")
        f.file(0x00020001, s2dir, "IMG_0001.JPG", ByteArray(10), "2026-12-01T10:00:00")
        val dcim = f.folder(0x00010001, 0, "DCIM"); val dir = f.folder(0x00010001, dcim, "100CANON")
        val img = f.file(0x00010001, dir, "IMG_4739.JPG", ByteArray(3372215) { (it * 31).toByte() }, "2026-12-05T00:25:38")
        val mvi = f.file(0x00010001, dir, "MVI_4740.MP4", ByteArray(1), "2026-12-05T00:30:00", size32 = 0xFFFFFFFFL)
        f.bigSizes[mvi] = 5_000_000_000L
        val misc = f.folder(0x00010001, 0, "MISC"); f.file(0x00010001, misc, "AUTXFER.TXT", ByteArray(1), "2026-12-05T00:00:00")
        return f to img
    }

    @Test fun scan_gives_norm_paths_keys_and_64bit_sizes() {
        val (f, img) = camera()
        val files = UsbScan.scan(f, tz).associateBy { it.norm }
        assertEquals(setOf("sd/100CANON/IMG_4739.JPG", "sd/100CANON/MVI_4740.MP4", "sd2/100CANON/IMG_0001.JPG"), files.keys)  // non-média ignoré
        val i = files.getValue("sd/100CANON/IMG_4739.JPG")
        assertEquals(img, i.handle); assertEquals(3372215L, i.size); assertEquals("2026-12-05T00:25:38", i.date)
        assertEquals("k:cc2befb42e5378eeb82b350975d0cf83", PhotoKey.final(i.norm, i.size, i.date))   // même clé qu'en Wi-Fi
        assertEquals(5_000_000_000L, files.getValue("sd/100CANON/MVI_4740.MP4").size)            // ObjectSize 64 bits
    }

    @Test fun transport_serializes_and_resumes_download() = runBlocking {
        val (f, img) = camera()
        val t = UsbTransport(f, tz)
        t.reindex()
        val out = ByteArrayOutputStream()
        val r = t.download("sd/100CANON/IMG_4739.JPG", out, com.ccapibara.rpsync.scheduler.Priority.BACKUP, { _, _ -> }, resumeFrom = 1_000, chunk = 65_536)
        assertEquals(3372215L - 1_000, r.written); assertTrue(r.resumed)
        assertArrayEquals(f.content.getValue(img).copyOfRange(1_000, 3372215), out.toByteArray())
        assertArrayEquals(byteArrayOf(9, 9, img.toByte()), t.thumbnail("sd/100CANON/IMG_4739.JPG", com.ccapibara.rpsync.scheduler.Priority.VISIBLE))
        assertArrayEquals(t.thumbnail("sd/100CANON/IMG_4739.JPG", com.ccapibara.rpsync.scheduler.Priority.VISIBLE),
            t.preview("sd/100CANON/IMG_4739.JPG", com.ccapibara.rpsync.scheduler.Priority.FULLSCREEN))   // aperçu USB = vignette
        assertTrue(runCatching { t.thumbnail("sd/100CANON/NOPE.JPG", com.ccapibara.rpsync.scheduler.Priority.VISIBLE) }.exceptionOrNull() is java.io.FileNotFoundException)
    }
}
