package dev.gyattodash.app

/**
 * Pure auto-scroll policy for the authoring chat transcript (issue #103).
 *
 * The Compose layer only feeds a layout snapshot plus the user's scroll/send
 * intent into [AuthoringChatScroll.step]. Nothing here imports Compose or
 * Android types, so the whole decision table runs on the plain JVM.
 */

/**
 * A snapshot of the transcript list layout.
 *
 * [lastVisibleBottom] and [viewportEnd] use the same pixel (or test) unit;
 * [canScrollForward] is the list's own "more content below" signal, which
 * stays accurate even when the newest bubble is taller than the viewport.
 */
data class ChatScrollLayout(
    val totalItems: Int = 0,
    val lastVisibleIndex: Int = -1,
    val lastVisibleBottom: Int = 0,
    val viewportEnd: Int = 0,
    val canScrollForward: Boolean = false,
)

/** State that survives individual layout frames. */
data class ChatScrollState(
    /** True while new content should keep the newest bubble pinned on screen. */
    val following: Boolean = true,
)

/** One frame/event observation handed to [AuthoringChatScroll.step]. */
data class ChatScrollObservation(
    val layout: ChatScrollLayout = ChatScrollLayout(),
    /** True while the user is dragging or flinging the transcript. */
    val userScrolling: Boolean = false,
    /** True on the observation that carries a freshly sent prompt. */
    val sentPrompt: Boolean = false,
)

/** The policy outcome for one observation. */
data class ChatScrollAction(
    val state: ChatScrollState,
    val scrollToBottom: Boolean,
)

/**
 * Chat auto-scroll state machine.
 *
 * The transcript follows new content until the user deliberately scrolls away
 * from the bottom. Streaming growth, notice changes and completion row swaps
 * must not clear that flag on their own; only user scroll position does.
 * Sending a prompt re-pins the transcript, and an empty/new chat has nothing
 * to scroll yet.
 */
object AuthoringChatScroll {
    /** Slack that still counts as "near the bottom" for user scroll gestures. */
    const val BOTTOM_TOLERANCE_PX: Int = 48

    /** True when the list is sitting at the logical end of its content. */
    fun isAtBottom(layout: ChatScrollLayout): Boolean {
        if (layout.totalItems <= 0) return true
        if (layout.canScrollForward) return false
        return layout.lastVisibleIndex >= layout.totalItems - 1
    }

    /**
     * True when the newest item is visible at the bottom, allowing a small
     * slack while the user drags. Content growth still overrides this for
     * following (see [step]) so a tall streaming reply cannot hide its tail.
     */
    fun isNearBottom(
        layout: ChatScrollLayout,
        tolerancePx: Int = BOTTOM_TOLERANCE_PX,
    ): Boolean {
        if (layout.totalItems <= 0) return true
        if (!layout.canScrollForward) return true
        if (layout.lastVisibleIndex < layout.totalItems - 1) return false
        return layout.lastVisibleBottom <= layout.viewportEnd + tolerancePx
    }

    fun step(
        state: ChatScrollState,
        observation: ChatScrollObservation,
        tolerancePx: Int = BOTTOM_TOLERANCE_PX,
    ): ChatScrollAction {
        val layout = observation.layout
        if (layout.totalItems <= 0) {
            return ChatScrollAction(
                state = ChatScrollState(following = !observation.userScrolling),
                scrollToBottom = false,
            )
        }
        val nearBottom = isNearBottom(layout, tolerancePx)
        val atBottom = isAtBottom(layout)
        val following = when {
            observation.userScrolling -> nearBottom
            observation.sentPrompt -> true
            nearBottom -> true
            else -> state.following
        }
        val shouldScroll = !observation.userScrolling &&
            following &&
            (observation.sentPrompt || !atBottom)
        return ChatScrollAction(
            state = ChatScrollState(following = following),
            scrollToBottom = shouldScroll,
        )
    }
}
