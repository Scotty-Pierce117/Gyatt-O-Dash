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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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

/** Preferred panel width; narrow phones shrink it to the room beside the handle. */
private val BUBBLE_PANEL_WIDTH = 300.dp

/** The panel's height before it has ever been measured; used for one hidden frame. */
private val BUBBLE_PANEL_ESTIMATE = 320.dp

/** The panel never collapses narrower than this while adapting to a tiny surface. */
private val BUBBLE_PANEL_MIN_WIDTH = 180.dp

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
 * panel — Done, Save, Undo, Redo, Grid, Align, Background, Reset to baseline
 * and Add gauge — with the "Editing <name>" hint in its header. The panel is anchored beside the handle, flipping to whichever
 * side has room.
 *
 * The layer is additive: only the handle and the open panel take pointer input,
 * so a touch anywhere else still reaches the gauges beneath. Collapsing on a
 * gauge interaction is [DashboardScreen]'s call (it watches the edit surface),
 * not this layer's, which is what keeps the bubble's own drag from collapsing
 * it mid-gesture.
 */
@Composable
internal fun EditBubble(
    modifier: Modifier,
    spot: BubbleSpot,
    onSpot: (BubbleSpot) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    gaugeName: String?,
    /** A restored draft's note, shown under the panel's header. */
    note: String?,
    canReset: Boolean,
    /** The persistent grid overlay is on (issue #61); visual only. */
    gridOn: Boolean,
    /** A gauge is selected, so there is a rect for the nine commands to place. */
    canAlign: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    dirty: Boolean,
    savedFlash: Boolean,
    /** The orientation layout being edited: `portrait` or `landscape`. */
    layoutTarget: String,
    /** A tap on the other Portrait/Landscape target switches the edit target. */
    onLayoutTarget: (String) -> Unit,
    onDone: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSave: () -> Unit,
    onToggleGrid: () -> Unit,
    onAlign: (AlignCommand) -> Unit,
    onBackground: () -> Unit,
    onResetAll: () -> Unit,
    /** Opens the Add-gauge palette: the phone's way to add a gauge (#65). */
    onAddGauge: () -> Unit,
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
    val latestSpot = rememberUpdatedState(spot)

    var size by remember { mutableStateOf(IntSize.Zero) }
    var panelSize by remember { mutableStateOf(IntSize.Zero) }
    // The live centre in pixels: dragged directly, glided by [magnetTo].
    var centre by remember { mutableStateOf(Offset.Zero) }
    var magnetTo by remember { mutableStateOf<Offset?>(null) }
    // The handle appears with its saved spot, not for the frame before the
    // surface has measured itself.
    var placed by remember { mutableStateOf(false) }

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
            val availableForPanel = (
                width - panelLeft - panelRight - 2f * radiusPx - gapPx
                ).coerceAtLeast(with(density) { BUBBLE_PANEL_MIN_WIDTH.toPx() })
            val panelWidth = if (measured) {
                panelSize.width.toFloat()
            } else {
                minOf(
                    with(density) { BUBBLE_PANEL_WIDTH.toPx() },
                    availableForPanel,
                )
            }
            val panelMaxHeight = editBubblePanelMaxHeightPx(height, marginPx)
            val panelHeight = if (measured) {
                panelSize.height.toFloat()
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
            val panelY = clampTo(rawY, marginPx, height - panelHeight - marginPx)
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
                    gaugeName = gaugeName,
                    note = note,
                    canReset = canReset,
                    gridOn = gridOn,
                    canAlign = canAlign,
                    canUndo = canUndo,
                    canRedo = canRedo,
                    dirty = dirty,
                    savedFlash = savedFlash,
                    layoutTarget = layoutTarget,
                    onLayoutTarget = onLayoutTarget,
                    onDone = onDone,
                    onUndo = onUndo,
                    onRedo = onRedo,
                    onSave = onSave,
                    onToggleGrid = onToggleGrid,
                    onAlign = onAlign,
                    onBackground = onBackground,
                    onResetAll = onResetAll,
                    onAddGauge = onAddGauge,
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
 * The panel the bubble opens (issue #63): the "Editing <name>" header, then
 * two four-button rows (Done / Save / Undo / Redo, and Grid / Align /
 * Background / Reset to baseline), with Add gauge on its own full-width row.
 * The actions are the ones the static bar carried — moving their home did not
 * change what they do, including the unsaved-changes warning behind Done.
 */
@Composable
private fun EditBubblePanel(
    modifier: Modifier,
    panelWidth: Dp,
    maxPanelHeight: Dp,
    gaugeName: String?,
    note: String?,
    canReset: Boolean,
    gridOn: Boolean,
    canAlign: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    dirty: Boolean,
    savedFlash: Boolean,
    /** The orientation layout being edited: `portrait` or `landscape`. */
    layoutTarget: String,
    /** A tap on the other Portrait/Landscape target switches the edit target. */
    onLayoutTarget: (String) -> Unit,
    onDone: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSave: () -> Unit,
    onToggleGrid: () -> Unit,
    onAlign: (AlignCommand) -> Unit,
    onBackground: () -> Unit,
    onResetAll: () -> Unit,
    onAddGauge: () -> Unit,
) {
    // The 9-point popover is a detail of the panel: it closes on any command,
    // and a selection that goes away takes it with the commands it offered.
    var alignOpen by remember { mutableStateOf(false) }
    LaunchedEffect(canAlign) {
        if (!canAlign) alignOpen = false
    }
    val pick: (AlignCommand) -> Unit = { command ->
        onAlign(command)
        alignOpen = false
    }

    Surface(
        modifier = modifier
            .width(panelWidth)
            .heightIn(max = maxPanelHeight),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                Text(
                    gaugeName?.let { "Editing $it" } ?: "Edit layout",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                note?.let { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Layout target (Spec #112): which orientation layout is edited.
            // Tapping the other target turns the window to that orientation.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                val target = orientationTargetOf(layoutTarget)
                BubbleAction(
                    label = "Portrait",
                    active = target == "portrait",
                    onClick = { if (target != "portrait") onLayoutTarget("portrait") },
                    modifier = Modifier.weight(1f),
                ) { BubbleIcon(painterResource(R.drawable.ic_rotate_screen)) }
                BubbleAction(
                    label = "Landscape",
                    active = target == "landscape",
                    onClick = { if (target != "landscape") onLayoutTarget("landscape") },
                    modifier = Modifier.weight(1f),
                ) { BubbleIcon(painterResource(R.drawable.ic_rotate_screen)) }
            }

            // Primary edit actions: finish or commit the session.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                BubbleAction(
                    label = "Done",
                    onClick = onDone,
                    tone = BubbleTone.Primary,
                    modifier = Modifier.weight(1f),
                ) { BubbleIcon(Icons.Filled.Check) }
                BubbleAction(
                    label = if (savedFlash) "Saved" else "Save",
                    enabled = dirty && !savedFlash,
                    onClick = onSave,
                    tone = BubbleTone.Tonal,
                    modifier = Modifier.weight(1f),
                ) { BubbleIcon(painterResource(R.drawable.ic_save)) }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                BubbleAction(
                    label = "Undo",
                    enabled = canUndo,
                    onClick = onUndo,
                    modifier = Modifier.weight(1f),
                ) { BubbleIcon(painterResource(R.drawable.ic_undo)) }
                BubbleAction(
                    label = "Redo",
                    enabled = canRedo,
                    onClick = onRedo,
                    modifier = Modifier.weight(1f),
                ) { BubbleIcon(painterResource(R.drawable.ic_redo)) }
            }

            // View and placement tools.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                BubbleAction(
                    label = "Grid",
                    active = gridOn,
                    onClick = onToggleGrid,
                    modifier = Modifier.weight(1f),
                ) { BubbleIcon(painterResource(R.drawable.ic_grid)) }
                Box(modifier = Modifier.weight(1f)) {
                    BubbleAction(
                        label = "Align",
                        enabled = canAlign,
                        active = alignOpen,
                        onClick = { alignOpen = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) { BubbleIcon(painterResource(R.drawable.ic_align)) }
                    DropdownMenu(
                        expanded = alignOpen && canAlign,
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
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                BubbleAction(
                    label = "Background",
                    onClick = onBackground,
                    modifier = Modifier.weight(1f),
                ) { BubbleIcon(painterResource(R.drawable.ic_background)) }
                BubbleAction(
                    label = "Reset to baseline",
                    enabled = canReset,
                    onClick = onResetAll,
                    modifier = Modifier.weight(1f),
                ) { BubbleIcon(painterResource(R.drawable.ic_reset)) }
            }

            // Adding is the one command that grows the dash rather than
            // changing it, so it gets its own full-width row (issue #65).
            BubbleAction(
                label = "Add gauge",
                onClick = onAddGauge,
                tone = BubbleTone.Tonal,
                modifier = Modifier.fillMaxWidth(),
            ) { BubbleIcon(Icons.Filled.Add) }
        }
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

/** One 18dp Material icon inside a [BubbleAction]. */
@Composable
private fun BubbleIcon(imageVector: androidx.compose.ui.graphics.vector.ImageVector) {
    Icon(
        imageVector,
        contentDescription = null,
        modifier = Modifier.size(18.dp).clearAndSetSemantics {},
    )
}

/** One 18dp curated drawable inside a [BubbleAction]. */
@Composable
private fun BubbleIcon(painter: androidx.compose.ui.graphics.painter.Painter) {
    Icon(
        painter,
        contentDescription = null,
        modifier = Modifier.size(18.dp).clearAndSetSemantics {},
    )
}

private enum class BubbleTone { Neutral, Primary, Tonal }

/**
 * One labelled icon in the panel: an icon beside the word it stands for so a
 * narrow phone gets readable labels instead of four cramped columns. 48 dp
 * minimum height keeps it a thumb target; the label is the accessibility name.
 */
@Composable
private fun BubbleAction(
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
        active -> colours.secondaryContainer
        !enabled -> Color.Transparent
        tone == BubbleTone.Primary -> colours.primary
        tone == BubbleTone.Tonal -> colours.secondaryContainer
        else -> colours.surfaceContainerHighest.copy(alpha = 0.55f)
    }
    val targetContent = when {
        !enabled -> colours.onSurface.copy(alpha = 0.38f)
        active -> colours.onSecondaryContainer
        tone == BubbleTone.Primary -> colours.onPrimary
        tone == BubbleTone.Tonal -> colours.onSecondaryContainer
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
            .heightIn(min = 48.dp)
            .semantics { selected = active },
        enabled = enabled,
        shape = MaterialTheme.shapes.large,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The icon is decoration; the label beside it names the action.
            icon()
            Spacer(Modifier.width(6.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
