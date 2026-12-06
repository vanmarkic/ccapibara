package com.ccapibara.rpsync.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Vecteurs de référence partagés avec le client macOS (docs/shared/autotone-golden.json, cf. docs/shared/README.md) :
 * même courbe au niveau près des deux côtés. black/white exacts, LUT à ±1.
 */
class AutoToneGoldenTest {
    private fun gray(g: Int) = (0xFF shl 24) or (g shl 16) or (g shl 8) or g

    /** Entrées définies par formule (entiers 32 bits), cf. docs/shared/README.md. */
    private fun input(name: String): IntArray = when (name) {
        "dark" -> IntArray(20000) { i -> gray(5 + (i * 7919) % 106) }
        "bright" -> IntArray(20000) { i -> gray(140 + (i * 7919) % 113) }
        "full" -> IntArray(20000) { i -> gray((i * 7919) % 256) }
        "face" -> IntArray(40000) { i -> gray(if (i % 10 == 0) 110 + (i * 31) % 41 else 5 + (i * 7919) % 56) }
        "color" -> IntArray(20000) { i -> (0xFF shl 24) or (((i * 7919) % 256) shl 16) or (((i * 911) % 200) shl 8) or ((i * 1031) % 150) }
        else -> error("entrée inconnue : $name")
    }

    @Test fun same_curves_as_macos() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/shared/autotone-golden.json") }.firstOrNull { it.isFile }
        assumeTrue("docs/shared/autotone-golden.json absent", file != null)
        val root = Json.parseToJsonElement(file!!.readText()).jsonObject
        val cases = root.getValue("cases").jsonArray
        assertTrue(cases.size >= 40)
        val inputs = HashMap<String, IntArray>()
        for (c in cases.map { it.jsonObject }) {
            val name = c.getValue("name").jsonPrimitive.content
            val p = c.getValue("params").jsonObject
            val params = AutoTone.Params(p.getValue("strength").jsonPrimitive.double, p.getValue("ev").jsonPrimitive.double,
                p.getValue("contrast").jsonPrimitive.double, p.getValue("highlights").jsonPrimitive.double)
            val px = inputs.getOrPut(c.getValue("input").jsonPrimitive.content) { input(c.getValue("input").jsonPrimitive.content) }
            val curve = AutoTone.analyze(px, params, c.getValue("sampleStep").jsonPrimitive.int)
            assertEquals("$name : noir", c.getValue("black").jsonPrimitive.int, curve.black)
            assertEquals("$name : blanc", c.getValue("white").jsonPrimitive.int, curve.white)
            val lut = c.getValue("lut").jsonArray.map { it.jsonPrimitive.int }
            for (v in 0..255) assertTrue("$name : lut[$v] = ${curve.lut[v]} (Mac : ${lut[v]})", kotlin.math.abs(curve.lut[v] - lut[v]) <= 1)
        }
    }
}
