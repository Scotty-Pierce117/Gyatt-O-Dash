package dev.gyattodash.app

import android.content.pm.ActivityInfo
import dev.gyattodash.decoder.OrientationLayouts

/** The three values of the global Orientation setting. */
internal const val ORIENTATION_SENSOR = "sensor"
internal const val ORIENTATION_PORTRAIT = "portrait"
internal const val ORIENTATION_LANDSCAPE = "landscape"

internal val ORIENTATION_VALUES = listOf(
    ORIENTATION_SENSOR,
    ORIENTATION_PORTRAIT,
    ORIENTATION_LANDSCAPE,
)

/**
 * Any stored or supplied value outside the three known choices falls back to
 * sensor. Portrait and landscape use the shared orientation-layout
 * normalization; a non-canonical spelling (whitespace, capitals) is still
 * outside the stored choices and falls back to sensor.
 */
internal fun normalizeOrientationSetting(value: String?): String {
    val orientation = OrientationLayouts.normalizeOrientation(value) ?: return ORIENTATION_SENSOR
    return if (value == orientation) orientation else ORIENTATION_SENSOR
}

/**
 * The app's visible surfaces as far as the global Orientation setting is
 * concerned. Only [DashboardViewer] can be locked; every other surface —
 * including the separate PreviewActivity and AuthoringActivity windows, which
 * never request a lock — follows the device sensor.
 */
enum class OrientationSurface {
    DashboardViewer,
    EditMode,
    SettingsOverlay,
    DefinitionsOverlay,
    ConversionWizard,
    PasteEditor,
    StagedPreview,
    Shell,
}

/**
 * The window orientation requested for [surface] under [orientationSetting]:
 * portrait and landscape lock only the opened library dashboard viewer, while
 * sensor (or an unknown stored value) leaves orientation to the system sensor
 * (`SCREEN_ORIENTATION_UNSPECIFIED`).
 *
 * In edit mode the viewing lock is released to the sensor, except while an
 * explicit Portrait | Landscape target is selected or Stay has turned the
 * window back to the current target: [editTargetLock] is that orientation
 * (`portrait` or `landscape`), and null follows the sensor.
 */
internal fun requestedOrientationFor(
    surface: OrientationSurface,
    orientationSetting: String,
    editTargetLock: String? = null,
): Int = when (surface) {
    OrientationSurface.EditMode -> when (OrientationLayouts.normalizeOrientation(editTargetLock)) {
        OrientationLayouts.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        OrientationLayouts.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    OrientationSurface.DashboardViewer -> when (normalizeOrientationSetting(orientationSetting)) {
        ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        ORIENTATION_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
}
