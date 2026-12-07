package com.ccapibara.rpsync.data.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream

/**
 * Sens de prise de vue. Android ne l'applique pas quand on décode soi-même (BitmapFactory), et un ré-encodage
 * le perd : on redresse donc les pixels, et l'image produite n'a plus besoin d'EXIF pour s'afficher droite.
 * Les vignettes de l'appareil n'ont pas d'EXIF : leur sens vient de l'en-tête de l'original ([fromHeader]).
 */
object Orient {
    /** Code EXIF d'orientation lu dans un JPEG (ou son début) ; 0 si absent ou illisible. */
    fun exif(bytes: ByteArray): Int = runCatching {
        ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
    }.getOrDefault(0)

    /** Sens d'après les premiers octets de l'original : 1 (normal) si rien n'est trouvé, jamais 0. */
    fun fromHeader(header: ByteArray): Int = exif(header).takeIf { it in 1..8 } ?: 1

    fun matrix(code: Int): Matrix? = Matrix().apply {
        when (code) {
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(270f); postScale(-1f, 1f) }
            else -> return null
        }
    }

    fun upright(bmp: Bitmap, code: Int): Bitmap {
        val m = matrix(code) ?: return bmp
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also { if (it !== bmp) bmp.recycle() }
    }

    /**
     * JPEG redressé : sens EXIF de l'image s'il existe, sinon [fallback] (sens de l'original, pour les vignettes).
     * Renvoie les octets d'origine si rien n'est à tourner.
     */
    fun fix(jpeg: ByteArray, fallback: Int = 0, quality: Int = 90): ByteArray {
        val code = exif(jpeg).takeIf { it > 1 } ?: (if (exif(jpeg) == 1) 1 else fallback)
        if (matrix(code) == null) return jpeg
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return jpeg
        val up = upright(bmp, code)
        return ByteArrayOutputStream().use { o -> up.compress(Bitmap.CompressFormat.JPEG, quality, o); o.toByteArray() }.also { up.recycle() }
    }
}
