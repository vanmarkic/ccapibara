package com.ccapibara.rpsync.data.backup

import com.ccapibara.rpsync.data.camera.CameraTransport
import com.ccapibara.rpsync.scheduler.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okio.Pipe
import okio.buffer
import java.io.IOException
import java.io.InputStream

/**
 * Original lu sur l'appareil et exposé comme flux, sans aucun fichier : une coroutine écrit
 * (transport.download) dans un tampon mémoire borné, le lecteur (PUT WebDAV) le vide.
 * Une erreur côté appareil est remontée au lecteur avec sa cause ; fermer le flux arrête la lecture de l'appareil.
 */
object CameraStream {
    const val BUFFER = 1L shl 20   // 1 Mio en mémoire, au plus

    fun open(scope: CoroutineScope, transport: CameraTransport, norm: String, priority: Priority, expected: Long?): InputStream {
        val pipe = Pipe(BUFFER)
        var failure: Throwable? = null
        val job: Job = scope.launch(Dispatchers.IO) {
            try {
                pipe.sink.buffer().use { sink ->
                    val r = transport.download(norm, sink.outputStream(), priority, { _, _ -> })
                    if (expected != null && r.written != expected) throw IOException("lecture appareil incomplète : ${r.written} / $expected o")
                }
            } catch (e: Throwable) { failure = e; pipe.cancel() }
        }
        val source = pipe.source.buffer()
        return object : InputStream() {
            private fun wrap(e: IOException): Nothing = throw failure?.let { IOException("appareil photo : ${it.message}", it) } ?: e
            override fun read(): Int = try { source.inputStream().read() } catch (e: IOException) { wrap(e) }
            override fun read(b: ByteArray, off: Int, len: Int): Int = try { source.inputStream().read(b, off, len) } catch (e: IOException) { wrap(e) }
            override fun close() { job.cancel(); pipe.cancel(); runCatching { source.close() } }
        }
    }
}
