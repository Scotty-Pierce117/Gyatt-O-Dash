package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.contentOrNull


/**
 * The palette window's pure contracts (issue #71, ADR 0006): every section is
 * collapsed by default and expansion is remembered per session in memory, and
 * tapping a row selects that row's document for the preview pane and Place.
 */
class PaletteWindowTest {

    private fun entry(renderer: String, name: String, id: String, readOnly: Boolean = false) =
        GaugeLibrary.Entry(
            id = id,
            name = name,
            document = GaugeFiles.withName(GaugeFiles.starter(renderer)!!, name),
            updatedAt = 1L,
            readOnly = readOnly,
        )

    // -- collapsed by default + per-session memory ----------------------------

    @Test
    fun `every section opens collapsed on a fresh session`() {
        val expansion = PaletteExpansion()
        val sections = PaletteSection.catalogue(
            listOf(
                entry("tach", "Tach", "factory-tach", readOnly = true),
                entry("h-bar", "Bar", "factory-bar", readOnly = true),
                entry("digital-readout", "Readout", "factory-readout", readOnly = true),
                entry("trend", "Trend", "factory-trend", readOnly = true),
                entry("led", "Lamp", "factory-led", readOnly = true),
                entry("label", "Label", "factory-label", readOnly = true),
                entry("pictogram", "Pictogram", "factory-pictogram", readOnly = true),
            ),
        )
        assertTrue(sections.size >= 9, "all seven families plus Your gauges and Start from type")
        for (section in sections) {
            assertFalse(expansion.isExpanded(section), "${section.key} must start collapsed")
        }
        assertTrue(expansion.expandedKeys().isEmpty())
    }

    @Test
    fun `toggling a section remembers only that section in the session`() {
        val expansion = PaletteExpansion()
        val circular = PaletteSection.Factory(GaugeFamily.Circular)
        val bars = PaletteSection.Factory(GaugeFamily.Bars)

        assertTrue(expansion.toggle(circular))
        assertTrue(expansion.isExpanded(circular))
        assertFalse(expansion.isExpanded(bars))
        assertFalse(expansion.isExpanded(PaletteSection.YourGauges))

        // A second window open in the same session reads the same memory.
        assertTrue(expansion.isExpanded(circular))

        assertFalse(expansion.toggle(circular))
        assertFalse(expansion.isExpanded(circular))
        assertTrue(expansion.expandedKeys().isEmpty())
    }

    @Test
    fun `your gauges and start from type expand independently`() {
        val expansion = PaletteExpansion()
        expansion.expand(PaletteSection.YourGauges)
        expansion.expand(PaletteSection.StartFromType)
        assertTrue(expansion.isExpanded(PaletteSection.YourGauges))
        assertTrue(expansion.isExpanded(PaletteSection.StartFromType))
        expansion.collapse(PaletteSection.YourGauges)
        assertFalse(expansion.isExpanded(PaletteSection.YourGauges))
        assertTrue(expansion.isExpanded(PaletteSection.StartFromType))
    }

    @Test
    fun `a fresh app start builds a fresh collapsed store`() {
        // The store is memory only: a new process has no persisted expansion.
        val firstSession = PaletteExpansion()
        val section = PaletteSection.Factory(GaugeFamily.Circular)
        firstSession.toggle(section)
        assertTrue(firstSession.isExpanded(section))

        val nextAppStart = PaletteExpansion()
        assertFalse(nextAppStart.isExpanded(section))
        assertTrue(nextAppStart.expandedKeys().isEmpty())
    }

    @Test
    fun `the catalogue keeps the family order and appends the two non-factory sections`() {
        val entries = listOf(
            entry("digital-readout", "Readout", "r1", readOnly = true),
            entry("tach", "Tach", "t1", readOnly = true),
            entry("h-bar", "Bar", "b1", readOnly = true),
        )
        val sections = PaletteSection.catalogue(entries)
        assertEquals(
            listOf(
                PaletteSection.Factory(GaugeFamily.Circular),
                PaletteSection.Factory(GaugeFamily.Bars),
                PaletteSection.Factory(GaugeFamily.Readout),
                PaletteSection.YourGauges,
                PaletteSection.StartFromType,
            ),
            sections,
        )
        // A non-factory entry does not create a factory family section.
        assertEquals(
            listOf(PaletteSection.YourGauges, PaletteSection.StartFromType),
            PaletteSection.catalogue(listOf(entry("tach", "Mine", "u1"))),
        )
    }

    // -- row-to-preview selection contract ------------------------------------

    @Test
    fun `nothing is selected until a row is tapped`() {
        val selection = PaletteSelection.NONE
        assertFalse(selection.hasPreview)
        assertNull(selection.preview)
        assertNull(selection.placeableDocument)
    }

    @Test
    fun `tapping a saved or factory row previews its document verbatim`() {
        val factory = entry("tach", "Race Tach", "factory-tach", readOnly = true)
        val saved = entry("digital-readout", "My Readout", "my-readout")
        val selection = PaletteSelection.NONE.selectEntry(factory)

        val preview = selection.preview
        assertNotNull(preview)
        assertTrue(selection.hasPreview)
        assertEquals("entry:factory-tach", preview!!.key)
        assertEquals("Race Tach", preview.title)
        assertSame(factory.document, preview.document)
        assertSame(factory.document, selection.placeableDocument)

        // A different row replaces the selection.
        val replaced = selection.selectEntry(saved)
        assertEquals("entry:my-readout", replaced.preview!!.key)
        assertEquals("My Readout", replaced.preview!!.title)
        assertSame(saved.document, replaced.preview!!.document)
        // The old selection object is immutable and unchanged.
        assertEquals("entry:factory-tach", selection.preview!!.key)
    }

    @Test
    fun `tapping a starter mints a blank document of that renderer`() {
        val outcome = PaletteSelection.NONE.selectStarter("analog-dial")
        val selected = outcome as? PaletteSelect.Selected
            ?: error("expected a starter selection, got $outcome")
        val preview = selected.selection.preview!!
        assertEquals("starter:analog-dial", preview.key)
        assertEquals("Analog dial", preview.title)
        assertEquals("analog-dial", GaugeFiles.rendererId(preview.document))
        assertNotNull(GaugeFiles.id(preview.document), "the starter document has an id to place")
        assertNull(GaugeFiles.problem(preview.document, "starter"), "a starter is a valid gauge document")
        assertSame(preview.document, selected.selection.placeableDocument)
    }

    @Test
    fun `an unknown starter renderer is refused by name and writes nothing`() {
        val outcome = PaletteSelection.NONE.selectStarter("not-a-renderer")
        val refused = outcome as? PaletteSelect.Refused
            ?: error("expected a refusal, got $outcome")
        assertTrue(refused.message.contains("not-a-renderer"))
        assertTrue(refused.message.contains("starter"))
    }

    @Test
    fun `each starter tap is a fresh gauge document`() {
        val first = (PaletteSelection.NONE.selectStarter("tach") as PaletteSelect.Selected)
            .selection.preview!!.document
        val second = (PaletteSelection.NONE.selectStarter("tach") as PaletteSelect.Selected)
            .selection.preview!!.document
        assertTrue(GaugeFiles.id(first) != GaugeFiles.id(second), "two taps must not place the same document id")
    }

    // -- the transient edit copy (issue #72) -----------------------------------

    private fun edited(result: PaletteDraft.Result): PaletteDraft =
        (result as? PaletteDraft.Result.Edited)?.draft
            ?: error("expected an edited draft, got $result")

    private fun refused(result: PaletteDraft.Result): PaletteDraft.Result.Refused =
        result as? PaletteDraft.Result.Refused
            ?: error("expected a refusal, got $result")

    @Test
    fun `editing a transient copy never touches the library entry or its document`() {
        val factory = entry("tach", "Race Tach", "factory-tach", readOnly = true)
        val source = factory.document
        val sourceText = source.toString()
        val draft = PaletteDraft.of(source)
        assertFalse(draft.edited)
        assertEquals(sourceText, draft.document.toString())

        val ranged = edited(draft.withRangeAndUnits(0.0, 9000.0, "rpm"))
        assertTrue(ranged.edited)
        assertEquals(9000.0, GaugeEdits.facts(ranged.document).max)
        assertEquals("rpm", GaugeEdits.facts(ranged.document).units)

        val tuned = edited(
            ranged.withThresholds(Thresholds.Values(warn = 7000.0, crit = 8000.0), 50.0, 120.0),
        )
        assertEquals(7000.0, GaugeEdits.facts(tuned.document).thresholds.warn)

        val coloured = edited(tuned.withStateColour("warn", "#ff0000"))
        assertEquals("#ff0000", GaugeEdits.facts(coloured.document).palette["warn"])

        val moved = edited(coloured.withMotionPreset("racing"))
        assertEquals("racing", infoOf(moved.document)["motionPreset"])

        val rebound = edited(moved.withChannel("RPMValue"))
        assertEquals("RPMValue", infoOf(rebound.document)["channel"])

        // The source document and its palette entry are untouched throughout.
        assertEquals(sourceText, source.toString())
        assertEquals(sourceText, factory.document.toString())
        assertFalse(draft.edited)
    }

    @Test
    fun `refused transient edits leave the draft unchanged`() {
        val source = GaugeFiles.withId(GaugeFiles.starter("digital-readout")!!, "my-readout")
        val draft = PaletteDraft.of(source)
        val badRange = refused(draft.withRangeAndUnits(100.0, 100.0, "rpm"))
        assertTrue(badRange.message.contains("less than"))
        val badWeight = refused(draft.withTypography(GaugeEdits.Typography(weight = 50)))
        assertTrue(badWeight.message.contains("weight"))
        val badThresholds = refused(
            draft.withThresholds(Thresholds.Values(warn = 90.0, crit = 80.0), null, null),
        )
        assertTrue(badThresholds.message.isNotBlank())
        val badColour = refused(draft.withStateColour("warn", "not-a-colour"))
        assertTrue(badColour.message.contains("not-a-colour"))
        val blankLabel = refused(draft.withLabelTypography(GaugeEdits.LabelTypography(text = "")))
        assertTrue(blankLabel.message.contains("empty"))
        assertFalse(draft.edited)
    }

    @Test
    fun `typography label and pictogram edits land on the transient copy only`() {
        val readoutSource = GaugeFiles.withId(GaugeFiles.starter("digital-readout")!!, "my-readout")
        val readout = PaletteDraft.of(readoutSource)
        val styled = edited(
            readout.withTypography(GaugeEdits.Typography(family = "Dash Sans", size = 0.5, digits = 2)),
        )
        assertEquals("Dash Sans", GaugeEdits.facts(styled.document).typography.family)
        assertEquals(2, GaugeEdits.facts(styled.document).typography.digits)
        assertEquals(readoutSource, readout.document)

        val labelSource = GaugeFiles.withId(GaugeFiles.starter("label")!!, "my-label")
        val label = PaletteDraft.of(labelSource)
        val retexted = edited(
            label.withLabelTypography(GaugeEdits.LabelTypography(text = "Coolant °F", align = "right")),
        )
        assertEquals("Coolant °F", GaugeEdits.facts(retexted.document).label.text)
        assertEquals(labelSource, label.document)

        val pictogramSource = GaugeFiles.withId(GaugeFiles.starter("pictogram")!!, "my-pictogram")
        val gift = PaletteDraft.of(pictogramSource)
        val asset = kotlinx.serialization.json.buildJsonObject {
            put("id", kotlinx.serialization.json.JsonPrimitive("pict-warn"))
            put("kind", kotlinx.serialization.json.JsonPrimitive("svg"))
            put("data", kotlinx.serialization.json.JsonPrimitive("PHN2Zz48L3N2Zz4="))
        }
        val art = edited(gift.withPictogramImage("warn", asset))
        assertEquals("pict-warn", GaugeEdits.facts(art.document).pictogramImages["warn"])
        assertEquals(pictogramSource, gift.document)
    }

    @Test
    fun `a pre-edited factory copy no longer matches the factory fork check`() {
        val factoryId = "01J8DASHFG0000000000000001"
        val factoryDoc = GaugeFiles.withId(GaugeFiles.starter("tach")!!, factoryId)
        val factory = GaugeLibrary.Entry(
            id = "factory-tach",
            name = "Race Tach",
            document = factoryDoc,
            updatedAt = 1L,
            readOnly = true,
        )
        // Before editing, the exact factory document is still factory origin.
        assertEquals(
            "factory-tach",
            FactoryFork.sourceFor(factoryId, factoryDoc, listOf(factory))?.id,
        )

        val draft = PaletteDraft.of(factoryDoc)
        val editedDoc = edited(draft.withRangeAndUnits(0.0, 9000.0, "rpm")).document
        val editedId = GaugeFiles.id(editedDoc)!!
        // The edited copy is an ordinary user document with a fresh id.
        assertTrue(editedId != factoryId)
        assertFalse(editedId.startsWith(GaugeLibrary.FACTORY_ID_PREFIX))
        assertNull(FactoryFork.sourceFor(editedId, editedDoc, listOf(factory)))
        // Even with a factory-prefixed (re-minted) id or the original factory
        // id, the edited content fails the factory-content check.
        assertNull(FactoryFork.sourceFor("01J8DASHFG0000000000000002", editedDoc, listOf(factory)))
        assertNull(FactoryFork.sourceFor(factoryId, editedDoc, listOf(factory)))
        // The library entry's source document is pristine.
        assertEquals(factoryDoc, factory.document)
    }

    @Test
    fun `a saved gauge keeps its id when edited`() {
        val savedDoc = GaugeFiles.withId(GaugeFiles.starter("tach")!!, "saved-tach")
        val saved = PaletteDraft.of(savedDoc)
        // A no-op edit does not rewrite identity.
        val same = edited(saved.withRangeAndUnits(0.0, 100.0, null))
        assertEquals("saved-tach", GaugeFiles.id(same.document))
        val changed = edited(saved.withRange(0.0, 9000.0))
        assertEquals("saved-tach", GaugeFiles.id(changed.document))
        assertTrue(changed.edited)
        assertNull(GaugeFiles.problem(changed.document, "edited copy"))
    }

    @Test
    fun `withDocument replaces the previewed document and keeps the row identity`() {
        val factory = entry("tach", "Race Tach", "factory-tach", readOnly = true)
        val selection = PaletteSelection.NONE.selectEntry(factory)
        val draft = PaletteDraft.of(factory.document)
        val editedDoc = edited(draft.withUnits("rpm")).document
        val replaced = selection.withDocument(editedDoc)
        assertEquals("entry:factory-tach", replaced.preview!!.key)
        assertEquals("Race Tach", replaced.preview!!.title)
        assertSame(editedDoc, replaced.preview!!.document)
        assertSame(editedDoc, replaced.placeableDocument)
        // An empty selection stays empty.
        assertSame(PaletteSelection.NONE, PaletteSelection.NONE.withDocument(editedDoc))
    }

    @Test
    fun `withReplacedDocument swaps the transient working copy and validates the document`() {
        val source = GaugeFiles.withName(GaugeFiles.starter("tach")!!, "Source")
        val sourceId = GaugeFiles.id(source)!!
        val draft = PaletteDraft.of(source)
        val next = GaugeFiles.withName(source, "AI Copy")
        val replaced = edited(draft.withReplacedDocument(next))
        assertTrue(replaced.edited)
        assertEquals(source, replaced.source)
        assertEquals(sourceId, GaugeFiles.id(replaced.document))
        assertEquals("AI Copy", GaugeFiles.name(replaced.document))
        assertFalse(draft.edited)
        assertEquals(source, draft.document)

        val invalid = kotlinx.serialization.json.buildJsonObject {
            put("schema_version", kotlinx.serialization.json.JsonPrimitive(2))
        }
        assertTrue(draft.withReplacedDocument(invalid) is PaletteDraft.Result.Refused)
        assertFalse(draft.edited)
    }

    /** Reads the few document facts the transient-edit test asserts. */
    private fun infoOf(document: kotlinx.serialization.json.JsonObject): Map<String, String?> {
        val data = document["data"] as? kotlinx.serialization.json.JsonObject
        val motion = document["motion"] as? kotlinx.serialization.json.JsonObject
        return mapOf(
            "channel" to (data?.get("channel") as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull,
            "motionPreset" to (motion?.get("preset") as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull,
        )
    }
}
