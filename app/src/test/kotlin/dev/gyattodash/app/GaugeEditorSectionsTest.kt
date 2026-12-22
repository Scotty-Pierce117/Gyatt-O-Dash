package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gauge editor's section model (issue #87): which authored surfaces exist,
 * in what order, for each renderer family, read-only factory copy and transient
 * copy. The Compose surface renders from this list; the styling itself is
 * device-verified.
 */
class GaugeEditorSectionsTest {

    private fun gauge(renderer: String?) = GaugeInfo(
        id = "g",
        name = "Gauge",
        channel = "rpm",
        units = "rpm",
        motionPreset = "smooth",
        rendererId = renderer,
    )

    private val analog = gauge("dial")
    private val readout = gauge("digital-readout")
    private val label = gauge("label")
    private val pictogram = gauge("pictogram")

    @Test
    fun `an analog gauge has binding response thresholds group colours and palette`() {
        val layout = GaugeEditorSections.forGauge(analog)
        assertEquals(
            listOf(
                GaugeEditorSection.Binding,
                GaugeEditorSection.GaugeResponse,
                GaugeEditorSection.Thresholds,
                GaugeEditorSection.Group,
                GaugeEditorSection.StateColours,
                GaugeEditorSection.Palette,
            ),
            layout.sections,
        )
        assertFalse(layout.showFactoryNotice)
    }

    @Test
    fun `a digital readout adds typography before the palette`() {
        val sections = GaugeEditorSections.forGauge(readout).sections
        assertTrue(GaugeEditorSection.Typography in sections)
        assertFalse(GaugeEditorSection.LabelTypography in sections)
        assertFalse(GaugeEditorSection.PictogramArt in sections)
        assertTrue(sections.indexOf(GaugeEditorSection.Typography) < sections.indexOf(GaugeEditorSection.Palette))
        assertEquals(sections.size, sections.distinct().size)
    }

    @Test
    fun `a label shows only its own typography and the palette`() {
        val sections = GaugeEditorSections.forGauge(label).sections
        assertEquals(
            listOf(
                GaugeEditorSection.LabelTypography,
                GaugeEditorSection.Palette,
            ),
            sections,
        )
    }

    @Test
    fun `a pictogram adds its art section before the palette`() {
        val sections = GaugeEditorSections.forGauge(pictogram).sections
        assertTrue(GaugeEditorSection.PictogramArt in sections)
        assertFalse(GaugeEditorSection.Typography in sections)
        assertFalse(GaugeEditorSection.LabelTypography in sections)
        assertTrue(sections.indexOf(GaugeEditorSection.PictogramArt) < sections.indexOf(GaugeEditorSection.Palette))
    }

    @Test
    fun `thresholds stay editable beside the group membership section for every non-label renderer`() {
        // Issue #146 removed the nested group editor: the section model has no
        // read-only threshold switch and always keeps editable Thresholds
        // before Group (membership create/join/leave). A label has neither.
        for (gauge in listOf(analog, readout, pictogram)) {
            val sections = GaugeEditorSections.forGauge(gauge).sections
            assertTrue(GaugeEditorSection.Thresholds in sections)
            assertTrue(GaugeEditorSection.Group in sections)
            assertTrue(
                sections.indexOf(GaugeEditorSection.Thresholds) <
                    sections.indexOf(GaugeEditorSection.Group),
            )
        }
        val labelSections = GaugeEditorSections.forGauge(label).sections
        assertFalse(GaugeEditorSection.Thresholds in labelSections)
        assertFalse(GaugeEditorSection.Group in labelSections)
    }

    @Test
    fun `a transient copy hides group and palette and keeps the renderer sections`() {
        val analogSections = GaugeEditorSections.forGauge(analog, transient = true).sections
        assertFalse(GaugeEditorSection.Group in analogSections)
        assertFalse(GaugeEditorSection.Palette in analogSections)
        assertEquals(
            listOf(
                GaugeEditorSection.Binding,
                GaugeEditorSection.GaugeResponse,
                GaugeEditorSection.Thresholds,
                GaugeEditorSection.StateColours,
            ),
            analogSections,
        )

        val readoutSections = GaugeEditorSections.forGauge(readout, transient = true).sections
        assertTrue(GaugeEditorSection.Typography in readoutSections)
        assertFalse(GaugeEditorSection.Group in readoutSections)
        assertFalse(GaugeEditorSection.Palette in readoutSections)

        val labelSections = GaugeEditorSections.forGauge(label, transient = true).sections
        assertEquals(listOf(GaugeEditorSection.LabelTypography), labelSections)
    }

    @Test
    fun `a factory gauge shows the fork notice and hides the palette save and reset`() {
        val factory = GaugeEditorSections.forGauge(readout, readOnly = true)
        assertTrue(factory.showFactoryNotice)
        assertFalse(GaugeEditorSection.Palette in factory.sections)
        assertTrue(GaugeEditorSection.Typography in factory.sections)
        assertTrue(GaugeEditorSection.Binding in factory.sections)

        val transientFactory = GaugeEditorSections.forGauge(readout, readOnly = true, transient = true)
        assertFalse(
            "transient mode owns its own status line instead of the factory notice",
            transientFactory.showFactoryNotice,
        )
        assertFalse(GaugeEditorSection.Palette in transientFactory.sections)
    }

    @Test
    fun `the five curated circular renderers add all six analog sections after state colours`() {
        val expected = listOf(
            GaugeEditorSection.Binding,
            GaugeEditorSection.GaugeResponse,
            GaugeEditorSection.Thresholds,
            GaugeEditorSection.Group,
            GaugeEditorSection.StateColours,
            GaugeEditorSection.Geometry,
            GaugeEditorSection.FaceAndBezel,
            GaugeEditorSection.ScaleAndTicks,
            GaugeEditorSection.LabelsAndText,
            GaugeEditorSection.ZonesAndMarkers,
            GaugeEditorSection.NeedleAndIndicator,
            GaugeEditorSection.Palette,
        )
        for (id in listOf("analog-dial", "tach", "fuel-meter", "arc-sweep", "round")) {
            val layout = GaugeEditorSections.forGauge(gauge(id))
            assertEquals("$id must get the curated analog plan", expected, layout.sections)
            assertFalse(layout.showFactoryNotice)
        }
        assertEquals("Text", GaugeEditorSection.LabelsAndText.chipTitle)
        assertEquals("Zones", GaugeEditorSection.ZonesAndMarkers.chipTitle)
        assertEquals("Needle", GaugeEditorSection.NeedleAndIndicator.chipTitle)
        assertEquals("Labels & text", GaugeEditorSection.LabelsAndText.title)
        assertEquals("Zones & markers", GaugeEditorSection.ZonesAndMarkers.title)
        assertEquals("Needle & indicator", GaugeEditorSection.NeedleAndIndicator.title)
    }

    @Test
    fun `non-curated and unknown renderers keep todays section plan without analog sections`() {
        for (id in listOf("dial", "custom-dial", "h-bar", "trend", "led", "unknown", null)) {
            val sections = GaugeEditorSections.forGauge(gauge(id)).sections
            assertFalse("$id must not get Geometry", GaugeEditorSection.Geometry in sections)
            assertFalse("$id must not get Face", GaugeEditorSection.FaceAndBezel in sections)
            assertFalse("$id must not get Scale", GaugeEditorSection.ScaleAndTicks in sections)
            assertFalse("$id must not get Labels", GaugeEditorSection.LabelsAndText in sections)
            assertFalse("$id must not get Zones", GaugeEditorSection.ZonesAndMarkers in sections)
            assertFalse("$id must not get Needle", GaugeEditorSection.NeedleAndIndicator in sections)
        }
        // The explicit curated id `round` is not a family fallback: a custom
        // renderer that merely mentions a circle keeps the old plan.
        val custom = gauge("custom")
        assertFalse(isCuratedCircularRenderer(custom.rendererId))
        assertTrue(isCuratedCircularRenderer("analog-dial"))
    }

    @Test
    fun `curated circular transient and factory variants keep the analog sections`() {
        val tach = gauge("tach")
        val transient = GaugeEditorSections.forGauge(tach, transient = true).sections
        assertEquals(
            listOf(
                GaugeEditorSection.Binding,
                GaugeEditorSection.GaugeResponse,
                GaugeEditorSection.Thresholds,
                GaugeEditorSection.StateColours,
                GaugeEditorSection.Geometry,
                GaugeEditorSection.FaceAndBezel,
                GaugeEditorSection.ScaleAndTicks,
                GaugeEditorSection.LabelsAndText,
                GaugeEditorSection.ZonesAndMarkers,
                GaugeEditorSection.NeedleAndIndicator,
            ),
            transient,
        )
        val factory = GaugeEditorSections.forGauge(tach, readOnly = true)
        assertTrue(factory.showFactoryNotice)
        assertEquals(
            listOf(
                GaugeEditorSection.Binding,
                GaugeEditorSection.GaugeResponse,
                GaugeEditorSection.Thresholds,
                GaugeEditorSection.Group,
                GaugeEditorSection.StateColours,
                GaugeEditorSection.Geometry,
                GaugeEditorSection.FaceAndBezel,
                GaugeEditorSection.ScaleAndTicks,
                GaugeEditorSection.LabelsAndText,
                GaugeEditorSection.ZonesAndMarkers,
                GaugeEditorSection.NeedleAndIndicator,
            ),
            factory.sections,
        )
        val transientFactory = GaugeEditorSections.forGauge(tach, readOnly = true, transient = true)
        assertFalse(transientFactory.showFactoryNotice)
        for (section in listOf(
            GaugeEditorSection.Geometry,
            GaugeEditorSection.FaceAndBezel,
            GaugeEditorSection.ScaleAndTicks,
            GaugeEditorSection.LabelsAndText,
            GaugeEditorSection.ZonesAndMarkers,
            GaugeEditorSection.NeedleAndIndicator,
        )) {
            assertTrue(section in transientFactory.sections)
        }
    }

    @Test
    fun `curated analog sections have unique keys jump chips and active tracking`() {
        val curvy = gauge("fuel-meter")
        val layout = GaugeEditorSections.forGauge(curvy)
        val items = GaugeEditorSections.listItems(
            sections = layout.sections,
            hasMissingDocument = false,
            showFactoryNotice = false,
        )
        val keys = items.map { it.key }
        assertEquals(keys.size, keys.distinct().size)
        assertEquals(
            layout.sections,
            items.filterIsInstance<GaugeEditorListItem.Content>().map { it.section },
        )
        for (section in listOf(
            GaugeEditorSection.Geometry,
            GaugeEditorSection.FaceAndBezel,
            GaugeEditorSection.ScaleAndTicks,
            GaugeEditorSection.LabelsAndText,
            GaugeEditorSection.ZonesAndMarkers,
            GaugeEditorSection.NeedleAndIndicator,
        )) {
            assertEquals(section, GaugeEditorSections.sectionForKey(layout.sections, "header:${section.name}"))
            assertTrue(section.chipTitle.isNotBlank())
            assertTrue(section.chipTitle.length <= section.title.length)
        }
        assertEquals(
            GaugeEditorSection.FaceAndBezel,
            GaugeEditorSections.activeSection(
                layout.sections,
                listOf(
                    "header:Geometry" to -20,
                    "sample:content" to 0,
                    "content:Geometry" to 20,
                    "header:FaceAndBezel" to 0,
                ),
            ),
        )
    }

    @Test
    fun `every section has a unique non-blank human label`() {
        val titles = GaugeEditorSection.entries.map { it.title }
        assertTrue(titles.all { it.isNotBlank() })
        assertEquals(titles.size, titles.distinct().size)
    }

    @Test
    fun `lazy item keys map back to their section for active-chip tracking`() {
        val sections = GaugeEditorSections.forGauge(analog).sections
        for (section in sections) {
            assertEquals(
                section,
                GaugeEditorSections.sectionForKey(sections, "header:${section.name}"),
            )
            assertEquals(
                section,
                GaugeEditorSections.sectionForKey(sections, "content:${section.name}"),
            )
        }
        assertNull(GaugeEditorSections.sectionForKey(sections, "factory-notice"))
        assertNull(GaugeEditorSections.sectionForKey(sections, null))
        assertNull(GaugeEditorSections.sectionForKey(sections, "content:Unknown"))
    }

    @Test
    fun `a hidden section key is ignored so the chip stays on a visible section`() {
        val transient = GaugeEditorSections.forGauge(analog, transient = true).sections
        assertNull(GaugeEditorSections.sectionForKey(transient, "header:Group"))
        assertNull(GaugeEditorSections.sectionForKey(transient, "content:Palette"))
        assertEquals(
            GaugeEditorSection.Thresholds,
            GaugeEditorSections.sectionForKey(transient, "header:Thresholds"),
        )
    }

    @Test
    fun `the lazy list plan emits every key once with a single trailing bottom filler`() {
        val variants = listOf(
            Triple(GaugeEditorSections.forGauge(analog).sections, true, false),
            Triple(GaugeEditorSections.forGauge(analog).sections, false, false),
            Triple(GaugeEditorSections.forGauge(gauge("tach")).sections, false, false),
            Triple(GaugeEditorSections.forGauge(readout, readOnly = true).sections, false, true),
            Triple(GaugeEditorSections.forGauge(label, transient = true).sections, true, false),
        )
        for ((sections, missing, factory) in variants) {
            val items = GaugeEditorSections.listItems(
                sections = sections,
                hasMissingDocument = missing,
                showFactoryNotice = factory,
            )
            val keys = items.map { it.key }
            assertEquals("duplicate Compose key", keys.size, keys.distinct().size)
            assertEquals(1, keys.count { it == "bottom-filler" })
            assertEquals(GaugeEditorListItem.BottomFiller, items.last())
            assertEquals(
                (if (missing) 1 else 0) + (if (factory) 1 else 0) + sections.size * 2 + 1,
                items.size,
            )
        }

        val ordered = GaugeEditorSections.listItems(
            sections = listOf(GaugeEditorSection.Binding, GaugeEditorSection.Palette),
            hasMissingDocument = true,
            showFactoryNotice = true,
        )
        assertEquals(
            listOf(
                "missing-document",
                "factory-notice",
                "header:Binding",
                "content:Binding",
                "header:Palette",
                "content:Palette",
                "bottom-filler",
            ),
            ordered.map { it.key },
        )
    }
}
