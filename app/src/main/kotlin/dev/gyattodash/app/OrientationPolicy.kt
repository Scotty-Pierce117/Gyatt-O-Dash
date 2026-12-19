package dev.gyattodash.app

import android.content.pm.ActivityInfo

/** The three values of the global Orientation setting. */
internal const val ORIENTATION_SENSOR = "sensor"
internal const val ORIENTATION_PORTRAIT = "portrait"
internal const val ORIENTATION_LANDSCAPE = "landscape"

internal val ORIENTATION_VALUES = listOf(
    ORIENTATION_SENSOR,
    ORIENTATION_PORTRAIT,
    ORIENTATION_LANDSCAPE,
)

/** Any stored or supplied value outside the three known choices falls back to sensor. */
internal fun normalizeOrientationSetting(value: String?): String =
    if (value in ORIENTATION_VALUES) value!! else ORIENTATION_SENSOR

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
    PreviewWindow,
    AuthoringWindow,
}

/**
 * The window orientation requested for [surface] under [orientationSetting]:
 * portrait and landscape lock only the opened library dashboard viewer, while
 * sensor (or an unknown stored value) leaves orientation to the system sensor
 * (`SCREEN_ORIENTATION_UNSPECIFIED`).
 */
internal fun requestedOrientationFor(surface: OrientationSurface, orientationSetting: String): Int =
    if (surface != OrientationSurface.DashboardViewer) {
        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    } else {
        when (normalizeOrientationSetting(orientationSetting)) {
            ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            ORIENTATION_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
