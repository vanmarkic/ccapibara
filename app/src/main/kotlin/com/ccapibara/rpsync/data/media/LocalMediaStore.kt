package com.ccapibara.rpsync.data.media

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.core.Diagnostics
import com.ccapibara.rpsync.domain.MediaKind
import com.ccapibara.rpsync.domain.MediaTypes
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stockage local partagé : {dossier}/{YYYY-MM-DD}/{nom}, via MediaStore (IS_PENDING pendant l'écriture),
 * accessible à la galerie, à l'app kDrive et au partage.
 *
 * CR3 (à VÉRIFIER sur l'appareil, résultat consigné dans Diagnostics) :
 *  1. collection Images, MIME image/x-canon-cr3 ;
 *  2. sinon collection Files, même MIME ;
 *  3. sinon collection Files, application/octet-stream.
 */
@Singleton
class LocalMediaStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val diag: Diagnostics,
) {
    private val cr: ContentResolver get() = context.contentResolver

    private data class Target(val collection: Uri, val mime: String, val label: String)

    private fun targets(ext: String): List<Target> {
        val mime = MediaTypes.mime(ext)
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val videos = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        return when (MediaTypes.kind(ext)) {
            MediaKind.JPEG -> listOf(Target(images, mime, "Images"))
            MediaKind.VIDEO -> listOf(Target(videos, mime, "Video"))
            MediaKind.RAW -> listOf(Target(images, mime, "Images+$mime"), Target(files, mime, "Files+$mime"),
                Target(files, "application/octet-stream", "Files+octet-stream"))
            MediaKind.OTHER -> listOf(Target(files, mime, "Files"))
        }
    }

    /**
     * Écrit un fichier de façon atomique. [writer] reçoit le flux et renvoie le nombre d'octets écrits.
     * Si [expectedSize] est connu et diffère, l'entrée est supprimée et une IOException levée.
     */
    suspend fun write(relativeDir: String, name: String, ext: String, expectedSize: Long?, writer: suspend (OutputStream) -> Long): Uri =
        withContext(Dispatchers.IO) {
            var uri: Uri? = null; var lastError: Exception? = null
            for (t in targets(ext)) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, t.mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir.trimEnd('/') + "/")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                try {
                    uri = cr.insert(t.collection, values)
                    if (uri != null) { if (MediaTypes.kind(ext) == MediaKind.RAW) diag.record("mediastore.$ext", "accepté : ${t.label}"); break }
                } catch (e: Exception) {
                    lastError = e
                    if (MediaTypes.kind(ext) == MediaKind.RAW) diag.record("mediastore.$ext.refus.${t.label}", e.javaClass.simpleName + ": " + (e.message ?: "").take(160))
                }
            }
            val u = uri ?: throw IOException("MediaStore a refusé $name", lastError)
            try {
                val n = (cr.openOutputStream(u, "w") ?: throw IOException("flux indisponible")).use { out -> writer(out) }
                if (expectedSize != null && expectedSize != n) throw IOException("taille $n ≠ attendue $expectedSize")
                cr.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                AppLog.d("Local", "écrit $relativeDir/$name ($n o)")
                u
            } catch (e: Throwable) {
                runCatching { cr.delete(u, null, null) }
                throw e
            }
        }

    fun open(uri: Uri): InputStream? = runCatching { cr.openInputStream(uri) }.getOrNull()

    /** Taille réelle, null si le fichier a disparu (supprimé par l'utilisateur). */
    fun size(uri: Uri): Long? = runCatching {
        cr.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
    }.getOrNull()

    fun delete(uri: Uri): Boolean = runCatching { cr.delete(uri, null, null) > 0 }.getOrDefault(false)

    /** Copie dans un fichier (lecture aléatoire pour l'extraction CR3). */
    fun copyTo(uri: Uri, dest: java.io.File): Boolean = runCatching {
        open(uri)?.use { i -> dest.outputStream().use { i.copyTo(it) } } != null
    }.getOrDefault(false)

    fun pfd(uri: Uri) = runCatching { cr.openFileDescriptor(uri, "r") }.getOrNull()
}
