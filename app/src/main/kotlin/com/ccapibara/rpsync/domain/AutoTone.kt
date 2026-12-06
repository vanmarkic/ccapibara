package com.ccapibara.rpsync.domain

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * « Baguette magique » : correction LÉGÈRE de l'exposition, calculée sur l'histogramme de luminance.
 *  1. niveaux : noir et blanc pris aux percentiles 0,5 % / 99,5 %, étirés en partie ([Params.strength]) et bornés ;
 *  2. tons moyens : gamma qui rapproche en partie la luminance moyenne de 118/255, borné, décalé par [Params.ev] (◀ ▶) ;
 *  3. contraste : courbe en S (> 0) ou en S inversé (< 0, éclaircit les ombres, retient les clairs) ;
 *  4. protection des hautes lumières : épaule douce au-dessus de 60 % (visages éclairés non brûlés).
 * Une seule table de 256 valeurs appliquée aux trois canaux : teintes conservées, aucun effet local.
 * Pur (pixels ARGB en IntArray) : même courbe calculée sur l'aperçu et appliquée à l'original.
 */
object AutoTone {
    /** [contrast] ∈ [-1, 1] ; [highlights] ∈ [0, 0,75] (au-delà la courbe ne serait plus monotone) ; [ev] ∈ [-1, 1]. */
    data class Params(val strength: Double = 0.5, val ev: Double = 0.0, val contrast: Double = 0.0, val highlights: Double = 0.3) {
        fun brighter() = copy(ev = (ev + EV_STEP).coerceAtMost(1.0))
        fun darker() = copy(ev = (ev - EV_STEP).coerceAtLeast(-1.0))
    }
    const val EV_STEP = 0.15

    /** Préréglages proposés à l'utilisateur (libellé → réglages). */
    val PRESETS = linkedMapOf(
        "Auto" to Params(),
        "Doux" to Params(strength = 0.35, contrast = -0.35, highlights = 0.4),
        "Ombres" to Params(strength = 0.5, ev = 0.3, contrast = -0.5, highlights = 0.6),   // S inversé : ombres levées, clairs retenus
        "Contraste" to Params(strength = 0.5, contrast = 0.4, highlights = 0.2),
    )

    data class Curve(val lut: IntArray, val black: Int, val white: Int, val gamma: Double) {
        val isIdentity get() = lut.withIndex().all { (i, v) -> kotlin.math.abs(i - v) <= 1 }
    }

    private fun luma(c: Int) = (299 * (c shr 16 and 0xFF) + 587 * (c shr 8 and 0xFF) + 114 * (c and 0xFF)) / 1000

    fun analyze(pixels: IntArray, params: Params = Params(), sampleStep: Int = 1): Curve {
        val strength = params.strength
        val hist = IntArray(256); var n = 0
        var i = 0
        while (i < pixels.size) { hist[luma(pixels[i])]++; n++; i += sampleStep }
        fun pct(p: Double): Int { var acc = 0; val limit = n * p; for (v in 0..255) { acc += hist[v]; if (acc > limit) return v }; return 255 }
        val lo = pct(0.005); val hi = pct(0.995)
        // étirement partiel et borné : on ne remonte jamais un noir au-delà de 40 ni un blanc sous 200
        val black = (lo * strength).roundToInt().coerceIn(0, 40)
        val white = (255 - (255 - hi) * strength).roundToInt().coerceIn(200, 255)
        val range = (white - black).coerceAtLeast(1)
        fun stretch(v: Int) = ((v - black) * 255.0 / range).coerceIn(0.0, 255.0)
        // moyenne après étirement → gamma vers 118, à moitié
        var sum = 0.0; for (v in 0..255) sum += hist[v] * stretch(v)
        val mean = (sum / n.coerceAtLeast(1)).coerceIn(1.0, 254.0)
        val target = mean + (118.0 - mean) * strength
        val autoGamma = (ln(target / 255.0) / ln(mean / 255.0)).coerceIn(0.75, 1.35)
        val gamma = (autoGamma * 2.0.pow(-params.ev)).coerceIn(0.5, 2.0)
        val k = params.contrast.coerceIn(-1.0, 1.0); val h = params.highlights.coerceIn(0.0, 0.75)
        val lut = IntArray(256) { v ->
            var x = (stretch(v) / 255.0).pow(gamma)
            x -= k * kotlin.math.sin(2 * Math.PI * x) / (2 * Math.PI)                         // S (k>0) / S inversé (k<0), monotone
            if (x > SHOULDER) { val d = (x - SHOULDER) / (1 - SHOULDER); x -= h * (1 - SHOULDER) * 4 * d * d * (1 - d) }
            (255.0 * x).roundToInt().coerceIn(0, 255)
        }
        return Curve(lut, black, white, gamma)
    }

    private const val SHOULDER = 0.6

    fun apply(pixels: IntArray, c: Curve, from: Int = 0, to: Int = pixels.size) {
        val l = c.lut
        for (k in from until to) {
            val p = pixels[k]
            pixels[k] = (p and -0x1000000) or (l[p shr 16 and 0xFF] shl 16) or (l[p shr 8 and 0xFF] shl 8) or l[p and 0xFF]
        }
    }

    fun meanLuma(pixels: IntArray): Double = pixels.sumOf { luma(it).toLong() }.toDouble() / pixels.size
}
