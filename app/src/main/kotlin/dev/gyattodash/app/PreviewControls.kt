package dev.gyattodash.app

/**
 * The gauge editor live preview's opt-in test-signal controls (issue #146):
 * compact 48 dp Play/Pause, Restart and Step actions driving `preview.js`'s
 * `window.PreviewControls` protocol. Kept pure so the button label/state
 * transitions are pinned off-device; [PreviewControlLink] wires the actions to
 * the WebView.
 */
internal enum class PreviewControlAction(val wire: String) {
    Play("play"),
    Pause("pause"),
    Restart("restart"),
    Step("step"),
}

/**
 * The preview control UI state: whether the sweep is currently playing and
 * whether the current page has finished loading and reported its controls
 * ready. Taps are ignored until [ready] so the Compose controls can never
 * diverge from a WebView that is still mounting/reloading.
 */
internal data class PreviewControlUi(
    val playing: Boolean = true,
    val ready: Boolean = true,
) {
    /** The Play/Pause button's label for the current state. */
    val playPauseLabel: String get() = if (playing) "Pause" else "Play"
}

/** One control tap's result: the updated UI state plus the JS command to send. */
internal data class PreviewControlTransition(
    val ui: PreviewControlUi,
    val action: PreviewControlAction,
)

/** Play/Pause toggles the sweep; Step holds a paused endpoint. */
internal fun previewPlayPauseTransition(ui: PreviewControlUi): PreviewControlTransition =
    if (ui.playing) {
        PreviewControlTransition(ui.copy(playing = false), PreviewControlAction.Pause)
    } else {
        PreviewControlTransition(ui.copy(playing = true), PreviewControlAction.Play)
    }

/** Restart resets the sweep to its start and resumes playing. */
internal fun previewRestartTransition(): PreviewControlTransition =
    PreviewControlTransition(PreviewControlUi(playing = true), PreviewControlAction.Restart)

/** Step pauses the sweep and jumps to the opposite range endpoint. */
internal fun previewStepTransition(ui: PreviewControlUi): PreviewControlTransition =
    PreviewControlTransition(ui.copy(playing = false), PreviewControlAction.Step)

/**
 * UI state while the preview page mounts/reloads/recreates: the Compose
 * controls stay disabled until the new page's controls-ready handshake arrives.
 */
internal fun previewControlsAwaitingReady(): PreviewControlUi =
    PreviewControlUi(playing = true, ready = false)

/**
 * UI state when the current page reports its controls ready: the page starts
 * its sweep playing, so the Compose controls agree with `PreviewControls`.
 */
internal fun previewControlsOnReady(): PreviewControlUi =
    PreviewControlUi(playing = true, ready = true)

/**
 * Applies a control tap only once the page's controls are ready; a tap while
 * mounting/reloading is ignored and returns null. Play/Pause toggles from the
 * current UI state, Restart resets to playing and Step holds the endpoint.
 */
internal fun previewControlTap(
    ui: PreviewControlUi,
    action: PreviewControlAction,
): PreviewControlTransition? {
    if (!ui.ready) return null
    return when (action) {
        PreviewControlAction.Play, PreviewControlAction.Pause -> previewPlayPauseTransition(ui)
        PreviewControlAction.Restart -> previewRestartTransition()
        PreviewControlAction.Step -> previewStepTransition(ui)
    }
}

/**
 * The preview mount's URL with the opt-in control/group query when enabled.
 * The palette window and preview window keep the plain URL (automatic sweep).
 */
internal fun previewMountUrl(
    controls: Boolean,
    groupOverrides: Boolean = false,
): String {
    val params = buildList {
        if (controls) add("controls=1")
        if (groupOverrides) add("group=1")
    }
    return if (params.isEmpty()) PREVIEW_URL else "$PREVIEW_URL?${params.joinToString("&")}"
}

/** The URL of the plain automatic-sweep preview mount. */
internal const val PREVIEW_URL = "https://appassets.androidplatform.net/assets/preview.html"
