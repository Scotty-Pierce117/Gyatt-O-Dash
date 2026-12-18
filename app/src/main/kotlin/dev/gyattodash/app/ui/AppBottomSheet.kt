package dev.gyattodash.app

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * The nested-scroll hook Material 3 1.3.1's ModalBottomSheet puts on its
 * surface (`ConsumeSwipeWithinBottomSheetBoundsNestedScrollConnection`) drags
 * the sheet whenever a scrollable child cannot consume a downward drag or
 * fling. Because this connection sits inside the content, closer to the
 * scrollable, consuming the leftover here keeps the sheet anchored while
 * leaving the child's scrolling untouched.
 */
private val SheetScrollDragBlocker = object : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset = available

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = available
}

/**
 * ModalBottomSheet 1.3.1 also puts a raw vertical `draggable` on the surface
 * itself, so a drag over non-scrollable content would move the sheet (and on
 * release its settle path could target Hidden). Wait for descendants to handle
 * the gesture in the Main pass, then swallow any unconsumed vertical drag once
 * it passes touch slop, before the ancestor draggable sees it. A scrollable or
 * draggable child consumes its own movement and is unaffected; taps never move
 * past slop, so clicks still land.
 */
private fun Modifier.blockSheetDrag(): Modifier = this
    .nestedScroll(SheetScrollDragBlocker)
    .pointerInput(Unit) {
        val touchSlop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
            var vertical = 0f
            var blocking = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                if (!blocking && !change.isConsumed) {
                    vertical += change.positionChange().y
                    if (abs(vertical) >= touchSlop) blocking = true
                }
                if (blocking && !change.isConsumed) change.consume()
            }
        }
    }

/**
 * The shared Material 3 modal bottom sheet: no drag handle, a pinned top-end
 * X button as the explicit dismiss affordance, and drag gestures swallowed so
 * scrolling inside a sheet (including at the top of a list or over blank
 * content) never moves or dismisses it. Outside-tap and Back still dismiss
 * through the standard ModalBottomSheet contract; X calls the same
 * [onDismissRequest] callback.
 *
 * Material 3 1.3.1 has no `sheetGesturesEnabled` parameter. Rejecting Hidden
 * through `confirmValueChange` would stop drag-settle, but ModalBottomSheet
 * routes its scrim tap through the same gate (`animateToDismiss` checks
 * `confirmValueChange(Hidden)`), silently breaking outside-tap dismissal and
 * leaving a dead "Close sheet" accessibility action. Consuming the gesture at
 * the pointer and nested-scroll layers instead leaves scrim and Back intact.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    closeEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        containerColor = containerColor,
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .blockSheetDrag(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 4.dp, top = 4.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onDismissRequest,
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
            content()
        }
    }
}
