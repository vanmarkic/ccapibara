package com.ccapibara.rpsync.domain.signature

import com.ccapibara.rpsync.domain.AutoTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SignatureTest {
    private fun gray(lo: Int, hi: Int, n: Int = 4000, seed: Int = 1) = Random(seed).let { r -> IntArray(n) { val g = r.nextInt(lo, hi + 1); (0xFF shl 24) or (g shl 16) or (g shl 8) or g } }

    @Test fun offsets_are_relative_to_the_signature() {
        val sig = Signature(AutoTone.Params(ev = 0.2, contrast = 0.3))
        val eff = sig.apply(Offset(ev = 0.15, contrast = -0.1))
        assertEquals(0.35, eff.ev, 1e-9); assertEquals(0.2, eff.contrast, 1e-9)
        // la signature change, l'écart de la photo reste par-dessus
        assertEquals(0.65, sig.copy(base = sig.base.copy(ev = 0.5)).apply(Offset(ev = 0.15)).ev, 1e-9)
        assertEquals(1.0, sig.apply(Offset(ev = 5.0)).ev, 1e-9)   // borné
    }

    @Test fun json_v1_round_trip_and_tolerant() {
        val sig = Signature(AutoTone.Params(strength = 0.4, ev = -0.15, contrast = 0.25, highlights = 0.5), enabled = true)
        val json = SignatureCodec.encode(sig)
        assertTrue(json.contains("\"version\":1"))
        assertEquals(sig, SignatureCodec.decode(json))
        assertEquals(Signature(), SignatureCodec.decode("{\"version\":1}"))       // champs manquants → défauts
        assertNull(SignatureCodec.decode("{\"version\":99}"))                    // version future : refusée, pas devinée
        assertNull(SignatureCodec.decode("n'importe quoi"))
    }

    @Test fun features_describe_the_scene_key() {
        val dark = Features.of(gray(0, 60)); val bright = Features.of(gray(180, 255))
        assertTrue(dark.mean < 0.3 && bright.mean > 0.7)
        assertTrue(dark.p95 < bright.p05)
        assertTrue(Features.of(gray(250, 255)).clippedHigh > 0.5)
        assertTrue(Features.of(gray(0, 4)).clippedLow > 0.5)
    }

    @Test fun learner_needs_evidence_then_follows_context() {
        val dark = Features.of(gray(0, 60)); val bright = Features.of(gray(180, 255))
        val l = Learner()
        assertNull(l.suggest(dark, emptyList()))                                // rien appris
        // le photographe éclaircit ses scènes sombres et assombrit ses scènes claires
        val ex = (1..6).map { Example(Features.of(gray(0, 60, seed = it)), Offset(ev = 0.4)) } +
            (1..6).map { Example(Features.of(gray(180, 255, seed = it)), Offset(ev = -0.3)) }
        val sd = l.suggest(dark, ex)!!; val sb = l.suggest(bright, ex)!!
        assertTrue("sombre : ${sd.ev}", sd.ev > 0.2 && sd.ev <= 0.4)
        assertTrue("clair : ${sb.ev}", sb.ev < -0.15 && sb.ev >= -0.3)
        // aucune tendance globale : les corrections dépendent du contexte
        assertNull(l.globalTrend(ex))
    }

    @Test fun few_or_distant_examples_shrink_to_zero() {
        val l = Learner()
        val ex = listOf(Example(Features.of(gray(0, 60)), Offset(ev = 0.6)))
        val s = l.suggest(Features.of(gray(0, 60, seed = 9)), ex)
        assertTrue("un seul exemple : prudence (${s?.ev})", s == null || s.ev < 0.35)
        val far = l.suggest(Features.of(gray(200, 255)), (1..6).map { Example(Features.of(gray(0, 50, seed = it)), Offset(ev = 0.5)) })
        assertTrue("contexte différent : ${far?.ev}", far == null || kotlin.math.abs(far.ev) < 0.1)
    }

    @Test fun consistent_trend_everywhere_proposes_a_base_update() {
        val l = Learner()
        val ex = (1..5).map { Example(Features.of(gray(0, 60, seed = it)), Offset(ev = 0.3)) } +
            (1..5).map { Example(Features.of(gray(100, 200, seed = it)), Offset(ev = 0.25)) } +
            (1..5).map { Example(Features.of(gray(180, 255, seed = it)), Offset(ev = 0.3)) }
        val t = assertNotNull(l.globalTrend(ex)).let { l.globalTrend(ex)!! }
        assertEquals(0.3, t.ev, 0.06)
        // adopter : la base bouge, les écarts sont recalés → rendu identique pour chaque photo
        val sig = Signature(); val o = Offset(ev = 0.3, contrast = 0.1)
        val (sig2, o2) = Learner.adopt(sig, t, o)
        assertEquals(sig.apply(o).ev, sig2.apply(o2).ev, 1e-9); assertEquals(sig.apply(o).contrast, sig2.apply(o2).contrast, 1e-9)
    }
}
