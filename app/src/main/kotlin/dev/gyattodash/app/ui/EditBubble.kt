package dev.gyattodash.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.gyattodash.decoder.OrientationLayouts
import kotlin.math.roundToInt

/**
 * Where the edit bubble rests, as a fraction of the room its centre may use
 * (issue #63).
 *
 * `x = 0` is the left edge and `x = 1` the right one; `y = 0` the top and
 * `y = 1` the bottom, each measured between the handle's own margins. A
 * fraction rather than a pixel pair is what lets a recreation — or a rotation
 * — bring the bubble back to the same place, which is why this is the shape
 * the session saves.
 */
internal data class BubbleSpot(val x: Float, val y: Float) {
    companion object {
        /**
         * The right edge, low on the rail (86% down): clear of the top-centre
         * readout chip and of the right-edge mid-height corner-handle targets
         * a right-aligned selection puts there, while still on the edge magnet
         * rail within reach of the thumb.
         */
        val DEFAULT = BubbleSpot(1f, 0.86f)

        /** The session's saved form: two fractions, nothing else. */
        val Saver = listSaver<BubbleSpot, Float>(
            save = { listOf(it.x, it.y) },
            restore = { BubbleSpot(it[0], it[1]) },
        )
    }
}

/**
 * The per-edge centre insets of the Edit bubble's travel rails. Each edge
 * carries the handle's radius plus its visual margin, and a side display
 * cutout adds its safe inset on top so the handle never rests under it
 * (issue #116 F3).
 */
internal data class BubbleInsets(
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
) {
    companion object {
        fun symmetric(inset: Float) = BubbleInsets(inset, inset, inset, inset)
    }
}

/** One edge's centre inset: the handle radius, its margin, and the safe inset beyond them. */
internal fun bubbleEdgeInset(radiusPx: Float, marginPx: Float, safePx: Float): Float =
    radiusPx + marginPx + safePx.coerceAtLeast(0f)

/**
 * The rail a bubble centre may travel along one axis: [startInset] from the
 * start edge and [endInset] from the end edge, and the middle when the surface
 * is too small for both margins.
 */
private fun rail(
    size: Float,
    startInset: Float,
    endInset: Float,
): ClosedFloatingPointRange<Float> {
    val half = size / 2f
    val start = startInset.coerceIn(0f, half)
    val end = (size - endInset).coerceAtLeast(half)
    return start..end
}

private fun xRail(width: Float, insets: BubbleInsets): ClosedFloatingPointRange<Float> =
    rail(width.coerceAtLeast(1f), insets.left, insets.right)

private fun yRail(height: Float, insets: BubbleInsets): ClosedFloatingPointRange<Float> =
    rail(height.coerceAtLeast(1f), insets.top, insets.bottom)

/**
 * The edge magnet's one decision (issue #63): a release anywhere becomes a
 * resting spot on the nearest screen edge.
 *
 * Distance is measured from the handle's centre to each edge, so the answer is
 * independent of the handle's size; [insets] is how far that centre stays from
 * the edge it lands on. Ties go left, then right, then top, then bottom, so a
 * release in the exact middle is deterministic instead of device-dependent.
 */
internal fun magnetTarget(
    centre: Offset,
    width: Float,
    height: Float,
    insets: BubbleInsets,
): Offset {
    val w = width.coerceAtLeast(1f)
    val h = height.coerceAtLeast(1f)
    val xRail = xRail(w, insets)
    val yRail = yRail(h, insets)
    val nearest = when {
        centre.x <= w - centre.x && centre.x <= centre.y && centre.x <= h - centre.y -> Edge.Left
        w - centre.x <= centre.y && w - centre.x <= h - centre.y -> Edge.Right
        centre.y <= h - centre.y -> Edge.Top
        else -> Edge.Bottom
    }
    return when (nearest) {
        Edge.Left -> Offset(xRail.start, centre.y.coerceIn(yRail))
        Edge.Right -> Offset(xRail.endInclusive, centre.y.coerceIn(yRail))
        Edge.Top -> Offset(centre.x.coerceIn(xRail), yRail.start)
        Edge.Bottom -> Offset(centre.x.coerceIn(xRail), yRail.endInclusive)
    }
}

internal fun magnetTarget(centre: Offset, width: Float, height: Float, inset: Float): Offset =
    magnetTarget(centre, width, height, BubbleInsets.symmetric(inset))

private enum class Edge { Left, Right, Top, Bottom }

/**
 * A bubble centre as the fraction of its rail that [BubbleSpot] stores; the
 * inverse of [bubbleCentre], so a position survives a recreation unchanged.
 */
internal fun spotOf(
    centre: Offset,
    width: Float,
    height: Float,
    insets: BubbleInsets,
): BubbleSpot {
    val xRail = xRail(width, insets)
    val yRail = yRail(height, insets)
    fun fraction(value: Float, rail: ClosedFloatingPointRange<Float>): Float {
        val span = rail.endInclusive - rail.start
        if (span <= 0f) return 0.5f
        return ((value - rail.start) / span).coerceIn(0f, 1f)
    }
    return BubbleSpot(fraction(centre.x, xRail), fraction(centre.y, yRail))
}

internal fun spotOf(centre: Offset, width: Float, height: Float, inset: Float): BubbleSpot =
    spotOf(centre, width, height, BubbleInsets.symmetric(inset))

/** The pixel centre a saved [spot] names on a surface of this size. */
internal fun bubbleCentre(
    spot: BubbleSpot,
    width: Float,
    height: Float,
    insets: BubbleInsets,
): Offset {
    val xRail = xRail(width, insets)
    val yRail = yRail(height, insets)
    fun on(rail: ClosedFloatingPointRange<Float>, fraction: Float): Float =
        rail.start + (rail.endInclusive - rail.start) * fraction.coerceIn(0f, 1f)
    return Offset(on(xRail, spot.x), on(yRail, spot.y))
}

internal fun bubbleCentre(spot: BubbleSpot, width: Float, height: Float, inset: Float): Offset =
    bubbleCentre(spot, width, height, BubbleInsets.symmetric(inset))

/** A drag or a magnet target kept on the surface instead of off it. */
internal fun clampBubbleCentre(
    centre: Offset,
    width: Float,
    height: Float,
    insets: BubbleInsets,
): Offset = Offset(
    centre.x.coerceIn(xRail(width, insets)),
    centre.y.coerceIn(yRail(height, insets)),
)

/** A range's clamped value, tolerant of a panel larger than the screen. */
private fun clampTo(value: Float, start: Float, end: Float): Float =
    if (end <= start) start else value.coerceIn(start, end)

/** The handle's diameter; a thumb target, not a toolbar. */
private val BUBBLE_SIZE = 56.dp

/** The visual gap between the handle at rest and the screen edge. */
private val BUBBLE_EDGE_MARGIN = 8.dp

/** The air between the handle and the panel it opens. */
private val BUBBLE_GAP = 10.dp

/** Preferred panel width (~240 dp); narrow phones shrink it to the room beside the handle. */
private val BUBBLE_PANEL_WIDTH = BUBBLE_PANEL_PREFERRED_WIDTH_DP.dp

/** Nominal panel width floor before the available-room clamp shrinks it on a tiny surface. */
private val BUBBLE_PANEL_MIN_WIDTH = BUBBLE_PANEL_MIN_WIDTH_DP.dp

/** The panel's height before it has ever been measured; used for one hidden frame. */
private val BUBBLE_PANEL_ESTIMATE = 260.dp

/** How long the release takes to glide to the nearest edge. */
private const val BUBBLE_GLIDE_MS = 180

/** The layout target normalized to portrait or landscape. */
private fun orientationTargetOf(value: String): String =
    OrientationLayouts.normalizeOrientation(value) ?: OrientationLayouts.LANDSCAPE

/**
 * The Edit bubble (issue #63): a floating handle that carries every edit
 * control, and the compact panel a tap opens beside it.
 *
 * Collapsed it is one circular button; a drag anywhere on it moves it, and on
 * release it glides to the nearest screen edge ([magnetTarget]) and reports
 * where it landed as a [BubbleSpot] the session saves. Expanded it shows the
 * panel with a pinned header above a scrolling body: one 48 dp row (title,
 * plus Back on subpages, and Undo/Redo on every page) where width fits, or a
 * stacked fallback on very narrow split-screen panes so Back/Undo/Redo keep
 * their 48 dp targets. The Root page carries the global controls (layout
 * target, Done, Save, Grid, frame Align, Background, Reset to baseline, Add
 * gauge and the contextual Paste row for a non-empty placement clipboard)
 * plus a selection-page entry when something is selected, with the baseline
 * "Editing <name>" title (or "Edit layout" without an anchor), while the
 * selection-driven pages host Gauge actions, the multi Selection, Transform
 * and Paste special. Switching pages resets the body scroll to the top. The
 * panel is anchored beside the handle, flipping to whichever side has room.
 *
 * The layer is additive: only the handle and the open panel take pointer input,
 * so a touch anywhere else still reaches the gauges beneath. Gauge taps, holds
 * and presses never expand or collapse the panel (Spec #140); the handle is
 * the explicit expand/collapse control. Its tap/Back collapse the panel from
 * any page, and drag still collapses it as before.
 */
@Composable
internal fun EditBubble(
    modifier: Modifier,
    spot: BubbleSpot,
    onSpot: (BubbleSpot) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    ui: EditBubbleUi,
    actions: EditBubbleActions,
    /** Side display-cutout / hidden-bar safe insets the handle and panel must clear (issue #116 F3). */
    safeInsetLeft: Dp = 0.dp,
    safeInsetRight: Dp = 0.dp,
) {
    val density = LocalDensity.current
    val handlePx = with(density) { BUBBLE_SIZE.toPx() }
    val radiusPx = handlePx / 2f
    val marginPx = with(density) { BUBBLE_EDGE_MARGIN.toPx() }
    val safeLeftPx = with(density) { safeInsetLeft.toPx() }
    val safeRightPx = with(density) { safeInsetRight.toPx() }
    val insets = BubbleInsets(
        left = bubbleEdgeInset(radiusPx, marginPx, safeLeftPx),
        right = bubbleEdgeInset(radiusPx, marginPx, safeRightPx),
        top = radiusPx + marginPx,
        bottom = radiusPx + marginPx,
    )
    val gapPx = with(density) { BUBBLE_GAP.toPx() }
    val imeBottomPx = WindowInsets.ime.getBottom(density).toFloat()
    val safeTopPx = WindowInsets.safeDrawing.getTop(density).toFloat()
    val safeBottomPx = WindowInsets.safeDrawing.getBottom(density).toFloat()
    val latestSpot = rememberUpdatedState(spot)

    var size by remember { mutableStateOf(IntSize.Zero) }
    var panelSize by remember { mutableStateOf(IntSize.Zero) }
    // The live centre in pixels: dragged directly, glided by [magnetTo].
    var centre by remember { mutableStateOf(Offset.Zero) }
    var magnetTo by remember { mutableStateOf<Offset?>(null) }
    // The handle appears with its saved spot, not for the frame before the
    // surface has measured itself.
    var placed by remember { mutableStateOf(false) }
    // Section expansion lives above the open panel (not inside it) and is
    // keyed by the edit-layout target: it survives panel collapse/reopen, page
    // changes and same-target recompositions, and resets when the target
    // switches (explicit Portrait | Landscape or sensor rotation opens a fresh
    // per-orientation edit session), when leaving/re-entering edit mode, for a
    // recovery draft or process death, and on any Activity-recreating config
    // change such as font scale (plain remember, not rememberSaveable, by
    // design since it is never saved).
    val sectionTarget = orientationTargetOf(ui.layoutTarget)
    var sectionSession by remember(sectionTarget) {
        mutableStateOf(BubbleSectionSession(target = sectionTarget))
    }
    val sectionState = sectionSession.stateFor(sectionTarget)

    // A recreation, a rotation, or the first layout re-reads the saved spot;
    // the size and the cutout insets are what change how a fraction maps to
    // pixels.
    LaunchedEffect(size, insets) {
        if (size.width <= 0 || size.height <= 0) return@LaunchedEffect
        centre = bubbleCentre(
            latestSpot.value,
            size.width.toFloat(),
            size.height.toFloat(),
            insets,
        )
        placed = true
    }

    // The edge magnet on release: one short glide, then the spot is the
    // session's to remember.
    LaunchedEffect(magnetTo) {
        val target = magnetTo ?: return@LaunchedEffect
        if (size.width <= 0 || size.height <= 0) {
            magnetTo = null
            return@LaunchedEffect
        }
        val from = centre
        animate(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = tween(BUBBLE_GLIDE_MS),
        ) { fraction, _ ->
            centre = Offset(
                from.x + (target.x - from.x) * fraction,
                from.y + (target.y - from.y) * fraction,
            )
        }
        centre = target
        magnetTo = null
        onSpot(spotOf(target, size.width.toFloat(), size.height.toFloat(), insets))
    }

    val colour = MaterialTheme.colorScheme

    Box(modifier = modifier.onSizeChanged { size = it }) {
        if (placed && size.width > 0 && size.height > 0) {
            val width = size.width.toFloat()
            val height = size.height.toFloat()

            val measured = panelSize.width > 0 && panelSize.height > 0
            val panelLeft = marginPx + safeLeftPx.coerceAtLeast(0f)
            val panelRight = marginPx + safeRightPx.coerceAtLeast(0f)
            // Never inflate the available width past the room actually left on
            // a narrow/split-screen window (E-11): the panel shrinks and its
            // single-column content scrolls instead of clipping off-edge.
            val availableForPanel = (
                width - panelLeft - panelRight - 2f * radiusPx - gapPx
                ).coerceAtLeast(1f)
            // Recompute from the live room every frame rather than reusing the
            // first measured width, so a panel that first measured narrow in
            // split-screen returns to the 240 dp preferred width when the
            // window widens. Only the height waits for its first measurement.
            val availableDp = with(density) { availableForPanel.toDp() }.value
            val panelWidthDp = editBubblePanelWidthDp(
                availableDp = availableDp,
                preferredDp = BUBBLE_PANEL_WIDTH.value,
                minDp = BUBBLE_PANEL_MIN_WIDTH.value,
            )
            val panelWidth = with(density) { panelWidthDp.dp.toPx() }
            val panelBounds = editBubblePanelBoundsPx(
                windowHeightPx = height,
                marginPx = marginPx,
                topInsetPx = safeTopPx,
                bottomInsetPx = safeBottomPx,
                imePx = imeBottomPx,
            )
            val panelMaxHeight = panelBounds.maxHeightPx
            val panelHeight = if (measured) {
                minOf(panelSize.height.toFloat(), panelMaxHeight)
            } else {
                minOf(
                    with(density) { BUBBLE_PANEL_ESTIMATE.toPx() },
                    panelMaxHeight,
                )
            }
            // The panel opens toward the middle of the screen: on the
            // right half it sits to the handle's left, and the other way
            // round on the left half.
            val opensLeft = centre.x > width / 2f
            val rawX = if (opensLeft) {
                centre.x - radiusPx - gapPx - panelWidth
            } else {
                centre.x + radiusPx + gapPx
            }
            val rawY = centre.y - panelHeight / 2f
            val panelX = clampTo(rawX, panelLeft, width - panelWidth - panelRight)
            val panelY = editBubblePanelTopPx(rawY, panelHeight, panelBounds)
            val panelOrigin = TransformOrigin(if (opensLeft) 1f else 0f, 0.5f)
            val handleContainer by animateColorAsState(
                targetValue = if (expanded) colour.secondaryContainer else colour.primary,
                animationSpec = tween(durationMillis = 180),
                label = "editBubbleHandleContainer",
            )
            val handleContent by animateColorAsState(
                targetValue = if (expanded) {
                    colour.onSecondaryContainer
                } else {
                    colour.onPrimary
                },
                animationSpec = tween(durationMillis = 180),
                label = "editBubbleHandleContent",
            )

            AnimatedVisibility(
                visible = expanded,
                modifier = Modifier.offset {
                    IntOffset(panelX.roundToInt(), panelY.roundToInt())
                },
                enter = fadeIn(
                    tween(durationMillis = 160, easing = FastOutLinearInEasing),
                ) + scaleIn(
                    initialScale = 0.92f,
                    animationSpec = tween(
                        durationMillis = 200,
                        easing = FastOutSlowInEasing,
                    ),
                    transformOrigin = panelOrigin,
                ),
                exit = fadeOut(
                    tween(durationMillis = 120, easing = FastOutLinearInEasing),
                ) + scaleOut(
                    targetScale = 0.92f,
                    animationSpec = tween(
                        durationMillis = 150,
                        easing = FastOutLinearInEasing,
                    ),
                    transformOrigin = panelOrigin,
                ),
            ) {
                EditBubblePanel(
                    modifier = Modifier
                        // The first frame has only an estimate; it stays
                        // invisible until the panel has measured itself.
                        .graphicsLayer { alpha = if (measured) 1f else 0f }
                        .onSizeChanged { panelSize = it },
                    panelWidth = with(density) { panelWidth.toDp() },
                    maxPanelHeight = with(density) { panelMaxHeight.toDp() },
                    ui = ui,
                    actions = actions,
                    sectionState = sectionState,
                    onToggleSection = { page, section ->
                        sectionSession = sectionSession.toggled(sectionTarget, page, section)
                    },
                )
            }

            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (centre.x - radiusPx).roundToInt(),
                            (centre.y - radiusPx).roundToInt(),
                        )
                    }
                    .size(BUBBLE_SIZE)
                    .clip(CircleShape)
                    // Clickable first: it is the outer detector, so the drag
                    // inside it consumes a moving finger before clickable can
                    // read the lift as a tap. A slop-sized wobble is still a
                    // tap, which is what expands the panel.
                    .clickable { onExpandedChange(!expanded) }
                    .pointerInput(insets) {
                        detectDragGestures(
                            onDragStart = {
                                // A moving panel would be a second thing under
                                // the finger; the drag closes it.
                                magnetTo = null
                                onExpandedChange(false)
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                centre = clampBubbleCentre(
                                    centre + amount,
                                    size.width.toFloat(),
                                    size.height.toFloat(),
                                    insets,
                                )
                            },
                            onDragEnd = {
                                magnetTo = magnetTarget(
                                    centre,
                                    size.width.toFloat(),
                                    size.height.toFloat(),
                                    insets,
                                )
                            },
                            onDragCancel = {
                                magnetTo = magnetTarget(
                                    centre,
                                    size.width.toFloat(),
                                    size.height.toFloat(),
                                    insets,
                                )
                            },
                        )
                    }
                    .semantics {
                        contentDescription = if (expanded) "Collapse edit controls" else "Edit controls"
                    },
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = CircleShape,
                    color = handleContainer,
                    contentColor = handleContent,
                    shadowElevation = 6.dp,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (expanded) Icons.Filled.Close else Icons.Filled.Edit,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The panel the bubble opens (issue #63, Spec #150): a pinned header above a
 * scrolling body. The header is one 48 dp row (title, Back on subpages,
 * Undo/Redo on every page) where the panel width fits, and a stacked fallback
 * on very narrow split-screen panes so Back/Undo/Redo keep their 48 dp
 * targets. The Root page carries the global controls
 * (selection-page entry when something is selected, Portrait/Landscape
 * target, Done, Save, Grid, the single frame Align, Background, Reset to
 * baseline, Add gauge and the contextual Paste row); the selection pages
 * (Gauge actions, Selection, Transform, Paste special) are drawn by their own
 * composables in EditBubblePages.kt. The session note is the first caption in
 * the body, and the body scroll state is recreated per page so a switch starts
 * at the top without a flash of the old offset.
 */
@Composable
private fun EditBubblePanel(
    modifier: Modifier,
    panelWidth: Dp,
    maxPanelHeight: Dp,
    ui: EditBubbleUi,
    actions: EditBubbleActions,
    sectionState: BubbleSectionState,
    onToggleSection: (EditBubblePage, BubbleSectionId) -> Unit,
) {
    val twoColumn = bubbleActionColumns(
        contentWidthDp = editBubblePanelContentWidthDp(panelWidth.value),
        fontScale = LocalDensity.current.fontScale,
    ) >= 2
    val header = editBubbleHeaderModel(ui)
    val headerLayout = editBubbleHeaderLayout(panelWidth.value, header.showsBack)
    val actionsPerRow = editBubbleHeaderActionsPerRow(panelWidth.value)
    val scrollState = remember(ui.page) { ScrollState(0) }
    Surface(
        modifier = modifier
            .width(panelWidth)
            .heightIn(max = maxPanelHeight),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        CompositionLocalProvider(LocalBubbleTwoColumn provides twoColumn) {
            Column(modifier = Modifier.fillMaxWidth()) {
                BubblePanelHeader(header, headerLayout, actionsPerRow, actions)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(scrollState)
                        .padding(BUBBLE_PANEL_PADDING_DP.dp),
                    verticalArrangement = Arrangement.spacedBy(BUBBLE_PANEL_GAP_DP.dp),
                ) {
                    ui.note?.let { message -> BubbleCaption(message) }
                    when (ui.page) {
                        EditBubblePage.Root -> RootBubblePage(ui, actions)
                        EditBubblePage.GaugeActions -> GaugeActionsBubblePage(
                            ui = ui,
                            actions = actions,
                            sectionState = sectionState,
                            onToggleSection = onToggleSection,
                        )
                        EditBubblePage.Selection -> SelectionBubblePage(
                            ui = ui,
                            actions = actions,
                            sectionState = sectionState,
                            onToggleSection = onToggleSection,
                        )
                        EditBubblePage.Transform -> TransformBubblePage(ui, actions)
                        EditBubblePage.PasteSpecial -> PasteSpecialBubblePage(ui, actions)
                    }
                }
            }
        }
    }
}

/**
 * The pinned Edit bubble header: Root shows its single-line title plus
 * icon-only Undo/Redo; subpages add the 48 dp Back button. Undo and Redo stay
 * visible on every page with their enabled states read from the header model.
 * One 48 dp row is used when the panel width fits Back/title/Undo/Redo; on
 * very narrow split-screen panes a stacked pinned fallback puts Back + title
 * on the first row and a wrapping FlowRow of 48 dp Undo/Redo actions below,
 * capped by [editBubbleHeaderActionsPerRow], so no button is ever squeezed or
 * clipped.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BubblePanelHeader(
    header: EditBubbleHeaderModel,
    layout: BubbleHeaderLayout,
    actionsPerRow: Int,
    actions: EditBubbleActions,
) {
    when (layout) {
        BubbleHeaderLayout.SingleRow -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = BUBBLE_TOUCH_TARGET_DP.dp)
                .padding(horizontal = BUBBLE_PANEL_PADDING_DP.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (header.showsBack) BubbleHeaderBackButton(actions)
            BubbleHeaderTitle(
                title = header.title,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
            )
            if (header.showsUndo) BubbleHeaderUndoButton(header, actions)
            if (header.showsRedo) BubbleHeaderRedoButton(header, actions)
        }

        BubbleHeaderLayout.Stacked -> Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = BUBBLE_PANEL_PADDING_DP.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = BUBBLE_TOUCH_TARGET_DP.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (header.showsBack) BubbleHeaderBackButton(actions)
                BubbleHeaderTitle(
                    title = header.title,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                maxItemsInEachRow = actionsPerRow,
            ) {
                if (header.showsUndo) BubbleHeaderUndoButton(header, actions)
                if (header.showsRedo) BubbleHeaderRedoButton(header, actions)
            }
        }
    }
}

@Composable
private fun BubbleHeaderTitle(title: String, modifier: Modifier) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
private fun BubbleHeaderBackButton(actions: EditBubbleActions) {
    BubbleHeaderIconButton(onClick = actions.onBack) {
        Icon(
            Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = "Back",
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun BubbleHeaderUndoButton(header: EditBubbleHeaderModel, actions: EditBubbleActions) {
    BubbleHeaderIconButton(onClick = actions.onUndo, enabled = header.canUndo) {
        Icon(
            painterResource(R.drawable.ic_undo),
            contentDescription = "Undo",
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun BubbleHeaderRedoButton(header: EditBubbleHeaderModel, actions: EditBubbleActions) {
    BubbleHeaderIconButton(onClick = actions.onRedo, enabled = header.canRedo) {
        Icon(
            painterResource(R.drawable.ic_redo),
            contentDescription = "Redo",
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun BubbleHeaderIconButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        // requiredSize keeps each header action exactly 48 dp in both layouts,
        // even inside a wrapping FlowRow on a narrow split-screen pane.
        modifier = Modifier.requiredSize(BUBBLE_TOUCH_TARGET_DP.dp),
    ) {
        icon()
    }
}

/**
 * Whether paired bubble actions sit side by side (roomy panel, normal font) or
 * stack full-width (narrow panel / large font), so essential labels wrap
 * instead of truncating (E-02).
 */
internal val LocalBubbleTwoColumn = compositionLocalOf { true }

/** A pair of bubble actions that stacks into one full-width column when the panel is compact. */
@Composable
internal fun BubbleActionPair(
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    if (LocalBubbleTwoColumn.current) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(BUBBLE_ACTION_GAP_DP.dp),
        ) {
            first(Modifier.weight(1f))
            second(Modifier.weight(1f))
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(BUBBLE_ACTION_GAP_DP.dp),
        ) {
            first(Modifier.fillMaxWidth())
            second(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun RootBubblePage(ui: EditBubbleUi, actions: EditBubbleActions) {
    // The 9-point popover is a detail of the panel: it closes on any command,
    // and a selection that goes away takes it with the commands it offered.
    var alignOpen by remember { mutableStateOf(false) }
    LaunchedEffect(ui.canAlign) {
        if (!ui.canAlign) alignOpen = false
    }
    val pick: (AlignCommand) -> Unit = { command ->
        actions.onAlign(command)
        alignOpen = false
    }

    // Selection-page entry (Spec #150): directly below the header/title and
    // session note, above the layout target. Hidden with nothing selected.
    // The note itself is drawn once at the top of the scrolling body.
    when (val selectionEntry = rootSelectionEntry(ui.selectionCount)) {
        RootSelectionEntry.Hidden -> Unit
        is RootSelectionEntry.Visible -> {
            BubbleAction(
                label = selectionEntry.label,
                onClick = { actions.onOpenSelectionPage(selectionEntry.targetPage) },
                tone = BubbleTone.Tonal,
                modifier = Modifier.fillMaxWidth(),
            ) {
                BubbleIcon(
                    painterResource(
                        if (selectionEntry.targetPage == EditBubblePage.GaugeActions) {
                            R.drawable.ic_tune
                        } else {
                            R.drawable.ic_list
                        },
                    ),
                )
            }
        }
    }

    // Layout target (Spec #112): which orientation layout is edited.
    // Tapping the other target turns the window to that orientation. The
    // active target swaps its icon to a check mark so the state is not carried
    // by colour fill alone (E-14).
    val target = orientationTargetOf(ui.layoutTarget)
    BubbleActionPair(
        first = { modifier ->
            BubbleAction(
                label = "Portrait",
                active = target == "portrait",
                onClick = { if (target != "portrait") actions.onLayoutTarget("portrait") },
                modifier = modifier,
            ) {
                if (target == "portrait") {
                    BubbleIcon(Icons.Filled.Check)
                } else {
                    BubbleIcon(painterResource(R.drawable.ic_rotate_screen))
                }
            }
        },
        second = { modifier ->
            BubbleAction(
                label = "Landscape",
                active = target == "landscape",
                onClick = { if (target != "landscape") actions.onLayoutTarget("landscape") },
                modifier = modifier,
            ) {
                if (target == "landscape") {
                    BubbleIcon(Icons.Filled.Check)
                } else {
                    BubbleIcon(painterResource(R.drawable.ic_rotate_screen))
                }
            }
        },
    )

    // Primary edit actions: finish or commit the session.
    BubbleActionPair(
        first = { modifier ->
            BubbleAction(
                label = "Done",
                onClick = actions.onDone,
                tone = BubbleTone.Primary,
                modifier = modifier,
            ) { BubbleIcon(Icons.Filled.Check) }
        },
        second = { modifier ->
            BubbleAction(
                label = if (ui.savedFlash) "Saved" else "Save",
                enabled = ui.dirty && !ui.savedFlash,
                onClick = actions.onSave,
                tone = BubbleTone.Tonal,
                modifier = modifier,
            ) { BubbleIcon(painterResource(R.drawable.ic_save)) }
        },
    )

    // View and placement tools.
    BubbleActionPair(
        first = { modifier ->
            BubbleAction(
                label = "Grid",
                active = ui.gridOn,
                onClick = actions.onToggleGrid,
                modifier = modifier,
            ) { BubbleIcon(painterResource(R.drawable.ic_grid)) }
        },
        second = { modifier ->
            Box(modifier = modifier) {
                BubbleAction(
                    label = "Align",
                    enabled = ui.canAlign,
                    active = alignOpen,
                    onClick = { alignOpen = true },
                    modifier = Modifier.fillMaxWidth(),
                ) { BubbleIcon(painterResource(R.drawable.ic_align)) }
                DropdownMenu(
                    expanded = alignOpen && ui.canAlign,
                    onDismissRequest = { alignOpen = false },
                ) {
                    AlignCommand.entries.filter { it.horizontal }
                        .forEach { command ->
                            BubbleAlignItem(command, pick)
                        }
                    HorizontalDivider()
                    AlignCommand.entries.filterNot { it.horizontal }
                        .forEach { command ->
                            BubbleAlignItem(command, pick)
                        }
                }
            }
        },
    )
    rootAlignHint(ui)?.let { BubbleCaption(it) }

    BubbleActionPair(
        first = { modifier ->
            BubbleAction(
                label = "Background",
                onClick = actions.onBackground,
                modifier = modifier,
            ) { BubbleIcon(painterResource(R.drawable.ic_background)) }
        },
        second = { modifier ->
            BubbleAction(
                label = "Reset to baseline",
                enabled = ui.canReset,
                onClick = actions.onResetAll,
                modifier = modifier,
            ) { BubbleIcon(painterResource(R.drawable.ic_reset)) }
        },
    )
    rootResetHint(ui)?.let { BubbleCaption(it) }

    // Adding is the one command that grows the dash rather than
    // changing it, so it gets its own full-width row (issue #65).
    BubbleAction(
        label = "Add gauge",
        onClick = actions.onAddGauge,
        tone = BubbleTone.Tonal,
        modifier = Modifier.fillMaxWidth(),
    ) { BubbleIcon(Icons.Filled.Add) }

    // Pasting a copied selection works on an empty page too: the root row uses
    // the current host page when no gauge is selected.
    if (ui.placementClipboardCount > 0) {
        BubbleAction(
            label = pasteRowLabel(ui.placementClipboardCount),
            onClick = actions.onPaste,
            tone = BubbleTone.Tonal,
            modifier = Modifier.fillMaxWidth(),
        ) { BubbleIcon(painterResource(R.drawable.ic_content_copy)) }
    }
}

@Composable
private fun BubbleAlignItem(command: AlignCommand, pick: (AlignCommand) -> Unit) {
    DropdownMenuItem(
        text = { Text(command.label) },
        onClick = { pick(command) },
        modifier = Modifier.heightIn(min = 48.dp),
    )
}

/** One 16dp Material icon inside a [BubbleAction]. */
@Composable
internal fun BubbleIcon(imageVector: androidx.compose.ui.graphics.vector.ImageVector) {
    Icon(
        imageVector,
        contentDescription = null,
        modifier = Modifier.size(16.dp).clearAndSetSemantics {},
    )
}

/** One 16dp curated drawable inside a [BubbleAction]. */
@Composable
internal fun BubbleIcon(painter: androidx.compose.ui.graphics.painter.Painter) {
    Icon(
        painter,
        contentDescription = null,
        modifier = Modifier.size(16.dp).clearAndSetSemantics {},
    )
}

internal enum class BubbleTone { Neutral, Primary, Tonal, Destructive }

/**
 * One labelled icon in the panel: an icon beside the word it stands for so a
 * narrow phone gets readable labels instead of four cramped columns. At least
 * 48 dp in both dimensions keeps it a thumb target; the label wraps rather
 * than truncating and is the accessibility name.
 */
@Composable
internal fun BubbleAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
    tone: BubbleTone = BubbleTone.Neutral,
    icon: @Composable () -> Unit,
) {
    val colours = MaterialTheme.colorScheme
    val targetContainer = when {
        !enabled -> Color.Transparent
        active -> colours.secondaryContainer
        tone == BubbleTone.Primary -> colours.primary
        tone == BubbleTone.Tonal -> colours.secondaryContainer
        tone == BubbleTone.Destructive -> colours.errorContainer
        else -> colours.surfaceContainerHighest.copy(alpha = 0.55f)
    }
    val targetContent = when {
        !enabled -> colours.onSurface.copy(alpha = 0.38f)
        active -> colours.onSecondaryContainer
        tone == BubbleTone.Primary -> colours.onPrimary
        tone == BubbleTone.Tonal -> colours.onSecondaryContainer
        tone == BubbleTone.Destructive -> colours.onErrorContainer
        else -> colours.onSurface
    }
    val containerColor by animateColorAsState(
        targetValue = targetContainer,
        animationSpec = tween(durationMillis = 180),
        label = "bubbleActionContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = targetContent,
        animationSpec = tween(durationMillis = 180),
        label = "bubbleActionContent",
    )
    Surface(
        onClick = onClick,
        modifier = modifier
            .sizeIn(
                minWidth = BUBBLE_TOUCH_TARGET_DP.dp,
                minHeight = BUBBLE_TOUCH_TARGET_DP.dp,
            )
            .semantics { selected = active },
        enabled = enabled,
        shape = MaterialTheme.shapes.large,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = BUBBLE_ACTION_HORIZONTAL_PADDING_DP.dp,
                    vertical = BUBBLE_ACTION_VERTICAL_PADDING_DP.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The icon is decoration; the label beside it names the action.
            icon()
            Spacer(Modifier.width(4.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
