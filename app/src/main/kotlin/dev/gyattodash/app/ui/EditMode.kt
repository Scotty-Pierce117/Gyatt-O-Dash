package dev.gyattodash.app

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.ChannelEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.json.JSONArray

/** One instance as the WebView currently paints it, in page and screen units. */
internal data class PlacedInstance(
    val pageId: String,
    val gaugeRef: String,
    val z: Int,
    /** Normalized rect in the page's own 0..1 space. */
    val layout: LayoutRect,
    /** The same rect as a fraction of the surface, after fill/fit mapping. */
    val screen: LayoutRect,
) {
    val key: String get() = "$pageId::$gaugeRef"

    /** Moves the local rect without waiting for a WebView round trip. */
    fun withLayout(next: LayoutRect): PlacedInstance {
        if (layout.w <= 0.0 || layout.h <= 0.0 || screen.w <= 0.0 || screen.h <= 0.0) {
            return copy(layout = next)
        }
        val sx = screen.w / layout.w
        val sy = screen.h / layout.h
        return copy(
            layout = next,
            screen = LayoutRect(
                x = screen.x + (next.x - layout.x) * sx,
                y = screen.y + (next.y - layout.y) * sy,
                w = next.w * sx,
                h = next.h * sy,
            ),
        )
    }
}

internal fun parseInstances(json: String): List<PlacedInstance> {
    val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
    val out = ArrayList<PlacedInstance>(array.length())
    for (index in 0 until array.length()) {
        val item = array.optJSONObject(index) ?: continue
        val pageId = item.optString("page_id").takeIf { it.isNotBlank() } ?: continue
        val gaugeRef = item.optString("gauge_ref").takeIf { it.isNotBlank() } ?: continue
        val layout = item.optJSONObject("layout")?.let {
            LayoutRect(it.optDouble("x"), it.optDouble("y"), it.optDouble("w"), it.optDouble("h"))
        } ?: continue
        val screen = item.optJSONObject("screen")?.let {
            LayoutRect(it.optDouble("x"), it.optDouble("y"), it.optDouble("w"), it.optDouble("h"))
        } ?: continue
        out += PlacedInstance(pageId, gaugeRef, item.optInt("z"), layout, screen)
    }
    return out
}

/** A frame's worth of drag output, rendered only while a gesture is active. */
private data class EditPreview(
    val guides: Guides = Guides(),
    /** The rect the finger is making; the readout shows it, not the stored one. */
    val rect: LayoutRect? = null,
)

private enum class EditGesture { None, Move, Resize, Pinch }

/** How a press that has not moved (yet) ended: see [holdForLongPress]. */
private enum class Hold { Pressed, Moved, Released }

private val frameJson = Json { ignoreUnknownKeys = true }

/**
 * The native edit surface: hit-testing, drag/scale gestures, the M3 selection
 * outline and its 48 dp corner targets, and the full-canvas snap guides.
 *
 * The WebView owns the fill/fit mapping and reports each instance's screen
 * rect; this layer only decides what the gesture means. All the geometry lives
 * in [EditGeometry], so the feel is testable off-device.
 *
 * Resizing follows the interaction's [AspectMode] (issues #39, #58): a long
 * press on a selected corner cycles locked → free → width → height, the handle
 * routing and pinch obey it, and the readout says which one is active.
 *
 * A long press on the gauge **body** is the other long press (issues #37,
 * #60; map #117; Spec #140): outside multi-select mode it replaces the
 * selection with that gauge as the anchor, gives the platform long-press
 * haptic and turns multi-select mode on; inside the mode it toggles like a
 * tap. Gauge taps, holds and presses never expand or collapse the Edit bubble;
 * the handle is its explicit control. The Gauge editor sheet opens from
 * Attributes on the bubble's Gauge actions page. Body and corner are separate
 * hit targets, so a body hold never cycles a resize mode and a corner hold
 * never touches selection or the bubble.
 *
 * A grid ([grid], issue #61) is drawn over the frame for the eyes only: the
 * 5% and 10% lines never snap a gesture, and dragging keeps the 1% grid and the
 * neighbour guides exactly as they were.
 */
@Composable
internal fun EditOverlay(
    modifier: Modifier,
    instances: List<PlacedInstance>,
    /** Ordered selection; the first key is the anchor. */
    selectedKeys: List<String>,
    /** Phone-side locked placement keys (`pageId::gaugeRef`). */
    lockedKeys: Set<String> = emptySet(),
    /** The anchor's hoisted aspect mode (cycles on a corner hold, Transform chips edit it). */
    aspectMode: AspectMode = AspectMode.Locked,
    onCycleAspect: () -> Unit = {},
    /** The edit session's Snap toggle; off keeps raw positions and suppresses guides. */
    snap: Boolean = true,
    /** The page frame's on-screen rect, as the host mapped it; null before it reports. */
    frame: LayoutRect? = null,
    /** The persistent 5%/10% grid over the frame (issue #61). Visual only. */
    grid: Boolean = false,
    /** Cutout / hidden-bar insets for the readout chip only; the frame mapping is full-window. */
    safeInsetTop: Dp = 0.dp,
    safeInsetLeft: Dp = 0.dp,
    safeInsetRight: Dp = 0.dp,
    onTapGauge: (PlacedInstance) -> Unit,
    onHoldGauge: (PlacedInstance) -> Unit,
    onDragStart: (PlacedInstance) -> Unit,
    onEmptyTap: () -> Unit,
    onManipulating: (Boolean) -> Unit,
    /**
     * A press that starts on a gauge or one of its corners. Gauge touches
     * never expand or collapse the Edit bubble (Spec #140); a press that
     * misses every gauge is not one.
     */
    onGaugeInteraction: () -> Unit = {},
    /**
     * One rect for the host. [mode] is the aspect mode the rect was made
     * under, so a commit can store a locked rect as measured.
     */
    onLayout: (PlacedInstance, LayoutRect, Boolean, AspectMode) -> Unit,
) {
    val latestInstances = rememberUpdatedState(instances)
    val latestSelectedKeys = rememberUpdatedState(selectedKeys)
    val latestLockedKeys = rememberUpdatedState(lockedKeys)
    val latestAspectMode = rememberUpdatedState(aspectMode)
    val latestSnap = rememberUpdatedState(snap)
    val latestFrame = rememberUpdatedState(frame)
    val latestTap = rememberUpdatedState(onTapGauge)
    val latestHold = rememberUpdatedState(onHoldGauge)
    val latestDragStart = rememberUpdatedState(onDragStart)
    val latestEmptyTap = rememberUpdatedState(onEmptyTap)
    val latestManipulating = rememberUpdatedState(onManipulating)
    val latestGaugeTouch = rememberUpdatedState(onGaugeInteraction)
    val latestLayout = rememberUpdatedState(onLayout)
    val latestCycleAspect = rememberUpdatedState(onCycleAspect)
    val density = LocalDensity.current
    // The platform's own long-press feedback is the hold's confirmation; it
    // needs a View, and the overlay is the thing that saw the press.
    val view = LocalView.current
    var preview by remember { mutableStateOf(EditPreview()) }
    // A cycle is announced even when it lands back on the default, so the
    // last step of the ring says what it did.
    var announced by remember { mutableStateOf<AspectMode?>(null) }

    val anchorKey = selectedKeys.firstOrNull()
    LaunchedEffect(anchorKey, selectedKeys.size) { announced = null }
    LaunchedEffect(announced) {
        if (announced != null) {
            delay(ANNOUNCE_MS)
            announced = null
        }
    }

    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val handleFill = MaterialTheme.colorScheme.surfaceVariant
    val guideColor = MaterialTheme.colorScheme.secondary
    val chipColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f)
    // The grid is a background rule under the selection and its guides, so it
    // is the quiet end of the M3 line conventions: the app's own divider pair
    // (outline for the strong rule, outline-variant for the fine one), faded a
    // little so it reads through a gauge but never competes with it (#40, #61).
    val gridMajor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
    val gridMinor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f)
    val selected = instances.firstOrNull { it.key == anchorKey }

    Box(modifier = modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    val handleRadiusPx = with(density) { 24.dp.toPx() }
                    val touchSlop = viewConfiguration.touchSlop

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        val height = size.height.toFloat().coerceAtLeast(1f)
                        val keysNow = latestSelectedKeys.value
                        val lockedNow = latestLockedKeys.value
                        // Corner handles exist only for a single unlocked selection.
                        val singleKey = keysNow.singleOrNull()
                        val handleInstance = if (singleKey != null && singleKey !in lockedNow) {
                            latestInstances.value.firstOrNull { it.key == singleKey }
                        } else {
                            null
                        }
                        val corner = handleAt(
                            down.position,
                            handleInstance,
                            width,
                            height,
                            handleRadiusPx,
                        )
                        val hit = instanceAt(down.position, latestInstances.value, width, height)
                        // Only the frame is editable: a `fit` dash's letterbox
                        // is not part of the page, and nothing is placed there.
                        // No frame reported yet means no selection: the gate
                        // fails closed rather than treating the stage as page.
                        val inFrame = latestFrame.value?.let {
                            insideFrame(down.position, it, width, height)
                        } ?: false
                        val startCorner = if (inFrame) corner else null
                        val startHit = if (inFrame) hit else null
                        // A press on a gauge or its corner is a gauge
                        // interaction; it never expands or collapses the Edit
                        // bubble (Spec #140).
                        if (startCorner != null || startHit != null) latestGaugeTouch.value()
                        val hitLocked = startHit != null && startHit.key in lockedNow

                        var gesture = EditGesture.None
                        var start: PlacedInstance? = null
                        var current = LayoutRect(0.0, 0.0, 0.0, 0.0)

                        when {
                            startCorner != null && handleInstance != null -> {
                                // A still press on a corner cycles the aspect
                                // mode (issues #39, #58) instead of resizing:
                                // it is the one gesture that must not move
                                // the gauge.
                                when (holdForLongPress(down, touchSlop)) {
                                    Hold.Pressed -> {
                                        val next = latestAspectMode.value.next
                                        latestCycleAspect.value()
                                        announced = next
                                        return@awaitEachGesture
                                    }
                                    Hold.Released -> return@awaitEachGesture
                                    Hold.Moved -> Unit
                                }
                                gesture = EditGesture.Resize
                                start = handleInstance
                                current = handleInstance.layout
                            }
                            startHit != null -> {
                                // Outside multi-select mode a tap selects this
                                // gauge singly and a hold selects it as the
                                // anchor and enters the mode with haptics;
                                // inside the mode both toggle. Past-slop
                                // motion promotes it singly and starts a move.
                                // The screen owns those transitions and never
                                // expands or collapses the bubble from them;
                                // a locked hit still selects/holds but a drag
                                // does nothing.
                                when (holdForLongPress(down, touchSlop)) {
                                    Hold.Pressed -> {
                                        view.performHapticFeedback(
                                            HapticFeedbackConstants.LONG_PRESS,
                                        )
                                        latestHold.value(startHit)
                                        return@awaitEachGesture
                                    }
                                    Hold.Released -> {
                                        latestTap.value(startHit)
                                        return@awaitEachGesture
                                    }
                                    Hold.Moved -> {
                                        if (hitLocked) return@awaitEachGesture
                                    }
                                }
                                latestDragStart.value(startHit)
                                gesture = EditGesture.Move
                                start = startHit
                                current = startHit.layout
                            }
                            else -> {
                                if (inFrame) latestEmptyTap.value()
                                return@awaitEachGesture
                            }
                        }

                        if (start != null) latestManipulating.value(true)
                        var moved = false
                        var pinchStart = 0f
                        var pinchBase = current

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break

                            val active = start
                            if (active != null) {
                                val modeNow = latestAspectMode.value
                                val snapNow = latestSnap.value
                                if (pressed.size >= 2) {
                                    val distance = (pressed[0].position - pressed[1].position).getDistance()
                                    if (pinchStart == 0f) {
                                        pinchStart = distance
                                        pinchBase = current
                                    }
                                    if (pinchStart > 0f) {
                                        gesture = EditGesture.Pinch
                                        current = EditGeometry.scaleBy(
                                            pinchBase,
                                            (distance / pinchStart).toDouble(),
                                            modeNow,
                                            snap = snapNow,
                                        )
                                        moved = true
                                        preview = previewFor(current, null)
                                        latestLayout.value(active, current, false, modeNow)
                                    }
                                } else {
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                    if (change != null && gesture != EditGesture.Pinch) {
                                        val dx = change.position.x - down.position.x
                                        val dy = change.position.y - down.position.y
                                        val activeFrame = latestFrame.value
                                        val pageDx = pageDelta(activeFrame, active, dx, width, horizontal = true)
                                        val pageDy = pageDelta(activeFrame, active, dy, height, horizontal = false)
                                        if ((change.position - down.position).getDistance() > touchSlop) {
                                            moved = true
                                        }
                                        // A sub-slop wobble must not leave a live
                                        // preview behind when the tap opens the sheet.
                                        if (moved) {
                                            if (gesture == EditGesture.Move) {
                                                val result = EditGeometry.move(
                                                    active.layout,
                                                    pageDx,
                                                    pageDy,
                                                    neighbours = latestInstances.value
                                                        .filter { it.key != active.key }
                                                        .map { it.layout },
                                                    snap = snapNow,
                                                )
                                                current = result.rect
                                                preview = previewFor(current, result.guides)
                                            } else if (gesture == EditGesture.Resize && startCorner != null) {
                                                current = EditGeometry.resize(
                                                    active.layout,
                                                    startCorner,
                                                    pageDx,
                                                    pageDy,
                                                    modeNow,
                                                    snap = snapNow,
                                                )
                                                preview = previewFor(current, null)
                                            }
                                            latestLayout.value(active, current, false, modeNow)
                                        }
                                    }
                                }
                            }
                            event.changes.forEach { it.consume() }
                        }

                        if (start != null) {
                            if (moved) {
                                // The selection's mode decides how the commit
                                // stores the rect: the shaped modes keep what
                                // the gesture measured, the default Free keeps
                                // the 1% grid unless Snap is off (see EditGeometry.clamp).
                                latestLayout.value(start, current, true, latestAspectMode.value)
                            }
                            latestManipulating.value(false)
                        }
                        preview = EditPreview()
                    }
                },
        ) {
            // The frame is the page: outline it when it is letterboxed, so the
            // editor shows exactly where the dash begins and ends.
            val visibleFrame = frame
            if (visibleFrame != null &&
                (visibleFrame.x > 0.0 || visibleFrame.y > 0.0 ||
                    visibleFrame.w < 1.0 || visibleFrame.h < 1.0)
            ) {
                drawRect(
                    color = guideColor.copy(alpha = 0.35f),
                    topLeft = Offset(
                        visibleFrame.x.toFloat() * size.width,
                        visibleFrame.y.toFloat() * size.height,
                    ),
                    size = Size(
                        visibleFrame.w.toFloat() * size.width,
                        visibleFrame.h.toFloat() * size.height,
                    ),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }

            val frameTop = (visibleFrame?.y ?: 0.0).toFloat() * size.height
            val frameBottom = ((visibleFrame?.y ?: 0.0) + (visibleFrame?.h ?: 1.0))
                .toFloat() * size.height
            val frameLeft = (visibleFrame?.x ?: 0.0).toFloat() * size.width
            val frameRight = ((visibleFrame?.x ?: 0.0) + (visibleFrame?.w ?: 1.0))
                .toFloat() * size.width

            // The persistent grid (issues #40, #61): 5% minor and 10% major
            // lines of the page frame, through the same mapping as the
            // gestures and the guides, so it is only ever inside the frame and
            // never in the letterbox. It is drawn before the selection, which
            // stays the loudest thing on screen.
            if (grid) {
                val majorWidth = 1.dp.toPx()
                val minorWidth = 0.75.dp.toPx()
                for (step in 0..GRID_STEPS) {
                    val major = step % GRID_MAJOR_EVERY == 0
                    val color = if (major) gridMajor else gridMinor
                    val width = if (major) majorWidth else minorWidth
                    val t = step.toFloat() / GRID_STEPS
                    val x = frameLeft + (frameRight - frameLeft) * t
                    drawLine(
                        color = color,
                        start = Offset(x, frameTop),
                        end = Offset(x, frameBottom),
                        strokeWidth = width,
                    )
                    val y = frameTop + (frameBottom - frameTop) * t
                    drawLine(
                        color = color,
                        start = Offset(frameLeft, y),
                        end = Offset(frameRight, y),
                        strokeWidth = width,
                    )
                }
            }

            // Every selected gauge is outlined; the anchor is thicker when
            // there is more than one, and a locked selection is dashed.
            selectedKeys.forEachIndexed { index, key ->
                val instance = instances.firstOrNull { it.key == key }
                if (instance != null) {
                    val left = instance.screen.x.toFloat() * size.width
                    val top = instance.screen.y.toFloat() * size.height
                    val right = (instance.screen.x + instance.screen.w).toFloat() * size.width
                    val bottom = (instance.screen.y + instance.screen.h).toFloat() * size.height
                    val locked = key in lockedKeys
                    val anchor = index == 0
                    val stroke = when {
                        anchor && selectedKeys.size > 1 -> 3.dp.toPx()
                        else -> 2.dp.toPx()
                    }
                    drawRect(
                        color = if (locked) tertiary else primary,
                        topLeft = Offset(left, top),
                        size = Size(right - left, bottom - top),
                        style = Stroke(
                            width = stroke,
                            pathEffect = if (locked) {
                                PathEffect.dashPathEffect(
                                    floatArrayOf(8.dp.toPx(), 6.dp.toPx()),
                                )
                            } else {
                                null
                            },
                        ),
                    )
                }
            }

            // Corner handles belong to a single unlocked selection only.
            val singleSelectedKey = selectedKeys.singleOrNull()
            if (singleSelectedKey != null && singleSelectedKey !in lockedKeys) {
                val instance = instances.firstOrNull { it.key == singleSelectedKey }
                if (instance != null) {
                    val left = instance.screen.x.toFloat() * size.width
                    val top = instance.screen.y.toFloat() * size.height
                    val right = (instance.screen.x + instance.screen.w).toFloat() * size.width
                    val bottom = (instance.screen.y + instance.screen.h).toFloat() * size.height
                    val radius = 7.dp.toPx()
                    listOf(
                        Offset(left, top),
                        Offset(right, top),
                        Offset(left, bottom),
                        Offset(right, bottom),
                    ).forEach { center ->
                        drawCircle(handleFill, radius = radius, center = center)
                        drawCircle(primary, radius = radius, center = center, style = Stroke(2.dp.toPx()))
                    }
                }
            }

            preview.guides.vertical?.let { pageX ->
                val anchor = selected
                if (anchor != null && anchor.layout.w > 0.0) {
                    val x = (
                        anchor.screen.x +
                            (pageX - anchor.layout.x) *
                            (anchor.screen.w / anchor.layout.w)
                        ).toFloat() * size.width
                    drawLine(
                        color = guideColor,
                        start = Offset(x, frameTop),
                        end = Offset(x, frameBottom),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
            }
            preview.guides.horizontal?.let { pageY ->
                val anchor = selected
                if (anchor != null && anchor.layout.h > 0.0) {
                    val y = (
                        anchor.screen.y +
                            (pageY - anchor.layout.y) *
                            (anchor.screen.h / anchor.layout.h)
                        ).toFloat() * size.height
                    drawLine(
                        color = guideColor,
                        start = Offset(frameLeft, y),
                        end = Offset(frameRight, y),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
            }
        }

        // The readout area is where the rect is told to the user (issues #39,
        // #58, #61): for as long as a gauge is selected its x/y/w/h stay here
        // as percentages of the frame — the values the document stores — and a
        // live drag replaces them with the finger's rect as it moves. The
        // aspect mode rides beside them while a gesture runs, a cycle is
        // announced, or a non-default mode is active; a locked selection and
        // Snap off are named too.
        val liveRect = preview.rect ?: selected?.layout
        val mode = when {
            preview.rect != null -> aspectMode
            announced != null -> announced
            aspectMode != AspectMode.Locked -> aspectMode
            else -> null
        }
        val lockedReadout = selectedKeys.isNotEmpty() && selectedKeys.all { it in lockedKeys }
        liveRect?.let { rect ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = safeInsetLeft,
                        end = safeInsetRight,
                        top = safeInsetTop + READOUT_TOP,
                    ),
                contentAlignment = Alignment.TopCenter,
            ) {
                Text(
                    readoutText(
                        rect = rect,
                        mode = mode,
                        locked = lockedReadout,
                        snap = snap,
                        count = selectedKeys.size,
                    ),
                    modifier = Modifier
                        .background(chipColor, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * The edit readout's line (issues #58, #61): one rect as percentages of the
 * page frame — the very numbers the document stores — with the aspect mode
 * named beside them when there is one active.
 */
internal fun readoutText(
    rect: LayoutRect,
    mode: AspectMode? = null,
    locked: Boolean = false,
    snap: Boolean = true,
    count: Int = 1,
): String {
    val values = "x %.1f  y %.1f  w %.1f  h %.1f".format(
        rect.x * 100.0,
        rect.y * 100.0,
        rect.w * 100.0,
        rect.h * 100.0,
    )
    val prefix = if (count > 1) "$count selected  ·  " else ""
    val parts = buildList {
        if (mode != null) add(mode.readout)
        if (locked) add("locked")
        if (!snap) add("snap off")
    }
    return prefix + values + parts.joinToString("") { "  ·  $it" }
}

/** How long a mode cycle stays announced when the mode is the default again. */
private const val ANNOUNCE_MS = 2_200L

/**
 * Where the readout chip sits below the top safe inset: the top of the edit
 * surface, its own non-draggable chip (issue #63, cutout inset issue #116 F3).
 * The bubble may glide past it; the chip never moves.
 */
private val READOUT_TOP = 12.dp

/** The grid's finest divisions: 20 steps of 5% across the frame (issue #61). */
private const val GRID_STEPS = 20

/** Every second step is a major line, so majors land every 10% (issue #61). */
private const val GRID_MAJOR_EVERY = 2

/**
 * Holds a touch still for the platform's long-press timeout (issue #58).
 *
 * A corner drag must still begin on the first past-slop move, so movement ends
 * the hold instead of waiting it out, and a lift is a tap. Only a finger that
 * stays put for the whole timeout reports [Hold.Pressed].
 */
private suspend fun AwaitPointerEventScope.holdForLongPress(
    down: PointerInputChange,
    slop: Float,
): Hold {
    val timeout = viewConfiguration.longPressTimeoutMillis * 1_000_000L
    val deadline = System.nanoTime() + timeout
    while (true) {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0L) return Hold.Pressed
        // The timeout is what turns a hold into a long press; `awaitPointerEvent`
        // alone would wait for the finger to do something.
        val event = withTimeoutOrNull(remaining / 1_000_000L + 1L) { awaitPointerEvent() }
            ?: return Hold.Pressed
        val pressed = event.changes.filter { it.pressed }
        if (pressed.isEmpty()) return Hold.Released
        // A second finger is a pinch, not a hold.
        if (pressed.size > 1) return Hold.Moved
        if (pressed.any { (it.position - down.position).getDistance() > slop }) {
            return Hold.Moved
        }
    }
}

private fun previewFor(rect: LayoutRect, guides: Guides?): EditPreview =
    EditPreview(guides = guides ?: Guides(), rect = rect)

/**
 * A pixel displacement as page units, through the frame's screen rect — the
 * same mapping the host laid the page out with. A host that has not reported
 * a frame yet (an older surface) falls back to the selected instance's own
 * screen ratio, which is the same number whenever one was reported.
 */
private fun pageDelta(
    frame: LayoutRect?,
    instance: PlacedInstance,
    pixels: Float,
    screen: Float,
    horizontal: Boolean,
): Double {
    if (frame != null) return EditGeometry.pageDelta(frame, pixels, screen, horizontal)
    val screenFraction = if (horizontal) instance.screen.w else instance.screen.h
    val pageSize = if (horizontal) instance.layout.w else instance.layout.h
    if (screenFraction <= 0.0 || pageSize <= 0.0) return 0.0
    return pixels / (screenFraction * screen) * pageSize
}

/** Whether a touch is inside the page frame rather than its letterbox. */
private fun insideFrame(position: Offset, frame: LayoutRect, width: Float, height: Float): Boolean {
    val fx = position.x / width
    val fy = position.y / height
    return fx >= frame.x && fx <= frame.right && fy >= frame.y && fy <= frame.bottom
}

/** The frame rect the host reports, normalized to the surface. */
internal fun parseFrame(json: String): LayoutRect? {
    val root = runCatching { frameJson.parseToJsonElement(json).jsonObject }.getOrNull()
        ?: return null
    fun number(key: String): Double? =
        (root[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
    val rect = LayoutRect(
        x = number("x") ?: return null,
        y = number("y") ?: return null,
        w = number("w") ?: return null,
        h = number("h") ?: return null,
    )
    if (!rect.x.isFinite() || !rect.y.isFinite() || !rect.w.isFinite() || !rect.h.isFinite()) {
        return null
    }
    if (rect.w <= 0.0 || rect.h <= 0.0) return null
    return rect
}

private fun instanceAt(
    position: Offset,
    instances: List<PlacedInstance>,
    width: Float,
    height: Float,
): PlacedInstance? {
    val fx = position.x / width
    val fy = position.y / height
    return instances
        .withIndex()
        .filter { (_, instance) ->
            fx >= instance.screen.x &&
                fy >= instance.screen.y &&
                fx <= instance.screen.x + instance.screen.w &&
                fy <= instance.screen.y + instance.screen.h
        }
        .maxWithOrNull(compareBy({ it.value.z }, { it.index }))
        ?.value
}

private fun handleAt(
    position: Offset,
    selected: PlacedInstance?,
    width: Float,
    height: Float,
    radiusPx: Float,
): Corner? {
    if (selected == null) return null
    val left = selected.screen.x.toFloat() * width
    val top = selected.screen.y.toFloat() * height
    val right = (selected.screen.x + selected.screen.w).toFloat() * width
    val bottom = (selected.screen.y + selected.screen.h).toFloat() * height
    val corners = listOf(
        Corner.TopLeft to Offset(left, top),
        Corner.TopRight to Offset(right, top),
        Corner.BottomLeft to Offset(left, bottom),
        Corner.BottomRight to Offset(right, bottom),
    )
    return corners.firstOrNull { (_, center) ->
        (position - center).getDistance() <= radiusPx
    }?.first
}

/**
 * The deliberate-exit guard (issue #62): a dirty buffer cannot leave the edit
 * surface without one of these three answers. Dismissing the dialog — Back or
 * a tap outside — is Stay, never a silent discard.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UnsavedChangesDialog(
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onStay: () -> Unit,
    title: String = "Unsaved changes",
    message: String = "This dashboard has edits that have not been saved. " +
        "Save them, discard them, or stay in edit mode?",
) {
    AlertDialog(
        onDismissRequest = onStay,
        title = { Text(title) },
        text = {
            DialogTextColumn {
                Text(message)
            }
        },
        confirmButton = {
            TextButton(onClick = onSave) { Text("Save") }
        },
        dismissButton = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDiscard) { Text("Discard") }
                TextButton(onClick = onStay) { Text("Stay") }
            }
        },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 6.dp,
    )
}

/** One of the nine labels in the align popover. */
@Composable
internal fun AlignItem(command: AlignCommand, onClick: (AlignCommand) -> Unit) {
    TextButton(onClick = { onClick(command) }) { Text(command.label) }
}

/** A cross-quantity remap is a decision, not something to apply silently. */
internal data class PendingRemap(val target: ChannelEntry, val message: String)

@Composable
internal fun RemapWarningDialog(
    pending: PendingRemap,
    onConfirm: (ChannelEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Different quantity") },
        text = {
            DialogTextColumn {
                Text(pending.message)
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(pending.target) }) { Text("Switch anyway") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 6.dp,
    )
}

/** Shared explanation for a caller whose channel catalogue is empty. */
internal const val NO_CHANNEL_CATALOGUE_NOTE =
    "No channel catalogue is available for the active ECU definition."

/** Fuller context behind [NO_CHANNEL_CATALOGUE_NOTE]'s InfoHint. */
internal const val CHANNEL_CATALOGUE_EMPTY_DETAIL =
    "Pick or import an ECU definition in Settings → Definitions so channels can be chosen here."

/**
 * What the picker's list says when nothing is shown (E-09): an empty
 * catalogue or a query with no matches; null when there is nothing to explain.
 */
internal fun channelPickerEmptyMessage(channelCount: Int, query: String): String? {
    val needle = query.trim()
    if (needle.isNotEmpty()) return "No channels match \"$needle\"."
    return if (channelCount <= 0) "No channels in this catalogue." else null
}

/**
 * The full-screen channel picker: a Material 3 top app bar, a SearchBar-style
 * field, the units-grouped catalogue and the current binding marked. The
 * authored range, zones and units are never touched; the remap warning dialog
 * can sit above this while the picker returns on cancel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChannelPicker(
    gaugeName: String,
    channels: List<ChannelEntry>,
    current: String?,
    deviceNote: String?,
    onDismiss: () -> Unit,
    onPick: (ChannelEntry) -> Unit,
    /** Fuller context behind the note's InfoHint; null shows the note alone. */
    deviceNoteDetail: String? = null,
) {
    var query by remember { mutableStateOf("") }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .imePadding(),
            ) {
                val compact = compactSurfaceFor(
                    widthDp = maxWidth.value,
                    heightDp = maxHeight.value,
                    imeVisible = rememberImeVisible(),
                )
                Column(modifier = Modifier.fillMaxSize()) {
                    if (compact) {
                        // Landscape with the keyboard: one compact row in
                        // place of the top app bar + search field so the
                        // filtered channel list keeps most of the height above
                        // the IME. The gauge name stays in the placeholder so
                        // the rebind context is not lost (E-10).
                        CompactSearchHeader(
                            onBack = onDismiss,
                            query = query,
                            onQueryChange = { query = it },
                            placeholder = if (gaugeName.isNotBlank()) {
                                "Search channels · $gaugeName"
                            } else {
                                "Search channels"
                            },
                        )
                    } else {
                        TopAppBar(
                            title = {
                                Text(
                                    "Channel · $gaugeName",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            navigationIcon = {
                                IconButton(onClick = onDismiss) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Back",
                                    )
                                }
                            },
                            windowInsets = WindowInsets(0, 0, 0, 0),
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.background,
                                titleContentColor = MaterialTheme.colorScheme.onBackground,
                                navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                            ),
                        )
                        ChannelSearchField(
                            query = query,
                            onQueryChange = { query = it },
                            placeholder = "Search channels",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                    }

                    val latestDeviceNote = deviceNote
                    var lastDeviceNote by remember { mutableStateOf(latestDeviceNote) }
                    if (latestDeviceNote != null) lastDeviceNote = latestDeviceNote
                    AnimatedVisibility(
                        visible = latestDeviceNote != null,
                        enter = fadeIn(tween(durationMillis = 160)) + expandVertically(
                            animationSpec = tween(durationMillis = 180),
                        ),
                        exit = fadeOut(tween(durationMillis = 100)) + shrinkVertically(
                            animationSpec = tween(durationMillis = 140),
                        ),
                    ) {
                        lastDeviceNote?.let { note ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ) {
                                Row(
                                    modifier = Modifier.padding(
                                        start = 12.dp,
                                        end = if (deviceNoteDetail != null) 4.dp else 12.dp,
                                        top = 4.dp,
                                        bottom = 4.dp,
                                    ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        note,
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(vertical = 4.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    if (deviceNoteDetail != null) {
                                        InfoHint(
                                            title = "Channel binding",
                                            detail = deviceNoteDetail,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val filtered = remember(channels, query) {
                        val needle = query.trim()
                        if (needle.isEmpty()) {
                            channels
                        } else {
                            channels.filter { entry ->
                                entry.name.contains(needle, ignoreCase = true) ||
                                    (entry.units ?: "").contains(needle, ignoreCase = true)
                            }
                        }
                    }
                    val groups = remember(filtered) {
                        filtered.groupBy {
                            it.units?.takeIf { unit -> unit.isNotBlank() } ?: "No units"
                        }.toSortedMap(
                            compareBy<String> { it == "No units" }.thenBy { it.lowercase() },
                        )
                    }

                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        val emptyMessage = channelPickerEmptyMessage(channels.size, query)
                        if (groups.isEmpty() && emptyMessage != null) {
                            item(key = "channel-empty") {
                                Text(
                                    emptyMessage,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 24.dp, vertical = 24.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                        groups.forEach { (units, entries) ->
                            item(key = "units:$units") {
                                Text(
                                    units,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .animateItem()
                                        .padding(horizontal = 20.dp, vertical = 10.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            items(entries, key = { "channel:${it.name}" }) { entry ->
                                val bound = entry.name.equals(current, ignoreCase = true)
                                val containerColor by animateColorAsState(
                                    targetValue = if (bound) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        Color.Transparent
                                    },
                                    animationSpec = tween(durationMillis = 180),
                                    label = "channelRowContainer",
                                )
                                val contentColor by animateColorAsState(
                                    targetValue = if (bound) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    animationSpec = tween(durationMillis = 180),
                                    label = "channelRowContent",
                                )
                                Surface(
                                    onClick = { onPick(entry) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .animateItem()
                                        .padding(horizontal = 12.dp, vertical = 2.dp),
                                    shape = MaterialTheme.shapes.medium,
                                    color = containerColor,
                                    contentColor = contentColor,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 52.dp)
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            entry.name,
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = if (bound) {
                                                FontWeight.Bold
                                            } else {
                                                FontWeight.Normal
                                            },
                                        )
                                        if (bound) {
                                            Icon(
                                                Icons.Filled.Check,
                                                contentDescription = "Bound channel",
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
