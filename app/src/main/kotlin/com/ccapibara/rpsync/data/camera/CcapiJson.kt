package com.ccapibara.rpsync.data.camera

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Lecture GÉNÉRIQUE des réponses CCAPI : aucun schéma supposé.
 * Les chemins sont toutes les chaînes « /ccapi/... » (relatives ou absolues) d'une réponse.
 */
object CcapiJson {
    private val ABS = Regex("""^https?://[^/]+(/ccapi/.*)$""")
    private val MEDIA = Regex("""\.(jpe?g|cr3|cr2|mp4|mov|hif|heic)$""", RegexOption.IGNORE_CASE)

    fun paths(el: JsonElement): Set<String> {
        val out = linkedSetOf<String>()
        fun walk(e: JsonElement) {
            when (e) {
                is JsonObject -> e.values.forEach(::walk)
                is JsonArray -> e.forEach(::walk)
                is JsonPrimitive -> if (e.isString) {
                    val s = e.content
                    if (s.startsWith("/ccapi/")) out += s else ABS.find(s)?.let { out += it.groupValues[1] }
                }
            }
        }
        walk(el); return out
    }

    fun isMedia(p: String) = MEDIA.containsMatchIn(p.substringBefore('?'))

    fun findLong(el: JsonElement, key: Regex): Long? = when (el) {
        is JsonObject -> el.entries.firstNotNullOfOrNull { (k, v) -> if (key.containsMatchIn(k)) (v as? JsonPrimitive)?.let { it.longOrNull ?: it.content.toLongOrNull() } else null }
            ?: el.values.firstNotNullOfOrNull { findLong(it, key) }
        is JsonArray -> el.firstNotNullOfOrNull { findLong(it, key) }
        else -> null
    }

    fun findString(el: JsonElement, key: Regex): String? = when (el) {
        is JsonObject -> el.entries.firstNotNullOfOrNull { (k, v) -> if (key.containsMatchIn(k)) (v as? JsonPrimitive)?.takeIf { it.isString }?.content else null }
            ?: el.values.firstNotNullOfOrNull { findString(it, key) }
        is JsonArray -> el.firstNotNullOfOrNull { findString(it, key) }
        else -> null
    }
}

/**
 * Formats CCAPI VÉRIFIÉS sur Canon EOS RP, firmware 1.6.0, CCAPI v1.0 (2026-12-05).
 * Réponses réelles dans docs/ccapi-samples/json/.
 *
 * ?kind=number  → {"contentsnumber":41,"pagenumber":1}
 * ?kind=info    → {"filesize":3372215,"protect":"disable","archive":"enable",
 *                   "rotate":"0","rating":"off",
 *                   "lastmodifieddate":"Sat, 05 Dec 2026 00:25:38 GMT","playtime":null}
 * ?kind=thumbnail → JPEG ~11 Ko
 * ?kind=display   → JPEG ~254 Ko
 * ?page=N         → même format que le listing ({"url":[...]})
 * event/polling   → {} quand rien n'a changé
 */
object CcapiHypotheses {
    const val ROOT = "/ccapi"                       // seul point d'entrée codé en dur
    fun thumbnail(p: String) = "$p?kind=thumbnail"
    fun display(p: String) = "$p?kind=display"
    fun info(p: String) = "$p?kind=info"
    fun count(dir: String) = "$dir?kind=number"
    fun page(dir: String, n: Int) = "$dir?page=$n"
    val PAGE_COUNT_KEY = Regex("pagenumber", RegexOption.IGNORE_CASE)
    val CONTENTS_COUNT_KEY = Regex("contentsnumber", RegexOption.IGNORE_CASE)
    val SIZE_KEY = Regex("filesize", RegexOption.IGNORE_CASE)
    val DATE_KEY = Regex("lastmodifieddate", RegexOption.IGNORE_CASE)
    val MODEL_KEY = Regex("productname", RegexOption.IGNORE_CASE)
}
