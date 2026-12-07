package com.ccapibara.rpsync.data.usb

import com.ccapibara.rpsync.data.camera.CameraTransport
import com.ccapibara.rpsync.data.camera.DownloadResult
import com.ccapibara.rpsync.scheduler.CameraRequestScheduler
import com.ccapibara.rpsync.scheduler.LoadClass
import com.ccapibara.rpsync.scheduler.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.OutputStream
import java.time.ZoneId
import kotlin.coroutines.coroutineContext

/**
 * USB (PTP) : une seule transaction à la fois (verrou), priorités via [scheduler] si fourni.
 * Les originaux sont lus par morceaux, ce qui laisse passer les vignettes entre deux morceaux.
 * Aperçu plein écran = vignette PTP (décision utilisateur, pas d'original en aperçu).
 */
class UsbTransport(
    private val session: PtpSession,
    private val tz: ZoneId = ZoneId.systemDefault(),
    private val scheduler: CameraRequestScheduler? = null,
) : CameraTransport {
    override val label = "USB"
    private val lock = Mutex()
    @Volatile private var files: Map<String, UsbFile> = emptyMap()

    private suspend fun <T> io(block: () -> T): T = lock.withLock { withContext(Dispatchers.IO) { block() } }
    private suspend fun <T> queued(p: Priority, cls: LoadClass, block: suspend () -> T): T =
        scheduler?.run(p, cls, block = block) ?: block()

    /** Relit la carte ; renvoie les fichiers vus. */
    suspend fun reindex(): List<UsbFile> = io { UsbScan.scan(session, tz) }.also { l -> files = l.associateBy { it.norm } }

    fun file(norm: String) = files[norm] ?: throw FileNotFoundException("absent de la carte (USB) : $norm")

    override suspend fun thumbnail(norm: String, priority: Priority): ByteArray {
        val h = file(norm).handle
        return queued(priority, LoadClass.SMALL) { io { session.thumbnail(h) } ?: throw FileNotFoundException("pas de vignette : $norm") }
    }

    override suspend fun preview(norm: String, priority: Priority) = thumbnail(norm, priority)

    override suspend fun header(norm: String, n: Int, priority: Priority): ByteArray {
        val f = file(norm)
        return queued(priority, LoadClass.SMALL) {
            val buf = ByteArray(minOf(n.toLong(), f.size).toInt())
            val k = io { session.partialObject(f.handle, 0, buf.size, buf) }
            buf.copyOf(k.coerceAtLeast(0))
        }
    }

    override suspend fun download(norm: String, out: OutputStream, priority: Priority, onProgress: (Long, Long?) -> Unit, resumeFrom: Long) =
        download(norm, out, priority, onProgress, resumeFrom, CHUNK)

    suspend fun download(norm: String, out: OutputStream, priority: Priority, onProgress: (Long, Long?) -> Unit, resumeFrom: Long, chunk: Int): DownloadResult {
        val f = file(norm)
        return queued(priority, LoadClass.LARGE) {
            val buf = ByteArray(chunk); var off = resumeFrom.coerceIn(0, f.size); var written = 0L
            while (off < f.size) {
                coroutineContext.ensureActive()
                val n = io { session.partialObject(f.handle, off, minOf(chunk.toLong(), f.size - off).toInt(), buf) }
                if (n <= 0) throw java.io.IOException("lecture USB interrompue à $off / ${f.size} o")
                withContext(Dispatchers.IO) { out.write(buf, 0, n) }
                off += n; written += n; onProgress(off, f.size)
            }
            DownloadResult(written, f.size - resumeFrom.coerceIn(0, f.size), resumeFrom > 0)
        }
    }

    companion object { const val CHUNK = 1 shl 20 }
}
