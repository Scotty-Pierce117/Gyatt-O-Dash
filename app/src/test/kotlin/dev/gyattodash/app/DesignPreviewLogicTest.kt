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

    private fun entry(id: String, name: String, baseline: Boolean = true) = LibraryEntry(
        id = id,
        name = name,
        importedAt = "2026-12-16T00:00:00Z",
        pages = 1,
        gauges = 0,
        signature = if (baseline) "speeduino" else null,
    )

    private val gaugeReply = """
        Here is the gauge:
        ```json
        {
          "schema_version": 2,
          "id": "g1",
          "name": "Oil Pressure",
          "data": {"channel": "oilPressure", "range": {"min": 0, "max": 120}},
          "renderer": {"id": "analog-dial"}
        }
        ```
    """.trimIndent()

    private val dashboardReply = """
        Here is the whole dashboard:
        ```json
        {
          "kind": "gdash",
          "format_version": 2,
          "min_reader": 2,
          "channels": {},
          "dash": {
            "schema_version": 2,
            "name": "Track Dash",
            "pages": [{"id": "main", "name": "Main", "items": []}]
          },
          "gauges": []
        }
        ```
    """.trimIndent()

    private val gaugeCandidate = ConversationCandidate(ConversationTargetKind.GAUGE, "Oil Pressure")
    private val dashboardCandidate = ConversationCandidate(ConversationTargetKind.DASHBOARD, "Track Dash")

    @Test
    fun `design cards map valid assistant replies strip raw json from prose and keep the document for code`() {
        val gaugeCard = DesignCardMapper.forMessage(
            ConversationMessage("m1", ConversationRole.ASSISTANT, gaugeReply, candidate = gaugeCandidate),
        )
        assertEquals(
            DesignCard(
                ConversationTargetKind.GAUGE,
                "Oil Pressure",
                "Gauge",
                PreviewDocumentKind.GAUGE,
            ),
            gaugeCard,
        )
        assertEquals(
            "Here is the gauge:",
            DesignCardMapper.transcriptProse(
                ConversationMessage("m1", ConversationRole.ASSISTANT, gaugeReply, candidate = gaugeCandidate),
            ),
        )
        val gaugeDoc = DesignCardDocuments.resolve(gaugeReply, gaugeCandidate)!!
        assertEquals(ConversationTargetKind.GAUGE, gaugeDoc.kind)
        assertEquals("Oil Pressure", gaugeDoc.name)
        assertTrue(gaugeDoc.json.contains("\"renderer\""))
        assertFalse(gaugeDoc.json.contains("```"))

        val dashboardCard = DesignCardMapper.forMessage(
            ConversationMessage(
                "m2",
                ConversationRole.ASSISTANT,
                dashboardReply,
                candidate = dashboardCandidate,
            ),
        )
        assertEquals(
            DesignCard(
                ConversationTargetKind.DASHBOARD,
                "Track Dash",
                "Dashboard",
                PreviewDocumentKind.DASHBOARD,
            ),
            dashboardCard,
        )
        val dashboardDoc = DesignCardDocuments.resolve(dashboardReply, dashboardCandidate)!!
        assertEquals(ConversationTargetKind.DASHBOARD, dashboardDoc.kind)
        assertEquals("Track Dash", dashboardDoc.name)
        assertTrue(dashboardDoc.json.contains("\"format_version\": 2"))

        // Prose/user/refused messages never become design cards.
        val prose = ConversationMessage("m3", ConversationRole.ASSISTANT, "Ask me anything about gauges.")
        assertTrue(DesignCardMapper.forMessage(prose) == null)
        assertEquals("Ask me anything about gauges.", DesignCardMapper.transcriptProse(prose))
        val user = ConversationMessage("m4", ConversationRole.USER, gaugeReply, candidate = gaugeCandidate)
        assertTrue(DesignCardMapper.forMessage(user) == null)
        val mismatched = ConversationMessage(
            "m5",
            ConversationRole.ASSISTANT,
            dashboardReply,
            candidate = gaugeCandidate,
        )
        assertTrue(DesignCardDocuments.resolve(mismatched.content, mismatched.candidate) == null)

        // A reply with only the document has no leftover prose/backticks.
        val jsonOnly = "```json\n${gaugeDoc.json}\n```"
        assertEquals(
            "",
            DesignCardDocuments.transcriptProse(
                jsonOnly,
                ConversationCandidate(ConversationTargetKind.GAUGE, "Oil Pressure"),
            ),
        )
        // Unfenced JSON between prose paragraphs is removed cleanly too.
        val embedded = "Before the dial.\n\n${gaugeDoc.json}\n\nAfter the dial."
        assertEquals(
            "Before the dial.\n\nAfter the dial.",
            DesignCardDocuments.transcriptProse(embedded, gaugeCandidate),
        )
    }

    @Test
    fun `tap preview reuses linked dashboard channels or asks for a source and gauge opens read-only`() {
        val linked = entry("imported", "Imported Dash", baseline = true)
        val phoneAuthored = entry("authored", "Phone Dash", baseline = false)
        val other = entry("other", "Other Dash", baseline = true)

        // Gauge cards open the read-only preview window with the extracted JSON.
        val gauge = DesignCardFlow.tapRequest(
            reply = gaugeReply,
            candidate = gaugeCandidate,
            target = ConversationTarget(),
            sources = listOf(linked, other),
        )
        assertTrue(gauge is DesignTapRequest.GaugePreview)
        assertEquals("Oil Pressure", (gauge as DesignTapRequest.GaugePreview).document.name)
        assertTrue(gauge.document.json.contains("\"schema_version\": 2"))

        // A linked Baseline-bearing dashboard source is reused automatically.
        val linkedTarget = ConversationTarget(
            kind = ConversationTargetKind.DASHBOARD,
            linkedEntryId = linked.id,
            linkedName = linked.name,
        )
        val staged = DesignCardFlow.tapRequest(
            reply = dashboardReply,
            candidate = dashboardCandidate,
            target = linkedTarget,
            sources = listOf(linked, other),
        )
        assertTrue(staged is DesignTapRequest.DashboardStage)
        assertEquals("imported", (staged as DesignTapRequest.DashboardStage).donorId)
        assertEquals("Track Dash", staged.document.name)

        // A phone-authored (Baseline-less) linked entry is not usable: pick a source.
        val authoredTarget = linkedTarget.copy(linkedEntryId = phoneAuthored.id)
        val choose = DesignCardFlow.tapRequest(
            reply = dashboardReply,
            candidate = dashboardCandidate,
            target = authoredTarget,
            sources = listOf(linked, other),
        )
        assertTrue(choose is DesignTapRequest.DashboardChooseSource)
        assertEquals(
            listOf(linked, other),
            (choose as DesignTapRequest.DashboardChooseSource).sources,
        )
        val single = DesignCardFlow.tapRequest(
            reply = dashboardReply,
            candidate = dashboardCandidate,
            target = ConversationTarget(),
            sources = listOf(linked),
        )
        assertTrue(single is DesignTapRequest.DashboardChooseSource)
        assertEquals(listOf(linked), (single as DesignTapRequest.DashboardChooseSource).sources)

        // No Baseline-bearing source at all raises the ADR 0004 Import path.
        val none = DesignCardFlow.tapRequest(
            reply = dashboardReply,
            candidate = dashboardCandidate,
            target = ConversationTarget(),
            sources = emptyList(),
        )
        assertTrue(none is DesignTapRequest.DashboardImportSource)
        assertEquals(
            dev.gyattodash.decoder.PastedDashboards.NO_SOURCE_MESSAGE,
            (none as DesignTapRequest.DashboardImportSource).message,
        )

        // Refused/prose replies have no preview request.
        assertTrue(DesignCardFlow.tapRequest("Just prose", null, linkedTarget, listOf(linked)) == null)
        assertTrue(
            DesignCardFlow.tapRequest(
                "```json\n{\"bad\":true}\n```",
                ConversationCandidate(ConversationTargetKind.GAUGE, "Bad"),
                linkedTarget,
                listOf(linked),
            ) == null,
        )
    }

    @Test
    fun `save to library decisions keep names capped create new entries and preserve lineage notices`() {
        val linked = entry("imported", "Imported Dash", baseline = true)
        val linkedTarget = ConversationTarget(
            kind = ConversationTargetKind.DASHBOARD,
            linkedEntryId = linked.id,
            linkedName = linked.name,
        )

        val gaugeSave = DesignCardFlow.saveRequest(
            reply = gaugeReply,
            candidate = gaugeCandidate,
            target = ConversationTarget(),
            sources = listOf(linked),
        )
        assertTrue(gaugeSave is DesignSaveRequest.Gauge)
        assertEquals(
            "Renamed Dial",
            DesignLibrarySave.effectiveName(gaugeSave!!, "  Renamed Dial  "),
        )
        assertEquals(
            "Oil Pressure",
            DesignLibrarySave.effectiveName(gaugeSave, "   "),
        )
        assertEquals("fallback", DesignLibrarySave.effectiveName(
            DesignSaveRequest.Gauge(
                DesignDocument(ConversationTargetKind.GAUGE, "{}", "  "),
                "fallback",
            ),
            "   ",
        ))
        assertEquals(
            64,
            DesignLibrarySave.effectiveName(gaugeSave, "x".repeat(90)).length,
        )
        assertEquals(
            "Added \"Oil Pressure\" to Your gauges.",
            DesignLibrarySave.notice(ConversationTargetKind.GAUGE, "Oil Pressure"),
        )

        // Dashboard with a usable linked source needs no source picker.
        val linkedSave = DesignCardFlow.saveRequest(
            reply = dashboardReply,
            candidate = dashboardCandidate,
            target = linkedTarget,
            sources = listOf(linked),
        )
        assertTrue(linkedSave is DesignSaveRequest.Dashboard)
        val dashboard = linkedSave as DesignSaveRequest.Dashboard
        assertEquals("imported", dashboard.donorId)
        assertTrue(dashboard.sources.isEmpty())
        assertTrue(dashboard.importMessage == null)
        assertEquals("Weekend", DesignLibrarySave.effectiveName(dashboard, "  Weekend  "))
        assertEquals("Track Dash", DesignLibrarySave.effectiveName(dashboard, "   "))
        assertEquals(
            "Added \"Weekend\" to your dashboards.",
            DesignLibrarySave.notice(ConversationTargetKind.DASHBOARD, "Weekend"),
        )

        // No usable linked source offers the picker; none offers Import instead.
        val chooseSave = DesignCardFlow.saveRequest(
            reply = dashboardReply,
            candidate = dashboardCandidate,
            target = ConversationTarget(),
            sources = listOf(linked),
        ) as DesignSaveRequest.Dashboard
        assertTrue(chooseSave.donorId == null)
        assertEquals(listOf(linked), chooseSave.sources)
        assertTrue(chooseSave.importMessage == null)

        val emptySave = DesignCardFlow.saveRequest(
            reply = dashboardReply,
            candidate = dashboardCandidate,
            target = ConversationTarget(),
            sources = emptyList(),
        ) as DesignSaveRequest.Dashboard
        assertTrue(emptySave.donorId == null)
        assertTrue(emptySave.sources.isEmpty())
        assertEquals(
            dev.gyattodash.decoder.PastedDashboards.NO_SOURCE_MESSAGE,
            emptySave.importMessage,
        )
    }

    @Test
    fun `design card export applies the effective name override to gauge and dashboard json and file name`() {
        val gaugeDoc = DesignCardDocuments.resolve(gaugeReply, gaugeCandidate)!!
        val gaugeText = DesignCardExport.json(gaugeDoc, "  Track Dial  ")
        assertTrue(gaugeText.contains("\"name\":\"Track Dial\""))
        assertEquals(
            "Track Dial.ltgauge",
            DesignCardExport.fileName(gaugeDoc, "  Track Dial  "),
        )

        val dashboardDoc = DesignCardDocuments.resolve(dashboardReply, dashboardCandidate)!!
        val dashboardText = DesignCardExport.json(dashboardDoc, "Weekend Dash")
        val out = kotlinx.serialization.json.Json.parseToJsonElement(dashboardText)
            .let { it as kotlinx.serialization.json.JsonObject }
        val dash = out["dash"] as kotlinx.serialization.json.JsonObject
        assertEquals(
            "Weekend Dash",
            (dash["name"] as kotlinx.serialization.json.JsonPrimitive).content,
        )
        assertEquals(
            "weekend-dash",
            (out["dashboard_id"] as kotlinx.serialization.json.JsonPrimitive).content,
        )
        assertTrue(dashboardText.contains("\"kind\":\"gdash\""))
        assertEquals(
            "Weekend Dash.gdash",
            DesignCardExport.fileName(dashboardDoc, "Weekend Dash"),
        )
        // Blank override falls back to the document name; cap is 64.
        val fallback = DesignCardDocuments.resolve(gaugeReply, gaugeCandidate)!!
        assertTrue(DesignCardExport.json(fallback, "   ").contains("\"name\":\"Oil Pressure\""))
        assertEquals(64, DesignCardExport.exportName(fallback, "y".repeat(80)).length)
    }

    @Test
    fun `read-only dashboard preview keeps save share and code while hiding accept`() {
        val readOnly = PreviewActionModel.forDashboard(hasDocument = true, readOnly = true)
        assertTrue(readOnly.saveToDevice)
        assertTrue(readOnly.share)
        assertTrue(readOnly.codeTab)
        assertFalse(readOnly.saveToLibrary)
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
