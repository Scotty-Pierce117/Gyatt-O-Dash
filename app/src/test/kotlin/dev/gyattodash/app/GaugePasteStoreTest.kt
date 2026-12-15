package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeLibrary
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The phone-side Paste gauge JSON path (issue #69) through the app store:
 * the same reader, refusals, 4 MB cap, non-finite rejection and painter
 * sandbox gate as a `.ltgauge` file import.
 */
class GaugePasteStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store(): LibraryStore = LibraryStore(tmp.newFolder("library"))

    private val validGauge = """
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
          "motion": { "preset": "analog" }
        }
    """.trimIndent()

    private fun refused(outcome: GaugeLibrary.Outcome): String =
        (outcome as? GaugeLibrary.Outcome.Refused)?.message
            ?: error("expected Refused, got $outcome")

    private fun painterGauge(source: String): String {
        val quoted = kotlinx.serialization.json.JsonPrimitive(source).toString()
        return """
            {
              "schema_version": 2,
              "id": "01J8DASHBAR000000000000000",
              "name": "Painted Bar",
              "data": { "channel": "map", "range": { "min": 0, "max": 250 } },
              "renderer": {
                "id": "custom-bar",
                "source": $quoted,
                "api": "ltgauge-draw/1"
              }
            }
        """.trimIndent()
    }

    @Test
    fun `a pasted valid gauge lands in the palette and round-trips`() {
        val store = store()
        val outcome = store.importPaletteGaugeText(validGauge)
        val entry = (outcome as? GaugeLibrary.Outcome.Ok)?.entry
            ?: error("expected Ok, got ${(outcome as GaugeLibrary.Outcome.Refused).message}")
        assertEquals("Pasted Coolant", entry.name)
        assertEquals("pasted-coolant", entry.id)
        val document = Json.parseToJsonElement(validGauge).jsonObject
        assertEquals(document, entry.document)
        assertEquals(document.toString(), store.paletteExportText(entry.id))
        assertEquals(listOf(entry.id), store.paletteEntries().map { it.id })
    }

    @Test
    fun `pasted dashboard and junk are refused with the file import's words`() {
        val store = store()
        val bundle = """
            {"kind":"gdash","format_version":2,"min_reader":2,"dashboard_id":"x",
             "dash":{"schema_version":2,"name":"X","pages":[]},"gauges":[],"channels":{}}
        """.trimIndent()

        val dashboard = refused(store.importPaletteGaugeText(bundle))
        assertTrue(dashboard, dashboard.contains("dashboard"))
        assertTrue(dashboard, dashboard.contains(".ltgauge"))
        // Exactly the same reader as a direct palette import.
        assertEquals(dashboard, refused(store.gaugePalette.importText(bundle)))

        val junk = refused(store.importPaletteGaugeText("hello from a chat"))
        assertTrue(junk, junk.contains("gauge document"))
        assertTrue(junk, junk.contains(".ltgauge"))

        val torn = refused(store.importPaletteGaugeText("""{"schema_version":2,"id":"x"}"""))
        assertTrue(torn, torn.contains("gauge document"))
        assertTrue(store.paletteEntries().isEmpty())
    }

    @Test
    fun `pasted non-finite and out-of-order values are refused as files are`() {
        val store = store()
        val infiniteRange = validGauge.replace("\"max\": 280", "\"max\": 1e400")
        val rangeRefusal = refused(store.importPaletteGaugeText(infiniteRange))
        assertTrue(rangeRefusal, rangeRefusal.contains("range"))

        val infiniteThreshold = validGauge.replace("\"warn\": 225", "\"warn\": 1e400")
        val thresholdRefusal = refused(store.importPaletteGaugeText(infiniteThreshold))
        assertTrue(thresholdRefusal, thresholdRefusal.contains("finite"))

        val reversed = validGauge.replace("\"warn\": 225", "\"warn\": 100")
        assertTrue(refused(store.importPaletteGaugeText(reversed)).contains("ascend"))

        assertTrue(store.paletteEntries().isEmpty())
    }

    @Test
    fun `oversized pasted text hits the same 4 MB cap as a file`() {
        val store = store()
        val huge = validGauge + " ".repeat(GaugeLibrary.MAX_DOCUMENT_BYTES.toInt())
        val refusal = refused(store.importPaletteGaugeText(huge))
        assertEquals(GaugeLibrary.TOO_LARGE, refusal)
        assertTrue(refusal, refusal.contains("4 MB"))
        assertTrue(store.paletteEntries().isEmpty())
    }

    @Test
    fun `pasted painter code is sandbox-gated`() {
        val store = store()
        val valid = "function drawDynamic(ctx) { ctx.sink.fillRect(0, 0, ctx.width, ctx.height); }"
        assertTrue(store.importPaletteGaugeText(painterGauge(valid)) is GaugeLibrary.Outcome.Ok)

        val fetch = refused(store.importPaletteGaugeText(painterGauge("function drawDynamic(ctx) { fetch('x'); }")))
        assertTrue(fetch, fetch.contains("fetch"))
        assertTrue(fetch, fetch.contains("not allowed in a renderer"))
        assertTrue(fetch, fetch.contains("gauge document"))
    }

    @Test
    fun `the pasted gauge is a real sibling palette entry on disk`() {
        val root = tmp.newFolder("dash")
        val store = LibraryStore(root)
        val outcome = store.importPaletteGaugeText(validGauge) as? GaugeLibrary.Outcome.Ok
            ?: error("expected Ok")
        val paletteRoot = File(root.parentFile, "gauges")
        assertTrue(File(paletteRoot, "${outcome.entry.id}.json").isFile)
        // A fresh store over the same files sees the pasted gauge.
        assertEquals("Pasted Coolant", LibraryStore(root).paletteEntries().single().name)
    }
}
