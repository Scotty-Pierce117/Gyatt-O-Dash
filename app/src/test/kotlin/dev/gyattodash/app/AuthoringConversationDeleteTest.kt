package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure AI home conversation-delete rules (#158): only the conversation whose
 * reply is currently running warns before deleting, deleting shows one Undo
 * snackbar whose non-Undo outcomes purge the trash slot, and a newer delete
 * permanently purges the older snackbar's token.
 */
class AuthoringConversationDeleteTest {

    @Test
    fun `delete warns only when the target conversation has the active running reply`() {
        assertEquals(
            ConversationDeleteGate.WarnRunningReply,
            conversationDeleteGate(activeReplyConversationId = "conv-1", targetId = "conv-1"),
        )
        assertEquals(
            ConversationDeleteGate.DeleteNow,
            conversationDeleteGate(activeReplyConversationId = "conv-1", targetId = "conv-2"),
        )
        assertEquals(
            ConversationDeleteGate.DeleteNow,
            conversationDeleteGate(activeReplyConversationId = null, targetId = "conv-1"),
        )
    }

    @Test
    fun `delete snackbar message names the conversation title`() {
        assertEquals("Deleted \"Track Dash\"", conversationDeletedMessage("Track Dash"))
    }

    @Test
    fun `only an Undo action restores while dismiss timeout and action-less outcomes purge`() {
        assertEquals(ConversationUndoDisposition.Restore, conversationUndoDisposition(actionPerformed = true))
        assertEquals(ConversationUndoDisposition.Purge, conversationUndoDisposition(actionPerformed = false))
    }

    @Test
    fun `a newer delete replaces the snackbar and permanently purges the older token`() {
        val first = PendingConversationUndo(token = "tok1", conversationId = "c1", title = "First")
        val second = PendingConversationUndo(token = "tok2", conversationId = "c2", title = "Second")
        val startedFresh = beginConversationUndo(previous = null, next = first)
        assertEquals(first, startedFresh.current)
        assertTrue(startedFresh.purgeTokens.isEmpty())

        val replaced = beginConversationUndo(previous = first, next = second)
        assertEquals(second, replaced.current)
        assertEquals(listOf("tok1"), replaced.purgeTokens)
    }
}
