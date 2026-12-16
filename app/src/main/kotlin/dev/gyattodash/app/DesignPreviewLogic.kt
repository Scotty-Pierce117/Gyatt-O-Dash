package dev.gyattodash.app

import dev.gyattodash.app.transport.LinkState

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
