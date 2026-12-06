package com.ccapibara.rpsync.data.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class DownscaleTest {
    private fun jpeg(w: Int, h: Int) = ByteArrayOutputStream().use { o ->
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF8844AA.toInt()) }.compress(Bitmap.CompressFormat.JPEG, 95, o); o.toByteArray() }

    @Test fun big_jpeg_becomes_screen_sized_and_lighter() {
        val src = jpeg(6000, 4000)   // capteur 24 Mpx
        val out = Downscale.jpeg(src, maxEdge = 2048)!!
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(out, 0, out.size, o)
        assertEquals(2048, maxOf(o.outWidth, o.outHeight)); assertEquals(1365, o.outHeight)
        assertTrue(out.size < src.size)
    }

    @Test fun small_jpeg_kept_size_and_garbage_is_null() {
        val out = Downscale.jpeg(jpeg(800, 600))!!
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(out, 0, out.size, o)
        assertEquals(800, o.outWidth)
        assertNull(Downscale.jpeg(ByteArray(100) { 7 }))
    }
}
