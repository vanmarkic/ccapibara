package com.ccapibara.rpsync.ui.gallery

/**
 * Pincer sur la grille : on cumule le facteur de zoom d'un geste ; au-delà d'un seuil, une colonne de moins
 * (vignettes plus grandes) ou de plus, puis le cumul repart de 1 (plusieurs pas possibles dans un même geste).
 */
object GridZoom {
    const val MIN = 2; const val MAX = 8; const val DEFAULT = 4
    private const val STEP_IN = 1.25f; private const val STEP_OUT = 0.8f

    /** Nouvelles (colonnes, cumul) après un facteur de zoom [factor]. */
    fun step(columns: Int, accum: Float, factor: Float): Pair<Int, Float> {
        val a = accum * factor
        return when {
            a >= STEP_IN && columns > MIN -> (columns - 1) to 1f
            a <= STEP_OUT && columns < MAX -> (columns + 1) to 1f
            a >= STEP_IN || a <= STEP_OUT -> columns to 1f   // déjà à la limite
            else -> columns to a
        }
    }
}
