package com.ccapibara.rpsync.ui.gallery

import android.graphics.Bitmap
import coil3.size.Size
import coil3.transform.Transformation
import com.ccapibara.rpsync.domain.AutoTone
import com.ccapibara.rpsync.share.ImageProcessor

/** Vignette de la galerie avec la signature (+ écart de la photo) : même rendu relatif qu'en plein écran. */
class SignatureTransformation(private val params: AutoTone.Params) : Transformation() {
    override val cacheKey = "signature:$params"
    override suspend fun transform(input: Bitmap, size: Size): Bitmap =
        ImageProcessor.tone(input.copy(Bitmap.Config.ARGB_8888, true), params)
}
