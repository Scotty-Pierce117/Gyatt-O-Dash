package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The AI author home's conversation-row overflow menu: Rename and Delete live
 * behind one trailing overflow instead of two cramped text buttons, and each
 * routes only to its own dialog.
 */
class AuthoringHomeMenuTest {

    @Test
    fun `conversation overflow offers Rename then Delete`() {
        assertEquals(
            listOf(ConversationRowAction.Rename, ConversationRowAction.Delete),
            ConversationRowMenu.items.map { it.action },
        )
        assertEquals(
            listOf("Rename", "Delete"),
            ConversationRowMenu.items.map { it.label },
        )
    }

    @Test
    fun `conversation row actions route only to their own callback`() {
        var renamed = 0
        var deleted = 0
        routeConversationRowAction(
            ConversationRowAction.Rename,
            rename = { renamed += 1 },
            delete = { deleted += 1 },
        )
        assertEquals(1, renamed)
        assertEquals(0, deleted)

        routeConversationRowAction(
            ConversationRowAction.Delete,
            rename = { renamed += 1 },
            delete = { deleted += 1 },
        )
        assertEquals(1, renamed)
        assertEquals(1, deleted)
    }
}
