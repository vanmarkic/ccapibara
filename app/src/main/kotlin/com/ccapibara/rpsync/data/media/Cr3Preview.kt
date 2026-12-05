package com.ccapibara.rpsync.data.media

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Extraction du JPEG embarqué d'un CR3 (conteneur ISO-BMFF).
 *
 * STRUCTURE NON VÉRIFIÉE sur des fichiers du RP (d'après la documentation communautaire du format CR3) :
 *  1. piste 1 (moov/trak[0]) : JPEG pleine résolution, localisé par stco/co64 + stsz ;
 *  2. box « PRVW » (dans une box uuid de premier niveau) : aperçu JPEG ~1620×1080 ;
 *  3. box « THMB » (dans moov/uuid) : vignette ~160×120.
 * Chaque candidat est validé par sa signature JPEG (FF D8) avant d'être retenu.
 */
object Cr3Preview {
    enum class Quality { FULL, PREVIEW, THUMB }
    data class Slice(val offset: Long, val length: Long, val quality: Quality)

    interface Source { val size: Long; fun read(pos: Long, len: Int): ByteArray }

    class ChannelSource(private val ch: FileChannel) : Source {
        override val size: Long = ch.size()
        override fun read(pos: Long, len: Int): ByteArray {
            val n = minOf(len.toLong(), size - pos).toInt().coerceAtLeast(0)
            val buf = ByteBuffer.allocate(n); var p = pos
            while (buf.hasRemaining()) { val k = ch.read(buf, p); if (k < 0) break; p += k }
            return buf.array()
        }
    }

    private val CONTAINERS = setOf("moov", "trak", "mdia", "minf", "stbl", "dinf", "uuid")

    /** Trouve le meilleur JPEG embarqué (FULL > PREVIEW > THUMB) ou null. */
    fun find(src: Source, prefer: Quality = Quality.FULL): Slice? {
        val found = mutableListOf<Slice>()
        var trackIndex = -1
        var stsz: Long? = null; var chunk: Long? = null

        fun walk(start: Long, end: Long, path: List<String>, depth: Int) {
            var pos = start
            while (pos + 8 <= end && depth < 8) {
                val h = src.read(pos, 16); if (h.size < 8) return
                var size = u32(h, 0); val type = String(h, 4, 4, Charsets.ISO_8859_1)
                var header = 8L
                if (size == 1L) { size = u64(h, 8); header = 16 } else if (size == 0L) size = end - pos
                if (size < header || pos + size > end) return
                val bodyStart = pos + header; val boxEnd = pos + size
                when (type) {
                    "trak" -> { trackIndex++; if (trackIndex == 0) walk(bodyStart, boxEnd, path + type, depth + 1) }
                    "stsz" -> if (trackIndex == 0) {
                        val b = src.read(bodyStart, 16); val fixed = u32(b, 4)
                        stsz = if (fixed != 0L) fixed else u32(b, 12)
                    }
                    "co64" -> if (trackIndex == 0) chunk = u64(src.read(bodyStart + 8, 8), 0)
                    "stco" -> if (trackIndex == 0) chunk = u32(src.read(bodyStart + 8, 4), 0)
                    "PRVW", "THMB" -> {
                        val q = if (type == "PRVW") Quality.PREVIEW else Quality.THUMB
                        jpegIn(src, bodyStart, boxEnd)?.let { found += Slice(it, boxEnd - it, q) }
                    }
                    else -> if (type in CONTAINERS) walk(if (type == "uuid") bodyStart + 16 else bodyStart, boxEnd, path + type, depth + 1)
                }
                pos = boxEnd
            }
        }
        walk(0, src.size, emptyList(), 0)
        val o = chunk; val l = stsz
        if (o != null && l != null && o + l <= src.size && isJpeg(src, o)) found += Slice(o, l, Quality.FULL)
        return found.filter { it.quality.ordinal >= prefer.ordinal }.minByOrNull { it.quality.ordinal } ?: found.minByOrNull { it.quality.ordinal }
    }

    private fun jpegIn(src: Source, start: Long, end: Long): Long? {
        val n = minOf(64L, end - start).toInt(); if (n < 3) return null
        val b = src.read(start, n)
        for (i in 0 until b.size - 2) if (b[i] == 0xFF.toByte() && b[i + 1] == 0xD8.toByte() && b[i + 2] == 0xFF.toByte()) return start + i
        return null
    }

    private fun isJpeg(src: Source, pos: Long) = src.read(pos, 3).let { it.size == 3 && it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte() }

    private fun u32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)
    private fun u64(b: ByteArray, o: Int): Long = (u32(b, o) shl 32) or u32(b, o + 4)

    fun extract(file: java.io.File, prefer: Quality = Quality.FULL): ByteArray? =
        RandomAccessFile(file, "r").use { raf -> extract(ChannelSource(raf.channel), prefer) }

    fun extract(src: Source, prefer: Quality = Quality.FULL): ByteArray? {
        val s = find(src, prefer) ?: return null
        if (s.length > 64L * 1024 * 1024) return null
        return src.read(s.offset, s.length.toInt())
    }
}
