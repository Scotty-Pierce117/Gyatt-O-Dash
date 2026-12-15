package dev.gyattodash.decoder

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Defensive `.ltgauge` extraction from model replies and the validation-only
 * paste-reader seam (issue #69 re-scope): the same refusals as paste, and no
 * write until the user confirms the preview.
 */
class GaugeExtractionTest {

    private val validGauge = """
        {
          "schema_version": 2,
          "id": "01J8DASHGAGE00000000000000",
          "name": "Extracted Coolant",
          "data": {
            "channel": "clt",
            "fallbacks": ["coolant", "CLT"],
            "range": { "min": 0, "max": 280 },
            "low_warn": 160,
            "warn": 225,
            "crit": 250
          },
          "renderer": { "id": "analog-dial" },
          "motion": { "preset": "analog" }
        }
    """.trimIndent()

    private fun tempLibrary(): GaugeLibrary {
        val dir = Files.createTempDirectory("gauge-extraction").toFile()
        return GaugeLibrary(File(dir, "gauges"))
    }

    @Test
    fun `extracts a gauge wrapped in markdown fences and prose`() {
        val reply = """
            Sure — here is the gauge you asked for:

            ```json
            $validGauge
            ```

            Save it as a .ltgauge file.
        """.trimIndent()
        val extracted = assertNotNull(GaugeExtraction.extract(reply))
        assertEquals("Extracted Coolant", extracted.document["name"]!!.toString().trim('"'))
        val check = GaugeLibrary.validateText(extracted.text)
        assertIs<GaugeLibrary.TextCheck.Ok>(check)
    }

    @Test
    fun `prefers a gauge-shaped object over an earlier prose JSON object`() {
        val reply = """
            I will return something like {"note": "schema"} first.
            Then the document:
            $validGauge
        """.trimIndent()
        val extracted = assertNotNull(GaugeExtraction.extract(reply))
        val check = assertIs<GaugeLibrary.TextCheck.Ok>(
            GaugeLibrary.validateText(extracted.text),
        )
        assertEquals("01J8DASHGAGE00000000000000", GaugeFiles.id(check.document))
    }

    @Test
    fun `handles braces and escaped quotes inside JSON strings`() {
        val gauge = validGauge.replace(
            "Extracted Coolant",
            "Boost {Bar} \\\"quoted\\\"",
        )
        val reply = "Here it is:\n```\n$gauge\n```\nEnjoy."
        val extracted = assertNotNull(GaugeExtraction.extract(reply))
        assertIs<GaugeLibrary.TextCheck.Ok>(GaugeLibrary.validateText(extracted.text))
    }

    @Test
    fun `no valid JSON object yields null and an honest message`() {
        assertNull(GaugeExtraction.extract("I cannot make that gauge."))
        assertNull(GaugeExtraction.extract("[1, 2, 3]"))
        assertNull(GaugeExtraction.extract("```json\n{ \"schema_version\": 2, \n```"))
        assertTrue(GaugeExtraction.NO_JSON_MESSAGE.contains("did not contain a valid JSON object"))
    }

    @Test
    fun `validation-only check uses the paste refusals and writes nothing`() {
        val library = tempLibrary()
        assertIs<GaugeLibrary.TextCheck.Ok>(GaugeLibrary.validateText(validGauge))
        assertTrue(library.entries().isEmpty(), "validating must not write a gauge")

        val cases = listOf(
            "not a gauge at all" to "gauge document",
            """{"kind":"gdash","schema_version":2}""" to "dashboard",
            validGauge.replace("\"max\": 280", "\"max\": 1e400") to "range",
            validGauge.replace("\"warn\": 225", "\"warn\": 1e400") to "finite",
            validGauge.replace("\"warn\": 225", "\"warn\": 100") to "ascend",
            validGauge + " ".repeat(GaugeLibrary.MAX_DOCUMENT_BYTES.toInt()) to "4 MB",
        )
        for ((text, expected) in cases) {
            val check = GaugeLibrary.validateText(text)
            val refused = assertIs<GaugeLibrary.TextCheck.Refused>(check)
            assertTrue(refused.message.contains(expected), "${refused.message} should name $expected")
            // The import path refuses the same text with the identical words.
            val imported = library.importText(text)
            val importRefused = assertIs<GaugeLibrary.Outcome.Refused>(imported)
            assertEquals(refused.message, importRefused.message)
        }
        assertTrue(library.entries().isEmpty())
    }

    @Test
    fun `validation-only check sandbox-gates painter source like paste`() {
        val source = "function drawDynamic(ctx) { fetch('x'); }"
        val quoted = kotlinx.serialization.json.JsonPrimitive(source).toString()
        val painter = """
            {
              "schema_version": 2,
              "id": "01J8DASHBAR000000000000000",
              "name": "Painted Bar",
              "data": { "channel": "map", "range": { "min": 0, "max": 250 } },
              "renderer": { "id": "custom-bar", "source": $quoted, "api": "ltgauge-draw/1" }
            }
        """.trimIndent()
        val refused = assertIs<GaugeLibrary.TextCheck.Refused>(
            GaugeLibrary.validateText(painter),
        )
        assertTrue(refused.message.contains("fetch"))
        assertTrue(refused.message.contains("not allowed in a renderer"))
    }

    @Test
    fun `extracted invalid gauge is refused by the shared reader with a named error`() {
        val reply = "```json\n" + validGauge.replace("\"warn\": 225", "\"warn\": 1e400") + "\n```"
        val extracted = assertNotNull(GaugeExtraction.extract(reply))
        val refused = assertIs<GaugeLibrary.TextCheck.Refused>(
            GaugeLibrary.validateText(extracted.text),
        )
        assertTrue(refused.message.contains("finite"), refused.message)
        assertTrue(refused.message.contains("gauge document"), refused.message)
    }
}
