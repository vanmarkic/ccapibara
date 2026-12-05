package com.ccapibara.rpsync.core

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Journal applicatif : tampon mémoire + fichier tournant (1 Mo × 2), exportable depuis les réglages.
 * Ne JAMAIS y passer d'identifiant ; un filtre masque en plus les motifs sensibles par sécurité.
 */
object AppLog {
    private const val MAX_FILE = 1_000_000L
    private var dir: File? = null
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT)
    private val buffer = ArrayDeque<String>()
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    private val SECRETS = listOf(
        Regex("(?i)(authorization:\\s*)(\\S+\\s*\\S*)"),
        Regex("(?i)(password|passwd|pwd|secret|token)([\"'=:\\s]+)([^\\s\"',}]+)"),
        Regex("(?i)(https?://)([^/@\\s]+)@"),
    )

    fun init(context: Context) { dir = File(context.filesDir, "logs").apply { mkdirs() } }

    fun redact(s: String): String {
        var r = s
        r = SECRETS[0].replace(r) { it.groupValues[1] + "<redacted>" }
        r = SECRETS[1].replace(r) { it.groupValues[1] + it.groupValues[2] + "<redacted>" }
        r = SECRETS[2].replace(r) { it.groupValues[1] + "<redacted>@" }
        return r
    }

    fun d(tag: String, msg: String) = write("D", tag, msg, null)
    fun i(tag: String, msg: String) = write("I", tag, msg, null)
    fun w(tag: String, msg: String, t: Throwable? = null) = write("W", tag, msg, t)
    fun e(tag: String, msg: String, t: Throwable? = null) = write("E", tag, msg, t)

    @Synchronized
    private fun write(level: String, tag: String, msg: String, t: Throwable?) {
        val line = redact("${fmt.format(Date())} $level/$tag: $msg" + (t?.let { " — ${it.javaClass.simpleName}: ${it.message}" } ?: ""))
        runCatching { Log.println(if (level == "E") Log.ERROR else if (level == "W") Log.WARN else Log.INFO, "RpSync", line) }
        buffer.addLast(line); if (buffer.size > 1000) buffer.removeFirst()
        _lines.value = buffer.toList()
        val d = dir ?: return
        runCatching {
            val f = File(d, "app.log")
            if (f.length() > MAX_FILE) f.renameTo(File(d, "app.1.log"))
            f.appendText(line + "\n")
        }
    }

    fun files(): List<File> = dir?.listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
}
