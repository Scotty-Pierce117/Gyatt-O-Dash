package dev.gyattodash.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure AI home conversation-delete rules (#158): only the conversation whose
 * reply is currently running warns before deleting, deleting shows one Undo
 * snackbar whose non-Undo outcomes purge the trash slot, and a newer delete
 * permanently purges the older snackbar's token regardless of IO completion
 * order.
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
        val first = PendingConversationUndo(token = "tok1", title = "First")
        val second = PendingConversationUndo(token = "tok2", title = "Second")
        val startedFresh = beginConversationUndo(previous = null, next = first)
        assertEquals(first, startedFresh.current)
        assertTrue(startedFresh.purgeTokens.isEmpty())

        val replaced = beginConversationUndo(previous = first, next = second)
        assertEquals(second, replaced.current)
        assertEquals(listOf("tok1"), replaced.purgeTokens)
    }

    @Test
    fun `rapid deletes keep user-action order regardless of which IO call finishes first`() {
        val newerFinishesFirst = ConversationUndoSequencer()
        val olderSeq = newerFinishesFirst.beginDelete()
        val newerSeq = newerFinishesFirst.beginDelete()
        val newerUpdate = newerFinishesFirst.completeDelete(newerSeq, "tokNewer", "Newer")
        assertEquals(PendingConversationUndo("tokNewer", "Newer"), newerUpdate.current)
        assertTrue(newerUpdate.purgeTokens.isEmpty())
        val olderLate = newerFinishesFirst.completeDelete(olderSeq, "tokOlder", "Older")
        assertEquals(PendingConversationUndo("tokNewer", "Newer"), olderLate.current)
        assertEquals(listOf("tokOlder"), olderLate.purgeTokens)

        val olderFinishesFirst = ConversationUndoSequencer()
        val firstSeq = olderFinishesFirst.beginDelete()
        val secondSeq = olderFinishesFirst.beginDelete()
        val firstUpdate = olderFinishesFirst.completeDelete(firstSeq, "tokFirst", "First")
        assertEquals(PendingConversationUndo("tokFirst", "First"), firstUpdate.current)
        assertTrue(firstUpdate.purgeTokens.isEmpty())
        val replaced = olderFinishesFirst.completeDelete(secondSeq, "tokSecond", "Second")
        assertEquals(PendingConversationUndo("tokSecond", "Second"), replaced.current)
        assertEquals(listOf("tokFirst"), replaced.purgeTokens)
    }

    @Test
    fun `a finished undo owner is never purged by a later delete`() {
        val sequencer = ConversationUndoSequencer()
        val firstSeq = sequencer.beginDelete()
        val first = sequencer.completeDelete(firstSeq, "tok1", "First")
        sequencer.clearOwner(first.current!!)
        val secondSeq = sequencer.beginDelete()
        val second = sequencer.completeDelete(secondSeq, "tok2", "Second")
        assertEquals(PendingConversationUndo("tok2", "Second"), second.current)
        assertTrue(second.purgeTokens.isEmpty())
    }

    @Test
    fun `undo restore outcome still runs when the screen coroutine is cancelled`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val restored = CompletableDeferred<ConversationRestoreResult>()
        val job = launch(Dispatchers.Default) {
            try {
                started.complete(Unit)
                awaitCancellation()
            } catch (e: CancellationException) {
                try {
                    applyConversationUndoOutcome(
                        disposition = ConversationUndoDisposition.Restore,
                        restore = {
                            ConversationRestoreResult.Ok("conv-1").also(restored::complete)
                        },
                        purge = {},
                    )
                } catch (_: CancellationException) {
                }
            }
        }
        started.await()
        job.cancelAndJoin()
        assertEquals(ConversationRestoreResult.Ok("conv-1"), restored.await())
    }

    @Test
    fun `non-undo purge outcome still runs when the snackbar leaves composition`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val purged = CompletableDeferred<Boolean>()
        val job = launch(Dispatchers.Default) {
            try {
                started.complete(Unit)
                awaitCancellation()
            } catch (e: CancellationException) {
                try {
                    applyConversationUndoOutcome(
                        disposition = ConversationUndoDisposition.Purge,
                        restore = { ConversationRestoreResult.Failed("restore must not run") },
                        purge = { purged.complete(true) },
                    )
                } catch (_: CancellationException) {
                }
            }
        }
        started.await()
        job.cancelAndJoin()
        assertTrue(purged.await())
        assertFalse(purged.isCancelled)
    }
}
