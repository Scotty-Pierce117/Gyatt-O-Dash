package dev.gyattodash.app

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collect

/** Plain flag (not snapshot state) masking our own scroll from user detection. */
private class AutoScrollFlag {
    var scrolling: Boolean = false
}

/**
 * Keeps the authoring chat transcript pinned to its newest content (issue
 * #103). Observes the list layout directly so long streaming replies that
 * outgrow the viewport keep their tail visible, and defers every decision to
 * the pure [AuthoringChatScroll] seam.
 */
@Composable
internal fun AuthoringChatAutoScroll(
    listState: LazyListState,
    sendRevision: Int,
    bottomTolerancePx: Int = AuthoringChatScroll.BOTTOM_TOLERANCE_PX,
) {
    val latestSendRevision = rememberUpdatedState(sendRevision)
    val autoScrolling = remember { AutoScrollFlag() }
    LaunchedEffect(listState) {
        var state = ChatScrollState()
        var handledSendRevision = latestSendRevision.value
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            ChatScrollObservation(
                layout = ChatScrollLayout(
                    totalItems = info.totalItemsCount,
                    lastVisibleIndex = last?.index ?: -1,
                    lastVisibleBottom = last?.let { it.offset + it.size } ?: 0,
                    viewportEnd = info.viewportEndOffset,
                    canScrollForward = listState.canScrollForward,
                ),
                userScrolling = listState.isScrollInProgress && !autoScrolling.scrolling,
                sentPrompt = latestSendRevision.value != handledSendRevision,
            )
        }.collect { observation ->
            val action = AuthoringChatScroll.step(state, observation, bottomTolerancePx)
            state = action.state
            if (observation.sentPrompt) handledSendRevision = latestSendRevision.value
            if (action.scrollToBottom) {
                autoScrolling.scrolling = true
                try {
                    scrollTranscriptToBottom(listState)
                } finally {
                    autoScrolling.scrolling = false
                }
            }
        }
    }
}

/**
 * One jump toward the real end of the transcript. Aligning only the last
 * item's top (the old scrollToItem behaviour) left the bottom of a reply that
 * is taller than the viewport off-screen, so once the newest item is laid out
 * we scroll by its remaining overflow. Snapshot-flow collection re-runs this
 * until the list reaches its end.
 */
private suspend fun scrollTranscriptToBottom(listState: LazyListState) {
    val info = listState.layoutInfo
    val total = info.totalItemsCount
    if (total <= 0) return
    val lastIndex = total - 1
    val last = info.visibleItemsInfo.lastOrNull()
    if (last == null || last.index < lastIndex) {
        listState.scrollToItem(lastIndex)
        return
    }
    val overflow = last.offset + last.size - info.viewportEndOffset
    if (overflow > 0) {
        listState.scrollBy(overflow.toFloat())
    } else if (listState.canScrollForward) {
        // Trailing content padding or rounding left a small scrollable tail.
        listState.scrollBy(100_000f)
    }
}
