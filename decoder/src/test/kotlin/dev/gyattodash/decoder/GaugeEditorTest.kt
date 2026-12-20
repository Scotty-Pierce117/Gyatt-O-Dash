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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir

/**
 * The gauge editor's writes (issue #60), at the store boundary.
 *
 * Since issue #62 these tests exercise the document-commit primitives directly
 * (no edit session open) — the same code Save runs. The buffered edit surface
 * path, where a write lands in the session and only Save touches the file, is
 * pinned in `EditSessionTest`.
 *
 * The editor's two document facts — the display range and the units — are
 * round-tripped through a real thawed entry on a real (temporary) filesystem,
 * because that is the contract the sheet relies on: the document is the truth
 * (ADR 0004), an export re-bundles what the phone wrote, and a refused edit
 * leaves the file exactly as it was.
 *
 * Stage 3's readout typography is pinned the same way: each of the model's
 * fields lands at its own path (`style.readout.font.*`, `style.readout.size`,
 * `align`, `unit_inline`, and `data.digits` — the model keeps the digit count on
 * the data binding), and clearing one removes the override rather than writing
 * a default, so the family default returns through the cascade.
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
                // The tach authors its digit count, which the typography facts
                // now expose beside the readout's style (stage 3).
                typography = GaugeEdits.Typography(digits = 0),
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
                // The tach authors its digit count, which the typography facts
                // now expose beside the readout's style (stage 3).
                typography = GaugeEdits.Typography(digits = 0),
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
            DocumentStore.channelOverridesOf(store.dashDocument(id)!!),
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

    // -- typography (the readout family, stage 3) --------------------------------

    /** The fixture's digital readout: 80..120 %, one authored decimal digit. */
    private val trim = "fixture-trim"

    /** The fixture's digital readout as it is authored: digits 1, no style. */
    private val trimTypography = GaugeEdits.Typography(digits = 1)

    /** One field of a gauge document by dotted path; null when it is absent. */
    private fun at(gauge: JsonObject, path: String): JsonPrimitive? {
        val parts = path.split(".")
        var node: JsonObject = gauge
        for (part in parts.dropLast(1)) {
            node = node[part] as? JsonObject ?: return null
        }
        return node[parts.last()] as? JsonPrimitive
    }

    /**
     * Each field of the model's readout typography, one at a time: it lands at
     * the model's own path, the editor reads it back, and clearing it removes
     * the field (the family default returns through the cascade) instead of
     * writing a default value.
     */
    @Test
    fun `every readout typography field round-trips and clears as an override`() {
        val cases = listOf(
            Triple(
                "style.readout.font.family",
                "IBM Plex Sans",
                GaugeEdits.Typography(family = "IBM Plex Sans"),
            ),
            Triple("style.readout.font.weight", "700", GaugeEdits.Typography(weight = 700)),
            Triple("style.readout.font.italic", "true", GaugeEdits.Typography(italic = true)),
            Triple("style.readout.font.tracking", "0.05", GaugeEdits.Typography(tracking = 0.05)),
            Triple("style.readout.size", "0.55", GaugeEdits.Typography(size = 0.55)),
            Triple("style.readout.align", "right", GaugeEdits.Typography(align = "right")),
            Triple("data.digits", "3", GaugeEdits.Typography(digits = 3)),
            Triple(
                "style.readout.unit_inline",
                "false",
                GaugeEdits.Typography(unitInline = false),
            ),
        )
        for ((path, expected, changed) in cases) {
            val store = newStore()
            assertEquals(trimTypography, store.gaugeFacts(id, trim)?.typography, "fixture baseline")

            written(store.setGaugeTypography(id, trim, changed))

            val gauge = store.gaugeDocument(id, trim)!!
            assertEquals(expected, at(gauge, path)?.content, "$path did not land in the document")
            assertEquals(changed, store.gaugeFacts(id, trim)?.typography, "$path did not read back")
            // Everything else the gauge says still stands.
            assertEquals(
                "egoCorrectionForVeAnalyze",
                dataOf(store, trim)["channel"]!!.jsonPrimitive.content,
            )

            // Clearing is override removal: the field is gone, not defaulted.
            written(store.setGaugeTypography(id, trim, GaugeEdits.Typography()))
            val cleared = store.gaugeDocument(id, trim)!!
            assertNull(at(cleared, path), "$path stayed as an empty override")
            assertEquals(GaugeEdits.Typography(), store.gaugeFacts(id, trim)?.typography)
            assertNull(cleared["style"], "an emptied readout leaves no style shell behind")
        }
    }

    @Test
    fun `a typography edit leaves the readout fields the editor does not own alone`() {
        val store = newStore()
        val file = store.gaugeFile(id, trim)
        val authored = store.gaugeDocument(id, trim)!!
        val style = (authored["style"] as? JsonObject) ?: JsonObject(emptyMap())
        val readout = (style["readout"] as? JsonObject) ?: JsonObject(emptyMap())
        val withUnowned = JsonObject(
            authored + (
                "style" to JsonObject(
                    style + (
                        "readout" to JsonObject(
                            readout + mapOf(
                                "tabular" to JsonPrimitive(true),
                                "plate" to JsonPrimitive(true),
                                "plate_radius" to JsonPrimitive(0.3),
                            ),
                        )
                    ) + ("title" to JsonObject(mapOf("size" to JsonPrimitive(0.2))))
                )
            ),
        )
        file.writeText(withUnowned.toString())

        written(
            store.setGaugeTypography(
                id,
                trim,
                GaugeEdits.Typography(family = "IBM Plex Sans", size = 0.5, align = "left"),
            ),
        )

        val after = store.gaugeDocument(id, trim)!!
        assertEquals("true", at(after, "style.readout.tabular")?.content, "tabular was overwritten")
        assertEquals("true", at(after, "style.readout.plate")?.content, "plate was overwritten")
        assertEquals("0.3", at(after, "style.readout.plate_radius")?.content, "radius was overwritten")
        assertEquals("0.2", at(after, "style.title.size")?.content, "the title block was overwritten")
        assertEquals("left", at(after, "style.readout.align")?.content)
    }

    @Test
    fun `a typography the model would not accept is refused and nothing is written`() {
        val store = newStore()
        val before = store.gaugeFile(id, trim).readText()

        val cases = listOf(
            GaugeEdits.Typography(weight = 50) to "100 to 900",
            GaugeEdits.Typography(weight = 1000) to "100 to 900",
            GaugeEdits.Typography(size = 0.0) to "greater than 0",
            GaugeEdits.Typography(size = Double.NaN) to "greater than 0",
            GaugeEdits.Typography(align = "middle") to "left, center or right",
            GaugeEdits.Typography(digits = 9) to "0 to 6",
            GaugeEdits.Typography(tracking = Double.POSITIVE_INFINITY) to "finite",
        )
        for ((typography, expected) in cases) {
            assertTrue(
                refused(store.setGaugeTypography(id, trim, typography)).contains(expected),
                "expected a refusal mentioning \"$expected\" for $typography",
            )
        }
        assertEquals(before, store.gaugeFile(id, trim).readText())
    }

    @Test
    fun `an export carries the typography the phone authored`() {
        val store = newStore()
        written(
            store.setGaugeTypography(
                id,
                trim,
                GaugeEdits.Typography(
                    family = "Dash Sans",
                    weight = 700,
                    italic = true,
                    tracking = 0.04,
                    size = 0.5,
                    align = "left",
                    digits = 2,
                    unitInline = false,
                ),
            ),
        )

        val exported = Json.parseToJsonElement(store.exportText(id, "0.0.1")).jsonObject
        val gauge = exported["gauges"]!!.let { it as JsonArray }
            .map { it.jsonObject }
            .single { it["id"]!!.jsonPrimitive.content == trim }
        val readout = gauge["style"]!!.jsonObject["readout"]!!.jsonObject
        val font = readout["font"]!!.jsonObject
        assertEquals("Dash Sans", font["family"]!!.jsonPrimitive.content)
        assertEquals(700, font["weight"]!!.jsonPrimitive.intOrNull)
        assertEquals(true, font["italic"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(0.04, font["tracking"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(0.5, readout["size"]!!.jsonPrimitive.doubleOrNull)
        assertEquals("left", readout["align"]!!.jsonPrimitive.content)
        assertEquals(false, readout["unit_inline"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(2, gauge["data"]!!.jsonObject["digits"]!!.jsonPrimitive.intOrNull)
    }

    // -- label + pictogram (issue #64) ------------------------------------------

    private val labelDashboard = "label-pictogram"
    private val labelId = "01J8DASHCAP100000000000001"
    private val pictogramId = "01J8DASHPCT100000000000001"
    private val labelText = "Coolant °F"

    private fun labelStore(): DocumentStore {
        val store = DocumentStore(tmp.resolve("library-label-pictogram"))
        val file = File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("label-pictogram.gdash")
        val bundle = Bundle.parse(file.readText())
        store.thaw(bundle, file.readBytes(), patchesJson = null)
        return store
    }

    private fun svg(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    private fun JsonObject.imageIds(): Set<String> =
        ((this["assets"] as? JsonObject)?.get("images") as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull }
            ?.toSet()
            .orEmpty()

    @Test
    fun `the label facts read the authored text and typography`() {
        val store = labelStore()
        assertEquals(
            GaugeEdits.LabelTypography(text = labelText, size = 0.55, align = "center"),
            store.gaugeFacts(labelDashboard, labelId)?.label,
        )
    }

    @Test
    fun `every label typography field round-trips and clears as an override`() {
        val cases = listOf(
            Triple(
                "style.label.font.family",
                "IBM Plex Sans",
                GaugeEdits.LabelTypography(text = labelText, family = "IBM Plex Sans"),
            ),
            Triple(
                "style.label.font.weight",
                "700",
                GaugeEdits.LabelTypography(text = labelText, weight = 700),
            ),
            Triple(
                "style.label.font.italic",
                "true",
                GaugeEdits.LabelTypography(text = labelText, italic = true),
            ),
            Triple(
                "style.label.font.tracking",
                "0.05",
                GaugeEdits.LabelTypography(text = labelText, tracking = 0.05),
            ),
            Triple(
                "style.label.size",
                "0.45",
                GaugeEdits.LabelTypography(text = labelText, size = 0.45),
            ),
            Triple(
                "style.label.align",
                "right",
                GaugeEdits.LabelTypography(text = labelText, align = "right"),
            ),
        )
        for ((path, expected, changed) in cases) {
            val store = labelStore()
            written(store.setGaugeLabelTypography(labelDashboard, labelId, changed))

            val gauge = store.gaugeDocument(labelDashboard, labelId)!!
            assertEquals(expected, at(gauge, path)?.content, "$path did not land in the document")
            assertEquals(changed, store.gaugeFacts(labelDashboard, labelId)?.label, "$path did not read back")
            // The authored text is a gauge-document fact; the label still binds nothing.
            val data = gauge["data"]!!.jsonObject
            assertEquals("", data["channel"]!!.jsonPrimitive.content)
            assertEquals(labelText, at(gauge, "style.label.text")?.content)

            // Clearing is override removal; only the required authored text stays.
            written(
                store.setGaugeLabelTypography(
                    labelDashboard,
                    labelId,
                    GaugeEdits.LabelTypography(text = labelText),
                ),
            )
            val cleared = store.gaugeDocument(labelDashboard, labelId)!!
            assertNull(at(cleared, path), "$path stayed as an empty override")
            assertEquals(labelText, at(cleared, "style.label.text")?.content)
            assertEquals(
                GaugeEdits.LabelTypography(text = labelText),
                store.gaugeFacts(labelDashboard, labelId)?.label,
            )
        }
    }

    @Test
    fun `a blank label text is refused and nothing is written`() {
        val store = labelStore()
        val before = store.gaugeFile(labelDashboard, labelId).readText()
        val factsBefore = store.gaugeFacts(labelDashboard, labelId)

        for (blank in listOf("", "   ", "\t\n")) {
            val message = refused(
                store.setGaugeLabelTypography(
                    labelDashboard,
                    labelId,
                    GaugeEdits.LabelTypography(text = blank, size = 0.4),
                ),
            )
            assertTrue(message.contains("authored text"), "unexpected refusal: $message")
            assertTrue(message.contains("empty"), "unexpected refusal: $message")
        }
        assertEquals(before, store.gaugeFile(labelDashboard, labelId).readText())
        assertEquals(factsBefore, store.gaugeFacts(labelDashboard, labelId))
    }

    @Test
    fun `a label typography the model would not accept is refused and nothing is written`() {
        val store = labelStore()
        val before = store.gaugeFile(labelDashboard, labelId).readText()
        val cases = listOf(
            GaugeEdits.LabelTypography(text = labelText, weight = 50) to "100 to 900",
            GaugeEdits.LabelTypography(text = labelText, weight = 1000) to "100 to 900",
            GaugeEdits.LabelTypography(text = labelText, size = 0.0) to "greater than 0",
            GaugeEdits.LabelTypography(text = labelText, size = Double.NaN) to "greater than 0",
            GaugeEdits.LabelTypography(text = labelText, align = "middle") to "left, center or right",
            GaugeEdits.LabelTypography(text = labelText, tracking = Double.POSITIVE_INFINITY) to "finite",
        )
        for ((label, expected) in cases) {
            assertTrue(
                refused(store.setGaugeLabelTypography(labelDashboard, labelId, label)).contains(expected),
                "expected a refusal mentioning \"$expected\" for $label",
            )
        }
        assertEquals(before, store.gaugeFile(labelDashboard, labelId).readText())
    }

    @Test
    fun `an export carries the label typography the phone authored`() {
        val store = labelStore()
        written(
            store.setGaugeLabelTypography(
                labelDashboard,
                labelId,
                GaugeEdits.LabelTypography(
                    text = "Oil Temp °F",
                    family = "Dash Sans",
                    weight = 700,
                    italic = true,
                    tracking = 0.04,
                    size = 0.5,
                    align = "left",
                ),
            ),
        )
        val exported = Json.parseToJsonElement(store.exportText(labelDashboard, "0.0.1")).jsonObject
        val gauge = exported["gauges"]!!.jsonArray.map { it.jsonObject }
            .single { it["id"]!!.jsonPrimitive.content == labelId }
        val label = gauge["style"]!!.jsonObject["label"]!!.jsonObject
        val font = label["font"]!!.jsonObject
        assertEquals("Oil Temp °F", label["text"]!!.jsonPrimitive.content)
        assertEquals("Dash Sans", font["family"]!!.jsonPrimitive.content)
        assertEquals(700, font["weight"]!!.jsonPrimitive.intOrNull)
        assertEquals(true, font["italic"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(0.04, font["tracking"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(0.5, label["size"]!!.jsonPrimitive.doubleOrNull)
        assertEquals("left", label["align"]!!.jsonPrimitive.content)
    }

    @Test
    fun `the pictogram facts read all five per-state artwork ids`() {
        val store = labelStore()
        assertEquals(
            mapOf(
                "low_crit" to "pict-low-crit",
                "low_warn" to "pict-low-warn",
                "normal" to "pict-normal",
                "warn" to "pict-warn",
                "crit" to "pict-crit",
            ),
            store.gaugeFacts(labelDashboard, pictogramId)?.pictogramImages,
        )
    }

    @Test
    fun `a pictogram art pick upserts its asset, prunes a replaced one, and removes back to fallback`() {
        val store = labelStore()
        val art = (Backgrounds.prepare(
            svg("""<svg xmlns="http://www.w3.org/2000/svg"><rect width="8" height="8"/></svg>"""),
        ) as Backgrounds.Check.Accepted).image

        val writtenText = written(
            store.setGaugePictogramImage(labelDashboard, pictogramId, "warn", art),
        )
        val afterSet = Json.parseToJsonElement(writtenText).jsonObject
        assertEquals(
            art.id,
            at(afterSet, "style.pictogram.images.warn")?.content,
        )
        val assets = ((afterSet["assets"] as JsonObject)["images"] as JsonArray)
            .map { it.jsonObject }
        assertTrue(assets.any { it["id"]!!.jsonPrimitive.content == art.id && it["kind"]!!.jsonPrimitive.content == "svg" })
        assertTrue("pict-warn" !in afterSet.imageIds(), "the replaced state's own art should be pruned")
        assertEquals(5, assets.size)
        assertEquals(art.id, store.gaugeFacts(labelDashboard, pictogramId)?.pictogramImages?.get("warn"))
        // The other states and that gauge's own facts stand; the label is untouched.
        assertEquals("pict-crit", store.gaugeFacts(labelDashboard, pictogramId)?.pictogramImages?.get("crit"))
        assertEquals(
            GaugeEdits.LabelTypography(text = labelText, size = 0.55, align = "center"),
            store.gaugeFacts(labelDashboard, labelId)?.label,
        )

        // Share the same asset with another state: removing one keeps the asset.
        written(store.setGaugePictogramImage(labelDashboard, pictogramId, "crit", art))
        val shared = store.gaugeDocument(labelDashboard, pictogramId)!!
        assertEquals(art.id, at(shared, "style.pictogram.images.crit")?.content)
        assertEquals(
            4,
            ((shared["assets"] as JsonObject)["images"] as JsonArray).size,
            "a shared asset is upserted once, and the replaced crit art is pruned",
        )
        written(store.setGaugePictogramImage(labelDashboard, pictogramId, "warn", null))
        val afterRemoveOne = store.gaugeDocument(labelDashboard, pictogramId)!!
        assertNull(at(afterRemoveOne, "style.pictogram.images.warn"))
        assertTrue(art.id in afterRemoveOne.imageIds(), "an asset still used by another state stays")

        // Removing the last reference prunes the asset and leaves the fallback unset.
        written(store.setGaugePictogramImage(labelDashboard, pictogramId, "crit", null))
        val afterRemoveLast = store.gaugeDocument(labelDashboard, pictogramId)!!
        assertNull(at(afterRemoveLast, "style.pictogram.images.crit"))
        assertTrue(art.id !in afterRemoveLast.imageIds(), "the unreferenced asset is pruned")
        assertEquals("pict-low-crit", store.gaugeFacts(labelDashboard, pictogramId)?.pictogramImages?.get("low_crit"))
    }

    @Test
    fun `a pictogram state outside the five is refused and nothing is written`() {
        val store = labelStore()
        val before = store.gaugeFile(labelDashboard, pictogramId).readText()
        val art = (Backgrounds.prepare(svg("<svg xmlns=\"http://www.w3.org/2000/svg\"/>")) as Backgrounds.Check.Accepted).image

        val message = refused(
            store.setGaugePictogramImage(labelDashboard, pictogramId, "hot", art),
        )
        assertTrue(message.contains("not a pictogram state"), message)
        assertEquals(before, store.gaugeFile(labelDashboard, pictogramId).readText())
    }

    @Test
    fun `a pictogram art pick refuses active SVG and writes nothing`() {
        val store = labelStore()
        val before = store.gaugeFile(labelDashboard, pictogramId).readText()
        val check = Backgrounds.prepare(svg("<svg><script>alert(1)</script></svg>"))
        assertTrue(check is Backgrounds.Check.Refused, "the shared seam must refuse active SVG")

        // The seam's refusal never reaches the store; the document is untouched.
        assertEquals(before, store.gaugeFile(labelDashboard, pictogramId).readText())
    }

    // -- whole-document replacement (issue #146 pending AI draft) --------------

    @Test
    fun `replaceGaugeDocument preserves the id buffers one undo step and refuses invalid documents`() {
        val store = newStore()
        val original = store.gaugeDocument(id, tach)!!
        val revised = GaugeFiles.withName(original, "AI Tach")
        written(store.replaceGaugeDocument(id, tach, revised))
        assertEquals("AI Tach", GaugeFiles.name(store.gaugeDocument(id, tach)!!))
        assertEquals(tach, GaugeFiles.id(store.gaugeDocument(id, tach)!!))

        val mismatched = GaugeFiles.withId(revised, "another-id")
        assertTrue(refused(store.replaceGaugeDocument(id, tach, mismatched)).contains("document id"))
        val broken = JsonObject(revised - "renderer")
        assertTrue(refused(store.replaceGaugeDocument(id, tach, broken)).contains("renderer.id"))
        assertEquals("AI Tach", GaugeFiles.name(store.gaugeDocument(id, tach)!!))

        val buffered = GaugeFiles.withName(revised, "AI Buffered")
        val fileBefore = store.gaugeFile(id, tach).readText()
        store.openSession(id)!!
        written(store.replaceGaugeDocument(id, tach, buffered))
        assertEquals("AI Buffered", GaugeFiles.name(store.gaugeDocument(id, tach)!!))
        assertEquals(fileBefore, store.gaugeFile(id, tach).readText(), "a buffered replace leaves the file untouched")
        assertTrue(store.undoSession(id) != null)
        assertEquals("AI Tach", GaugeFiles.name(store.gaugeDocument(id, tach)!!))
        assertEquals(false, store.sessionState(id)!!.canUndo)

        written(store.replaceGaugeDocument(id, tach, buffered))
        assertTrue(store.saveSession(id))
        assertEquals("AI Buffered", GaugeFiles.name(store.gaugeDocument(id, tach)!!))
    }

    @Test
    fun `an export carries the pictogram artwork the phone authored`() {
        val store = labelStore()
        val art = (Backgrounds.prepare(
            svg("""<svg xmlns="http://www.w3.org/2000/svg"><circle cx="4" cy="4" r="4"/></svg>"""),
        ) as Backgrounds.Check.Accepted).image
        written(store.setGaugePictogramImage(labelDashboard, pictogramId, "normal", art))

        val exported = Json.parseToJsonElement(store.exportText(labelDashboard, "0.0.1")).jsonObject
        val gauge = exported["gauges"]!!.jsonArray.map { it.jsonObject }
            .single { it["id"]!!.jsonPrimitive.content == pictogramId }
        assertEquals(
            art.id,
            at(gauge, "style.pictogram.images.normal")?.content,
        )
        val assets = ((gauge["assets"]!!.jsonObject["images"]) as JsonArray)
            .map { it.jsonObject }
        assertTrue(assets.any {
            it["id"]!!.jsonPrimitive.content == art.id &&
                it["data"]!!.jsonPrimitive.content == art.data
        })
        assertTrue("pict-normal" !in assets.map { it["id"]!!.jsonPrimitive.content })
    }
}
