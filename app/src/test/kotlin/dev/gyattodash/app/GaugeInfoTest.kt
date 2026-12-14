package dev.gyattodash.app

import dev.gyattodash.decoder.Bundle
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The editor's typography gate (issue #60, stage 3): the section exists only for
 * gauges whose renderer family is the digital readout. The UI's `if` is
 * review-verified (no Compose infrastructure), so the data it branches on is
 * pinned here: the renderer id read out of the gauge document, and the family
 * that id means.
 */
class GaugeInfoTest {

    private fun fixture(): Bundle = Bundle.parse(
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText(),
    )

    @Test
    fun `only the digital readout advertises the typography section`() {
        val gauges = fixture().gaugeInfo()

        val readout = gauges.getValue("fixture-trim")
        assertEquals("digital-readout", readout.rendererId)
        assertTrue(readout.isReadout)

        for (id in listOf("fixture-tach", "fixture-boost", "fixture-coolant", "fixture-sd-lamp")) {
            assertFalse("$id must not show the readout typography", gauges.getValue(id).isReadout)
        }
    }

    @Test
    fun `a gauge the editor cannot place carries no renderer and no typography`() {
        val unknown = GaugeInfo(
            id = "hand-authored",
            name = "Hand authored",
            channel = null,
            units = null,
            motionPreset = null,
        )
        assertEquals(null, unknown.rendererId)
        assertFalse(unknown.isReadout)
        assertFalse(unknown.isLabel)
        assertFalse(unknown.isPictogram)
    }

    @Test
    fun `only a label advertises the label typography section and only a pictogram the art section`() {
        val text = File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("label-pictogram.gdash")
            .readText()
        val gauges = Bundle.parse(text).gaugeInfo()

        val label = gauges.getValue("01J8DASHCAP100000000000001")
        assertEquals("label", label.rendererId)
        assertTrue(label.isLabel)
        assertFalse(label.isReadout)
        assertFalse(label.isPictogram)

        val pictogram = gauges.getValue("01J8DASHPCT100000000000001")
        assertEquals("pictogram", pictogram.rendererId)
        assertTrue(pictogram.isPictogram)
        assertFalse(pictogram.isReadout)
        assertFalse(pictogram.isLabel)
    }

    @Test
    fun `pictogram fallback hints name the on-art and the dimmed normal fallback`() {
        assertTrue(pictogramFallbackHint("normal").contains("on-art"))
        assertTrue(pictogramFallbackHint("normal").contains("off_dim"))
        for (state in listOf("low_crit", "low_warn", "warn", "crit")) {
            val hint = pictogramFallbackHint(state)
            assertTrue("$state hint: $hint", hint.contains("on-art"))
            assertTrue("$state hint: $hint", hint.contains("warn") && hint.contains("crit"))
        }
    }
}
