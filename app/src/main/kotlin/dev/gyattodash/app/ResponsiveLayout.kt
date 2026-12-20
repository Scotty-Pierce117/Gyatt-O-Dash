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

// -- Compact Edit bubble panel metrics (issue #136) ---------------------------

/** Preferred expanded-panel width; narrow/split windows shrink it to the room beside the handle. */
internal const val BUBBLE_PANEL_PREFERRED_WIDTH_DP = 240f

/**
 * Nominal panel-width floor: lifts a sub-floor preferred width while the
 * available-room clamp may still shrink a tinier surface below 180 dp
 * (production preferred 240 dp makes the floor nominal).
 */
internal const val BUBBLE_PANEL_MIN_WIDTH_DP = 180f

/** Outer padding on each side of the panel's content column. */
internal const val BUBBLE_PANEL_PADDING_DP = 8f

/** Vertical gap between panel rows, section headers and expanded section bodies. */
internal const val BUBBLE_PANEL_GAP_DP = 4f

/**
 * 4 dp gap between paired/stacked actions and in the compact Transform field
 * rows / Aspect-mode chip FlowRow.
 */
internal const val BUBBLE_ACTION_GAP_DP = 4f

/** Minimum touch target for every bubble action tile and section header. */
internal const val BUBBLE_TOUCH_TARGET_DP = 48f

/** Horizontal padding inside one action tile. */
internal const val BUBBLE_ACTION_HORIZONTAL_PADDING_DP = 6f

/** Vertical padding inside one action tile (the 48 dp minimum height still governs). */
internal const val BUBBLE_ACTION_VERTICAL_PADDING_DP = 4f

/**
 * The expanded panel's width for the room available beside the handle: the
 * ~240 dp preferred width, never wider than the room. [minDp] lifts a
 * sub-floor [preferredDp], while the available-room clamp may still shrink a
 * tinier surface below 180 dp so the panel never clips off-edge (E-11); the
 * production 240 dp preferred width makes the floor nominal.
 */
internal fun editBubblePanelWidthDp(
    availableDp: Float,
    preferredDp: Float = BUBBLE_PANEL_PREFERRED_WIDTH_DP,
    minDp: Float = BUBBLE_PANEL_MIN_WIDTH_DP,
): Float {
    val cap = preferredDp.coerceAtLeast(minDp)
    return minOf(cap, availableDp.coerceAtLeast(1f))
}

/** Content width inside the expanded panel after its compact outer padding. */
internal fun editBubblePanelContentWidthDp(panelWidthDp: Float): Float =
    (panelWidthDp - 2f * BUBBLE_PANEL_PADDING_DP).coerceAtLeast(0f)

/**
 * Content width inside the compact Edit bubble panel that still fits two
 * wrapped labels side by side. At the preferred 240 dp panel the content is
 * 224 dp, so pairs sit side by side up to a 1.3 font scale and stack on narrower
 * panels or larger fonts.
 */
internal const val BUBBLE_TWO_COLUMN_MIN_CONTENT_WIDTH_DP = 200f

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

// -- Full-screen Gauge editor layout with persistent preview pane (issue #146) --

/** How the full-screen gauge editor arranges the sections and the live preview pane. */
internal enum class GaugeEditorArrangement {
    /** Preview pane + controls pinned below the top bar above scrolling chips/sections (portrait/narrow). */
    Stacked,

    /** Sections on one side, preview pane on the other (wide landscape). */
    Split,
}

/**
 * The full-screen gauge editor's adaptive layout decision, pinned off-device:
 * - wide landscape ([widthDp] > [heightDp] and at least
 *   [GAUGE_EDITOR_SPLIT_MIN_WIDTH_DP]) splits sections and preview;
 * - portrait and narrow split-screen windows stack the preview pane + controls
 *   above the scrolling section chips/sections;
 * - an open keyboard or a very short height shrinks the preview to a compact
 *   strip/pane scaled to the available post-IME height, leaving
 *   [GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP] of scrollable sections where
 *   the window allows so fields and Apply stay reachable;
 * - compact section navigation lives in the preview controls (sharing the
 *   wrapping FlowRow instead of adding a separate starving row);
 * - narrow widths or large font scales move Edit with AI into the top-bar
 *   overflow menu with the same label.
 */
internal data class GaugeEditorResponsiveLayout(
    val arrangement: GaugeEditorArrangement,
    /** Compact preview strip (stacked) or narrow preview pane (split). */
    val compactPreview: Boolean,
    /** Compact header/section navigation for short heights or landscape IME. */
    val compactChrome: Boolean,
    /** Preview weight in the split Row (sections get the remainder). */
    val previewWeight: Float,
    /** Height of the stacked preview pane (preview + controls). */
    val previewHeightDp: Float,
    /** Compact stacked strip lays the preview beside its wrapping controls. */
    val previewStripHorizontal: Boolean,
    /** The compact Section menu sits in the preview controls, not a separate nav row. */
    val sectionNavInPreview: Boolean,
    /** Estimated scrollable sections height left after the top chrome and preview. */
    val sectionsAreaHeightDp: Float,
    /** Edit with AI lives in the top-bar overflow menu instead of inline. */
    val editWithAiInOverflow: Boolean,
)

internal const val GAUGE_EDITOR_SPLIT_MIN_WIDTH_DP = 600f
internal const val GAUGE_EDITOR_SHORT_HEIGHT_DP = 360f
internal const val GAUGE_EDITOR_SPLIT_PREVIEW_WEIGHT = 0.42f
internal const val GAUGE_EDITOR_SPLIT_COMPACT_PREVIEW_WEIGHT = 0.32f
internal const val GAUGE_EDITOR_TOP_BAR_HEIGHT_DP = 56f
internal const val GAUGE_EDITOR_SECTION_NAV_HEIGHT_DP = 48f
internal const val GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP = 96f
internal const val GAUGE_EDITOR_COMPACT_PREVIEW_MIN_DP = 88f
internal const val GAUGE_EDITOR_COMPACT_PREVIEW_MAX_DP = 136f
internal const val GAUGE_EDITOR_NORMAL_PREVIEW_MIN_DP = 140f
internal const val GAUGE_EDITOR_NORMAL_PREVIEW_MAX_DP = 240f
internal const val GAUGE_EDITOR_FONT_BOOST_DP = 80f
internal const val GAUGE_EDITOR_COMPACT_STRIP_MAX_FONT_SCALE = 1.3f

/** Inline Edit with AI needs this much window width and no larger font scale. */
internal const val GAUGE_EDITOR_AI_INLINE_MIN_WIDTH_DP = 360f
internal const val GAUGE_EDITOR_AI_INLINE_MAX_FONT_SCALE = 1.3f

/** Whether Edit with AI must move from the top bar into the overflow menu. */
internal fun gaugeEditorEditWithAiOverflowFor(widthDp: Float, fontScale: Float): Boolean =
    widthDp < GAUGE_EDITOR_AI_INLINE_MIN_WIDTH_DP ||
        fontScale > GAUGE_EDITOR_AI_INLINE_MAX_FONT_SCALE

internal fun gaugeEditorLayoutFor(
    widthDp: Float,
    heightDp: Float,
    imeVisible: Boolean,
    fontScale: Float,
): GaugeEditorResponsiveLayout {
    val arrangement = if (
        widthDp > heightDp && widthDp >= GAUGE_EDITOR_SPLIT_MIN_WIDTH_DP
    ) {
        GaugeEditorArrangement.Split
    } else {
        GaugeEditorArrangement.Stacked
    }
    val compactPreview = imeVisible || heightDp < GAUGE_EDITOR_SHORT_HEIGHT_DP
    val compactChrome = compactSurfaceFor(widthDp, heightDp, imeVisible)
    val sectionNavInPreview = compactChrome
    val navRow = if (sectionNavInPreview) 0f else GAUGE_EDITOR_SECTION_NAV_HEIGHT_DP
    val fontBoost = (fontScale.coerceIn(1f, 1.6f) - 1f) * GAUGE_EDITOR_FONT_BOOST_DP
    val available = heightDp -
        GAUGE_EDITOR_TOP_BAR_HEIGHT_DP -
        navRow -
        GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP
    val previewHeight = if (compactPreview) {
        available.coerceIn(
            GAUGE_EDITOR_COMPACT_PREVIEW_MIN_DP + fontBoost,
            GAUGE_EDITOR_COMPACT_PREVIEW_MAX_DP + fontBoost,
        )
    } else {
        val desired = (heightDp * 0.32f).coerceIn(
            GAUGE_EDITOR_NORMAL_PREVIEW_MIN_DP,
            GAUGE_EDITOR_NORMAL_PREVIEW_MAX_DP,
        )
        desired.coerceAtMost(
            available.coerceAtLeast(GAUGE_EDITOR_NORMAL_PREVIEW_MIN_DP),
        )
    }
    val previewWeight = if (compactPreview) {
        GAUGE_EDITOR_SPLIT_COMPACT_PREVIEW_WEIGHT
    } else {
        GAUGE_EDITOR_SPLIT_PREVIEW_WEIGHT
    }
    val sectionsArea = when (arrangement) {
        GaugeEditorArrangement.Split ->
            heightDp - GAUGE_EDITOR_TOP_BAR_HEIGHT_DP - navRow
        GaugeEditorArrangement.Stacked ->
            heightDp - GAUGE_EDITOR_TOP_BAR_HEIGHT_DP - previewHeight - navRow
    }.coerceAtLeast(0f)
    return GaugeEditorResponsiveLayout(
        arrangement = arrangement,
        compactPreview = compactPreview,
        compactChrome = compactChrome,
        previewWeight = previewWeight,
        previewHeightDp = previewHeight,
        previewStripHorizontal = compactPreview &&
            arrangement == GaugeEditorArrangement.Stacked &&
            fontScale <= GAUGE_EDITOR_COMPACT_STRIP_MAX_FONT_SCALE,
        sectionNavInPreview = sectionNavInPreview,
        sectionsAreaHeightDp = sectionsArea,
        editWithAiInOverflow = gaugeEditorEditWithAiOverflowFor(widthDp, fontScale),
    )
}
