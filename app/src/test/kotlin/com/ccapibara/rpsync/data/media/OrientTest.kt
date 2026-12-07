package com.ccapibara.rpsync.data.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class OrientTest {
    /** JPEG paysage 300×200 (capteur) ; [orientation] écrite en EXIF si > 0 (photo prise à la verticale = 6). */
    private fun jpeg(orientation: Int = 0): ByteArray {
        val b = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF336699.toInt()) }
        val bytes = ByteArrayOutputStream().use { o -> b.compress(Bitmap.CompressFormat.JPEG, 90, o); o.toByteArray() }
        if (orientation == 0) return bytes
        val f = File.createTempFile("orient", ".jpg").apply { writeBytes(bytes) }
        ExifInterface(f.absolutePath).apply { setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString()); saveAttributes() }
        return f.readBytes().also { f.delete() }
    }
    private fun size(b: ByteArray) = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(b, 0, b.size, it) }.let { it.outWidth to it.outHeight }

    @Test fun exif_portrait_is_turned_upright() {
        assertEquals(200 to 300, size(Orient.fix(jpeg(6))))
    }

    @Test fun thumbnail_without_exif_uses_original_header() {
        val header = jpeg(6).copyOf(2000)   // début de l'original : l'EXIF est en tête
        assertEquals(6, Orient.fromHeader(header))
        assertEquals(200 to 300, size(Orient.fix(jpeg(0), fallback = Orient.fromHeader(header))))
    }

    @Test fun landscape_and_unknown_are_untouched() {
        val land = jpeg(1); assertEquals(land.toList(), Orient.fix(land, fallback = 6).toList())   // EXIF « normal » prime sur le repli
        val plain = jpeg(0); assertEquals(plain.toList(), Orient.fix(plain).toList())
        assertEquals(1, Orient.fromHeader(ByteArray(100)))
    }

    @Test fun downscaled_preview_keeps_portrait() {
        val big = jpeg(6)
        assertEquals(200 to 300, size(Downscale.jpeg(big, maxEdge = 2048)!!))
    }

    /** Version enregistrée (pleine résolution) : le sens de l'original est recopié dans l'EXIF. */
    @Test fun saved_version_keeps_orientation_tag() {
        val out = File.createTempFile("version", ".jpg").apply { writeBytes(jpeg(0)) }
        com.ccapibara.rpsync.share.ImageProcessor.copyExif(ExifInterface(jpeg(6).inputStream()), out, "{}")
        assertEquals(6, ExifInterface(out.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        out.delete()
    }
}
