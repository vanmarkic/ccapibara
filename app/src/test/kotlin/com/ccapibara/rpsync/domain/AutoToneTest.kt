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
        val c = AutoTone.analyze(px, AutoTone.Params(highlights = 0.0))
        assertTrue("courbe ≈ identité (γ=${c.gamma}, noir ${c.black}, blanc ${c.white})", c.lut.withIndex().all { (i, v) -> kotlin.math.abs(i - v) <= 8 })
        // avec la protection des clairs (Auto) : tons moyens intacts, seuls les clairs sont légèrement retenus
        val a = AutoTone.analyze(px)
        assertTrue((0..150).all { kotlin.math.abs(a.lut[it] - it) <= 8 }); assertTrue(a.lut[220] < 220); assertEquals(255, a.lut[255])
    }

    @Test fun every_preset_and_extreme_is_monotonic() {
        val px = img(5, 200)
        val all = AutoTone.PRESETS.values + listOf(AutoTone.Params(ev = 1.0, contrast = 1.0, highlights = 0.75), AutoTone.Params(ev = -1.0, contrast = -1.0, highlights = 0.75))
        for (p in all) { val l = AutoTone.analyze(px, p).lut; assertTrue(p.toString(), (1..255).all { l[it] >= l[it - 1] }) }
    }

    @Test fun s_curve_and_inverse_s() {
        val px = img(0, 255)
        val flat = AutoTone.analyze(px, AutoTone.Params(highlights = 0.0)).lut
        val s = AutoTone.analyze(px, AutoTone.Params(contrast = 0.5, highlights = 0.0)).lut
        val inv = AutoTone.analyze(px, AutoTone.Params(contrast = -0.5, highlights = 0.0)).lut
        assertTrue(s[64] < flat[64] && s[192] > flat[192])        // S : ombres plus sombres, clairs plus clairs
        assertTrue(inv[64] > flat[64] && inv[192] < flat[192])    // S inversé : l'inverse
    }

    @Test fun arrows_move_exposure() {
        val px = img(30, 180); val p = AutoTone.Params()
        fun mean(q: AutoTone.Params) = IntArray(px.size) { px[it] }.also { AutoTone.apply(it, AutoTone.analyze(px, q)) }.let(AutoTone::meanLuma)
        assertTrue(mean(p.brighter()) > mean(p) + 3); assertTrue(mean(p.darker()) < mean(p) - 3)
        assertEquals(1.0, generateSequence(p) { it.brighter() }.drop(20).first().ev, 1e-9)   // borné
    }

    /** Scène sombre avec un visage dans la pénombre : « Ombres » le lève sans le brûler, mieux qu'une courbe sans protection. */
    @Test fun face_in_shadow_is_not_blown() {
        val r = Random(2)
        val px = IntArray(40_000) { i -> val g = if (i % 10 == 0) r.nextInt(110, 150) else r.nextInt(5, 60); (0xFF shl 24) or (g shl 16) or (g shl 8) or g }
        fun faceMean(q: AutoTone.Params): Double { val c = AutoTone.analyze(px, q); return px.filterIndexed { i, _ -> i % 10 == 0 }.map { c.lut[it and 0xFF] }.average() }
        val unprotected = faceMean(AutoTone.Params(ev = 0.3, highlights = 0.0))
        val shadows = faceMean(AutoTone.PRESETS.getValue("Ombres"))
        assertTrue("visage : $shadows (sans protection : $unprotected)", shadows < unprotected && shadows < 215)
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
