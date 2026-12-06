package com.ccapibara.rpsync.domain

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * « Baguette magique » : correction LÉGÈRE de l'exposition, calculée sur l'histogramme de luminance.
 *  1. niveaux : noir et blanc pris aux percentiles 0,5 % / 99,5 %, étirés à moitié seulement ([strength]) et bornés ;
 *  2. tons moyens : gamma qui rapproche à moitié la luminance moyenne de 118/255, borné à [0,75 ; 1,35].
 * Une seule table de 256 valeurs appliquée aux trois canaux : teintes conservées, aucun effet local.
 * Pur (pixels ARGB en IntArray) : même courbe calculée sur l'aperçu et appliquée à l'original.
 */
object AutoTone {
    data class Curve(val lut: IntArray, val black: Int, val white: Int, val gamma: Double) {
        val isIdentity get() = lut.withIndex().all { (i, v) -> kotlin.math.abs(i - v) <= 1 }
    }

    private fun luma(c: Int) = (299 * (c shr 16 and 0xFF) + 587 * (c shr 8 and 0xFF) + 114 * (c and 0xFF)) / 1000

    fun analyze(pixels: IntArray, strength: Double = 0.5, sampleStep: Int = 1): Curve {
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
        val gamma = (ln(target / 255.0) / ln(mean / 255.0)).coerceIn(0.75, 1.35)
        val lut = IntArray(256) { v -> (255.0 * (stretch(v) / 255.0).pow(gamma)).roundToInt().coerceIn(0, 255) }
        return Curve(lut, black, white, gamma)
    }

    fun apply(pixels: IntArray, c: Curve, from: Int = 0, to: Int = pixels.size) {
        val l = c.lut
        for (k in from until to) {
            val p = pixels[k]
            pixels[k] = (p and -0x1000000) or (l[p shr 16 and 0xFF] shl 16) or (l[p shr 8 and 0xFF] shl 8) or l[p and 0xFF]
        }
    }

    fun meanLuma(pixels: IntArray): Double = pixels.sumOf { luma(it).toLong() }.toDouble() / pixels.size
}
