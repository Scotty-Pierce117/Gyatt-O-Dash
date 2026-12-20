package dev.gyattodash.app

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Compose foundation's mouse slop ratio (`mouseSlop / defaultTouchSlop` in
 * `DragGestureDetector.kt`, 1.7.5). `ViewConfiguration` publishes only
 * `touchSlop` (and the stylus-specific handwriting slop, which is not a drag
 * slop), so the mouse ratio is mirrored here.
 */
private const val MOUSE_SLOP_RATIO = 0.125f / 18f

/**
 * The vertical leftover [SheetScrollDragBlocker] claims from a post-scroll
 * event. M3's sheet connection dispatches `available.toFloat()` (its y axis)
 * only for [NestedScrollSource.UserInput], so horizontal deltas and
 * side-effect scrolls are left untouched.
 */
internal fun sheetScrollDragLeftover(
    available: Offset,
    source: NestedScrollSource,
): Offset = if (source == NestedScrollSource.UserInput) {
    Offset(0f, available.y)
} else {
    Offset.Zero
}

/**
 * The vertical leftover [SheetScrollDragBlocker] claims from a post-fling.
 * M3's sheet connection passes the available y velocity to its settle/dismiss
 * callback unconditionally, so claiming it keeps the sheet anchored.
 */
internal fun sheetFlingDragLeftover(available: Velocity): Velocity =
    Velocity(0f, available.y)

/** Touch/stylus use `touchSlop`; mouse mirrors foundation's smaller ratio. */
internal fun sheetPointerSlop(pointerType: PointerType, touchSlop: Float): Float =
    if (pointerType == PointerType.Mouse) touchSlop * MOUSE_SLOP_RATIO else touchSlop

/**
 * The extra top safe-drawing padding a sheet needs for a child measured
 * against `maxHeightPx - topInsetPx`. Short sheets fit below the status bar
 * already and stay compact; full-height or tall scrollable sheets fill the
 * measured height and reserve the top inset so their header clears the status
 * bar and cutout while the sheet surface still extends behind them.
 */
internal fun sheetTopInsetPaddingPx(
    childHeightPx: Int,
    maxHeightPx: Int,
    topInsetPx: Int,
): Int {
    if (topInsetPx <= 0 || maxHeightPx == Constraints.Infinity) return 0
    val available = (maxHeightPx - topInsetPx).coerceAtLeast(0)
    return if (childHeightPx >= available) topInsetPx else 0
}

/**
 * The nested-scroll hook Material 3 1.3.1's ModalBottomSheet puts on its
 * surface (`ConsumeSwipeWithinBottomSheetBoundsNestedScrollConnection`) drags
 * the sheet whenever a scrollable child cannot consume a downward drag or
 * fling. Because this connection sits inside the content, closer to the
 * scrollable, consuming the vertical leftover here keeps the sheet anchored
 * while leaving the child's scrolling untouched.
 *
 * This depends on `skipPartiallyExpanded = true` (the default in
 * [AppBottomSheet] and every call site): with no PartiallyExpanded anchor,
 * Expanded is the minimum anchor, so M3's pre-scroll and pre-fling hooks
 * (`dispatchRawDelta` on upward deltas / `onFling` when offset > minAnchor)
 * cannot move the sheet. Only M3's post-scroll/post-fling hooks could drag
 * toward Hidden, and they see zero vertical leftover from this connection.
 */
private val SheetScrollDragBlocker = object : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset = sheetScrollDragLeftover(available, source)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        sheetFlingDragLeftover(available)
}

/**
 * ModalBottomSheet 1.3.1 also puts a raw vertical `draggable` on the surface
 * itself, so a drag over non-scrollable content would move the sheet (and on
 * release its settle path could target Hidden). Wait for descendants to handle
 * the gesture in the Main pass, then swallow any unconsumed vertical drag once
 * it passes touch slop, before the ancestor draggable sees it. A scrollable or
 * draggable child consumes its own movement and is unaffected; taps never move
 * past slop, so clicks still land. Multi-touch is tracked as one gesture: if
 * the tracked pointer lifts while another pressed pointer remains, tracking
 * passes to a remaining pointer instead of ending the guard.
 */
private fun Modifier.blockSheetDrag(): Modifier = this
    .nestedScroll(SheetScrollDragBlocker)
    .pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
            var trackedId = down.id
            var slop = sheetPointerSlop(down.type, viewConfiguration.touchSlop)
            var vertical = 0f
            var blocking = false
            val pressed = mutableSetOf(down.id)
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                for (change in event.changes) {
                    if (change.pressed) pressed += change.id else pressed -= change.id
                }
                var change = event.changes.firstOrNull { it.id == trackedId }
                if (change == null || !change.pressed) {
                    // The tracked pointer lifted (or vanished): keep guarding
                    // with any remaining pressed pointer, only finish once the
                    // whole gesture is up.
                    val nextId = pressed.firstOrNull { it != trackedId } ?: pressed.firstOrNull()
                    if (nextId == null) break
                    trackedId = nextId
                    change = event.changes.firstOrNull { it.id == nextId }
                    if (change == null) {
                        if (blocking) {
                            for (c in event.changes) if (!c.isConsumed) c.consume()
                        }
                        continue
                    }
                    slop = sheetPointerSlop(change.type, viewConfiguration.touchSlop)
                    if (!blocking) vertical = 0f
                }
                if (!blocking && !change.isConsumed) {
                    vertical += change.positionChange().y
                    if (abs(vertical) >= slop) blocking = true
                }
                if (blocking) {
                    for (c in event.changes) if (!c.isConsumed) c.consume()
                }
            }
        }
    }

/**
 * Applies the bottom safe-drawing inset and, only when the measured content
 * fills the available height (full-height or tall scrollable sheets), the top
 * safe-drawing inset. Measuring against `maxHeight - topInset` first means a
 * short sheet keeps its compact height, while a full-height/tall sheet gets
 * top padding inside the blocked wrapper (so the surface still reaches y=0
 * and the drag blocker covers the inset).
 */
@Composable
private fun Modifier.sheetSafeDrawingInsets(): Modifier {
    val density = LocalDensity.current
    val topInset = WindowInsets.safeDrawing.only(WindowInsetsSides.Top).getTop(density)
    return layout { measurable, constraints ->
        val available = if (constraints.hasBoundedHeight) {
            (constraints.maxHeight - topInset).coerceAtLeast(0)
        } else {
            Constraints.Infinity
        }
        val childConstraints = if (constraints.hasBoundedHeight) {
            constraints.copy(maxHeight = maxOf(available, constraints.minHeight))
        } else {
            constraints
        }
        val placeable = measurable.measure(childConstraints)
        val topPadding = sheetTopInsetPaddingPx(
            childHeightPx = placeable.height,
            maxHeightPx = if (constraints.hasBoundedHeight) constraints.maxHeight else Constraints.Infinity,
            topInsetPx = topInset,
        )
        val maxHeight = if (constraints.hasBoundedHeight) constraints.maxHeight else Constraints.Infinity
        val height = (placeable.height + topPadding).coerceIn(constraints.minHeight, maxHeight)
        layout(placeable.width, height) {
            placeable.place(0, topPadding)
        }
    }
}

/**
 * Animates a sheet to Hidden and then delivers [onDismissRequest], mirroring
 * M3's animate-to-dismiss contract. The returned lambda is safe to call more
 * than once: the first call starts one hide and the callback is delivered at
 * most once. Sheets with their own header button can use this so their close
 * animation matches the wrapper X.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberAnimatedSheetDismiss(
    sheetState: SheetState,
    onDismissRequest: () -> Unit,
    enabled: Boolean = true,
): () -> Unit {
    val scope = rememberCoroutineScope()
    val currentOnDismiss = rememberUpdatedState(onDismissRequest)
    val started = remember { mutableStateOf(false) }
    val delivered = remember { mutableStateOf(false) }
    return remember(sheetState, enabled) {
        {
            if (enabled && !started.value && !delivered.value) {
                started.value = true
                scope.launch {
                    try {
                        sheetState.hide()
                    } finally {
                        if (!sheetState.isVisible && !delivered.value) {
                            delivered.value = true
                            currentOnDismiss.value()
                        }
                        // Hide was cancelled before reaching Hidden: allow a
                        // retry. Once delivered, the sheet is leaving
                        // composition and must not invoke the callback again.
                        if (sheetState.isVisible && !delivered.value) {
                            started.value = false
                        }
                    }
                }
            }
        }
    }
}

/**
 * The shared Material 3 modal bottom sheet: no drag handle, a pinned top-end
 * X button as the explicit dismiss affordance (sheets whose own header already
 * has a close/done control pass [showCloseButton] = false), and drag gestures
 * swallowed so scrolling inside a sheet (including at the top of a list, over
 * blank content, or starting in the bottom safe-drawing inset strip) never
 * moves or dismisses it.
 *
 * Outside-tap and Back still go through ModalBottomSheet's standard
 * animate-to-Hidden contract. The wrapper X animates `sheetState.hide()` and
 * then calls [onDismissRequest] (see [rememberAnimatedSheetDismiss]), honoring
 * [closeEnabled] and delivering the callback at most once even if another
 * dismiss path completes during the animation.
 *
 * Material 3 1.3.1 has no `sheetGesturesEnabled` parameter. Rejecting Hidden
 * through `confirmValueChange` would stop drag-settle, but ModalBottomSheet
 * routes its scrim tap through the same gate (`animateToDismiss` checks
 * `confirmValueChange(Hidden)`), silently breaking outside-tap dismissal and
 * leaving a dead "Close sheet" accessibility action. Consuming the gesture at
 * the pointer and nested-scroll layers instead leaves scrim and Back intact.
 *
 * Insets: ModalBottomSheet's default `contentWindowInsets` pads only the bottom
 * (`safeDrawing.only(Bottom)`) inside its surface — outside the drag blocker —
 * and never pads the top, so full-height/tall sheets put their X or title
 * under the status bar/cutout and a drag starting in the bottom inset strip
 * could still move the sheet. This wrapper clears `contentWindowInsets` and
 * applies bottom and horizontal (side-cutout) safe-drawing padding inside the
 * blocked wrapper (covering the inset strip) plus top safe-drawing padding
 * when content fills the height (short sheets stay compact; full-height/tall
 * sheets clear the status bar).
 *
 * Keyboard avoidance (L-01/G-02/G-03): the wrapper also consumes the IME inset
 * with `imePadding()`, so every sheet's content is measured above the soft
 * keyboard. A full-height sheet therefore hands its `BoxWithConstraints` the
 * keyboard-shrunk height, letting compact-header decisions observe the real
 * usable height and keeping fields and actions scrollable above the IME.
 *
 * [sheetState] must be created with `skipPartiallyExpanded = true` (the
 * default), which [SheetScrollDragBlocker] relies on; see its comment.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    closeEnabled: Boolean = true,
    showCloseButton: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val currentOnDismiss = rememberUpdatedState(onDismissRequest)
    val delivered = remember { mutableStateOf(false) }
    val deliverOnce: () -> Unit = remember {
        {
            if (!delivered.value) {
                delivered.value = true
                currentOnDismiss.value()
            }
        }
    }
    val closeSheet = rememberAnimatedSheetDismiss(sheetState, deliverOnce, closeEnabled)

    ModalBottomSheet(
        onDismissRequest = deliverOnce,
        modifier = modifier,
        sheetState = sheetState,
        containerColor = containerColor,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .blockSheetDrag()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal,
                    ),
                )
                .imePadding()
                .sheetSafeDrawingInsets(),
        ) {
            if (showCloseButton) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 4.dp, top = 4.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = closeSheet,
                        enabled = closeEnabled,
                        modifier = Modifier.size(48.dp),
                        colors = IconButtonDefaults.iconButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_close),
                            contentDescription = "Close",
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
            content()
        }
    }
}
