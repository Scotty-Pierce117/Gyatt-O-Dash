package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir

/**
 * The gauge editor's writes (issue #60), at the store boundary.
 *
 * The editor's two document facts — the display range and the units — are
 * round-tripped through a real thawed entry on a real (temporary) filesystem,
 * because that is the contract the sheet relies on: the document is the truth
 * (ADR 0004), an export re-bundles what the phone wrote, and a refused edit
 * leaves the file exactly as it was.
 *
 * The channel is the instance's own `channel_override` in the dash document and
 * is round-tripped here too: the three writes are one section of one editor, so
 * they are pinned together.
 *
 * Not pinned here (no Compose infrastructure): the body long-press, its
 * disambiguation from the corner-handle long-press, and the haptic buzz — they
 * are listed for the phone check instead.
 */
class GaugeEditorTest {

    @TempDir
    lateinit var tmp: File

    private val id = "format-fixture"

    /** The tach: authored 0..8000 rpm, digits 0, warn 6500, crit 7200. */
    private val tach = "fixture-tach"

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")

    /** A thawed fixture entry: the store the editor writes into. */
    private fun newStore(): DocumentStore {
        val store = DocumentStore(tmp.resolve("library"))
        val fixture = Bundle.parse(fixtureFile().readText())
        store.thaw(fixture, fixtureFile().readBytes(), patchesJson = null)
        return store
    }

    private fun written(outcome: GaugeEdits.Outcome): String {
        assertTrue(outcome is GaugeEdits.Outcome.Written, "expected a write, got $outcome")
        return (outcome as GaugeEdits.Outcome.Written).text
    }

    private fun refused(outcome: GaugeEdits.Outcome): String {
        assertTrue(outcome is GaugeEdits.Outcome.Refused, "expected a refusal, got $outcome")
        return (outcome as GaugeEdits.Outcome.Refused).message
    }

    private fun dataOf(store: DocumentStore, gaugeId: String = "fixture-tach"): JsonObject =
        store.gaugeDocument(id, gaugeId)!!["data"]!!.jsonObject

    private fun rangeOf(data: JsonObject): JsonObject = data["range"]!!.jsonObject

    // -- range ------------------------------------------------------------------

    @Test
    fun `a range edit round-trips through the gauge document`() {
        val store = newStore()

        val text = written(store.setGaugeRange(id, tach, -500.0, 9000.0))

        // The document on disk is what changed: the editor reads it back.
        assertEquals(
            GaugeEdits.Facts(
                min = -500.0,
                max = 9000.0,
                units = "rpm",
                thresholds = Thresholds.Values(warn = 6500.0, crit = 7200.0),
            ),
            store.gaugeFacts(id, tach),
        )
        assertEquals(
            text,
            store.gaugeDocument(id, tach)!!.toString(),
            "the returned text is the document as it now stands",
        )

        // Everything else the gauge says is untouched.
        val gauge = store.gaugeDocument(id, tach)!!
        val data = dataOf(store)
        assertEquals(tach, gauge["id"]!!.jsonPrimitive.content)
        assertEquals("RPMValue", data["channel"]!!.jsonPrimitive.content)
        assertEquals(6500.0, data["warn"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(7200.0, data["crit"]!!.jsonPrimitive.doubleOrNull)
        assertEquals("rpm", data["units"]!!.jsonPrimitive.contentOrNull)
    }

    @Test
    fun `a reversed range is refused and nothing is written`() {
        val store = newStore()
        val before = store.gaugeFile(id, tach).readText()

        val message = refused(store.setGaugeRange(id, tach, 8000.0, 0.0))

        assertEquals("min (8000) must be less than max (0)", message)
        assertEquals(
            before,
            store.gaugeFile(id, tach).readText(),
            "a refused range must not rewrite the document",
        )
        assertEquals(
            GaugeEdits.Facts(
                min = 0.0,
                max = 8000.0,
                units = "rpm",
                thresholds = Thresholds.Values(warn = 6500.0, crit = 7200.0),
            ),
            store.gaugeFacts(id, tach),
        )
    }

    @Test
    fun `an empty range is refused as well`() {
        val store = newStore()
        val before = store.gaugeFile(id, tach).readText()

        assertEquals(
            "min (100) must be less than max (100)",
            refused(store.setGaugeRange(id, tach, 100.0, 100.0)),
        )
        assertEquals(before, store.gaugeFile(id, tach).readText())
    }

    @Test
    fun `a range that is not two finite numbers is refused`() {
        val store = newStore()
        val before = store.gaugeFile(id, tach).readText()

        assertTrue(refused(store.setGaugeRange(id, tach, Double.NaN, 10.0)).contains("finite"))
        assertTrue(
            refused(store.setGaugeRange(id, tach, 0.0, Double.POSITIVE_INFINITY)).contains("finite"),
        )
        assertEquals(
            "A range needs both a minimum and a maximum.",
            GaugeEdits.rangeProblem(null, 10.0),
        )
        assertEquals(before, store.gaugeFile(id, tach).readText())
    }

    // -- units ------------------------------------------------------------------

    @Test
    fun `a units edit round-trips through the gauge document`() {
        val store = newStore()

        written(store.setGaugeUnits(id, tach, " RPM "))

        assertEquals("RPM", store.gaugeFacts(id, tach)?.units, "units are trimmed")
    }

    @Test
    fun `blank units remove the field rather than writing an empty one`() {
        val store = newStore()

        written(store.setGaugeUnits(id, tach, "   "))

        val data = dataOf(store)
        assertNull(data["units"], "an empty suffix is not a units value")
        assertNull(store.gaugeFacts(id, tach)?.units)
        // The rest of the gauge still stands.
        assertEquals("RPMValue", data["channel"]!!.jsonPrimitive.content)
        assertEquals(0.0, data["digits"]!!.jsonPrimitive.doubleOrNull)
    }

    // -- channel (the instance's own override) -----------------------------------

    @Test
    fun `a channel edit round-trips through the dash document`() {
        val store = newStore()
        val patch = """{"pages":{"page-main":{"fixture-tach":{"channel":"MAPValue"}}}}"""

        val text = store.patchDash(id, patch)
        assertNotNull(text)

        val instance = DocumentStore.instanceOf(
            Json.parseToJsonElement(text).jsonObject,
            "page-main",
            tach,
        )
        assertNotNull(instance)
        assertEquals("MAPValue", instance["channel_override"]!!.jsonPrimitive.contentOrNull)
        // The binding the decoder polls is the instance's, not the gauge's.
        assertEquals(
            listOf(ChannelOverride(tach, "MAPValue", "page-main")),
            store.channelOverrides(id),
        )
        // The gauge document keeps its authored channel: the edit is per instance.
        assertEquals("RPMValue", dataOf(store)["channel"]!!.jsonPrimitive.content)
    }

    // -- the whole set, and the export ------------------------------------------

    @Test
    fun `an export carries the range, the units and the channel the phone wrote`() {
        val store = newStore()
        written(store.setGaugeRange(id, tach, 0.0, 12000.0))
        written(store.setGaugeUnits(id, tach, "rpm x1000"))
        assertNotNull(
            store.patchDash(
                id,
                """{"pages":{"page-main":{"fixture-tach":{"channel":"MAPValue"}}}}""",
            ),
        )

        val exported = Json.parseToJsonElement(store.exportText(id, "0.0.1")).jsonObject
        val gauge = exported["gauges"]!!.let { it as JsonArray }
            .map { it.jsonObject }
            .single { it["id"]!!.jsonPrimitive.content == tach }
        val data = gauge["data"]!!.jsonObject
        assertEquals(0.0, rangeOf(data)["min"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(12000.0, rangeOf(data)["max"]!!.jsonPrimitive.doubleOrNull)
        assertEquals("rpm x1000", data["units"]!!.jsonPrimitive.contentOrNull)
        // The channel travels as the instance's override, as it always has.
        assertTrue(exported.toString().contains("channel_override"))
    }

    // -- refusals that are not about the numbers --------------------------------

    @Test
    fun `a gauge this entry does not carry is refused`() {
        val store = newStore()

        assertTrue(refused(store.setGaugeRange(id, "not-here", 0.0, 10.0)).contains("no document"))
        assertNull(store.gaugeFacts(id, "not-here"))
        assertNull(store.gaugeDocument(id, "not-here"))
    }

    @Test
    fun `a gauge id that is not a safe file name is refused`() {
        val store = newStore()

        assertTrue(
            refused(store.setGaugeRange(id, "../escape", 0.0, 10.0))
                .contains("safe document name"),
        )
    }

    @Test
    fun `a torn gauge document is refused by name, never rewritten`() {
        val store = newStore()
        val file = store.gaugeFile(id, tach)
        file.writeText("{ this is not a gauge")

        assertTrue(refused(store.setGaugeRange(id, tach, 0.0, 10.0)).contains(tach))
        assertEquals("{ this is not a gauge", file.readText())
    }
}
