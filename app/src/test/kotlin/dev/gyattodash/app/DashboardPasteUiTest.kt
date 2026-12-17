package dev.gyattodash.app

import dev.gyattodash.decoder.UnresolvedBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The pure summary logic behind whole-dashboard authoring's Compose surfaces
 * (issue #73): the warning summary shown on the preview.
 */
class DashboardPasteUiTest {

    @Test
    fun `the warning summary names distinct unresolved channels case-insensitively`() {
        assertNull(DashboardPasteUi.warningSummary(emptyList()))

        assertEquals(
            "Unresolved channel: missing",
            DashboardPasteUi.warningSummary(listOf(UnresolvedBinding("Gauge", "missing"))),
        )

        val summary = DashboardPasteUi.warningSummary(
            listOf(
                UnresolvedBinding("Gauge A", "clt"),
                UnresolvedBinding("Gauge B", "CLT"),
                UnresolvedBinding("Group \"coolant\"", "rpm"),
            ),
        )
        assertEquals("Unresolved channels: clt, rpm", summary)
        assertEquals(
            listOf("clt", "rpm"),
            DashboardPasteUi.unresolvedChannels(
                listOf(
                    UnresolvedBinding("A", "clt"),
                    UnresolvedBinding("B", "CLT"),
                    UnresolvedBinding("C", "rpm"),
                ),
            ),
        )
    }
}
