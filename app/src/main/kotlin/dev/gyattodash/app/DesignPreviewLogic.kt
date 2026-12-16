package dev.gyattodash.app

import dev.gyattodash.app.transport.LinkState
import dev.gyattodash.decoder.GaugeExtraction
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.PastedDashboards
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Pure decision helpers for the Spec #93 design cards, preview actions and
 * preview-surface fixes. Kept free of Compose and Android types so tickets B
 * and C share one contract that tests on the plain JVM.
 */

/** A preview surface's test-signal toggle state plus what it renders. */
data class PreviewTestSignalState(
    val on: Boolean,
    val mode: TestSignalMode,
)

/**
 * Preview-surface **test-signal** policy (Spec #93 bug 1).
 *
 * A staged whole-dashboard preview starts ON so the pasted design sweeps even
 * though the normal dashboard cold start is OFF ([TEST_SIGNAL_DEFAULT]); its
 * overlay still offers a compact toggle. Normal dashboards keep the cold-start
 * parked default, and a live link always wins through [testSignalMode].
 */
object PreviewTestSignal {
    /** Initial toggle: staged previews auto-sweep; normal dashboards stay OFF. */
    fun initialOn(isStagedPreview: Boolean): Boolean = isStagedPreview

    /** What a preview surface renders on mount for [linkState]. */
    fun initialMode(
        isStagedPreview: Boolean,
        linkState: LinkState = LinkState.Idle,
    ): TestSignalMode = testSignalMode(linkState, initialOn(isStagedPreview))

    /** The toggle decision: always flips the current state. */
    fun toggled(currentOn: Boolean): Boolean = !currentOn

    /** The mode for the current toggle + live link. */
    fun mode(linkState: LinkState, on: Boolean): TestSignalMode = testSignalMode(linkState, on)

    /** Combined initial state for the overlay toggle + renderer. */
    fun initialState(
        isStagedPreview: Boolean,
        linkState: LinkState = LinkState.Idle,
    ): PreviewTestSignalState {
        val on = initialOn(isStagedPreview)
        return PreviewTestSignalState(on = on, mode = testSignalMode(linkState, on))
    }

    /** Combined state after the overlay toggle is tapped. */
    fun toggle(
        state: PreviewTestSignalState,
        linkState: LinkState = LinkState.Idle,
    ): PreviewTestSignalState {
        val on = toggled(state.on)
        return PreviewTestSignalState(on = on, mode = testSignalMode(linkState, on))
    }
}

/** What the shell should do after a staged-dashboard Accept result. */
sealed interface AcceptNavigationDecision {
    /**
     * Success: the library list refreshes immediately, the staged preview
     * closes, the shell selects Dashboards, and the accepted entry opens (so
     * Back lands on Dashboards with the new row visible).
     */
    data class OpenAccepted(
        val entryId: String,
        val refreshEntries: Boolean = true,
        val selectTab: AppTab = AppTab.Dashboards,
    ) : AcceptNavigationDecision

    /** Failed: the staged preview stays open and shows [message]. */
    data class StayOnPreview(val message: String) : AcceptNavigationDecision
}

/**
 * Pure **Accept navigation/refresh** policy (Spec #93 bug 2): decide what the
 * shell does with [AcceptResult], and when the Dashboards list re-reads the
 * store (landing/resuming on Dashboards covers standalone `AuthoringActivity`).
 */
object AcceptNavigation {
    fun afterAccept(result: AcceptResult): AcceptNavigationDecision = when (result) {
        is AcceptResult.Ok -> AcceptNavigationDecision.OpenAccepted(entryId = result.entry.id)
        is AcceptResult.Failed -> AcceptNavigationDecision.StayOnPreview(result.message)
    }

    /** Whether the Dashboards tab should refresh `entries` on this event. */
    fun shouldRefreshEntries(selectedTab: AppTab, resumed: Boolean): Boolean =
        selectedTab == AppTab.Dashboards && resumed
}

/** Which preview surface a document's action model belongs to. */
enum class PreviewDocumentKind(
    /** Save-to-device file extension. */
    val extension: String,
    /** Share/FileProvider MIME type. */
    val mimeType: String,
) {
    GAUGE(".ltgauge", "application/json"),
    DASHBOARD(".gdash", "application/json"),
}

/** Availability of the preview surface's share/save actions and Code tab. */
data class PreviewActions(
    val saveToDevice: Boolean,
    val share: Boolean,
    val codeTab: Boolean,
    val saveToLibrary: Boolean,
)

/**
 * Pure **preview action model** (Spec #93): Save to device / Share / Code tab
 * require valid document text in hand; Save to library additionally requires
 * an editable (non-read-only) preview and the caller's validation/source gate.
 * A read-only historical preview keeps Save to device, Share and Code while
 * hiding the inline Save to library/Accept action; the long-press card sheet's
 * own "Save to library" uses the `canSaveToLibrary` gate with a non-read-only
 * action model.
 */
object PreviewActionModel {
    fun of(
        kind: PreviewDocumentKind,
        hasDocument: Boolean,
        readOnly: Boolean,
        canSaveToLibrary: Boolean,
    ): PreviewActions = PreviewActions(
        saveToDevice = hasDocument,
        share = hasDocument,
        codeTab = hasDocument,
        saveToLibrary = hasDocument && !readOnly && canSaveToLibrary,
    )

    /** Gauge preview window (authoring or read-only historical). */
    fun forGauge(
        hasDocument: Boolean,
        readOnly: Boolean,
        canSaveToLibrary: Boolean = true,
    ): PreviewActions = of(
        kind = PreviewDocumentKind.GAUGE,
        hasDocument = hasDocument,
        readOnly = readOnly,
        canSaveToLibrary = canSaveToLibrary,
    )

    /** Dashboard staged preview surface (authoring or read-only historical). */
    fun forDashboard(
        hasDocument: Boolean,
        readOnly: Boolean,
        canSaveToLibrary: Boolean = true,
    ): PreviewActions = of(
        kind = PreviewDocumentKind.DASHBOARD,
        hasDocument = hasDocument,
        readOnly = readOnly,
        canSaveToLibrary = canSaveToLibrary,
    )

    /**
     * The Save-to-device picker's prefilled file name: the editable preview
     * name with path-reserved characters replaced, capped to 64 characters,
     * plus `.ltgauge`/`.gdash` for [kind].
     */
    fun suggestedFileName(kind: PreviewDocumentKind, name: String): String {
        val safe = name.trim()
            .map { char ->
                if (char in "\\/:*?\"<>|" || char.code < 0x20) '-' else char
            }
            .joinToString("")
            .trim()
            .take(GaugeNameCap)
            .trim()
        val fallback = when (kind) {
            PreviewDocumentKind.GAUGE -> "gauge"
            PreviewDocumentKind.DASHBOARD -> "dashboard"
        }
        return (safe.ifEmpty { fallback }) + kind.extension
    }

    private const val GaugeNameCap = 64
}

/**
 * Pure **first-paint gating** state for gauge/staged preview surfaces (Spec
 * #93 black-flash fix). The asset mounts report through the existing
 * `PreviewBridge.report` / `GyattBridge.report` text channel:
 * - `info: first-painted` ([FIRST_PAINT_REPORT]) — the first real frame was
 *   rendered into a sized surface (`preview.js` after `GaugeHost.render`,
 *   `host.js` after a dashboard frame);
 * - `error: …` — the mount failed; show the error instead of a loading pane.
 * Until the first-painted token arrives the surface shows its themed loading
 * placeholder, never an empty dark pane.
 */
data class FirstPaintState(
    val painted: Boolean = false,
    val error: String? = null,
) {
    /** The themed placeholder is shown until the first painted frame/error. */
    val showLoading: Boolean get() = !painted && error == null

    /** The preview content is revealed only after first paint with no error. */
    val showContent: Boolean get() = painted && error == null
}

object FirstPaintGate {
    /** Token reported by `preview.js` and `host.js` once the first frame draws. */
    const val FIRST_PAINT_TOKEN: String = "first-painted"

    /** The complete bridge report line for the first painted frame. */
    const val FIRST_PAINT_REPORT: String = "info: $FIRST_PAINT_TOKEN"

    /** Fresh state for a newly mounted/reloaded preview. */
    fun initial(): FirstPaintState = FirstPaintState()

    /**
     * Folds one bridge report line into [state]. Non-paint lifecycle lines
     * (`info: mounted`, fetch/size reports) leave it unchanged; `error:` sets
     * [FirstPaintState.error]; the first-painted token (only when no error is
     * set) marks [FirstPaintState.painted].
     */
    fun onBridgeMessage(state: FirstPaintState, message: String): FirstPaintState {
        val text = message.trim()
        if (text.startsWith("error:")) {
            val error = text.removePrefix("error:").trim().ifEmpty { "Preview failed." }
            return state.copy(error = error)
        }
        if (state.error == null && text.endsWith(FIRST_PAINT_TOKEN)) {
            return state.copy(painted = true)
        }
        return state
    }
}

/** What the chat should do with a completed live authoring candidate. */
enum class ChatAutoOpenDecision {
    /** Launch the preview/source picker now. */
    OpenNow,

    /** Keep composing the committed chat row; launch after the next frame(s). */
    WaitForSettle,

    /** Do not auto-launch; the completion stays on its design card. */
    StayInChat,
}

/**
 * Pure **deferred auto-open** policy (Spec #93 black-flash fix). A live,
 * visible, resumed chat that observed the run completion still waits
 * [SETTLE_FRAMES] committed frames after the completed turn's row was placed
 * before launching the preview window, so the end-of-stream chat dip finishes
 * first. Background/reattached completions and non-candidate completions stay
 * in chat. Builds on [AuthoringResultPresentation.shouldAutoOpen].
 */
object AuthoringAutoOpen {
    /** Committed composition frames to let settle before auto-launching. */
    const val SETTLE_FRAMES: Int = 2

    fun decide(
        active: Boolean,
        resumed: Boolean,
        observedLiveRun: Boolean,
        framesSinceCommitted: Int,
        hasCandidate: Boolean = true,
        requiredFrames: Int = SETTLE_FRAMES,
    ): ChatAutoOpenDecision {
        if (!hasCandidate) return ChatAutoOpenDecision.StayInChat
        if (!AuthoringResultPresentation.shouldAutoOpen(active, resumed, observedLiveRun)) {
            return ChatAutoOpenDecision.StayInChat
        }
        val frames = framesSinceCommitted.coerceAtLeast(0)
        val required = requiredFrames.coerceAtLeast(0)
        return if (frames < required) {
            ChatAutoOpenDecision.WaitForSettle
        } else {
            ChatAutoOpenDecision.OpenNow
        }
    }

    fun shouldOpenNow(
        active: Boolean,
        resumed: Boolean,
        observedLiveRun: Boolean,
        framesSinceCommitted: Int,
        hasCandidate: Boolean = true,
        requiredFrames: Int = SETTLE_FRAMES,
    ): Boolean = decide(
        active = active,
        resumed = resumed,
        observedLiveRun = observedLiveRun,
        framesSinceCommitted = framesSinceCommitted,
        hasCandidate = hasCandidate,
        requiredFrames = requiredFrames,
    ) == ChatAutoOpenDecision.OpenNow
}

/** A card's compact Material identity: glyph kind, document name and document type. */
data class DesignCard(
    val kind: ConversationTargetKind,
    val name: String,
    val kindLabel: String,
    val documentKind: PreviewDocumentKind,
)

/**
 * Pure **design card mapping** (Ticket C): an assistant message renders a card
 * only when its persisted candidate metadata names a gauge or dashboard, and
 * its prose is the reply with the candidate document removed (the raw JSON
 * stays in [ConversationMessage.content] for the preview's Code tab).
 */
object DesignCardMapper {
    fun forMessage(message: ConversationMessage): DesignCard? {
        if (message.role != ConversationRole.ASSISTANT) return null
        val candidate = message.candidate ?: return null
        val kindLabel = when (candidate.kind) {
            ConversationTargetKind.GAUGE -> "Gauge"
            ConversationTargetKind.DASHBOARD -> "Dashboard"
            ConversationTargetKind.UNSET -> return null
        }
        val documentKind = when (candidate.kind) {
            ConversationTargetKind.GAUGE -> PreviewDocumentKind.GAUGE
            ConversationTargetKind.DASHBOARD -> PreviewDocumentKind.DASHBOARD
            ConversationTargetKind.UNSET -> return null
        }
        val fallback = if (candidate.kind == ConversationTargetKind.GAUGE) "Gauge" else "Dashboard"
        val name = AuthoringConversations.suggestedName(
            candidateName = candidate.name,
            fallback = null,
            default = fallback,
        )
        return DesignCard(
            kind = candidate.kind,
            name = name,
            kindLabel = kindLabel,
            documentKind = documentKind,
        )
    }

    fun transcriptProse(message: ConversationMessage): String =
        DesignCardDocuments.transcriptProse(message.content, message.candidate)
}

/** A validated design document extracted from one assistant reply. */
data class DesignDocument(
    val kind: ConversationTargetKind,
    val json: String,
    val name: String,
)

/**
 * Extraction/validation edge for design-card actions. Runs the same paste
 * gates as [AuthoringChat] ([GaugeExtraction], [GaugeLibrary.validateText],
 * [PastedDashboards.validate]) against a stored reply, off the main thread in
 * the UI. Old iterations work because the raw reply JSON is persisted on every
 * assistant message.
 */
object DesignCardDocuments {
    fun resolve(reply: String, candidate: ConversationCandidate?): DesignDocument? {
        val card = candidate ?: return null
        val extracted = GaugeExtraction.extract(reply) ?: return null
        return when (card.kind) {
            ConversationTargetKind.DASHBOARD -> {
                if (!PastedDashboards.isBundle(extracted.document)) return null
                when (val checked = PastedDashboards.validate(extracted.text)) {
                    is PastedDashboards.Check.Refused -> null
                    is PastedDashboards.Check.Ok -> DesignDocument(
                        kind = ConversationTargetKind.DASHBOARD,
                        json = extracted.text,
                        name = AuthoringConversations.suggestedName(
                            candidateName = card.name,
                            fallback = checked.dashboard.name,
                            default = "Dashboard",
                        ),
                    )
                }
            }
            ConversationTargetKind.GAUGE -> {
                if (PastedDashboards.isBundle(extracted.document)) return null
                when (val checked = GaugeLibrary.validateText(extracted.text)) {
                    is GaugeLibrary.TextCheck.Refused -> null
                    is GaugeLibrary.TextCheck.Ok -> DesignDocument(
                        kind = ConversationTargetKind.GAUGE,
                        json = extracted.text,
                        name = AuthoringConversations.suggestedName(
                            candidateName = card.name,
                            fallback = GaugeFiles.name(checked.document),
                            default = "Gauge",
                        ),
                    )
                }
            }
            ConversationTargetKind.UNSET -> null
        }
    }

    /**
     * Removes the candidate's JSON document (and its surrounding markdown
     * fence when it was fenced) from [reply], keeping prose and any other
     * blocks. Non-card replies return the reply unchanged.
     *
     * This runs during chat composition, so it finds the largest design-shaped
     * JSON object with a cheap brace scan instead of parsing/validating JSON on
     * the main thread; validation stays on [Dispatchers.IO] in card actions.
     */
    fun transcriptProse(reply: String, candidate: ConversationCandidate?): String {
        if (candidate == null) return reply
        val document = findBestJsonObject(reply) ?: return reply
        val index = reply.indexOf(document)
        if (index < 0) return reply
        var start = index
        var end = index + document.length

        val lineStart = reply.lastIndexOf('\n', start - 1) + 1
        val beforeOnLine = reply.substring(lineStart, start)
        val inlineFence = beforeOnLine.indexOf("```")
        if (inlineFence >= 0) {
            start = lineStart + inlineFence
        } else if (lineStart > 0) {
            val prevEnd = lineStart - 1
            val prevStart = reply.lastIndexOf('\n', prevEnd - 1) + 1
            val prevLine = reply.substring(prevStart, prevEnd).trim()
            if (prevLine.startsWith("```")) start = prevStart
        }

        val endLine = reply.indexOf('\n', end).let { if (it < 0) reply.length else it }
        val afterOnLine = reply.substring(end, endLine).trim()
        if (afterOnLine.startsWith("```")) {
            end = if (endLine < reply.length) endLine + 1 else endLine
        } else if (endLine < reply.length) {
            val nextEnd = reply.indexOf('\n', endLine + 1).let { if (it < 0) reply.length else it }
            val nextLine = reply.substring(endLine + 1, nextEnd).trim()
            if (nextLine.startsWith("```")) {
                end = if (nextEnd < reply.length) nextEnd + 1 else nextEnd
            }
        }

        return (reply.substring(0, start) + reply.substring(end))
            .replace(Regex("\\n[ \\t]*\\n(?:[ \\t]*\\n)+"), "\n\n")
            .trim()
    }

    private fun findBestJsonObject(reply: String): String? {
        var best: String? = null
        var bestScore = -1
        var index = 0
        while (index < reply.length) {
            if (reply[index] != '{') {
                index += 1
                continue
            }
            val end = balancedEnd(reply, index)
            if (end == null) {
                index += 1
                continue
            }
            val candidate = reply.substring(index, end + 1)
            val score = designScore(candidate)
            if (score > bestScore || (score == bestScore && candidate.length > (best?.length ?: 0))) {
                best = candidate
                bestScore = score
            }
            index = end + 1
        }
        return best
    }

    /** Same shape preference as the paste extractor, without JSON parsing. */
    private fun designScore(objectText: String): Int = when {
        objectText.contains("\"kind\"") && objectText.contains("gdash") -> 3
        objectText.contains("\"schema_version\"") -> 2
        objectText.contains("\"renderer\"") || objectText.contains("\"data\"") -> 1
        else -> 0
    }

    private fun balancedEnd(text: String, start: Int): Int? {
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until text.length) {
            val char = text[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
                continue
            }
            when (char) {
                '"' -> inString = true
                '{' -> depth += 1
                '}' -> {
                    depth -= 1
                    if (depth == 0) return index
                }
            }
        }
        return null
    }
}

/** How a dashboard design resolves its **channels source** for view/save. */
sealed interface DesignSourceDecision {
    data class UseLinked(val donorId: String) : DesignSourceDecision

    data class Choose(val sources: List<LibraryEntry>) : DesignSourceDecision

    data class ImportRequired(
        val message: String = PastedDashboards.NO_SOURCE_MESSAGE,
    ) : DesignSourceDecision
}

/** What a card tap should open. */
sealed interface DesignTapRequest {
    data class GaugePreview(val document: DesignDocument) : DesignTapRequest

    data class DashboardStage(
        val document: DesignDocument,
        val donorId: String,
    ) : DesignTapRequest

    data class DashboardChooseSource(
        val document: DesignDocument,
        val sources: List<LibraryEntry>,
    ) : DesignTapRequest

    data class DashboardImportSource(
        val document: DesignDocument,
        val message: String,
    ) : DesignTapRequest
}

/** What the long-press Save-to-library confirmation needs before writing. */
sealed interface DesignSaveRequest {
    data class Gauge(
        val document: DesignDocument,
        val defaultName: String,
    ) : DesignSaveRequest

    data class Dashboard(
        val document: DesignDocument,
        val defaultName: String,
        /** A usable linked Baseline-bearing source: saves without a picker. */
        val donorId: String? = null,
        /** Offered by the picker when [donorId] is null and this is non-empty. */
        val sources: List<LibraryEntry> = emptyList(),
        /** ADR 0004 Import wording when no source exists at all. */
        val importMessage: String? = null,
    ) : DesignSaveRequest
}

/**
 * Pure **design card preview/save decisions** (Ticket C). A gauge opens the
 * read-only preview window directly. A dashboard reuses the conversation's
 * linked Baseline-bearing channels source when it is still usable; otherwise
 * it asks for one, or surfaces the ADR 0004 Import path when the library has
 * none. Saving to the library uses the same source decision but always creates
 * a new entry.
 */
object DesignCardFlow {
    fun dashboardSource(
        target: ConversationTarget,
        sources: List<LibraryEntry>,
    ): DesignSourceDecision {
        val linkedId = target.linkedEntryId?.trim()?.takeIf { it.isNotEmpty() }
        val linked = linkedId?.let { id -> sources.firstOrNull { it.id == id } }
        if (linked != null) return DesignSourceDecision.UseLinked(linked.id)
        return if (sources.isEmpty()) {
            DesignSourceDecision.ImportRequired()
        } else {
            DesignSourceDecision.Choose(sources)
        }
    }

    fun tapRequest(
        reply: String,
        candidate: ConversationCandidate?,
        target: ConversationTarget,
        sources: List<LibraryEntry>,
    ): DesignTapRequest? {
        val document = DesignCardDocuments.resolve(reply, candidate) ?: return null
        return tapRequest(document, target, sources)
    }

    fun tapRequest(
        document: DesignDocument,
        target: ConversationTarget,
        sources: List<LibraryEntry>,
    ): DesignTapRequest = when (document.kind) {
        ConversationTargetKind.GAUGE -> DesignTapRequest.GaugePreview(document)
        ConversationTargetKind.DASHBOARD -> when (val decision = dashboardSource(target, sources)) {
            is DesignSourceDecision.UseLinked ->
                DesignTapRequest.DashboardStage(document, decision.donorId)
            is DesignSourceDecision.Choose ->
                DesignTapRequest.DashboardChooseSource(document, decision.sources)
            is DesignSourceDecision.ImportRequired ->
                DesignTapRequest.DashboardImportSource(document, decision.message)
        }
        ConversationTargetKind.UNSET -> DesignTapRequest.GaugePreview(document)
    }

    fun tapRequest(
        message: ConversationMessage,
        target: ConversationTarget,
        sources: List<LibraryEntry>,
    ): DesignTapRequest? = tapRequest(message.content, message.candidate, target, sources)

    fun saveRequest(
        reply: String,
        candidate: ConversationCandidate?,
        target: ConversationTarget,
        sources: List<LibraryEntry>,
    ): DesignSaveRequest? {
        val document = DesignCardDocuments.resolve(reply, candidate) ?: return null
        return saveRequest(document, target, sources)
    }

    fun saveRequest(
        document: DesignDocument,
        target: ConversationTarget,
        sources: List<LibraryEntry>,
    ): DesignSaveRequest = when (document.kind) {
        ConversationTargetKind.GAUGE -> DesignSaveRequest.Gauge(
            document = document,
            defaultName = AuthoringConversations.suggestedName(
                candidateName = document.name,
                fallback = null,
                default = "Gauge",
            ),
        )
        ConversationTargetKind.DASHBOARD -> {
            val base = DesignSaveRequest.Dashboard(
                document = document,
                defaultName = AuthoringConversations.suggestedName(
                    candidateName = document.name,
                    fallback = null,
                    default = "Dashboard",
                ),
            )
            when (val decision = dashboardSource(target, sources)) {
                is DesignSourceDecision.UseLinked -> base.copy(donorId = decision.donorId)
                is DesignSourceDecision.Choose -> base.copy(sources = decision.sources)
                is DesignSourceDecision.ImportRequired ->
                    base.copy(importMessage = decision.message)
            }
        }
        ConversationTargetKind.UNSET -> DesignSaveRequest.Gauge(
            document = document,
            defaultName = document.name,
        )
    }

    fun saveRequest(
        message: ConversationMessage,
        target: ConversationTarget,
        sources: List<LibraryEntry>,
    ): DesignSaveRequest? = saveRequest(message.content, message.candidate, target, sources)
}

/** Naming and notice decisions shared by the card's Save-to-library action. */
object DesignLibrarySave {
    fun effectiveName(request: DesignSaveRequest, entered: String?): String = when (request) {
        is DesignSaveRequest.Gauge -> AuthoringAccept.effectiveName(
            entered = entered,
            fallback = request.defaultName,
            default = "Gauge",
        )
        is DesignSaveRequest.Dashboard -> AuthoringAccept.effectiveName(
            entered = entered,
            fallback = request.defaultName,
            default = "Dashboard",
        )
    }

    /** Notice appended to the conversation after a card save lands. */
    fun notice(kind: ConversationTargetKind, name: String): String = when (kind) {
        ConversationTargetKind.GAUGE -> "Added \"$name\" to Your gauges."
        ConversationTargetKind.DASHBOARD -> "Added \"$name\" to your dashboards."
        ConversationTargetKind.UNSET -> "Added \"$name\"."
    }
}

/**
 * Non-destructive card export decisions: applies the effective name override
 * to the gauge/dashboard JSON and derives the picker's `.ltgauge`/`.gdash`
 * file name without touching the library or staging.
 */
object DesignCardExport {
    fun exportName(document: DesignDocument, nameOverride: String?): String {
        val fallback = if (document.kind == ConversationTargetKind.DASHBOARD) "Dashboard" else "Gauge"
        return AuthoringAccept.effectiveName(
            entered = nameOverride,
            fallback = document.name,
            default = fallback,
        )
    }

    fun json(document: DesignDocument, nameOverride: String?): String = when (document.kind) {
        ConversationTargetKind.DASHBOARD -> dashboardJson(document, nameOverride)
        else -> gaugeJson(document, nameOverride)
    }

    fun gaugeJson(document: DesignDocument, nameOverride: String?): String =
        AuthoringAccept.renameGaugeJson(document.json, exportName(document, nameOverride))

    fun dashboardJson(document: DesignDocument, nameOverride: String?): String {
        val name = exportName(document, nameOverride)
        val root = runCatching {
            Json.parseToJsonElement(document.json) as? JsonObject
        }.getOrNull() ?: return document.json
        val dash = root["dash"] as? JsonObject ?: return document.json
        val namedDash = JsonObject(dash + ("name" to JsonPrimitive(name)))
        val exported = JsonObject(
            root + mapOf(
                "dash" to namedDash,
                "dashboard_id" to JsonPrimitive(dashboardSlug(name)),
            ),
        )
        return exported.toString()
    }

    /** Same 64-character slug shape as the decoder's dashboard ids. */
    private fun dashboardSlug(name: String): String {
        val out = StringBuilder(name.length)
        for (char in name.lowercase()) {
            val safe = char in 'a'..'z' || char in '0'..'9'
            if (!safe && (out.isEmpty() || out.last() == '-')) continue
            out.append(if (safe) char else '-')
        }
        val trimmed = out.toString().trim('-').take(64).trimEnd('-')
        return trimmed.ifEmpty { "dashboard" }
    }

    fun fileName(document: DesignDocument, nameOverride: String?): String {
        val documentKind = if (document.kind == ConversationTargetKind.DASHBOARD) {
            PreviewDocumentKind.DASHBOARD
        } else {
            PreviewDocumentKind.GAUGE
        }
        return PreviewActionModel.suggestedFileName(
            documentKind,
            exportName(document, nameOverride),
        )
    }
}
