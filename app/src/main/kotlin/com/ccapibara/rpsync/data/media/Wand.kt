package com.ccapibara.rpsync.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.data.backup.WebDavService
import com.ccapibara.rpsync.data.camera.CameraSource
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.domain.AutoTone
import com.ccapibara.rpsync.domain.RemotePathPlanner
import com.ccapibara.rpsync.scheduler.Priority
import com.ccapibara.rpsync.share.ImageProcessor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Baguette magique : courbe calculée sur l'aperçu (ce que l'utilisateur voit), puis appliquée telle quelle à
 * l'original en pleine résolution et envoyée sur kDrive à côté de l'original ({nom}_auto.jpg, jamais d'écrasement).
 * L'original n'est jamais modifié ; seul un fichier temporaire existe le temps de l'envoi.
 */
@Singleton
class Wand @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val source: CameraSource,
    private val dav: WebDavService,
    private val settings: SettingsRepository,
) {
    data class Preview(val bytes: ByteArray, val curve: AutoTone.Curve)

    companion object {
        /** EXIF ImageDescription d'une version : {"rpsync":1,"label":…,"strength":…,"ev":…,"contrast":…,"highlights":…} (réglages effectifs). */
        fun description(label: String, p: AutoTone.Params) =
            "{\"rpsync\":1,\"label\":\"${label.replace("\"", "'")}\",\"strength\":${p.strength},\"ev\":${p.ev},\"contrast\":${p.contrast},\"highlights\":${p.highlights}}"
    }
    /** Aperçu décodé une fois ; chaque réglage (préréglage, ◀ ▶) recalcule la courbe dessus. */
    class Base(val px: IntArray, val w: Int, val h: Int)

    suspend fun decode(jpeg: ByteArray): Base? = withContext(Dispatchers.Default) {
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.let { Orient.upright(it, Orient.exif(jpeg)) } ?: return@withContext null
        Base(IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) }, bmp.width, bmp.height)
            .also { bmp.recycle() }
    }

    suspend fun render(b: Base, params: AutoTone.Params): Preview = withContext(Dispatchers.Default) {
        val curve = AutoTone.analyze(b.px, params, sampleStep = 4)
        val px = b.px.copyOf().also { AutoTone.apply(it, curve) }
        val bmp = Bitmap.createBitmap(px, b.w, b.h, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream().use { o -> bmp.compress(Bitmap.CompressFormat.JPEG, 90, o); o.toByteArray() }
        bmp.recycle(); Preview(out, curve)
    }

    /** Original (appareil, sinon kDrive) avec [curve] appliquée, en pleine résolution → fichier TEMPORAIRE (à effacer). */
    suspend fun renderOriginal(p: PhotoEntity, params: AutoTone.Params, suffix: String = "_sig", description: String? = null): File =
        renderOriginal(p, null, suffix, description, params)

    suspend fun renderOriginal(p: PhotoEntity, curve: AutoTone.Curve?, suffix: String = "_sig", description: String? = null, params: AutoTone.Params? = null): File = withContext(Dispatchers.IO) {
        val original = source.active()?.let { t -> ByteArrayOutputStream().use { o -> t.download(p.cardPath, o, Priority.FULLSCREEN, { _, _ -> }); o.toByteArray() } }
            ?: p.remotePath?.let { r -> dav.open().use { it.client.get(r.trim('/').split('/'), maxBytes = 128L shl 20) } }
            ?: throw IOException("original introuvable : appareil éteint et photo pas encore sur kDrive")
        var reduced = false
        val bmp = try { BitmapFactory.decodeByteArray(original, 0, original.size, BitmapFactory.Options().apply { inMutable = true }) }
            catch (e: OutOfMemoryError) { reduced = true; BitmapFactory.decodeByteArray(original, 0, original.size, BitmapFactory.Options().apply { inMutable = true; inSampleSize = 2 }) }
            ?: throw IOException("décodage impossible (format non JPEG ?)")
        if (curve == null) ImageProcessor.tone(bmp, params ?: AutoTone.Params())   // courbe mesurée sur l'image entière
        else {
            // par bandes de 256 lignes : pas de second tableau de 24 Mpx en mémoire
            val strip = IntArray(bmp.width * 256)
            var y = 0
            while (y < bmp.height) {
                val h = minOf(256, bmp.height - y)
                bmp.getPixels(strip, 0, bmp.width, 0, y, bmp.width, h); AutoTone.apply(strip, curve, 0, bmp.width * h)
                bmp.setPixels(strip, 0, bmp.width, 0, y, bmp.width, h); y += h
            }
        }
        if (reduced) AppLog.w("Wand", "${p.name} : résolution réduite (mémoire insuffisante)")
        val tmp = File(ctx.cacheDir, "share/wand").apply { mkdirs() }.let { File(it, p.name.substringBeforeLast('.') + suffix + ".jpg") }
        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }; bmp.recycle()
        ImageProcessor.copyExif(ExifInterface(original.inputStream()), tmp, description)
        tmp
    }

    /** Version signée envoyée sur kDrive à côté de l'original ({nom}_sig.jpg, jamais d'écrasement) ; renvoie le chemin. */
    suspend fun saveToKdrive(p: PhotoEntity, curve: AutoTone.Curve, description: String? = null): String = withContext(Dispatchers.IO) {
        val tmp = renderOriginal(p, curve, description = description)
        try {
            val s = settings.current()
            val dir = RemotePathPlanner.dir(s.remoteRoot, p.dayKey ?: LocalDate.now().toString())
            dav.open().use { sess ->
                sess.client.ensureDirs(dir)
                sess.client.uploadNoOverwrite(dir, tmp.name, tmp.length(), "image/jpeg", null, {}, { tmp.inputStream() })
            }.also { AppLog.i("Wand", "${p.name} → $it") }
        } finally { tmp.delete() }
    }
}
