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
    }
}
