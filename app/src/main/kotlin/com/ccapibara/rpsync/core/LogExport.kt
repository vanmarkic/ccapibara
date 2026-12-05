package com.ccapibara.rpsync.core

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Export des logs de debug (sans identifiants : AppLog masque déjà les secrets). */
object LogExport {
    fun intent(context: Context, extra: Map<String, String>): Intent {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val zip = File(dir, "rpsync-logs-${System.currentTimeMillis()}.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { z ->
            AppLog.files().forEach { f -> z.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
            z.putNextEntry(ZipEntry("diagnostics.txt"))
            z.write(extra.entries.joinToString("\n") { "${it.key} = ${AppLog.redact(it.value)}" }.toByteArray()); z.closeEntry()
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", zip)
        return Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Exporter les logs")
    }
}
