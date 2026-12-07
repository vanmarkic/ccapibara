package com.ccapibara.rpsync.data

import com.ccapibara.rpsync.data.backup.CameraStream
import com.ccapibara.rpsync.data.camera.CameraTransport
import com.ccapibara.rpsync.data.camera.DownloadResult
import com.ccapibara.rpsync.scheduler.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.OutputStream

/** Faux appareil : sert [data], ou échoue après [failAfter] octets. */
class FakeTransport(private val data: ByteArray, private val failAfter: Int? = null) : CameraTransport {
    override val label = "faux"
    var reads = 0
    override suspend fun thumbnail(norm: String, priority: Priority) = ByteArray(0)
    override suspend fun preview(norm: String, priority: Priority) = ByteArray(0)
    override suspend fun header(norm: String, n: Int, priority: Priority) = data.copyOf(minOf(n, data.size))
    override suspend fun download(norm: String, out: OutputStream, priority: Priority, onProgress: (Long, Long?) -> Unit, resumeFrom: Long): DownloadResult {
        reads++
        var n = 0
        for (chunk in data.toList().chunked(64 * 1024)) {
            if (failAfter != null && n >= failAfter) throw IOException("Wi-Fi coupé")
            out.write(chunk.toByteArray()); n += chunk.size
        }
        out.flush(); return DownloadResult(n.toLong(), data.size.toLong(), false)
    }
}

class CameraStreamTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test fun streams_whole_file_through_bounded_memory() {
        val data = ByteArray(5 * 1024 * 1024) { (it * 7).toByte() }   // > tampon de 1 Mio
        val got = CameraStream.open(scope, FakeTransport(data), "sd/x.JPG", Priority.BACKUP, data.size.toLong()).use { it.readBytes() }
        assertArrayEquals(data, got)
    }

    @Test fun camera_error_reaches_reader_with_its_cause() {
        val e = runCatching {
            CameraStream.open(scope, FakeTransport(ByteArray(3 * 1024 * 1024), failAfter = 1024 * 1024), "sd/x.JPG", Priority.BACKUP, null).use { it.readBytes() }
        }.exceptionOrNull()
        assertTrue(e.toString(), e is IOException && e.message!!.contains("Wi-Fi coupé"))
    }
}
