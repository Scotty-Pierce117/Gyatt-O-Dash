package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure auto-scroll policy for the authoring chat transcript (issue #103):
 * sending a prompt pins the newest rows, streaming growth keeps the tail
 * visible even past viewport height, user-scrolled-up stays put, and empty /
 * notice transitions behave predictably.
 */
class AuthoringChatScrollTest {

    private val bottom = ChatScrollLayout(
        totalItems = 4,
        lastVisibleIndex = 3,
        lastVisibleBottom = 1000,
        viewportEnd = 1000,
        canScrollForward = false,
    )

    private val following = ChatScrollState(following = true)
    private val unfollowed = ChatScrollState(following = false)

    @Test
    fun `sending a prompt pins and scrolls to the newest rows even from a stale bottom layout`() {
        // Old layout still reports the bottom, as it does before the new
        // streaming rows are composed; send must still request a scroll.
        val action = AuthoringChatScroll.step(
            state = following,
            observation = ChatScrollObservation(
                layout = bottom,
                sentPrompt = true,
            ),
        )
        assertTrue(action.scrollToBottom)
        assertTrue(action.state.following)

        // Once the new user/assistant rows exist below the viewport, the
        // next frame keeps scrolling to them.
        val withRows = AuthoringChatScroll.step(
            state = action.state,
            observation = ChatScrollObservation(
                layout = bottom.copy(
                    totalItems = 6,
                    canScrollForward = true,
                ),
            ),
        )
        assertTrue(withRows.scrollToBottom)
        assertTrue(withRows.state.following)
    }

    @Test
    fun `sending a prompt re-pins a chat the user had scrolled up earlier`() {
        val action = AuthoringChatScroll.step(
            state = unfollowed,
            observation = ChatScrollObservation(
                layout = bottom.copy(canScrollForward = true),
                sentPrompt = true,
            ),
        )
        assertTrue(action.scrollToBottom)
        assertTrue(action.state.following)
    }

    @Test
    fun `streaming growth scrolls while the last bubble is taller than the viewport`() {
        // Last item is the visible last index, but its bottom extends past the
        // viewport: the old index-only nearBottom plus top-aligned
        // scrollToItem hid the tail of a long reply.
        val tall = ChatScrollLayout(
            totalItems = 2,
            lastVisibleIndex = 1,
            lastVisibleBottom = 2600,
            viewportEnd = 1000,
            canScrollForward = true,
        )
        assertFalse(AuthoringChatScroll.isAtBottom(tall))

        val firstGrowth = AuthoringChatScroll.step(
            state = following,
            observation = ChatScrollObservation(layout = tall),
        )
        assertTrue(firstGrowth.scrollToBottom)
        assertTrue(firstGrowth.state.following)

        // Further token growth keeps the transcript following the bottom.
        val moreGrowth = AuthoringChatScroll.step(
            state = firstGrowth.state,
            observation = ChatScrollObservation(
                layout = tall.copy(lastVisibleBottom = 3200),
            ),
        )
        assertTrue(moreGrowth.scrollToBottom)
        assertTrue(moreGrowth.state.following)

        // At the real end there is nothing left to do.
        val settled = AuthoringChatScroll.step(
            state = moreGrowth.state,
            observation = ChatScrollObservation(
                layout = tall.copy(
                    lastVisibleBottom = 1000,
                    canScrollForward = false,
                ),
            ),
        )
        assertFalse(settled.scrollToBottom)
        assertTrue(settled.state.following)
    }

    @Test
    fun `streaming growth does not yank back a user who scrolled up`() {
        val scrolledAway = ChatScrollLayout(
            totalItems = 4,
            lastVisibleIndex = 2,
            lastVisibleBottom = 900,
            viewportEnd = 1000,
            canScrollForward = true,
        )
        // User drags up away from the bottom.
        val dragging = AuthoringChatScroll.step(
            state = following,
            observation = ChatScrollObservation(
                layout = scrolledAway,
                userScrolling = true,
            ),
        )
        assertFalse(dragging.scrollToBottom)
        assertFalse(dragging.state.following)

        // Reply streams in below; the reader stays where they scrolled.
        val streaming = AuthoringChatScroll.step(
            state = dragging.state,
            observation = ChatScrollObservation(
                layout = scrolledAway.copy(
                    totalItems = 6,
                    lastVisibleBottom = 3000,
                ),
            ),
        )
        assertFalse(streaming.scrollToBottom)
        assertFalse(streaming.state.following)

        // New notice / completion state changes also leave them alone.
        val notice = AuthoringChatScroll.step(
            state = streaming.state,
            observation = ChatScrollObservation(
                layout = scrolledAway.copy(totalItems = 7),
            ),
        )
        assertFalse(notice.scrollToBottom)
        assertFalse(notice.state.following)
    }

    @Test
    fun `scrolling back to the bottom resumes following`() {
        val atBottom = AuthoringChatScroll.step(
            state = unfollowed,
            observation = ChatScrollObservation(
                layout = bottom,
                userScrolling = true,
            ),
        )
        assertFalse(atBottom.scrollToBottom)
        assertTrue(atBottom.state.following)

        // Once released, new streaming growth follows again.
        val growth = AuthoringChatScroll.step(
            state = atBottom.state,
            observation = ChatScrollObservation(
                layout = bottom.copy(
                    lastVisibleBottom = 1400,
                    canScrollForward = true,
                ),
            ),
        )
        assertTrue(growth.scrollToBottom)
        assertTrue(growth.state.following)
    }

    @Test
    fun `near bottom drag keeps following while a far scroll does not`() {
        val nearBottom = bottom.copy(
            lastVisibleBottom = 1020,
            viewportEnd = 1000,
            canScrollForward = true,
        )
        assertTrue(AuthoringChatScroll.isNearBottom(nearBottom))
        val near = AuthoringChatScroll.step(
            state = following,
            observation = ChatScrollObservation(
                layout = nearBottom,
                userScrolling = true,
            ),
        )
        assertTrue(near.state.following)
        assertFalse(near.scrollToBottom)

        val farUp = bottom.copy(
            lastVisibleBottom = 1400,
            viewportEnd = 1000,
            canScrollForward = true,
        )
        assertFalse(AuthoringChatScroll.isNearBottom(farUp))
        val far = AuthoringChatScroll.step(
            state = following,
            observation = ChatScrollObservation(
                layout = farUp,
                userScrolling = true,
            ),
        )
        assertFalse(far.state.following)
        assertFalse(far.scrollToBottom)
    }

    @Test
    fun `empty and new chat has nothing to scroll until a prompt is sent`() {
        val empty = ChatScrollObservation(layout = ChatScrollLayout())
        assertTrue(AuthoringChatScroll.isAtBottom(ChatScrollLayout()))
        val emptyAction = AuthoringChatScroll.step(state = following, observation = empty)
        assertFalse(emptyAction.scrollToBottom)
        assertTrue(emptyAction.state.following)

        val welcome = ChatScrollLayout(
            totalItems = 1,
            lastVisibleIndex = 0,
            lastVisibleBottom = 800,
            viewportEnd = 1000,
        )
        val welcomeAction = AuthoringChatScroll.step(
            state = following,
            observation = ChatScrollObservation(layout = welcome),
        )
        assertFalse(welcomeAction.scrollToBottom)
        assertTrue(welcomeAction.state.following)

        // Sending replaces the welcome row with streaming user + assistant.
        val sent = AuthoringChatScroll.step(
            state = welcomeAction.state,
            observation = ChatScrollObservation(
                layout = welcome,
                sentPrompt = true,
            ),
        )
        assertTrue(sent.scrollToBottom)
        assertEquals(
            ChatScrollState(following = true),
            sent.state,
        )
    }

    @Test
    fun `notices and completion swaps keep following only for readers at the bottom`() {
        // Ephemeral notice appended below the fold while following.
        val notice = AuthoringChatScroll.step(
            state = following,
            observation = ChatScrollObservation(
                layout = bottom.copy(
                    totalItems = 5,
                    lastVisibleIndex = 3,
                    canScrollForward = true,
                ),
            ),
        )
        assertTrue(notice.scrollToBottom)
        assertTrue(notice.state.following)

        // Notice dismissed / streaming rows swapped for committed rows: same
        // promise, no snap if already at the bottom.
        val swapped = AuthoringChatScroll.step(
            state = notice.state,
            observation = ChatScrollObservation(
                layout = bottom.copy(totalItems = 6, lastVisibleIndex = 5),
            ),
        )
        assertFalse(swapped.scrollToBottom)
        assertTrue(swapped.state.following)

        // State-only change while at the bottom does not scroll.
        val stateOnly = AuthoringChatScroll.step(
            state = swapped.state,
            observation = ChatScrollObservation(layout = bottom),
        )
        assertFalse(stateOnly.scrollToBottom)

        // Completion growth for a scrolled-up reader stays put.
        val unfollowedSwap = AuthoringChatScroll.step(
            state = unfollowed,
            observation = ChatScrollObservation(
                layout = bottom.copy(
                    totalItems = 6,
                    canScrollForward = true,
                    lastVisibleBottom = 2400,
                ),
            ),
        )
        assertFalse(unfollowedSwap.scrollToBottom)
        assertFalse(unfollowedSwap.state.following)
    }
}
