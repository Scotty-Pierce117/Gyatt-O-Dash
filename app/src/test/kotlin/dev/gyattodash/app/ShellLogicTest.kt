package dev.gyattodash.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pure shell rules for the Google-style three-tab overhaul (phase 1B):
 * bottom-bar visibility, Back target, Dashboards search/metadata, swipe-delete
 * decisions, Undo token replacement, AI-tab overflow model and Diagnostics
 * status.
 */
class ShellLogicTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun entry(
        id: String,
        name: String,
        pages: Int = 1,
        gauges: Int = 2,
        instances: Int = 3,
        signature: String? = null,
    ) = LibraryEntry(
        id = id,
        name = name,
        importedAt = "2026-12-16T00:00:00Z",
        pages = pages,
        gauges = gauges,
        instances = instances,
        signature = signature,
    )

    @Test
    fun `bottom nav declares AI left Dashboards center Settings right`() {
        assertEquals(
            listOf("AI", "Dashboards", "Settings"),
            AppTab.entries.map { it.label },
        )
    }

    @Test
    fun `tab switches carry a shared-axis direction`() {
        // Visual order: AI (0), Dashboards (1), Settings (2).
        assertEquals(-1, tabTransitionDirection(AppTab.Dashboards, AppTab.AI))
        assertEquals(1, tabTransitionDirection(AppTab.AI, AppTab.Dashboards))
        assertEquals(1, tabTransitionDirection(AppTab.AI, AppTab.Settings))
        assertEquals(1, tabTransitionDirection(AppTab.Dashboards, AppTab.Settings))
        assertEquals(-1, tabTransitionDirection(AppTab.Settings, AppTab.AI))
        assertEquals(-1, tabTransitionDirection(AppTab.Settings, AppTab.Dashboards))
        assertEquals(0, tabTransitionDirection(AppTab.Dashboards, AppTab.Dashboards))
        assertEquals(0, tabTransitionDirection(AppTab.AI, AppTab.AI))
        assertEquals(0, tabTransitionDirection(AppTab.Settings, AppTab.Settings))
    }

    @Test
    fun `bottom bar is visible only on top-level tabs`() {
        assertTrue(bottomBarVisible(false, false, false, false))
        assertFalse("open dashboard hides bar", bottomBarVisible(true, false, false, false))
        assertFalse("paste editor hides bar", bottomBarVisible(false, true, false, false))
        assertFalse("staged preview hides bar", bottomBarVisible(false, false, true, false))
        assertFalse("AI staged full-screen hides bar", bottomBarVisible(false, false, false, true))
    }

    @Test
    fun `bottom chrome hides while the keyboard is visible`() {
        assertTrue(bottomChromeVisible(showBar = true, imeVisible = false))
        assertFalse(bottomChromeVisible(showBar = true, imeVisible = true))
        assertFalse(bottomChromeVisible(showBar = false, imeVisible = false))
        assertFalse(bottomChromeVisible(showBar = false, imeVisible = true))
    }

    @Test
    fun `back on ai and settings returns to dashboards before exiting`() {
        assertNull("dashboards is home: let the activity exit", tabBackTarget(AppTab.Dashboards))
        assertEquals(AppTab.Dashboards, tabBackTarget(AppTab.AI))
        assertEquals(AppTab.Dashboards, tabBackTarget(AppTab.Settings))
        assertEquals(AiBackStep.ToAiHome, aiBackStep(inChat = true))
        assertEquals(AiBackStep.ToDashboardsTab, aiBackStep(inChat = false))
    }

    @Test
    fun `search filters case-insensitively and blank shows all`() {
        val entries = listOf(
            entry("a", "Track Day", signature = "MS3 1.5.2"),
            entry("b", "Daily Driver", pages = 3, gauges = 12, instances = 15),
            entry("c", "Rally", signature = "rusEFI"),
        )
        assertEquals(entries, filterDashboards(entries, ""))
        assertEquals(entries, filterDashboards(entries, "   "))
        assertEquals(listOf("a"), filterDashboards(entries, "track").map { it.id })
        assertEquals(listOf("c"), filterDashboards(entries, "RUSEFI").map { it.id })
        assertEquals("metadata counts are searchable", listOf("b"), filterDashboards(entries, "15 instances").map { it.id })
        assertEquals(listOf("a"), filterDashboards(entries, "ms3 1.5").map { it.id })
        assertTrue(filterDashboards(entries, "nothing").isEmpty())
    }

    @Test
    fun `dashboard metadata folds signature into counts and omits it when absent`() {
        assertEquals(
            "2 pages · 4 gauges · 6 instances · INI MS3 1.5.2",
            dashboardMeta(entry("a", "A", 2, 4, 6, "MS3 1.5.2")),
        )
        assertEquals(
            "1 page · 1 gauge · 0 instances",
            dashboardMeta(entry("b", "B", 1, 1, 0, null)),
        )
        assertEquals(
            "1 page · 1 gauge · 1 instance",
            dashboardMeta(entry("c", "C", 1, 1, 1, "   ")),
        )
        assertFalse(dashboardMeta(entry("d", "D", 1, 1, 1, null)).contains("INI"))
    }

    @Test
    fun `only end-to-start swipe with gestures enabled deletes`() {
        assertEquals(SwipeDecision.Delete, swipeDeleteDecision(RowSwipeDirection.EndToStart, true))
        assertEquals(SwipeDecision.Ignore, swipeDeleteDecision(RowSwipeDirection.StartToEnd, true))
        assertEquals(SwipeDecision.Ignore, swipeDeleteDecision(RowSwipeDirection.Settled, true))
        assertEquals(
            "a modal blocks swipe-delete",
            SwipeDecision.Ignore,
            swipeDeleteDecision(RowSwipeDirection.EndToStart, false),
        )
    }

    @Test
    fun `newer delete owns the undo token and list helpers follow store order`() {
        val first = PendingUndo("tok1", "a", "A")
        val second = PendingUndo("tok2", "b", "B")
        assertEquals(second, latestPendingUndo(first, second))
        assertEquals(second, latestPendingUndo(null, second))

        val entries = listOf(entry("a", "Alpha"), entry("b", "Beta"))
        assertEquals(listOf("b"), listAfterDelete(entries, "a").map { it.id })
        val restored = listAfterRestore(listOf(entry("b", "Beta")), entry("a", "Alpha"))
        assertEquals(listOf("a", "b"), restored.map { it.id })
    }

    @Test
    fun `ai tab overflow carries the three authoring tools`() {
        val items = AuthoringTabModel.items()
        assertEquals(
            listOf(
                AuthoringMenuAction.SaveSkill,
                AuthoringMenuAction.ShareSkill,
                AuthoringMenuAction.PasteDashboard,
            ),
            items.map { it.action },
        )
        assertTrue(items.any { it.label.contains("Save skill") })
        assertTrue(items.any { it.label.contains("Share skill") })
        assertTrue(items.any { it.label.contains("Paste dashboard JSON") })
    }

    @Test
    fun `diagnostics summary reports log size and crash presence`() {
        val dir = tmp.newFolder("diagnostics")
        val log = File(dir, "diagnostics.log")
        val empty = diagnosticsSummary(log, null)
        assertFalse(empty.hasLog)
        assertFalse(empty.hasCrash)
        assertTrue(empty.text.contains("No diagnostics log yet"))
        assertTrue(empty.text.contains("No crash report"))

        log.writeText("x".repeat(2048))
        val withBoth = diagnosticsSummary(log, "2026-12-16 crash trace")
        assertTrue(withBoth.hasLog)
        assertEquals(2048L, withBoth.logBytes)
        assertTrue(withBoth.hasCrash)
        assertTrue(withBoth.text.contains("2.0 KB"))
        assertTrue(withBoth.text.contains("Crash report saved"))

        assertEquals("512 B", diagnosticsSizeLabel(512))
        assertEquals("1.5 KB", diagnosticsSizeLabel(1536))
        assertEquals("2.0 MB", diagnosticsSizeLabel(2L * 1024 * 1024))
    }
}
