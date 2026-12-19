package dev.gyattodash.app

import dev.gyattodash.decoder.OrientationLayouts

/**
 * Pure decisions for the per-orientation dashboard layouts' edit-mode target
 * control and window orientation (Spec #112, Ticket B / issue #114). Kept out
 * of the composables so the JVM tests pin them.
 */

/** The layout target matching a window's shape: wider than tall is landscape. */
internal fun windowOrientationOf(widthDp: Int, heightDp: Int): String =
    if (widthDp > heightDp) {
        OrientationLayouts.LANDSCAPE
    } else {
        OrientationLayouts.PORTRAIT
    }

/** The selector's label for one target. */
internal fun layoutTargetLabel(target: String): String =
    if (OrientationLayouts.normalizeOrientation(target) == OrientationLayouts.PORTRAIT) {
        "Portrait"
    } else {
        "Landscape"
    }

/**
 * A request to switch the edit target: [explicit] is true for a tap on the
 * other Portrait/Landscape target (which turns the window to that orientation),
 * false for a sensor rotation that already moved the window.
 */
internal data class TargetSwitchRequest(
    val target: String,
    val explicit: Boolean,
)

/** What a switch decision does to the session and the window lock. */
internal data class TargetSwitchResolution(
    val target: String,
    /** The orientation to request while this target is selected; null follows the sensor. */
    val orientationLock: String?,
    val commitCurrent: Boolean,
    val discardCurrent: Boolean,
)

/** The three answers a dirty target switch asks for. */
internal enum class TargetSwitchChoice { Save, Discard, Stay }

/**
 * Whether moving from [current] to [requested] must ask Save / Discard / Stay
 * first: only a dirty buffer on the current orientation layout is at risk.
 */
internal fun targetSwitchNeedsPrompt(
    current: String,
    requested: String,
    dirty: Boolean,
): Boolean {
    val from = OrientationLayouts.normalizeOrientation(current) ?: return false
    val to = OrientationLayouts.normalizeOrientation(requested) ?: return false
    return from != to && dirty
}

/**
 * Applies the answer to a dirty target switch:
 * - Save commits the current orientation's session, then switches;
 * - Discard drops the current session's edits, then switches;
 * - Stay cancels the switch, keeping the target and locking the window back to
 *   the current target's orientation (if a sensor rotation had moved it).
 *
 * An explicit Portrait/Landscape tap locks the window to the chosen target
 * while it is selected, even when system auto-rotate is off or the viewing
 * lock said otherwise; a sensor rotation keeps following the sensor.
 */
internal fun resolveTargetSwitch(
    choice: TargetSwitchChoice,
    currentTarget: String,
    pendingTarget: String,
    explicit: Boolean,
): TargetSwitchResolution {
    val pending = OrientationLayouts.normalizeOrientation(pendingTarget) ?: currentTarget
    val current = OrientationLayouts.normalizeOrientation(currentTarget) ?: pending
    return when (choice) {
        TargetSwitchChoice.Save -> TargetSwitchResolution(
            target = pending,
            orientationLock = if (explicit) pending else null,
            commitCurrent = true,
            discardCurrent = false,
        )
        TargetSwitchChoice.Discard -> TargetSwitchResolution(
            target = pending,
            orientationLock = if (explicit) pending else null,
            commitCurrent = false,
            discardCurrent = true,
        )
        TargetSwitchChoice.Stay -> TargetSwitchResolution(
            target = current,
            orientationLock = current,
            commitCurrent = false,
            discardCurrent = false,
        )
    }
}

/** What the sensor-rotation effect should do for the current window state. */
internal enum class SensorSwitchAction {
    /** Leave the session and any open prompt alone. */
    None,
    /** The window returned to the current target: cancel the sensor prompt. */
    CancelPrompt,
    /** The window rotated to the other orientation: request that switch. */
    RequestSwitch,
}

/**
 * The sensor-rotation decision while editing. The window rotating to the
 * other orientation requests a switch (which prompts if dirty); rotating back
 * to the current target cancels a sensor-driven prompt so its Save / Discard
 * side effects never run. An explicit Portrait | Landscape tap's prompt is
 * independent of the window and is left alone.
 */
internal fun sensorTargetSwitchAction(
    windowOrientation: String,
    currentTarget: String,
    pending: TargetSwitchRequest?,
): SensorSwitchAction {
    val window = OrientationLayouts.normalizeOrientation(windowOrientation)
        ?: return SensorSwitchAction.None
    val current = OrientationLayouts.normalizeOrientation(currentTarget)
        ?: return SensorSwitchAction.None
    return when {
        window == current -> {
            if (pending != null && !pending.explicit &&
                OrientationLayouts.normalizeOrientation(pending.target) != current
            ) {
                SensorSwitchAction.CancelPrompt
            } else {
                SensorSwitchAction.None
            }
        }
        pending != null -> SensorSwitchAction.None
        else -> SensorSwitchAction.RequestSwitch
    }
}

/** The resolution for a clean (or already resolved) switch with no prompt. */
internal fun cleanTargetSwitch(
    requestedTarget: String,
    explicit: Boolean,
): TargetSwitchResolution {
    val target = OrientationLayouts.normalizeOrientation(requestedTarget)
        ?: return TargetSwitchResolution(
            target = OrientationLayouts.LANDSCAPE,
            orientationLock = null,
            commitCurrent = false,
            discardCurrent = false,
        )
    return TargetSwitchResolution(
        target = target,
        orientationLock = if (explicit) target else null,
        commitCurrent = false,
        discardCurrent = false,
    )
}
