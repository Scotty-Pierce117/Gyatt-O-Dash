package dev.gyattodash.app

import dev.gyattodash.app.transport.LinkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure decision helpers for the Spec #93 design-card / preview surfaces
 * (tickets B/C): preview test signal, Accept navigation/refresh, preview
 * action availability, first-paint gating and deferred chat auto-open.
 */
class DesignPreviewLogicTest {

    private val live = LinkState.Live(
        device = "usb",
        frames = 1,
        hz = 10.0,
        mode = "framed",
        decodes = 1,
        signature = "speeduino",
        frameBytes = 44,
        maxGapMs = 100,
    )

    @Test
    fun `staged dashboard previews auto-sweep while normal dashboards cold-start parked`() {
        // Staged preview starts on regardless of the normal cold-start default.
        assertTrue(PreviewTestSignal.initialOn(isStagedPreview = true))
        assertEquals(
            TestSignalMode.Sweep,
            PreviewTestSignal.initialMode(isStagedPreview = true, linkState = LinkState.Idle),
        )
        // Normal dashboard surfaces keep the cold-start parked default.
        assertFalse(PreviewTestSignal.initialOn(isStagedPreview = false))
        assertEquals(
            TestSignalMode.Parked,
            PreviewTestSignal.initialMode(isStagedPreview = false, linkState = LinkState.Idle),
        )
        // The compact overlay toggle flips the decision; live data still wins.
        assertEquals(
            PreviewTestSignalState(on = false, mode = TestSignalMode.Parked),
            PreviewTestSignal.toggle(
                PreviewTestSignal.initialState(isStagedPreview = true, linkState = LinkState.Idle),
                linkState = LinkState.Idle,
            ),
        )
        assertEquals(
            PreviewTestSignalState(on = true, mode = TestSignalMode.Live),
            PreviewTestSignal.initialState(isStagedPreview = true, linkState = live),
        )
        assertEquals(
            TestSignalMode.Live,
            PreviewTestSignal.mode(linkState = live, on = true),
        )
    }

    @Test
    fun `accepting a staged dashboard opens the new entry on a refreshed Dashboards tab`() {
        val entry = LibraryEntry(
            id = "accepted-1",
            name = "Accepted",
            importedAt = "2026-12-16T00:00:00Z",
            pages = 1,
            gauges = 1,
        )
        val decision = AcceptNavigation.afterAccept(AcceptResult.Ok(entry))
        assertEquals(
            AcceptNavigationDecision.OpenAccepted(
                entryId = "accepted-1",
                refreshEntries = true,
                selectTab = AppTab.Dashboards,
            ),
            decision,
        )

        // Failed Accept keeps the staged preview open with the error; nothing
        // is refreshed or opened.
        assertEquals(
            AcceptNavigationDecision.StayOnPreview("nope"),
            AcceptNavigation.afterAccept(AcceptResult.Failed("nope")),
        )

        // Landing/resuming on Dashboards refreshes entries (covers standalone
        // AuthoringActivity accepting a dashboard).
        assertTrue(AcceptNavigation.shouldRefreshEntries(AppTab.Dashboards, resumed = true))
        assertFalse(AcceptNavigation.shouldRefreshEntries(AppTab.Dashboards, resumed = false))
        assertFalse(AcceptNavigation.shouldRefreshEntries(AppTab.AI, resumed = true))
        assertFalse(AcceptNavigation.shouldRefreshEntries(AppTab.Settings, resumed = true))
    }

    @Test
    fun `preview action model gates save share code tab and save to library`() {
        val gauge = PreviewActionModel.forGauge(hasDocument = true, readOnly = false)
        assertTrue(gauge.saveToDevice)
        assertTrue(gauge.share)
        assertTrue(gauge.codeTab)
        assertTrue(gauge.saveToLibrary)

        // Read-only/historical preview: Back only in the chrome, but Save to
        // device, Share and the Code tab stay available.
        val historicalGauge = PreviewActionModel.forGauge(hasDocument = true, readOnly = true)
        assertTrue(historicalGauge.saveToDevice)
        assertTrue(historicalGauge.share)
        assertTrue(historicalGauge.codeTab)
        assertFalse(historicalGauge.saveToLibrary)

        // A dashboard with a validation/source gate closed cannot save to library.
        val blocked = PreviewActionModel.forDashboard(
            hasDocument = true,
            readOnly = false,
            canSaveToLibrary = false,
        )
        assertTrue(blocked.saveToDevice)
        assertTrue(blocked.share)
        assertTrue(blocked.codeTab)
        assertFalse(blocked.saveToLibrary)

        // No document text: nothing can be saved, shared or shown as code.
        val empty = PreviewActionModel.of(
            kind = PreviewDocumentKind.DASHBOARD,
            hasDocument = false,
            readOnly = false,
            canSaveToLibrary = true,
        )
        assertFalse(empty.saveToDevice)
        assertFalse(empty.share)
        assertFalse(empty.codeTab)
        assertFalse(empty.saveToLibrary)

        // Prefilled Save-to-device names use the format's extension.
        assertEquals(
            "Weekend Dash.gdash",
            PreviewActionModel.suggestedFileName(PreviewDocumentKind.DASHBOARD, "Weekend Dash"),
        )
        assertEquals(
            "Oil Dial.ltgauge",
            PreviewActionModel.suggestedFileName(PreviewDocumentKind.GAUGE, "  Oil Dial  "),
        )
        assertEquals(
            "dashboard.gdash",
            PreviewActionModel.suggestedFileName(PreviewDocumentKind.DASHBOARD, "   "),
        )
        assertEquals(
            "bad-name.gdash",
            PreviewActionModel.suggestedFileName(PreviewDocumentKind.DASHBOARD, "bad/name"),
        )
    }

    @Test
    fun `first-paint gate waits through loading until the painted signal and honors errors`() {
        val loading = FirstPaintGate.initial()
        assertTrue(loading.showLoading)
        assertFalse(loading.showContent)

        // Ordinary lifecycle/mount/size reports do not reveal the surface.
        val mounted = FirstPaintGate.onBridgeMessage(loading, "info: mounted")
        assertEquals(loading, mounted)
        assertTrue(mounted.showLoading)

        // The asset token marks the first actual frame.
        val painted = FirstPaintGate.onBridgeMessage(
            FirstPaintGate.onBridgeMessage(mounted, "info: gauge fetch: ok HTTP 200"),
            FirstPaintGate.FIRST_PAINT_REPORT,
        )
        assertTrue(painted.painted)
        assertFalse(painted.showLoading)
        assertTrue(painted.showContent)

        // An error before paint replaces the loading state with the error.
        val failed = FirstPaintGate.onBridgeMessage(loading, "error: painter rejected")
        assertFalse(failed.painted)
        assertFalse(failed.showLoading)
        assertFalse(failed.showContent)
        assertEquals("painter rejected", failed.error)

        // Once painted, later non-error reports are harmless no-ops.
        assertEquals(
            painted,
            FirstPaintGate.onBridgeMessage(painted, "info: mounted"),
        )
    }

    @Test
    fun `deferred chat auto-open waits for the committed frame to settle`() {
        // Live, visible completion waits through the settle frames before
        // launching the preview window (no end-of-stream dip).
        assertEquals(
            ChatAutoOpenDecision.WaitForSettle,
            AuthoringAutoOpen.decide(
                active = true,
                resumed = true,
                observedLiveRun = true,
                framesSinceCommitted = 0,
            ),
        )
        assertEquals(
            ChatAutoOpenDecision.WaitForSettle,
            AuthoringAutoOpen.decide(
                active = true,
                resumed = true,
                observedLiveRun = true,
                framesSinceCommitted = AuthoringAutoOpen.SETTLE_FRAMES - 1,
            ),
        )
        assertEquals(
            ChatAutoOpenDecision.OpenNow,
            AuthoringAutoOpen.decide(
                active = true,
                resumed = true,
                observedLiveRun = true,
                framesSinceCommitted = AuthoringAutoOpen.SETTLE_FRAMES,
            ),
        )
        assertTrue(
            AuthoringAutoOpen.shouldOpenNow(
                active = true,
                resumed = true,
                observedLiveRun = true,
                framesSinceCommitted = AuthoringAutoOpen.SETTLE_FRAMES,
            ),
        )

        // Background/reattached completions never auto-launch; the card stays.
        assertEquals(
            ChatAutoOpenDecision.StayInChat,
            AuthoringAutoOpen.decide(
                active = false,
                resumed = true,
                observedLiveRun = true,
                framesSinceCommitted = 10,
            ),
        )
        assertEquals(
            ChatAutoOpenDecision.StayInChat,
            AuthoringAutoOpen.decide(
                active = true,
                resumed = false,
                observedLiveRun = true,
                framesSinceCommitted = 10,
            ),
        )
        assertEquals(
            ChatAutoOpenDecision.StayInChat,
            AuthoringAutoOpen.decide(
                active = true,
                resumed = true,
                observedLiveRun = false,
                framesSinceCommitted = 10,
            ),
        )
        assertEquals(
            ChatAutoOpenDecision.StayInChat,
            AuthoringAutoOpen.decide(
                active = true,
                resumed = true,
                observedLiveRun = true,
                framesSinceCommitted = 10,
                hasCandidate = false,
            ),
        )
    }
}
