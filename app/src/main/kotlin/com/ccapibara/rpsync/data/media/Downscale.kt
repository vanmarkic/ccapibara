package com.ccapibara.rpsync.data.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/** Réduit un JPEG en mémoire (aperçu plein écran) : décodage échantillonné, puis JPEG ~[maxEdge] px. Rien sur disque. */
object Downscale {
    fun jpeg(bytes: ByteArray, maxEdge: Int = 2048, quality: Int = 85): ByteArray? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= maxEdge) sample *= 2
        // sens de prise de vue appliqué aux pixels : le JPEG réduit n'a plus d'EXIF, il doit être droit par lui-même
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?.let { Orient.upright(it, Orient.exif(bytes)) } ?: return null
        val long = maxOf(bmp.width, bmp.height)
        val scaled = if (long > maxEdge) Bitmap.createScaledBitmap(bmp, bmp.width * maxEdge / long, bmp.height * maxEdge / long, true) else bmp
        return ByteArrayOutputStream().use { out -> scaled.compress(Bitmap.CompressFormat.JPEG, quality, out); out.toByteArray() }
            .also { if (scaled !== bmp) bmp.recycle(); scaled.recycle() }
    }
}
