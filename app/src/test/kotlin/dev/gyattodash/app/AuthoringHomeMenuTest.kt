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

    @Test
    fun `design card long-press sheet offers exactly save to library save to device and share`() {
        assertEquals(
            listOf(
                DesignCardAction.SaveToLibrary,
                DesignCardAction.SaveToDevice,
                DesignCardAction.Share,
            ),
            DesignCardMenu.items.map { it.action },
        )
        assertEquals(
            listOf("Save to library", "Save to device", "Share"),
            DesignCardMenu.items.map { it.label },
        )
    }

    @Test
    fun `design card actions route only to their own callback`() {
        var library = 0
        var device = 0
        var share = 0
        for (action in DesignCardAction.entries) {
            routeDesignCardAction(
                action,
                saveToLibrary = { library += 1 },
                saveToDevice = { device += 1 },
                share = { share += 1 },
            )
        }
        assertEquals(1, library)
        assertEquals(1, device)
        assertEquals(1, share)
    }
}
