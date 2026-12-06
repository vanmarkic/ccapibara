package com.ccapibara.rpsync.share

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.ccapibara.rpsync.domain.ResizeMath
import com.ccapibara.rpsync.domain.SharePreset
import java.io.File
import java.io.InputStream

/**
 * Redimensionnement + compression pour le partage.
 *  - décodage échantillonné (inSampleSize) puis mise à l'échelle filtrée : pas d'OOM sur 26 Mpx ;
 *  - orientation EXIF appliquée physiquement (les métadonnées d'origine ne sont pas recopiées telles quelles) ;
 *  - EXIF utiles recopiés, GPS retiré si demandé.
 */
object ImageProcessor {
    internal val KEEP = listOf(
        ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT,
    )
    internal val GPS = listOf(
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
    )

    /** Recopie les EXIF utiles (GPS et orientation compris) : version retouchée en pleine résolution. */
    fun copyExif(src: ExifInterface, out: File, description: String? = null) {
        val dst = ExifInterface(out.absolutePath)
        (KEEP + GPS + ExifInterface.TAG_ORIENTATION).forEach { tag -> src.getAttribute(tag)?.let { dst.setAttribute(tag, it) } }
        dst.setAttribute(ExifInterface.TAG_SOFTWARE, "RP Sync")
        // libellé + réglages, lisibles par le client macOS (format : docs/android/reponse-macos-2026-12-06.md)
        description?.let { dst.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, it) }
        dst.saveAttributes()
    }

    /** [open] doit pouvoir être appelé plusieurs fois (bornes, EXIF, décodage). */
    /** Applique les réglages de tonalité (signature) à un bitmap, par bandes : courbe mesurée sur l'image elle-même. */
    fun tone(bmp: Bitmap, params: com.ccapibara.rpsync.domain.AutoTone.Params): Bitmap {
        val b = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true).also { bmp.recycle() }
        val sample = IntArray(b.width * b.height / 16 + 1); var k = 0
        for (y in 0 until b.height step 4) for (x in 0 until b.width step 4) if (k < sample.size) sample[k++] = b.getPixel(x, y)
        val curve = com.ccapibara.rpsync.domain.AutoTone.analyze(sample.copyOf(k), params)
        val strip = IntArray(b.width * 256); var y = 0
        while (y < b.height) { val h = minOf(256, b.height - y)
            b.getPixels(strip, 0, b.width, 0, y, b.width, h); com.ccapibara.rpsync.domain.AutoTone.apply(strip, curve, 0, b.width * h)
            b.setPixels(strip, 0, b.width, 0, y, b.width, h); y += h }
        return b
    }

    fun process(open: () -> InputStream, preset: SharePreset, stripGps: Boolean, out: File, tone: com.ccapibara.rpsync.domain.AutoTone.Params? = null) {
        val exif = open().use { ExifInterface(it) }
        val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val rotated = orientation in listOf(ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        val srcW = bounds.outWidth; val srcH = bounds.outHeight
        require(srcW > 0 && srcH > 0) { "image illisible" }
        val (ow, oh) = if (rotated) srcH to srcW else srcW to srcH
        val (tw, th) = ResizeMath.target(ow, oh, preset)
        val (dw, dh) = if (rotated) th to tw else tw to th            // cible dans le repère du capteur
        val opts = BitmapFactory.Options().apply { inSampleSize = ResizeMath.inSampleSize(srcW, srcH, dw, dh) }
        val decoded = open().use { BitmapFactory.decodeStream(it, null, opts) } ?: error("décodage impossible")

        val m = Matrix()
        m.postScale(dw.toFloat() / decoded.width, dh.toFloat() / decoded.height)
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
        }
        var result = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
        if (result !== decoded) decoded.recycle()
        if (tone != null) result = tone(result, tone)   // signature du photographe
        out.outputStream().use { result.compress(Bitmap.CompressFormat.JPEG, ResizeMath.quality(preset), it) }
        result.recycle()

        val dst = ExifInterface(out.absolutePath)
        (KEEP + if (stripGps) emptyList() else GPS).forEach { tag -> exif.getAttribute(tag)?.let { dst.setAttribute(tag, it) } }
        dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        dst.saveAttributes()
    }
}
