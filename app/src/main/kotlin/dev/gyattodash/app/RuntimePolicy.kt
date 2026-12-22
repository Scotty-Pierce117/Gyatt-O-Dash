package dev.gyattodash.app

import dev.gyattodash.app.transport.LinkState

/**
 * What the gauge surface does with the retained ECU value map for one link
 * state (Spec #190, ticket #200). A live link keeps values flowing; every
 * other state drops them so no frozen reading can look live. Reconnecting (the
 * supervisor's silence watchdog) additionally marks the host stale unless the
 * synthetic test sweep is the thing on screen.
 */
data class LiveValuePolicy(
    val clearValues: Boolean,
    val stale: Boolean,
)

fun liveValuePolicy(linkState: LinkState, testSignalOn: Boolean): LiveValuePolicy = when (linkState) {
    is LinkState.Live -> LiveValuePolicy(clearValues = false, stale = false)
    is LinkState.Reconnecting -> LiveValuePolicy(clearValues = true, stale = !testSignalOn)
    LinkState.Idle, LinkState.Connecting, is LinkState.Failed ->
        LiveValuePolicy(clearValues = true, stale = false)
}

/** Reset telltales is a view-mode action: never while editing or over a staged preview. */
fun resetTelltalesAvailable(editMode: Boolean, stagedPreview: Boolean): Boolean =
    !editMode && !stagedPreview

internal const val RESET_TELLTALES_TITLE = "Reset telltales"
internal const val RESET_TELLTALES_SUPPORT = "Clear peak and min markers on every gauge."
