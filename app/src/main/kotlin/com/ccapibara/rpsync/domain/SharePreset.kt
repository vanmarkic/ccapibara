package com.ccapibara.rpsync.domain

sealed interface SharePreset {
    val label: String
    data object Original : SharePreset { override val label = "Original" }
    data class LongEdge(override val label: String, val px: Int, val quality: Int) : SharePreset
    data class Width(override val label: String, val px: Int, val quality: Int) : SharePreset

    companion object {
        val MESSAGING = LongEdge("Messagerie", 1600, 80)
        val SOCIAL = LongEdge("Réseaux sociaux", 2048, 85)
        val INSTAGRAM = Width("Instagram", 1080, 90)
        fun custom(px: Int, q: Int) = LongEdge("Personnalisé", px.coerceIn(320, 8000), q.coerceIn(30, 100))
    }
}

object ResizeMath {
    /** Taille cible (sans agrandissement). w/h = dimensions APRÈS orientation. */
    fun target(w: Int, h: Int, preset: SharePreset): Pair<Int, Int> = when (preset) {
        SharePreset.Original -> w to h
        is SharePreset.LongEdge -> {
            val long = maxOf(w, h)
            if (long <= preset.px) w to h
            else { val r = preset.px.toDouble() / long; Math.round(w * r).toInt().coerceAtLeast(1) to Math.round(h * r).toInt().coerceAtLeast(1) }
        }
        is SharePreset.Width -> if (w <= preset.px) w to h
            else preset.px to Math.round(h * preset.px.toDouble() / w).toInt().coerceAtLeast(1)
    }

    /** Plus grande puissance de 2 telle que l'image échantillonnée reste ≥ la cible (évite les OOM). */
    fun inSampleSize(srcW: Int, srcH: Int, dstW: Int, dstH: Int): Int {
        var s = 1
        while (srcW / (s * 2) >= dstW && srcH / (s * 2) >= dstH) s *= 2
        return s
    }

    fun quality(preset: SharePreset) = when (preset) {
        SharePreset.Original -> 100
        is SharePreset.LongEdge -> preset.quality
        is SharePreset.Width -> preset.quality
    }
}
