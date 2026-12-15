package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

/**
 * Gauge families (issue #68 re-scope): the renderer -> family mapping mirrors
 * gauge-core's families.ts, the Factory section order is stable, and rows
 * inside a section sort alphabetically by name.
 */
class GaugeFamiliesTest {

    private val expectedMapping = mapOf(
        "analog-dial" to GaugeFamily.Circular,
        "tach" to GaugeFamily.Circular,
        "arc-sweep" to GaugeFamily.Circular,
        "round" to GaugeFamily.Circular,
        "fuel-meter" to GaugeFamily.Circular,
        "h-bar" to GaugeFamily.Bars,
        "v-bar" to GaugeFamily.Bars,
        "segmented-bar" to GaugeFamily.Bars,
        "digital-readout" to GaugeFamily.Readout,
        "trend" to GaugeFamily.TimeSeries,
        "histogram" to GaugeFamily.TimeSeries,
        "led" to GaugeFamily.Indicator,
        "label" to GaugeFamily.Label,
        "pictogram" to GaugeFamily.Pictogram,
    )

    @Test
    fun `the fourteen curated renderers map to the families in gauge-core`() {
        for ((renderer, family) in expectedMapping) {
            assertEquals(family, GaugeFamilies.familyOfRenderer(renderer), renderer)
        }
        // Unknown/custom renderers fall back to circular, as families.ts does.
        assertEquals(GaugeFamily.Circular, GaugeFamilies.familyOfRenderer("custom-painter"))
        assertEquals(GaugeFamily.Circular, GaugeFamilies.familyOfRenderer(null))
    }

    @Test
    fun `the section order is the curated family declaration order`() {
        assertEquals(
            listOf(
                GaugeFamily.Circular,
                GaugeFamily.Bars,
                GaugeFamily.Readout,
                GaugeFamily.TimeSeries,
                GaugeFamily.Indicator,
                GaugeFamily.Label,
                GaugeFamily.Pictogram,
            ),
            GaugeFamilies.SECTION_ORDER,
        )
    }

    private fun entry(renderer: String, name: String): GaugeLibrary.Entry {
        val document: JsonObject = GaugeFiles.withName(GaugeFiles.starter(renderer)!!, name)
        return GaugeLibrary.Entry(
            id = name.lowercase().replace(' ', '-'),
            name = name,
            document = document,
            updatedAt = 0L,
            readOnly = true,
        )
    }

    @Test
    fun `sections follow the family order omit empty families and sort rows by name`() {
        val entries = listOf(
            entry("tach", "Zebra Tach"),
            entry("digital-readout", "Alpha Readout"),
            entry("analog-dial", "alpha dial"),
            entry("h-bar", "Beta Bar"),
            entry("tach", "middle tach"),
            entry("led", "Lamp"),
        )
        val sections = GaugeFamilies.sections(entries)
        assertEquals(
            listOf(GaugeFamily.Circular, GaugeFamily.Bars, GaugeFamily.Readout, GaugeFamily.Indicator),
            sections.map { it.family },
        )
        assertEquals(
            listOf("alpha dial", "middle tach", "Zebra Tach"),
            sections.first().entries.map { it.name },
        )
        assertEquals(
            entries.size,
            sections.sumOf { it.entries.size },
        )
        assertTrue(sections.all { section -> section.entries.all { GaugeFamilies.familyOfRenderer(it.rendererId) == section.family } })
    }
}
