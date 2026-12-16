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
        val gauge = PreviewActionModel.of(hasDocument = true, readOnly = false)
        assertTrue(gauge.saveToDevice)
        assertTrue(gauge.share)
        assertTrue(gauge.codeTab)
        assertTrue(gauge.saveToLibrary)

        // Read-only/historical preview: Back only in the chrome, but Save to
        // device, Share and the Code tab stay available.
        val historicalGauge = PreviewActionModel.of(hasDocument = true, readOnly = true)
        assertTrue(historicalGauge.saveToDevice)
        assertTrue(historicalGauge.share)
        assertTrue(historicalGauge.codeTab)
        assertFalse(historicalGauge.saveToLibrary)

        // A preview with a validation/source gate closed cannot save to library.
        val blocked = PreviewActionModel.of(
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
            ),
            gaugeCard,
        )
        assertEquals(
            "Here is the gauge:",
            DesignCardDocuments.transcriptProse(
                gaugeReply,
                gaugeCandidate,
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
        assertEquals(
            "Ask me anything about gauges.",
            DesignCardDocuments.transcriptProse(prose.content, prose.candidate),
        )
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
            channelSources = listOf(linked, other),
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
            channelSources = listOf(linked, other),
        )
        assertTrue(staged is DesignTapRequest.DashboardStage)
        assertEquals("imported", (staged as DesignTapRequest.DashboardStage).channelSourceId)
        assertEquals("Track Dash", staged.document.name)

        // A phone-authored (Baseline-less) linked entry is not usable: pick a source.
        val authoredTarget = linkedTarget.copy(linkedEntryId = phoneAuthored.id)
        val choose = DesignCardFlow.tapRequest(
            reply = dashboardReply,
            candidate = dashboardCandidate,
            target = authoredTarget,
            channelSources = listOf(linked, other),
        )
        assertTrue(choose is DesignTapRequest.DashboardChooseSource)
        assertEquals(
            listOf(linked, other),
            (choose as DesignTapRequest.DashboardChooseSource).channelSources,
        )
        val single = DesignCardFlow.tapRequest(
            reply = dashboardReply,
            candidate = dashboardCandidate,
            target = ConversationTarget(),
            channelSources = listOf(linked),
        )
        assertTrue(single is DesignTapRequest.DashboardChooseSource)
        assertEquals(listOf(linked), (single as DesignTapRequest.DashboardChooseSource).channelSources)

        // No Baseline-bearing source at all raises the ADR 0004 Import path.
        val none = DesignCardFlow.tapRequest(
            reply = dashboardReply,
            candidate = dashboardCandidate,
            target = ConversationTarget(),
            channelSources = emptyList(),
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
            channelSources = listOf(linked),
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
            channelSources = listOf(linked),
        )
        assertTrue(linkedSave is DesignSaveRequest.Dashboard)
        val dashboard = linkedSave as DesignSaveRequest.Dashboard
        assertEquals("imported", dashboard.channelSourceId)
        assertTrue(dashboard.channelSources.isEmpty())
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
            channelSources = listOf(linked),
        ) as DesignSaveRequest.Dashboard
        assertTrue(chooseSave.channelSourceId == null)
        assertEquals(listOf(linked), chooseSave.channelSources)
        assertTrue(chooseSave.importMessage == null)

        val emptySave = DesignCardFlow.saveRequest(
            reply = dashboardReply,
            candidate = dashboardCandidate,
            target = ConversationTarget(),
            channelSources = emptyList(),
        ) as DesignSaveRequest.Dashboard
        assertTrue(emptySave.channelSourceId == null)
        assertTrue(emptySave.channelSources.isEmpty())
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
        val readOnly = PreviewActionModel.of(hasDocument = true, readOnly = true)
        assertTrue(readOnly.saveToDevice)
        assertTrue(readOnly.share)
        assertTrue(readOnly.codeTab)
        assertFalse(readOnly.saveToLibrary)
    }

    @Test
    fun `live staged preview tabs default to rendered and keep collapse state across code switches`() {
        val initial = StagedPreviewTabs.initial()
        assertEquals(PreviewTab.Rendered, initial.tab)
        assertTrue(initial.showsDashboard)
        assertFalse(initial.showsCode)
        assertFalse(initial.codeCollapsed)

        // Code replaces the visible stage with raw JSON, keeping the collapsed
        // toggle local to the pane; switching back restores Rendered.
        val code = StagedPreviewTabs.select(initial, PreviewTab.Code)
        assertTrue(code.showsCode)
        assertFalse(code.showsDashboard)
        val collapsed = StagedPreviewTabs.toggleCodeCollapsed(code)
        assertTrue(collapsed.codeCollapsed)
        assertTrue(collapsed.showsCode)
        val expanded = StagedPreviewTabs.toggleCodeCollapsed(collapsed)
        assertFalse(expanded.codeCollapsed)

        val renderedAgain = StagedPreviewTabs.select(collapsed, PreviewTab.Rendered)
        assertTrue(renderedAgain.showsDashboard)
        assertFalse(renderedAgain.showsCode)
        assertTrue(renderedAgain.codeCollapsed)
        assertEquals("Rendered", PreviewTab.Rendered.label)
        assertEquals("Code", PreviewTab.Code.label)
    }

    @Test
    fun `library save effects refresh both kinds and only dashboards open a saved entry`() {
        val gauge = LibrarySavePolicy.afterGaugeSaved()
        assertTrue(gauge.refreshLibrary)
        assertEquals(null, gauge.openDashboardId)

        val dashboard = LibrarySavePolicy.afterDashboardSaved("saved-dash")
        assertTrue(dashboard.refreshLibrary)
        assertEquals("saved-dash", dashboard.openDashboardId)
    }

    @Test
    fun `transcript stripping aligns with extractor first-wins tie break and nested code`() {
        val firstGauge = """{"schema_version":2,"id":"g1","name":"First Dial","data":{"channel":"oilPressure","range":{"min":0,"max":120}},"renderer":{"id":"analog-dial"}}"""
        val longerGauge = """{"schema_version":2,"id":"g2","name":"Second Dial With A Much Longer Name","data":{"channel":"coolant","range":{"min":0,"max":120}},"renderer":{"id":"analog-dial"},"extra":"padding-padding-padding-padding"}"""
        val firstCandidate = ConversationCandidate(ConversationTargetKind.GAUGE, "First Dial")
        val reply = "Use this dial:\n```json\n$firstGauge\n```\nReference only:\n```json\n$longerGauge\n```"
        // Equal score -> the extractor keeps the first object, not the longest.
        assertEquals(firstGauge, ConversationCandidates.validate(reply)!!.json)
        assertEquals(firstGauge, DesignCardDocuments.resolve(reply, firstCandidate)!!.json)
        val prose = DesignCardDocuments.transcriptProse(reply, firstCandidate)
        assertTrue(prose, prose.startsWith("Use this dial:"))
        assertFalse(prose, prose.contains("First Dial"))
        assertTrue(prose, prose.contains("Reference only:"))
        assertTrue(prose, prose.contains("Second Dial With A Much Longer Name"))

        // A malformed outer brace containing a valid gauge object: the inner
        // document is the design, so only it is removed, leaving the prose.
        val nested = "Example config: { note: $firstGauge }\nDone."
        assertEquals(firstGauge, DesignCardDocuments.resolve(nested, firstCandidate)!!.json)
        val nestedProse = DesignCardDocuments.transcriptProse(nested, firstCandidate)
        assertTrue(nestedProse, nestedProse.contains("Example config:"))
        assertTrue(nestedProse, nestedProse.contains("Done."))
        assertFalse(nestedProse, nestedProse.contains("First Dial"))
    }

    @Test
    fun `dashboard card export preserves the stored bundle identity when the name is unchanged`() {
        val original = """
            {
              "kind": "gdash",
              "format_version": 2,
              "min_reader": 2,
              "dashboard_id": "original-bundle-id",
              "channels": {},
              "dash": {
                "schema_version": 2,
                "name": "Track Dash",
                "pages": [{"id": "main", "name": "Main", "items": []}]
              },
              "gauges": []
            }
        """.trimIndent()
        val document = DesignCardDocuments.resolve(original, dashboardCandidate)!!
        // No override or an identical/same-as-design name keeps the exact
        // stored bundle JSON, including its original dashboard_id.
        assertEquals(original, DesignCardExport.json(document, null))
        assertEquals(original, DesignCardExport.json(document, "   "))
        assertEquals(original, DesignCardExport.json(document, "Track Dash"))
        assertEquals("Track Dash.gdash", DesignCardExport.fileName(document, null))

        // An explicit different name override still rewrites the dash name and
        // derives the identity slug.
        val renamed = DesignCardExport.json(document, "Weekend Dash")
        val out = kotlinx.serialization.json.Json.parseToJsonElement(renamed)
            .let { it as kotlinx.serialization.json.JsonObject }
        assertEquals(
            "weekend-dash",
            (out["dashboard_id"] as kotlinx.serialization.json.JsonPrimitive).content,
        )
        assertEquals(
            "Weekend Dash.gdash",
            DesignCardExport.fileName(document, "Weekend Dash"),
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
        assertEquals(
            ChatAutoOpenDecision.OpenNow,
            AuthoringAutoOpen.decide(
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
