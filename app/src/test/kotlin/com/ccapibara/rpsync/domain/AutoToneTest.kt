package com.ccapibara.rpsync.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AutoToneTest {
    /** Image de synthèse : niveaux de gris aléatoires dans [lo, hi]. */
    private fun img(lo: Int, hi: Int, n: Int = 20_000) = Random(1).let { r -> IntArray(n) { val g = r.nextInt(lo, hi + 1); (0xFF shl 24) or (g shl 16) or (g shl 8) or g } }

    @Test fun underexposed_gets_lighter_but_gently() {
        val px = img(5, 110); val before = AutoTone.meanLuma(px)
        val c = AutoTone.analyze(px); AutoTone.apply(px, c)
        val after = AutoTone.meanLuma(px)
        assertTrue("$before → $after", after > before + 15)
        assertTrue("pas de correction brutale : $before → $after", after < 135)
    }

    @Test fun overexposed_gets_darker_but_gently() {
        val px = img(140, 252); val before = AutoTone.meanLuma(px)
        AutoTone.apply(px, AutoTone.analyze(px))
        val after = AutoTone.meanLuma(px)
        assertTrue("$before → $after", after < before - 10)
        assertTrue("$after", after > 110)
    }

    @Test fun well_exposed_is_almost_untouched() {
        val px = img(0, 255)   // pleine dynamique, moyenne ~127
        val c = AutoTone.analyze(px)
        assertTrue("courbe ≈ identité (γ=${c.gamma}, noir ${c.black}, blanc ${c.white})", c.lut.withIndex().all { (i, v) -> kotlin.math.abs(i - v) <= 8 })
    }

    @Test fun hue_preserved_alpha_kept_and_lut_monotonic() {
        val c = AutoTone.analyze(img(20, 120))
        assertTrue((1..255).all { c.lut[it] >= c.lut[it - 1] })
        val px = intArrayOf(0x80402010.toInt()); AutoTone.apply(px, c)
        assertEquals(0x80, px[0] ushr 24)
        val r = px[0] shr 16 and 0xFF; val g = px[0] shr 8 and 0xFF; val b = px[0] and 0xFF
        assertTrue(r >= g && g >= b)   // ordre des canaux conservé : pas de virage de teinte
    }

    @Test fun same_curve_on_preview_and_original() {
        val big = img(10, 100, 200_000); val small = big.copyOfRange(0, 20_000)
        val cs = AutoTone.analyze(small); val cb = AutoTone.analyze(big, sampleStep = 10)
        assertTrue(cs.lut.indices.all { kotlin.math.abs(cs.lut[it] - cb.lut[it]) <= 3 })
    }
}
