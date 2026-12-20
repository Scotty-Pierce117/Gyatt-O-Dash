package dev.gyattodash.app

/**
 * Pure portrait/landscape layout decisions across the non-dashboard surfaces
 * (issue #115). The Compose wiring reads the current window size and keyboard
 * visibility and consults these functions so the arrangement rules are pinned
 * off-device by JVM tests.
 */

/** The palette window's arrangement: the 40/60 split in landscape, preview above catalogue in portrait. */
internal enum class PaletteArrangement {
    /** Catalogue left, preview pane right (landscape). */
    Split,

    /** Preview pane above the scrolling catalogue (portrait). */
    Stacked,
}

internal fun paletteArrangementFor(widthDp: Float, heightDp: Float): PaletteArrangement =
    if (widthDp > heightDp) PaletteArrangement.Split else PaletteArrangement.Stacked

/**
 * Whether a screen with its own chrome (preview window, paste editor) switches
 * to the landscape two-pane arrangement: a real landscape window with enough
 * width for two readable panes. Portrait and narrow split-screen windows keep
 * the stacked column.
 */
internal fun landscapeTwoPaneFor(widthDp: Float, heightDp: Float): Boolean =
    widthDp > heightDp && widthDp >= MIN_LANDSCAPE_TWO_PANE_WIDTH_DP

internal const val MIN_LANDSCAPE_TWO_PANE_WIDTH_DP = 560f

/** Below this measured height a surface needs its compact header/composer/controls. */
internal const val COMPACT_SURFACE_HEIGHT_DP = 320f

/**
 * Whether a surface measured at [widthDp] × [heightDp] should use its compact
 * layout: either the measured space is already short (a sheet shrunk by the
 * keyboard or a small landscape window), or it is a landscape window with the
 * keyboard open, where the IME leaves too little height for full chrome.
 */
internal fun compactSurfaceFor(widthDp: Float, heightDp: Float, imeVisible: Boolean): Boolean {
    if (heightDp < COMPACT_SURFACE_HEIGHT_DP) return true
    return imeVisible && widthDp > heightDp
}

/** The authoring chat's compact/keyboard layout: top bar hidden, composer capped, photo chips shrunk. */
internal data class AuthoringChatLayout(
    val compact: Boolean,
    val composerMaxLines: Int,
    val showTopBar: Boolean,
    val photoChipSizeDp: Int,
)

internal fun authoringChatLayoutFor(
    widthDp: Float,
    heightDp: Float,
    imeVisible: Boolean,
): AuthoringChatLayout {
    val compact = compactSurfaceFor(widthDp, heightDp, imeVisible)
    return AuthoringChatLayout(
        compact = compact,
        composerMaxLines = if (compact) 1 else 6,
        showTopBar = !compact,
        photoChipSizeDp = if (compact) 32 else 64,
    )
}

/**
 * Wizard progress headers are ~100 dp tall, which buries the scroll body on the
 * short viewports of landscape windows; compact them whenever the window is in
 * landscape or otherwise compact.
 */
internal fun wizardCompactHeaderFor(widthDp: Float, heightDp: Float, imeVisible: Boolean): Boolean =
    widthDp > heightDp || compactSurfaceFor(widthDp, heightDp, imeVisible)

/**
 * The Page background sheet's preview height for a sheet whose measured height
 * is [availableHeightDp]: full 150 dp when there is room, shrinking with the
 * sheet so the colour/image body keeps usable space above the keyboard, with a
 * 72 dp floor so the preview never disappears.
 */
internal fun backgroundPreviewHeightDp(availableHeightDp: Float): Float =
    (availableHeightDp * 0.3f).coerceIn(72f, 150f)

// -- Staged whole-dashboard preview (issue #115 item 2) ----------------------

internal const val STAGED_PREVIEW_COMPACT_HEIGHT_DP = 420f

/**
 * The staged whole-dashboard preview's chrome arrangement: landscape and short
 * windows use a compact single-row header and compact Accept card so the live
 * Rendered preview keeps visible room; with the keyboard open in that compact
 * arrangement the header and card status row step aside so the name field and
 * Accept / Discard stay above the keyboard without being covered.
 */
internal data class StagedPreviewLayout(
    val compact: Boolean,
    val showHeader: Boolean,
    val showCardStatusRow: Boolean,
)

internal fun stagedPreviewLayoutFor(
    widthDp: Float,
    heightDp: Float,
    imeVisible: Boolean,
    readOnly: Boolean = false,
): StagedPreviewLayout {
    val compact = widthDp > heightDp || heightDp < STAGED_PREVIEW_COMPACT_HEIGHT_DP
    // Only the editable card has a name field, so only it can summon the
    // keyboard; the read-only variant keeps its status row even if an IME is
    // somehow reported.
    val hideChromeForIme = compact && imeVisible && !readOnly
    return StagedPreviewLayout(
        compact = compact,
        showHeader = !hideChromeForIme,
        showCardStatusRow = !hideChromeForIme,
    )
}

/**
 * In a compact window the Code tab docks the Accept card below the code pane
 * in the Column flow instead of overlaying it, so the raw JSON and its toolbar
 * always stay visible above the card. The Rendered tab keeps the card over the
 * live dashboard WebView.
 */
internal fun stagedPreviewDocksCard(compact: Boolean, showsCode: Boolean): Boolean =
    compact && showsCode

// -- Dashboard overlay safe-area insets (issue #115 item 4) ------------------

/**
 * The dashboard's safe-area insets in CSS pixels (dp-equivalent window units):
 * the top gesture zone for the host and chrome, plus the left/right landscape
 * cutouts so chrome overlays clear the display cutout and hidden system bars.
 */
internal data class DashboardSafeInsets(
    val topCssPx: Float,
    val leftCssPx: Float,
    val rightCssPx: Float,
)

internal fun dashboardSafeInsetsFor(
    barsTopPx: Int,
    barsLeftPx: Int,
    barsRightPx: Int,
    cutoutTopPx: Int,
    cutoutLeftPx: Int,
    cutoutRightPx: Int,
    density: Float,
): DashboardSafeInsets {
    fun toCss(px: Int): Float =
        if (density > 0f) px.coerceAtLeast(0) / density else 0f
    return DashboardSafeInsets(
        topCssPx = toCss(maxOf(barsTopPx, cutoutTopPx)),
        leftCssPx = toCss(maxOf(barsLeftPx, cutoutLeftPx)),
        rightCssPx = toCss(maxOf(barsRightPx, cutoutRightPx)),
    )
}

// -- Edit bubble expanded panel (issue #115 item 7) --------------------------

/**
 * The tallest the expanded Edit bubble panel may measure: the window height
 * minus the bubble's top and bottom margins. The panel scrolls inside this
 * bound so a short landscape window, large font or restored-draft note can
 * never push it off the bottom of the screen.
 */
internal fun editBubblePanelMaxHeightPx(windowHeightPx: Float, marginPx: Float): Float =
    editBubblePanelBoundsPx(windowHeightPx, marginPx).maxHeightPx

/**
 * The vertical band the expanded Edit bubble panel may occupy (E-01/E-11):
 * clear of the top safe inset/status bar, and above both the bottom safe inset
 * and the soft keyboard when the IME is open. The panel scrolls inside this
 * band, so the Transform fields and Apply/Reset buttons stay reachable above
 * the keyboard in portrait and short landscape.
 */
internal data class EditBubblePanelBounds(
    val topPx: Float,
    val bottomPx: Float,
    val maxHeightPx: Float,
)

internal fun editBubblePanelBoundsPx(
    windowHeightPx: Float,
    marginPx: Float,
    topInsetPx: Float = 0f,
    bottomInsetPx: Float = 0f,
    imePx: Float = 0f,
): EditBubblePanelBounds {
    val top = marginPx + topInsetPx.coerceAtLeast(0f)
    val bottomObstruction = maxOf(bottomInsetPx.coerceAtLeast(0f), imePx.coerceAtLeast(0f))
    val bottom = (windowHeightPx - bottomObstruction - marginPx).coerceAtLeast(top)
    return EditBubblePanelBounds(
        topPx = top,
        bottomPx = bottom,
        maxHeightPx = (bottom - top).coerceAtLeast(0f),
    )
}

/** Clamps a panel's top edge inside [bounds]; a panel taller than the band pins to the top. */
internal fun editBubblePanelTopPx(
    rawTopPx: Float,
    panelHeightPx: Float,
    bounds: EditBubblePanelBounds,
): Float {
    val maxTop = (bounds.bottomPx - panelHeightPx).coerceAtLeast(bounds.topPx)
    return rawTopPx.coerceIn(bounds.topPx, maxTop)
}

// -- Responsive form/menu decisions (gauge editor + edit bubble) -------------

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
        availableWidthDp >= DENSE_FIELD_TWO_COLUMN_MIN_WIDTH_DP &&
        fontScale <= DENSE_FIELD_TWO_COLUMN_MAX_FONT_SCALE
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
        contentWidthDp >= BUBBLE_TWO_COLUMN_MIN_CONTENT_WIDTH_DP &&
        fontScale <= BUBBLE_TWO_COLUMN_MAX_FONT_SCALE
    ) {
        2
    } else {
        1
    }

/** The gauge editor's section-navigation affordance: full chip strip or compact Section menu. */
internal enum class SectionNavMode { Chips, CompactMenu }

internal fun sectionNavModeFor(compact: Boolean): SectionNavMode =
    if (compact) SectionNavMode.CompactMenu else SectionNavMode.Chips
