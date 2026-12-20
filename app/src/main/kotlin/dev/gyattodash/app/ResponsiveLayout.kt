package dev.gyattodash.app

/**
 * Pure responsive layout decisions for the gauge editor and Edit bubble
 * (width/font-scale breakpoints, section navigation and chip overflow cues).
 * Kept out of [OrientationLayout] so orientation-layout rules stay focused on
 * rotation/pane arrangement; the Compose wiring consults these and is pinned
 * off-device by JVM tests.
 */

/**
 * One breakpoint rule: a two-column row needs both enough available width and
 * a font scale that keeps the paired content readable. [minWidthDp] is the
 * measured row width while [maxFontScale] is the largest admissible scale.
 */
internal fun meetsTwoColumnBreakpoint(
    widthDp: Float,
    fontScale: Float,
    minWidthDp: Float,
    maxFontScale: Float,
): Boolean = widthDp >= minWidthDp && fontScale <= maxFontScale

/**
 * Minimum available width for a two-column weighted field row. Below this (or
 * with large font scale) fields stack full-width so labels and values never
 * clip and a narrow window never leaves an empty half-row.
 */
internal const val DENSE_FIELD_TWO_COLUMN_MIN_WIDTH_DP = 300f

/** Largest font scale that keeps paired fields readable side by side. */
internal const val DENSE_FIELD_TWO_COLUMN_MAX_FONT_SCALE = 1.3f

internal fun denseFieldColumns(availableWidthDp: Float, fontScale: Float): Int =
    if (
        meetsTwoColumnBreakpoint(
            widthDp = availableWidthDp,
            fontScale = fontScale,
            minWidthDp = DENSE_FIELD_TWO_COLUMN_MIN_WIDTH_DP,
            maxFontScale = DENSE_FIELD_TWO_COLUMN_MAX_FONT_SCALE,
        )
    ) {
        2
    } else {
        1
    }

/** Content width inside the Edit bubble panel (after its 10 dp side padding) that still fits two labels. */
internal const val BUBBLE_TWO_COLUMN_MIN_CONTENT_WIDTH_DP = 250f

/** Largest font scale that keeps two compact bubble actions readable side by side. */
internal const val BUBBLE_TWO_COLUMN_MAX_FONT_SCALE = 1.3f

internal fun bubbleActionColumns(contentWidthDp: Float, fontScale: Float): Int =
    if (
        meetsTwoColumnBreakpoint(
            widthDp = contentWidthDp,
            fontScale = fontScale,
            minWidthDp = BUBBLE_TWO_COLUMN_MIN_CONTENT_WIDTH_DP,
            maxFontScale = BUBBLE_TWO_COLUMN_MAX_FONT_SCALE,
        )
    ) {
        2
    } else {
        1
    }

/** The gauge editor's section-navigation affordance: full chip strip or compact Section menu. */
internal enum class SectionNavMode { Chips, CompactMenu }

internal fun sectionNavModeFor(compact: Boolean): SectionNavMode =
    if (compact) SectionNavMode.CompactMenu else SectionNavMode.Chips

/** Which edge chevrons the gauge editor's chip strip shows for its current scroll state. */
internal data class SectionChipCues(
    val back: Boolean,
    val forward: Boolean,
)

internal fun sectionChipCues(canScrollBackward: Boolean, canScrollForward: Boolean): SectionChipCues =
    SectionChipCues(back = canScrollBackward, forward = canScrollForward)
