package dev.gyattodash.app

import dev.gyattodash.decoder.ChannelManifest
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.EcuFamily
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pure shell rules for the Google-style shell: home FAB and speed-dial
 * visibility/actions, Back target, Dashboards search/metadata, swipe-delete
 * decisions, Undo token replacement, AI screen overflow model and Diagnostics
 * status. The shell renders no navigation bar (spec #155).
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
        definitionId: String? = null,
    ) = LibraryEntry(
        id = id,
        name = name,
        importedAt = "2026-12-16T00:00:00Z",
        pages = pages,
        gauges = gauges,
        instances = instances,
        signature = signature,
        definitionId = definitionId,
        definitionVersion = definitionId?.let { 1 },
    )

    private fun definition(
        id: String,
        family: EcuFamily = EcuFamily.MS3,
        signature: String = "MS3 Format 0601.16P",
    ) = EcuDefinition(
        id = id,
        family = family,
        name = id,
        signature = signature,
        channels = ChannelManifest(blockSize = 32, entries = emptyList()),
    )

    @Test
    fun `shell destinations keep AI Dashboards Settings order`() {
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
    fun `hidden tab slots leave the window after fading so overlays keep their gestures`() {
        assertEquals(-1441, tabSlotPlacementX(active = false, hiddenOffscreen = true, widthPx = 1440))
        assertEquals(0, tabSlotPlacementX(active = false, hiddenOffscreen = false, widthPx = 1440))
        assertEquals(0, tabSlotPlacementX(active = true, hiddenOffscreen = true, widthPx = 1440))
        assertEquals(0, tabSlotPlacementX(active = false, hiddenOffscreen = true, widthPx = 0))
    }

    @Test
    fun `home plus FAB is visible only on Dashboards home outside full-screen surfaces and the keyboard`() {
        assertTrue(
            homeFabVisible(
                selectedTab = AppTab.Dashboards,
                storeReady = true,
                fullScreen = false,
                imeVisible = false,
            ),
        )
        assertFalse(
            "AI screen hides the home FAB",
            homeFabVisible(AppTab.AI, storeReady = true, fullScreen = false, imeVisible = false),
        )
        assertFalse(
            "Settings screen hides the home FAB",
            homeFabVisible(AppTab.Settings, storeReady = true, fullScreen = false, imeVisible = false),
        )
        assertFalse(
            "full-screen surfaces hide the home FAB",
            homeFabVisible(AppTab.Dashboards, storeReady = true, fullScreen = true, imeVisible = false),
        )
        assertFalse(
            "the keyboard hides the home FAB",
            homeFabVisible(AppTab.Dashboards, storeReady = true, fullScreen = false, imeVisible = true),
        )
        assertFalse(
            "the FAB waits for store maintenance",
            homeFabVisible(AppTab.Dashboards, storeReady = false, fullScreen = false, imeVisible = false),
        )
    }

    @Test
    fun `home speed dial offers New dashboard and Import gdash bundle`() {
        assertEquals(
            listOf("New dashboard", "Import .gdash bundle"),
            homeFabActions.map { it.label },
        )
        assertEquals(
            listOf(HomeFabAction.NewDashboard, HomeFabAction.ImportBundle),
            homeFabActions,
        )
    }

    @Test
    fun `each home speed-dial action routes only to its own destination`() {
        var newDashboard = 0
        var importBundle = 0
        routeHomeFabAction(
            HomeFabAction.NewDashboard,
            onNewDashboard = { newDashboard += 1 },
            onImport = { importBundle += 1 },
        )
        assertEquals(1, newDashboard)
        assertEquals(0, importBundle)
        routeHomeFabAction(
            HomeFabAction.ImportBundle,
            onNewDashboard = { newDashboard += 1 },
            onImport = { importBundle += 1 },
        )
        assertEquals(1, newDashboard)
        assertEquals(1, importBundle)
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
        val ms3 = definition("ms3-def")
        val entries = listOf(
            entry("a", "Track Day", signature = "MS3 1.5.2", definitionId = ms3.id),
            entry("b", "Daily Driver", pages = 3, gauges = 12, instances = 15),
            entry("c", "Rally", signature = "rusEFI"),
        )
        val definitions = mapOf(ms3.id to ms3)
        assertEquals(entries, filterDashboards(entries, "", definitions))
        assertEquals(entries, filterDashboards(entries, "   ", definitions))
        assertEquals(listOf("a"), filterDashboards(entries, "track", definitions).map { it.id })
        assertEquals(listOf("c"), filterDashboards(entries, "RUSEFI", definitions).map { it.id })
        assertEquals("family labels are searchable", listOf("a"), filterDashboards(entries, "MegaSquirt MS3", definitions).map { it.id })
        assertEquals("metadata counts are searchable", listOf("b"), filterDashboards(entries, "15 instances", definitions).map { it.id })
        assertEquals(listOf("a"), filterDashboards(entries, "ms3 1.5", definitions).map { it.id })
        assertTrue(filterDashboards(entries, "nothing", definitions).isEmpty())
    }

    @Test
    fun `dashboard metadata shows the linked definition family and signature instead of a bare INI signature`() {
        val ms3 = definition("ms3-def")
        assertEquals(
            "2 pages · 4 gauges · 6 instances · MegaSquirt MS3 · MS3 Format 0601.16P",
            dashboardMeta(
                entry("a", "A", 2, 4, 6, "MS3 Format 0601.16P", definitionId = ms3.id),
                ms3,
            ),
        )
        // An unlinked entry keeps its recorded signature without the retired INI prefix.
        assertEquals(
            "1 page · 1 gauge · 0 instances · MS3 1.5.2",
            dashboardMeta(entry("b", "B", 1, 1, 0, "MS3 1.5.2")),
        )
        assertEquals(
            "1 page · 1 gauge · 0 instances",
            dashboardMeta(entry("c", "C", 1, 1, 0, null)),
        )
        assertEquals(
            "1 page · 1 gauge · 1 instance",
            dashboardMeta(entry("d", "D", 1, 1, 1, "   ")),
        )
        assertFalse(dashboardMeta(entry("e", "E", 1, 1, 1, null)).contains("INI"))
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
        // An accepted/converted row is inserted or replaced in name order
        // without waiting for a suspending store reload (issue #107).
        assertEquals(
            listOf("a", "b"),
            listAfterUpsert(listOf(entry("b", "Beta")), entry("a", "Alpha")).map { it.id },
        )
        assertEquals(
            listOf(entry("a", "Alpha"), entry("b", "Beta 2")),
            listAfterUpsert(
                listOf(entry("a", "Alpha"), entry("b", "Beta")),
                entry("b", "Beta 2"),
            ),
        )
    }

    @Test
    fun `ai screen overflow carries the three authoring tools`() {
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
    fun `ai screen overflow puts profiles in creation order above the authoring tools`() {
        val state = AuthoringProfilesState(
            profiles = listOf(
                AiProfile(
                    id = "p2",
                    name = "Work",
                    provider = "openai",
                    apiKey = "k",
                    model = "gpt-5-mini",
                ),
                AiProfile(
                    id = "p1",
                    name = "Local",
                    provider = "compatible",
                    baseUrl = "http://localhost:11434/v1",
                    model = "llama3",
                ),
                AiProfile(
                    id = "p3",
                    name = "Draft",
                    provider = "claude",
                    model = "",
                ),
            ),
            activeId = "p2",
        )
        val model = AuthoringTabModel.model(state)
        assertEquals("Profile", model.profileHeader)
        assertEquals(listOf("p2", "p1", "p3"), model.profiles.map { it.id })
        assertEquals(listOf("Work", "Local", "Draft"), model.profiles.map { it.name })
        assertEquals(
            listOf(
                "OpenAI · gpt-5-mini",
                "OpenAI-compatible · llama3",
                "Anthropic · Not configured",
            ),
            model.profiles.map { it.subtitle },
        )
        assertEquals(listOf(true, false, false), model.profiles.map { it.active })
        assertEquals(
            listOf(
                AuthoringMenuAction.SaveSkill,
                AuthoringMenuAction.ShareSkill,
                AuthoringMenuAction.PasteDashboard,
            ),
            model.actions.map { it.action },
        )
        assertEquals(AuthoringTabModel.items(), model.actions)

        // The active marker follows the active id, not the first row.
        val switched = AuthoringTabModel.model(state.copy(activeId = "p1"))
        assertEquals(listOf(false, true, false), switched.profiles.map { it.active })

        // While profiles are loading the authoring tools stay available.
        val loading = AuthoringTabModel.model(null)
        assertTrue(loading.profiles.isEmpty())
        assertEquals(AuthoringTabModel.items(), loading.actions)
    }

    @Test
    fun `launch refresh loads unconditionally once ready while returns require a visible list`() {
        assertFalse(LibraryRefreshPolicy.shouldLoadInitial(storeReady = false, libraryLoaded = false))
        assertTrue(LibraryRefreshPolicy.shouldLoadInitial(storeReady = true, libraryLoaded = false))
        assertFalse(LibraryRefreshPolicy.shouldLoadInitial(storeReady = true, libraryLoaded = true))

        assertTrue(
            LibraryRefreshPolicy.shouldRefreshOnReturn(
                selectedTab = AppTab.Dashboards,
                resumed = true,
                dashboardOpen = false,
                pasteOpen = false,
                stagedPreview = false,
            ),
        )
        assertFalse(
            "a restored open dashboard must not double-load on return",
            LibraryRefreshPolicy.shouldRefreshOnReturn(
                selectedTab = AppTab.Dashboards,
                resumed = true,
                dashboardOpen = true,
                pasteOpen = false,
                stagedPreview = false,
            ),
        )
        assertFalse(
            LibraryRefreshPolicy.shouldRefreshOnReturn(
                selectedTab = AppTab.Dashboards,
                resumed = true,
                dashboardOpen = false,
                pasteOpen = true,
                stagedPreview = false,
            ),
        )
        assertFalse(
            LibraryRefreshPolicy.shouldRefreshOnReturn(
                selectedTab = AppTab.Dashboards,
                resumed = true,
                dashboardOpen = false,
                pasteOpen = false,
                stagedPreview = true,
            ),
        )
        assertFalse(
            LibraryRefreshPolicy.shouldRefreshOnReturn(
                selectedTab = AppTab.Settings,
                resumed = true,
                dashboardOpen = false,
                pasteOpen = false,
                stagedPreview = false,
            ),
        )
        assertFalse(
            LibraryRefreshPolicy.shouldRefreshOnReturn(
                selectedTab = AppTab.Dashboards,
                resumed = false,
                dashboardOpen = false,
                pasteOpen = false,
                stagedPreview = false,
            ),
        )
    }

    @Test
    fun `deferred dashboard open is dropped after the user navigates away`() {
        val snapshot = ShellNavigationSnapshot(
            tab = AppTab.AI,
            authoringRoute = AuthoringRoute.Home,
            dashboardId = null,
            pasteOpen = false,
            stagedId = null,
            definitionsOpen = false,
        )
        assertTrue(
            snapshot.stillCurrent(
                tab = AppTab.AI,
                authoringRoute = AuthoringRoute.Home,
                dashboardId = null,
                pasteOpen = false,
                stagedId = null,
                definitionsOpen = false,
            ),
        )
        assertFalse(
            snapshot.stillCurrent(
                tab = AppTab.Settings,
                authoringRoute = AuthoringRoute.Home,
                dashboardId = null,
                pasteOpen = false,
                stagedId = null,
                definitionsOpen = false,
            ),
        )
        assertFalse(
            snapshot.stillCurrent(
                tab = AppTab.AI,
                authoringRoute = AuthoringRoute.Chat(
                    conversationId = "c1",
                    initialTarget = ConversationTarget(),
                    token = 2,
                ),
                dashboardId = null,
                pasteOpen = false,
                stagedId = null,
                definitionsOpen = false,
            ),
        )
        assertFalse(
            snapshot.stillCurrent(
                tab = AppTab.AI,
                authoringRoute = AuthoringRoute.Home,
                dashboardId = "d1",
                pasteOpen = false,
                stagedId = null,
                definitionsOpen = false,
            ),
        )
        assertFalse(
            snapshot.stillCurrent(
                tab = AppTab.AI,
                authoringRoute = AuthoringRoute.Home,
                dashboardId = null,
                pasteOpen = false,
                stagedId = "s1",
                definitionsOpen = false,
            ),
        )
        assertFalse(
            snapshot.stillCurrent(
                tab = AppTab.AI,
                authoringRoute = AuthoringRoute.Home,
                dashboardId = null,
                pasteOpen = true,
                stagedId = null,
                definitionsOpen = true,
            ),
        )
    }

    @Test
    fun `crash report clipboard text copies the full report verbatim`() {
        assertNull(crashReportClipboardText(null))
        assertNull(crashReportClipboardText(""))
        assertNull(crashReportClipboardText("   \n\t "))

        val report = "2026-12-20T12:10:00Z\nmain\n\njava.lang.IllegalStateException: boom\n\tat a.b.C.d(C.kt:1)"
        assertEquals(report, crashReportClipboardText(report))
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
