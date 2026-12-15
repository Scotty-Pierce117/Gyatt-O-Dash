package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * The palette's Paste gauge JSON return path (issue #69): pasted text runs
 * the same `GaugeLibrary` reader and refusals as a `.ltgauge` file import,
 * rejects non-finite/oversized values exactly as files do, and sandbox-gates
 * inline painter code before it enters the palette.
 */
class PasteGaugeTest {

    @org.junit.jupiter.api.io.TempDir
    lateinit var tmp: File

    private fun library(): GaugeLibrary = GaugeLibrary(File(tmp, "gauges"))

    private val happyGauge = """
        {
          "schema_version": 2,
          "id": "01J8DASHGAGE00000000000000",
          "name": "Pasted Coolant",
          "data": {
            "channel": "clt",
            "fallbacks": ["coolant", "CLT"],
            "units": "°F",
            "range": { "min": 0, "max": 280 },
            "low_warn": 160,
            "warn": 225,
            "crit": 250,
            "digits": 0
          },
          "renderer": { "id": "analog-dial" },
          "style": { "palette": { "needle": "#38bdf8" } },
          "motion": { "preset": "analog" }
        }
    """.trimIndent()

    private fun painterGauge(source: String, api: String? = "ltgauge-draw/1"): String {
        val apiField = if (api == null) "" else ",\"api\":\"$api\""
        val quotedSource = kotlinx.serialization.json.JsonPrimitive(source).toString()
        return """
            {
              "schema_version": 2,
              "id": "01J8DASHBAR000000000000000",
              "name": "Painted Bar",
              "data": {
                "channel": "map",
                "range": { "min": 0, "max": 250 }
              },
              "renderer": {
                "id": "custom-bar",
                "source": $quotedSource$apiField
              }
            }
        """.trimIndent()
    }

    private fun refused(outcome: GaugeLibrary.Outcome): String =
        (outcome as? GaugeLibrary.Outcome.Refused)?.message
            ?: error("expected Refused, got $outcome")

    @Test
    fun `pasted text round-trips a valid gauge verbatim`() {
        val lib = library()
        val imported = lib.importText(happyGauge) as? GaugeLibrary.Outcome.Ok
            ?: error("expected the pasted gauge to import")
        assertEquals("pasted-coolant", imported.entry.id)
        assertEquals("Pasted Coolant", imported.entry.name)
        val expected = Json.parseToJsonElement(happyGauge).jsonObject
        assertEquals(expected, imported.entry.document)
        assertEquals(expected.toString(), lib.exportText(imported.entry.id))
    }

    @Test
    fun `pasted dashboard and junk are refused by name like a file`() {
        val lib = library()
        val bundle = """
            {"kind":"gdash","format_version":2,"min_reader":2,"dashboard_id":"x",
             "dash":{"schema_version":2,"name":"X","pages":[]},"gauges":[],"channels":{}}
        """.trimIndent()

        val dashboard = refused(lib.importText(bundle))
        assertTrue(dashboard.contains("dashboard"), dashboard)
        assertTrue(dashboard.contains(".ltgauge"), dashboard)

        val torn = refused(lib.importText("""{"schema_version":2,"id":"x"}"""))
        assertTrue(torn.contains("gauge document"), torn)

        val junk = refused(lib.importText("not a gauge at all"))
        assertTrue(junk.contains("not a gauge document"), junk)
        assertTrue(junk.contains(".ltgauge"), junk)

        // A `.gdash` JSON dashboard is refused by the same words as
        // GaugeFiles.problem gives a file import.
        val document = Json.parseToJsonElement(bundle).jsonObject
        assertEquals(GaugeFiles.problem(document, "That file"), dashboard)
        assertTrue(lib.entries().isEmpty())
    }

    @Test
    fun `non-finite range and threshold values are refused as files are`() {
        val lib = library()
        val infiniteRange = happyGauge.replace("\"max\": 280", "\"max\": 1e400")
        val rangeRefusal = refused(lib.importText(infiniteRange))
        assertTrue(rangeRefusal.contains("range"), rangeRefusal)
        assertTrue(rangeRefusal.contains("gauge document"), rangeRefusal)

        val infiniteThreshold = happyGauge.replace("\"warn\": 225", "\"warn\": 1e400")
        val thresholdRefusal = refused(lib.importText(infiniteThreshold))
        assertTrue(thresholdRefusal.contains("finite"), thresholdRefusal)
        assertTrue(thresholdRefusal.contains("threshold"), thresholdRefusal)

        // Non-ascending thresholds are refused too, and files take the same
        // decision because both enter through GaugeFiles.problem.
        val reversed = happyGauge.replace("\"warn\": 225", "\"warn\": 100")
        val orderRefusal = refused(lib.importText(reversed))
        assertTrue(orderRefusal.contains("ascend"), orderRefusal)

        // The raw JSON parser already refuses literal NaN/Infinity.
        val nan = happyGauge.replace("\"max\": 280", "\"max\": NaN")
        assertTrue(refused(lib.importText(nan)).contains("gauge document"))

        assertTrue(lib.entries().isEmpty())
    }

    @Test
    fun `oversized pasted text is refused with the file import cap`() {
        val lib = library()
        val huge = happyGauge + " ".repeat(GaugeLibrary.MAX_DOCUMENT_BYTES.toInt())
        val refusal = refused(lib.importText(huge))
        assertTrue(refusal.contains("4 MB"), refusal)
        assertTrue(refusal.contains(".ltgauge"), refusal)
        assertTrue(lib.entries().isEmpty())
    }

    @Test
    fun `painter code is sandbox-gated before it enters the palette`() {
        val lib = library()
        val valid = """
            /* fetch is mentioned in this comment only */
            function drawDynamic(ctx) {
              var s = ctx.sink;
              s.setFillStyle(ctx.style.palette.needle);
              s.fillRect(0, 0, ctx.width * ctx.values.bar, ctx.height);
            }
        """.trimIndent()
        (lib.importText(painterGauge(valid)) as? GaugeLibrary.Outcome.Ok)
            ?: error("a valid painter gauge must import")

        val fetch = refused(lib.importText(painterGauge("function drawDynamic(ctx) { fetch('x'); }")))
        assertTrue(fetch.contains("fetch"), fetch)
        assertTrue(fetch.contains("not allowed in a renderer"), fetch)

        val reflection = refused(
            lib.importText(painterGauge("function drawDynamic(ctx) { return ctx.sink.constructor; }")),
        )
        assertTrue(reflection.contains("constructor"), reflection)
        assertTrue(reflection.contains("reflection escape"), reflection)

        val withStatement = refused(
            lib.importText(painterGauge("function drawDynamic(ctx) { with (ctx) { } }")),
        )
        assertTrue(withStatement.contains("with"), withStatement)

        val missingApi = refused(lib.importText(painterGauge(valid, api = null)))
        assertTrue(missingApi.contains("ltgauge-draw/1"), missingApi)

        val wrongApi = refused(lib.importText(painterGauge(valid, api = "ltgauge-draw/2")))
        assertTrue(wrongApi.contains("ltgauge-draw/1"), wrongApi)

        val oversized = refused(
            lib.importText(painterGauge("function drawDynamic(ctx) { " + " ".repeat(70 * 1024) + " }")),
        )
        assertTrue(oversized.contains("budget"), oversized)

        // The same document gets the same refusal from GaugeFiles.problem
        // (the file-import path uses the identical check).
        val document = Json.parseToJsonElement(
            painterGauge("function drawDynamic(ctx) { fetch('x'); }"),
        ).jsonObject
        assertNotNull(GaugeFiles.problem(document, "That file"))
        assertTrue(GaugeFiles.problem(document, "That file")!!.contains("fetch"))
    }
}
