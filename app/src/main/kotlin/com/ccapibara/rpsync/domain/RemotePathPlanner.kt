package com.ccapibara.rpsync.domain

/** /{racine}/EOS RP/{YYYY}/{YYYY-MM-DD}/{nom original}, collisions suffixées, jamais d'écrasement. */
object RemotePathPlanner {
    fun dir(root: String, day: String): List<String> {
        val segs = root.split('/').filter { it.isNotBlank() }
        val year = day.take(4)
        return segs + listOf("EOS RP", year, day)
    }

    fun candidate(fileName: String, attempt: Int): String {
        if (attempt == 0) return fileName
        val dot = fileName.lastIndexOf('.')
        return if (dot <= 0) "${fileName}_$attempt" else fileName.substring(0, dot) + "_$attempt" + fileName.substring(dot)
    }

    fun join(segments: List<String>) = "/" + segments.joinToString("/")
}
