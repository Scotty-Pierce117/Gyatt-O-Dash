package dev.gyattodash.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pure helpers for **refusal notices** and the **repair prompt** (Spec #172).
 *
 * A refusal is a validation refusal of a model-authored gauge or dashboard:
 * its visible notice is uniform, it persists structured [ConversationRefusal]
 * metadata so **Ask AI to fix** survives reopening, and only the newest
 * unresolved refusal notice is actionable.
 */
object AuthoringRefusal {
    /** Uniform visible text of a **refusal notice**. */
    fun noticeText(error: String): String = "The design was refused: $error"

    /**
     * Kind-specific **repair prompt** sent by **Ask AI to fix**. It names the
     * gauge or dashboard design and the exact validation error and does not
     * repeat the rejected reply (already in provider history).
     */
    fun repairPrompt(error: String, kind: ConversationTargetKind): String {
        val subject = when (kind) {
            ConversationTargetKind.GAUGE -> "The gauge design"
            ConversationTargetKind.DASHBOARD -> "The dashboard design"
            ConversationTargetKind.UNSET ->
                throw IllegalArgumentException("A repair prompt needs a gauge or dashboard refusal.")
        }
        return "$subject was refused by validation: $error\n\n" +
            "Fix the design and return the complete corrected JSON document only."
    }

    /**
     * Persists a **refusal notice** (uniform visible text + structured refusal
     * metadata) into [conversationId] off the main thread. Returns the updated
     * conversation, or null when there is no conversation or the write fails
     * so the caller can show the uniform notice text ephemerally.
     */
    suspend fun persistNotice(
        conversations: AuthoringConversations,
        conversationId: String?,
        refusal: ConversationRefusal,
    ): Conversation? {
        val id = conversationId ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                conversations.appendMessage(
                    id,
                    ConversationRole.NOTICE,
                    noticeText(refusal.error),
                    refusal = refusal,
                )
            }.getOrNull()
        }
    }

    /**
     * The actionable **refusal notice** in [messages]: the newest notice that
     * carries refusal metadata and has no later USER or ASSISTANT turn.
     * Trailing NOTICE rows do not hide it; an older refusal superseded by a
     * later turn is never returned.
     */
    fun actionableRefusal(messages: List<ConversationMessage>): ConversationMessage? {
        val start = messages.indexOfLast {
            it.role == ConversationRole.USER || it.role == ConversationRole.ASSISTANT
        } + 1
        for (index in messages.lastIndex downTo start) {
            val message = messages[index]
            if (message.role == ConversationRole.NOTICE && message.refusal != null) {
                return message
            }
        }
        return null
    }

    /** Whether the message with [messageId] is the one actionable refusal notice. */
    fun isActionableRefusal(messages: List<ConversationMessage>, messageId: String): Boolean =
        actionableRefusal(messages)?.id == messageId

    /**
     * Classifies a chat result: only a validation refusal ([AuthoringChat.SendResult.Refused])
     * carries structured refusal metadata; no-JSON, provider, cancellation and
     * candidate outcomes stay ordinary.
     */
    fun refusalOf(result: AuthoringChat.SendResult): ConversationRefusal? =
        when (result) {
            is AuthoringChat.SendResult.Refused ->
                ConversationRefusal(error = result.message, kind = result.kind)
            else -> null
        }
}
