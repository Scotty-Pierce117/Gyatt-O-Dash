package dev.gyattodash.app

import dev.gyattodash.decoder.UnresolvedBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pure routing and summary logic behind whole-dashboard authoring's
 * Compose surfaces (issue #73): source-picker state and the warning summary.
 */
class DashboardPasteUiTest {

    private fun entry(id: String) = LibraryEntry(
        id = id,
        name = id.replaceFirstChar { it.uppercase() },
        importedAt = "2026-12-15T00:00:00Z",
        pages = 1,
        gauges = 0,
    )

    @Test
    fun `the channels source picker distinguishes none one and many`() {
        assertTrue(DashboardPasteUi.sourceChoice(emptyList()) is DashboardPasteUi.SourceChoice.None)

        val single = DashboardPasteUi.sourceChoice(listOf(entry("donor")))
        assertTrue(single is DashboardPasteUi.SourceChoice.Single)
        assertEquals("donor", (single as DashboardPasteUi.SourceChoice.Single).entry.id)

        val many = DashboardPasteUi.sourceChoice(listOf(entry("a"), entry("b")))
        assertTrue(many is DashboardPasteUi.SourceChoice.Many)
        assertEquals(listOf("a", "b"), (many as DashboardPasteUi.SourceChoice.Many).entries.map { it.id })
    }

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
