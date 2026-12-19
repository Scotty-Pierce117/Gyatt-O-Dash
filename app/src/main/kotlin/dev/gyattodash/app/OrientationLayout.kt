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
        composerMaxLines = if (compact) 2 else 6,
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
