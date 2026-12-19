package dev.gyattodash.app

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
