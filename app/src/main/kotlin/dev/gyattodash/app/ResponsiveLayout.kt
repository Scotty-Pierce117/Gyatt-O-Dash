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

// -- Edit bubble pinned header layout (Spec #150 follow-up) -------------------

/** Minimum single-line title width kept by the pinned header's one-row layout. */
internal const val BUBBLE_HEADER_TITLE_MIN_WIDTH_DP = 48f

/** How the pinned Edit bubble header arranges its title and 48 dp actions. */
internal enum class BubbleHeaderLayout {
    SingleRow,
    Stacked,
}

/**
 * Minimum inner width for the pinned header's one-row layout: Back when the
 * page shows it, the minimum single-line title width, and both 48 dp Undo/Redo
 * buttons.
 */
internal fun editBubbleHeaderRequiredWidthDp(showsBack: Boolean): Float =
    (if (showsBack) BUBBLE_TOUCH_TARGET_DP else 0f) +
        BUBBLE_HEADER_TITLE_MIN_WIDTH_DP +
        2f * BUBBLE_TOUCH_TARGET_DP

/**
 * The pinned header layout for a panel of [panelWidthDp]: one 48 dp row when
 * the inner content width fits Back (subpages), a minimum 48 dp single-line
 * title and both 48 dp Undo/Redo buttons; otherwise the stacked fallback so
 * very narrow split-screen panes never squeeze an action below 48 dp.
 */
internal fun editBubbleHeaderLayout(
    panelWidthDp: Float,
    showsBack: Boolean,
): BubbleHeaderLayout =
    if (editBubblePanelContentWidthDp(panelWidthDp) >= editBubbleHeaderRequiredWidthDp(showsBack)) {
        BubbleHeaderLayout.SingleRow
    } else {
        BubbleHeaderLayout.Stacked
    }

/**
 * How many 48 dp Undo/Redo buttons fit side by side on one FlowRow line of the
 * stacked header at [panelWidthDp]: two only from the 96 dp pair threshold,
 * otherwise one per row so neither is clipped or squeezed.
 */
internal fun editBubbleHeaderActionsPerRow(panelWidthDp: Float): Int {
    val contentWidthDp = editBubblePanelContentWidthDp(panelWidthDp)
    return if (contentWidthDp >= 2f * BUBBLE_TOUCH_TARGET_DP) 2 else 1
}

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
 * - an open keyboard or a very short height shrinks the preview pane to the
 *   available post-IME height while reserving its wrapped full-width 48 dp
 *   control rows plus a visible preview box, leaving
 *   [GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP] of scrollable sections where
 *   the window allows so fields and Apply stay reachable;
 * - compact section navigation lives in the preview controls (sharing the
 *   wrapping FlowRow instead of adding a separate starving row); the wrap
 *   width/height is computed from the controls and section title so controls
 *   never clip, and split previews grow their weight only when needed to fit;
 * - narrow widths or large font scales move Edit with AI into the top-bar
 *   overflow menu with the same label.
 */
internal data class GaugeEditorResponsiveLayout(
    val arrangement: GaugeEditorArrangement,
    /** Compact preview pane (stacked) or narrow/preview pane (split). */
    val compactPreview: Boolean,
    /** Compact header/section navigation for short heights or landscape IME. */
    val compactChrome: Boolean,
    /** Preview weight in the split Row (sections get the remainder). */
    val previewWeight: Float,
    /** Height of the stacked preview pane (preview + controls); split panes fill the height. */
    val previewHeightDp: Float,
    /** Width available to the wrapped preview controls at the chosen layout. */
    val previewControlsWidthDp: Float,
    /** Height of the wrapped 48 dp control rows (including the Section menu when shown). */
    val previewControlsHeightDp: Float,
    /** Number of wrapped control rows at [previewControlsWidthDp]. */
    val previewControlsRows: Int,
    /** True when the full wrapped controls fit inside the preview pane. */
    val previewControlsFit: Boolean,
    /** Visible preview box height left after the wrapped control rows (clamped at zero). */
    val previewBoxHeightDp: Float,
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
internal const val GAUGE_EDITOR_SPLIT_MAX_PREVIEW_WEIGHT = 0.55f
internal const val GAUGE_EDITOR_SPLIT_PREVIEW_WEIGHT_STEP = 0.04f
internal const val GAUGE_EDITOR_TOP_BAR_HEIGHT_DP = 56f
internal const val GAUGE_EDITOR_SECTION_NAV_HEIGHT_DP = 48f
internal const val GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP = 96f
internal const val GAUGE_EDITOR_COMPACT_PREVIEW_MIN_DP = 88f
internal const val GAUGE_EDITOR_COMPACT_PREVIEW_MAX_DP = 136f
internal const val GAUGE_EDITOR_NORMAL_PREVIEW_MIN_DP = 140f
internal const val GAUGE_EDITOR_NORMAL_PREVIEW_MAX_DP = 240f
internal const val GAUGE_EDITOR_FONT_BOOST_DP = 80f

/** Minimum touch target height for every preview control (Play/Pause, Restart, Step, Section menu). */
internal const val GAUGE_EDITOR_CONTROL_HEIGHT_DP = 48f

/** Vertical gap between wrapped control rows. */
internal const val GAUGE_EDITOR_CONTROL_ROW_GAP_DP = 4f

/** Horizontal spacing between control items (compact vs normal). */
internal const val GAUGE_EDITOR_CONTROL_COMPACT_SPACING_DP = 4f
internal const val GAUGE_EDITOR_CONTROL_SPACING_DP = 8f

/** Horizontal content padding inside control buttons (compact vs normal). */
internal const val GAUGE_EDITOR_CONTROL_COMPACT_HORIZONTAL_PADDING_DP = 8f
internal const val GAUGE_EDITOR_CONTROL_HORIZONTAL_PADDING_DP = 12f

/** Maximum width of the compact Section menu button before its title ellipsizes. */
internal const val GAUGE_EDITOR_SECTION_MENU_MAX_WIDTH_DP = 120f

/** Minimum visible preview box height kept below the wrapped control rows when height allows. */
internal const val GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP = 22f

/** Stacked preview pane outer/inner padding (outer horizontal 12 dp each side; vertical 4 dp each). */
internal const val GAUGE_EDITOR_PREVIEW_OUTER_HORIZONTAL_DP = 24f
internal const val GAUGE_EDITOR_PREVIEW_OUTER_VERTICAL_DP = 8f

/** Split preview pane outer padding (start 8 + end 12 horizontal; 8 dp top/bottom). */
internal const val GAUGE_EDITOR_SPLIT_OUTER_HORIZONTAL_DP = 20f
internal const val GAUGE_EDITOR_SPLIT_OUTER_VERTICAL_DP = 16f

/**
 * Inline Edit with AI and the Basic/Advanced mode action need this much window
 * width with no larger font scale; below it both move into the top-bar
 * overflow menu so the gauge title keeps room to read (ADR 0012).
 */
internal const val GAUGE_EDITOR_AI_INLINE_MIN_WIDTH_DP = 480f
internal const val GAUGE_EDITOR_AI_INLINE_MAX_FONT_SCALE = 1.3f

/** Whether Edit with AI and the mode toggle must move from the top bar into the overflow menu. */
internal fun gaugeEditorEditWithAiOverflowFor(widthDp: Float, fontScale: Float): Boolean =
    widthDp < GAUGE_EDITOR_AI_INLINE_MIN_WIDTH_DP ||
        fontScale > GAUGE_EDITOR_AI_INLINE_MAX_FONT_SCALE

/** Height of one wrapped control row, preserving the 48 dp target and growing with large fonts. */
internal fun gaugeEditorControlRowHeightDp(fontScale: Float): Float {
    val scale = fontScale.coerceAtLeast(1f)
    return maxOf(GAUGE_EDITOR_CONTROL_HEIGHT_DP, 20f * scale + 18f)
}

private fun gaugeEditorControlTextWidthDp(label: String, fontScale: Float): Float =
    label.length * 8f * fontScale.coerceAtLeast(1f)

/**
 * Conservative widths of the preview controls in FlowRow order: Play/Pause,
 * Restart, Step and (when [includeSectionMenu]) the compact Section menu.
 * Buttons keep a 48 dp touch target; widths account for icon, spacing,
 * horizontal padding and scaled label text.
 */
internal fun gaugeEditorControlWidthsDp(
    compact: Boolean,
    includeSectionMenu: Boolean,
    sectionTitle: String,
    fontScale: Float,
): List<Float> {
    val padding = if (compact) {
        GAUGE_EDITOR_CONTROL_COMPACT_HORIZONTAL_PADDING_DP
    } else {
        GAUGE_EDITOR_CONTROL_HORIZONTAL_PADDING_DP
    }
    val buttonChrome = 18f + 4f + 2f * padding
    val items = mutableListOf(
        buttonChrome + gaugeEditorControlTextWidthDp("Pause", fontScale),
        buttonChrome + gaugeEditorControlTextWidthDp("Restart", fontScale),
        buttonChrome + gaugeEditorControlTextWidthDp("Step", fontScale),
    )
    if (includeSectionMenu) {
        val title = sectionTitle.ifBlank { "Sections" }
        val menuChrome = 18f + 2f * padding
        items += minOf(
            GAUGE_EDITOR_SECTION_MENU_MAX_WIDTH_DP,
            menuChrome + gaugeEditorControlTextWidthDp(title, fontScale),
        )
    }
    return items
}

/**
 * Greedy wrapped-row count for [itemWidthsDp] in [availableWidthDp] with
 * [horizontalSpacingDp] between adjacent items (the same packing FlowRow uses).
 */
internal fun gaugeEditorWrappedRowCount(
    availableWidthDp: Float,
    itemWidthsDp: List<Float>,
    horizontalSpacingDp: Float,
): Int {
    if (itemWidthsDp.isEmpty()) return 0
    var rows = 1
    var rowWidth = 0f
    for (item in itemWidthsDp) {
        val needed = if (rowWidth <= 0f) item else rowWidth + horizontalSpacingDp + item
        if (rowWidth > 0f && needed > availableWidthDp + 0.01f) {
            rows += 1
            rowWidth = item
        } else {
            rowWidth = needed
        }
    }
    return rows
}

/** Total height of [rows] wrapped control rows including the 4 dp row gaps. */
internal fun gaugeEditorControlsHeightDp(rows: Int, fontScale: Float): Float {
    if (rows <= 0) return 0f
    val rowHeight = gaugeEditorControlRowHeightDp(fontScale)
    return rows * rowHeight + (rows - 1) * GAUGE_EDITOR_CONTROL_ROW_GAP_DP
}

internal fun gaugeEditorLayoutFor(
    widthDp: Float,
    heightDp: Float,
    imeVisible: Boolean,
    fontScale: Float,
    sectionTitle: String = "Sections",
): GaugeEditorResponsiveLayout {
    val compactPreview = imeVisible || heightDp < GAUGE_EDITOR_SHORT_HEIGHT_DP
    val compactChrome = compactSurfaceFor(widthDp, heightDp, imeVisible)
    val sectionNavInPreview = compactChrome
    val navRow = if (sectionNavInPreview) 0f else GAUGE_EDITOR_SECTION_NAV_HEIGHT_DP
    val fontScaleSafe = fontScale.coerceAtLeast(1f)
    val fontBoost = (fontScale.coerceIn(1f, 1.6f) - 1f) * GAUGE_EDITOR_FONT_BOOST_DP
    val innerPadding = if (compactPreview) 4f else 8f
    val contentSpacer = if (compactPreview) 2f else 6f
    val previewChromeV = GAUGE_EDITOR_PREVIEW_OUTER_VERTICAL_DP + 2f * innerPadding
    val previewChromeH = GAUGE_EDITOR_PREVIEW_OUTER_HORIZONTAL_DP + 2f * innerPadding
    val controlSpacing = if (compactPreview) {
        GAUGE_EDITOR_CONTROL_COMPACT_SPACING_DP
    } else {
        GAUGE_EDITOR_CONTROL_SPACING_DP
    }
    val controlWidths = gaugeEditorControlWidthsDp(
        compact = compactPreview,
        includeSectionMenu = sectionNavInPreview,
        sectionTitle = sectionTitle,
        fontScale = fontScaleSafe,
    )
    fun rowsFor(availableWidthDp: Float): Int =
        gaugeEditorWrappedRowCount(availableWidthDp, controlWidths, controlSpacing)

    val mainAreaHeight =
        (heightDp - GAUGE_EDITOR_TOP_BAR_HEIGHT_DP - navRow).coerceAtLeast(0f)
    val baseSplitWeight = if (compactPreview) {
        GAUGE_EDITOR_SPLIT_COMPACT_PREVIEW_WEIGHT
    } else {
        GAUGE_EDITOR_SPLIT_PREVIEW_WEIGHT
    }
    val splitCandidate = widthDp > heightDp && widthDp >= GAUGE_EDITOR_SPLIT_MIN_WIDTH_DP
    val splitPaneContentHeight =
        (mainAreaHeight - GAUGE_EDITOR_SPLIT_OUTER_VERTICAL_DP - 2f * innerPadding).coerceAtLeast(0f)

    data class SplitChoice(
        val weight: Float,
        val width: Float,
        val rows: Int,
        val height: Float,
    )

    fun splitChoice(weight: Float): SplitChoice {
        val width = (widthDp * weight - GAUGE_EDITOR_SPLIT_OUTER_HORIZONTAL_DP - 2f * innerPadding)
            .coerceAtLeast(0f)
        val rows = rowsFor(width)
        return SplitChoice(
            weight = weight,
            width = width,
            rows = rows,
            height = gaugeEditorControlsHeightDp(rows, fontScaleSafe),
        )
    }

    var chosenSplit: SplitChoice? = null
    if (splitCandidate) {
        val weights = buildList {
            var weight = baseSplitWeight
            while (weight < GAUGE_EDITOR_SPLIT_MAX_PREVIEW_WEIGHT - 0.0001f) {
                add(weight)
                weight += GAUGE_EDITOR_SPLIT_PREVIEW_WEIGHT_STEP
            }
            add(GAUGE_EDITOR_SPLIT_MAX_PREVIEW_WEIGHT)
        }
        // Prefer a weight whose wrapping controls fit while still leaving the
        // minimum visible preview box; fall back to one that at least fits the
        // controls; if no weight does, stack full-width below.
        chosenSplit = weights
            .map(::splitChoice)
            .firstOrNull { choice ->
                choice.height + contentSpacer + GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP <=
                    splitPaneContentHeight + 0.01f
            }
            ?: weights
                .map(::splitChoice)
                .firstOrNull { it.height + contentSpacer <= splitPaneContentHeight + 0.01f }
    }

    if (chosenSplit != null) {
        val controlsFit = chosenSplit.height + contentSpacer <= splitPaneContentHeight + 0.01f
        val boxHeight =
            (splitPaneContentHeight - chosenSplit.height - contentSpacer).coerceAtLeast(0f)
        return GaugeEditorResponsiveLayout(
            arrangement = GaugeEditorArrangement.Split,
            compactPreview = compactPreview,
            compactChrome = compactChrome,
            previewWeight = chosenSplit.weight,
            previewHeightDp = splitPaneContentHeight,
            previewControlsWidthDp = chosenSplit.width,
            previewControlsHeightDp = chosenSplit.height,
            previewControlsRows = chosenSplit.rows,
            previewControlsFit = controlsFit,
            previewBoxHeightDp = boxHeight,
            sectionNavInPreview = sectionNavInPreview,
            sectionsAreaHeightDp = mainAreaHeight,
            editWithAiInOverflow = gaugeEditorEditWithAiOverflowFor(widthDp, fontScale),
        )
    }

    // Stacked: controls are always full-width below the preview box so the
    // wrapped 48 dp rows get the most room; the pane height reserves the
    // measured rows plus a minimum preview box, clamped to the window.
    val controlsWidth = (widthDp - previewChromeH).coerceAtLeast(0f)
    val rows = rowsFor(controlsWidth)
    val controlsHeight = gaugeEditorControlsHeightDp(rows, fontScaleSafe)
    val availableAfterSections = heightDp -
        GAUGE_EDITOR_TOP_BAR_HEIGHT_DP -
        navRow -
        GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP
    val adaptivePreviewHeight = if (compactPreview) {
        availableAfterSections.coerceIn(
            GAUGE_EDITOR_COMPACT_PREVIEW_MIN_DP + fontBoost,
            GAUGE_EDITOR_COMPACT_PREVIEW_MAX_DP + fontBoost,
        )
    } else {
        val desired = (heightDp * 0.32f).coerceIn(
            GAUGE_EDITOR_NORMAL_PREVIEW_MIN_DP,
            GAUGE_EDITOR_NORMAL_PREVIEW_MAX_DP,
        )
        desired.coerceAtMost(
            availableAfterSections.coerceAtLeast(GAUGE_EDITOR_NORMAL_PREVIEW_MIN_DP),
        )
    }
    val minimumForControls =
        previewChromeV + contentSpacer + controlsHeight + GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP
    val paneAvailable = (heightDp - GAUGE_EDITOR_TOP_BAR_HEIGHT_DP - navRow).coerceAtLeast(0f)
    val previewHeight = maxOf(adaptivePreviewHeight, minimumForControls)
        .coerceAtMost(paneAvailable)
    val controlsFit = previewChromeV + contentSpacer + controlsHeight <= previewHeight + 0.01f
    val previewBoxHeight =
        (previewHeight - previewChromeV - contentSpacer - controlsHeight).coerceAtLeast(0f)
    val sectionsArea =
        (heightDp - GAUGE_EDITOR_TOP_BAR_HEIGHT_DP - previewHeight - navRow).coerceAtLeast(0f)
    return GaugeEditorResponsiveLayout(
        arrangement = GaugeEditorArrangement.Stacked,
        compactPreview = compactPreview,
        compactChrome = compactChrome,
        previewWeight = baseSplitWeight,
        previewHeightDp = previewHeight,
        previewControlsWidthDp = controlsWidth,
        previewControlsHeightDp = controlsHeight,
        previewControlsRows = rows,
        previewControlsFit = controlsFit,
        previewBoxHeightDp = previewBoxHeight,
        sectionNavInPreview = sectionNavInPreview,
        sectionsAreaHeightDp = sectionsArea,
        editWithAiInOverflow = gaugeEditorEditWithAiOverflowFor(widthDp, fontScale),
    )
}
