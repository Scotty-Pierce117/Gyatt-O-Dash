package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The authoring host's route transition direction: forward home -> chat,
 * back chat -> home, and no slide for same-route/token changes.
 */
class AuthoringHostTest {

    @Test
    fun `authoring route transitions move forward to chat and back to home`() {
        val home = AuthoringRoute.Home
        val chat = AuthoringRoute.Chat(
            conversationId = null,
            initialTarget = ConversationTarget(),
            token = 1,
        )
        assertEquals(1, authoringRouteDirection(home, chat))
        assertEquals(-1, authoringRouteDirection(chat, home))
        assertEquals(0, authoringRouteDirection(chat, chat.copy(token = 2)))
        assertEquals(0, authoringRouteDirection(home, home))
    }
}
