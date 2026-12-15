package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue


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
}
