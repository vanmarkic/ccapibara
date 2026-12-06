package com.ccapibara.rpsync.domain.signature

import com.ccapibara.rpsync.domain.AutoTone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Signature de retouche du photographe : réglages RELATIFS (chaque photo est d'abord mesurée, cf. [AutoTone]),
 * appliqués partout à l'affichage et au partage. Une photo n'a que des ÉCARTS ([Offset]) par rapport à elle :
 * si la signature évolue, les écarts restent par-dessus.
 */
data class Signature(val base: AutoTone.Params = AutoTone.Params(), val enabled: Boolean = true) {
    fun apply(o: Offset): AutoTone.Params =
        base.copy(ev = (base.ev + o.ev).coerceIn(-1.0, 1.0), contrast = (base.contrast + o.contrast).coerceIn(-1.0, 1.0))
}

/** Écart d'une photo par rapport à la signature. */
data class Offset(val ev: Double = 0.0, val contrast: Double = 0.0) {
    val isZero get() = abs(ev) < 1e-9 && abs(contrast) < 1e-9
    operator fun minus(o: Offset) = Offset(ev - o.ev, contrast - o.contrast)
}

/**
 * Format de fichier v1 (prévu pour être partagé avec le client macOS via kDrive) :
 * {"version":1,"enabled":true,"strength":0.5,"ev":0.0,"contrast":0.0,"highlights":0.3}
 * Une version inconnue est refusée (null), jamais devinée.
 */
object SignatureCodec {
    @Serializable private data class V1(val version: Int = 1, val enabled: Boolean = true, val strength: Double = 0.5,
                                        val ev: Double = 0.0, val contrast: Double = 0.0, val highlights: Double = 0.3)
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    fun encode(s: Signature) = json.encodeToString(V1.serializer(), V1(1, s.enabled, s.base.strength, s.base.ev, s.base.contrast, s.base.highlights))
    fun decode(text: String?): Signature? = runCatching {
        val v = json.decodeFromString(V1.serializer(), text ?: return null)
        if (v.version != 1) null else Signature(AutoTone.Params(v.strength, v.ev, v.contrast, v.highlights), v.enabled)
    }.getOrNull()
}

/** Mesures d'une scène (sur la vignette) : ce qui distingue « scène sombre », « contre-jour », « photo lumineuse »… */
data class Features(val mean: Double, val p05: Double, val p50: Double, val p95: Double, val clippedHigh: Double, val clippedLow: Double) {
    fun vector() = doubleArrayOf(mean, p05, p50, p95, clippedHigh, clippedLow)
    fun distance(o: Features): Double { val a = vector(); val b = o.vector(); return kotlin.math.sqrt(a.indices.sumOf { (a[it] - b[it]).let { d -> d * d } }) }
    fun encode() = vector().joinToString(";") { "%.4f".format(java.util.Locale.ROOT, it) }

    companion object {
        fun decode(s: String?): Features? = s?.split(';')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 6 }
            ?.let { Features(it[0], it[1], it[2], it[3], it[4], it[5]) }

        fun of(pixels: IntArray): Features {
            val hist = IntArray(256)
            for (c in pixels) hist[(299 * (c shr 16 and 0xFF) + 587 * (c shr 8 and 0xFF) + 114 * (c and 0xFF)) / 1000]++
            val n = pixels.size.coerceAtLeast(1)
            fun pct(p: Double): Double { var acc = 0; for (v in 0..255) { acc += hist[v]; if (acc > n * p) return v / 255.0 }; return 1.0 }
            val mean = (0..255).sumOf { it.toLong() * hist[it] } / (255.0 * n)
            return Features(mean, pct(0.05), pct(0.5), pct(0.95), (250..255).sumOf { hist[it] }.toDouble() / n, (0..5).sumOf { hist[it] }.toDouble() / n)
        }
    }
}

/** Une photo ajustée à la main : sa scène et l'écart choisi. */
data class Example(val features: Features, val offset: Offset)

/**
 * Apprentissage contextuel : « dans ce genre de scène, tu corriges comme ça ».
 *  - suggestion par photo : plus proches voisins dans l'espace des [Features], pondérés par la ressemblance,
 *    avec un rappel vers zéro ([lambda]) : peu d'exemples ou exemples trop différents → presque rien ;
 *  - tendance globale : seulement si la même correction se retrouve dans au moins deux familles de scènes
 *    (sombres / moyennes / claires), avec le même signe et un écart faible entre familles → proposer de
 *    déplacer la base de la signature.
 * Rien n'est appliqué sans validation de l'utilisateur.
 */
class Learner(private val k: Int = 7, private val sigma: Double = 0.15, private val lambda: Double = 1.0) {
    fun suggest(f: Features, examples: List<Example>): Offset? {
        if (examples.isEmpty()) return null
        val near = examples.map { it to it.features.distance(f) }.sortedBy { it.second }.take(k)
        var sw = 0.0; var ev = 0.0; var ct = 0.0
        for ((e, d) in near) { val w = exp(-(d * d) / (sigma * sigma)); sw += w; ev += w * e.offset.ev; ct += w * e.offset.contrast }
        val o = Offset(round(ev / (sw + lambda)), round(ct / (sw + lambda)))
        return o.takeIf { abs(it.ev) >= 0.05 || abs(it.contrast) >= 0.05 }
    }

    fun globalTrend(examples: List<Example>, minPerBin: Int = 3): Offset? {
        val bins = examples.groupBy { when { it.features.mean < 0.35 -> 0; it.features.mean > 0.65 -> 2; else -> 1 } }
            .values.filter { it.size >= minPerBin }
        if (bins.size < 2) return null
        fun trend(sel: (Offset) -> Double, minAbs: Double, maxSpread: Double): Double {
            val means = bins.map { b -> b.map { sel(it.offset) }.average() }
            val sameSign = means.all { it > 0 } || means.all { it < 0 }
            return if (sameSign && means.all { abs(it) >= minAbs } && means.max() - means.min() <= maxSpread) round(means.average()) else 0.0
        }
        val t = Offset(trend({ it.ev }, 0.15, 0.15), trend({ it.contrast }, 0.1, 0.15))
        return t.takeIf { !it.isZero }
    }

    companion object {
        private fun round(x: Double) = (x * 100).roundToInt() / 100.0

        /** Adopter une tendance : la base se déplace, l'écart de chaque photo est recalé d'autant (rendu inchangé). */
        fun adopt(sig: Signature, trend: Offset, photo: Offset): Pair<Signature, Offset> =
            Signature(sig.base.copy(ev = sig.base.ev + trend.ev, contrast = sig.base.contrast + trend.contrast), sig.enabled) to (photo - trend)
    }
}
