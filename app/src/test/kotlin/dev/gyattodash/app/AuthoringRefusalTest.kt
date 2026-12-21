package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure refusal-notice helpers for Spec #172: uniform notice text, kind-specific
 * **repair prompt** templates, and the latest-unresolved **refusal notice**
 * selection that drives the **Ask AI to fix** action.
 */
class AuthoringRefusalTest {

    private fun notice(id: String, refusal: ConversationRefusal?, content: String = "notice") =
        ConversationMessage(
            id = id,
            role = ConversationRole.NOTICE,
            content = content,
            refusal = refusal,
        )

    private fun turn(id: String, role: ConversationRole, content: String = "text") =
        ConversationMessage(id = id, role = role, content = content)

    private fun refusal(
        error: String,
        kind: ConversationTargetKind = ConversationTargetKind.GAUGE,
    ) = ConversationRefusal(error = error, kind = kind)

    @Test
    fun `notice text uses the exact validation error after the uniform prefix`() {
        assertEquals(
            "The design was refused: range max must be finite",
            AuthoringRefusal.noticeText("range max must be finite"),
        )
    }

    @Test
    fun `repair prompt templates name the gauge and dashboard and ask for the complete corrected JSON only`() {
        assertEquals(
            "The gauge design was refused by validation: warn must be <= 100\n\n" +
                "Fix the design and return the complete corrected JSON document only.",
            AuthoringRefusal.repairPrompt(
                error = "warn must be <= 100",
                kind = ConversationTargetKind.GAUGE,
            ),
        )
        assertEquals(
            "The dashboard design was refused by validation: missing channels\n\n" +
                "Fix the design and return the complete corrected JSON document only.",
            AuthoringRefusal.repairPrompt(
                error = "missing channels",
                kind = ConversationTargetKind.DASHBOARD,
            ),
        )
    }

    @Test
    fun `refusal notices and repair prompts reject an unset kind`() {
        val refusal = runCatching {
            ConversationRefusal("schema_version must be 2", ConversationTargetKind.UNSET)
        }
        assertTrue(refusal.isFailure)
        val prompt = runCatching {
            AuthoringRefusal.repairPrompt(
                error = "schema_version must be 2",
                kind = ConversationTargetKind.UNSET,
            )
        }
        assertTrue(prompt.isFailure)
    }

    @Test
    fun `latest refusal is actionable while trailing notices do not hide it`() {
        val refused = notice("n1", refusal("bad threshold"))
        val messages = listOf(
            turn("u1", ConversationRole.USER, "Make a gauge"),
            turn("a1", ConversationRole.ASSISTANT, "bad reply"),
            refused,
        )
        assertEquals(refused, AuthoringRefusal.actionableRefusal(messages))
        assertTrue(AuthoringRefusal.isActionableRefusal(messages, refused.id))

        val withTrailingNotice = messages + notice("n2", null, "Stopped.")
        assertEquals(refused, AuthoringRefusal.actionableRefusal(withTrailingNotice))
        assertTrue(AuthoringRefusal.isActionableRefusal(withTrailingNotice, refused.id))
        assertFalse(AuthoringRefusal.isActionableRefusal(withTrailingNotice, "n2"))
    }

    @Test
    fun `a later user or assistant turn supersedes an earlier refusal`() {
        val refused = notice("n1", refusal("bad threshold"))
        val base = listOf(
            turn("u1", ConversationRole.USER, "Make a gauge"),
            turn("a1", ConversationRole.ASSISTANT, "bad reply"),
            refused,
        )
        val answeredByUser = base + turn("u2", ConversationRole.USER, "Try again")
        assertNull(AuthoringRefusal.actionableRefusal(answeredByUser))
        assertFalse(AuthoringRefusal.isActionableRefusal(answeredByUser, refused.id))

        val answeredByAssistant = base + turn("a2", ConversationRole.ASSISTANT, "Fixed reply")
        assertNull(AuthoringRefusal.actionableRefusal(answeredByAssistant))
    }

    @Test
    fun `old plain notices carry no actionable refusal`() {
        val messages = listOf(
            turn("u1", ConversationRole.USER, "Make a gauge"),
            turn("a1", ConversationRole.ASSISTANT, "bad reply"),
            notice("n1", null, "The design was refused: old format"),
        )
        assertNull(AuthoringRefusal.actionableRefusal(messages))
        assertFalse(AuthoringRefusal.isActionableRefusal(messages, "n1"))
        assertNull(AuthoringRefusal.actionableRefusal(emptyList()))
    }

    @Test
    fun `only the newest refusal before a later turn is actionable`() {
        val first = notice("n1", refusal("first error"))
        val second = notice("n2", refusal("second error"))
        val messages = listOf(
            turn("u1", ConversationRole.USER, "Make a gauge"),
            turn("a1", ConversationRole.ASSISTANT, "bad reply"),
            first,
            turn("a2", ConversationRole.ASSISTANT, "fixed reply"),
            notice("n2", refusal("second error")),
            notice("n3", null, "Trailing notice"),
        )
        // `second` is the newest refusal after the last user/assistant turn.
        val newer = listOf(
            turn("u1", ConversationRole.USER, "Make a gauge"),
            turn("a1", ConversationRole.ASSISTANT, "bad reply"),
            first,
            turn("u2", ConversationRole.USER, "Try again"),
            turn("a2", ConversationRole.ASSISTANT, "still bad"),
            second,
            notice("n3", null, "Trailing notice"),
        )
        assertEquals(second, AuthoringRefusal.actionableRefusal(newer))
        assertTrue(AuthoringRefusal.isActionableRefusal(newer, "n2"))
        assertFalse(AuthoringRefusal.isActionableRefusal(newer, "n1"))

        // Two refusals with no intervening user/assistant turn: only the newest.
        val repeated = listOf(
            turn("u1", ConversationRole.USER, "Make a gauge"),
            turn("a1", ConversationRole.ASSISTANT, "bad reply"),
            first,
            second,
        )
        assertEquals(second, AuthoringRefusal.actionableRefusal(repeated))
        assertFalse(AuthoringRefusal.isActionableRefusal(repeated, "n1"))

        // A harder case: a stale refusal before a later turn is not resurrected.
        val stale = listOf(
            turn("u1", ConversationRole.USER, "Make a gauge"),
            first,
            turn("a1", ConversationRole.ASSISTANT, "fixed reply"),
        )
        assertNull(AuthoringRefusal.actionableRefusal(messages + turn("u3", ConversationRole.USER, "Continue")))
        assertNull(AuthoringRefusal.actionableRefusal(stale))
    }

    @Test
    fun `reopened conversation keeps the latest unresolved refusal actionable`() {
        val root = java.nio.file.Files.createTempDirectory("authoring-refusal").toFile()
        val store = AuthoringConversations(root) { 10L }
        val conversation = store.create()
        store.appendMessage(conversation.id, ConversationRole.USER, "Make a gauge")
        store.appendMessage(conversation.id, ConversationRole.ASSISTANT, "bad reply")
        store.appendMessage(
            conversation.id,
            ConversationRole.NOTICE,
            AuthoringRefusal.noticeText("bad threshold"),
            refusal = refusal("bad threshold"),
        )
        val reopened = AuthoringConversations(root).load(conversation.id)!!
        val actionable = AuthoringRefusal.actionableRefusal(reopened.messages)
        assertEquals(AuthoringRefusal.noticeText("bad threshold"), actionable?.content)
        assertEquals(refusal("bad threshold"), actionable?.refusal)
    }

    @Test
    fun `persistNotice appends the uniform notice with refusal metadata and degrades to null`() =
        kotlinx.coroutines.runBlocking {
            val root = java.nio.file.Files.createTempDirectory("persist-refusal").toFile()
            val store = AuthoringConversations(root) { 10L }
            val conversation = store.create()
            val gaugeRefusal = refusal("bad threshold")
            val updated = AuthoringRefusal.persistNotice(store, conversation.id, gaugeRefusal)
            assertEquals(AuthoringRefusal.noticeText("bad threshold"), updated?.messages?.last()?.content)
            assertEquals(gaugeRefusal, updated?.messages?.last()?.refusal)
            val reloaded = AuthoringConversations(root).load(conversation.id)!!
            assertEquals(AuthoringRefusal.noticeText("bad threshold"), reloaded.messages.last().content)
            assertEquals(gaugeRefusal, reloaded.messages.last().refusal)
            assertNull(AuthoringRefusal.persistNotice(store, null, gaugeRefusal))
            assertNull(AuthoringRefusal.persistNotice(store, "missing-conversation", gaugeRefusal))
        }

    @Test
    fun `refusalOf classifies only Refused results as validation refusals`() {
        val gaugeRefusal = AuthoringChat.SendResult.Refused(
            reply = "```json\n{}\n```",
            message = "range max must be finite",
            kind = ConversationTargetKind.GAUGE,
        )
        assertEquals(
            ConversationRefusal("range max must be finite", ConversationTargetKind.GAUGE),
            AuthoringRefusal.refusalOf(gaugeRefusal),
        )
        val dashboardRefusal = AuthoringChat.SendResult.Refused(
            reply = "{}",
            message = "missing channels",
            kind = ConversationTargetKind.DASHBOARD,
        )
        assertEquals(
            ConversationRefusal("missing channels", ConversationTargetKind.DASHBOARD),
            AuthoringRefusal.refusalOf(dashboardRefusal),
        )

        assertNull(AuthoringRefusal.refusalOf(AuthoringChat.SendResult.NoJson("prose", "No JSON.")))
        assertNull(AuthoringRefusal.refusalOf(AuthoringChat.SendResult.Failed("offline")))
        assertNull(AuthoringRefusal.refusalOf(AuthoringChat.SendResult.Cancelled()))
        assertNull(AuthoringRefusal.refusalOf(AuthoringChat.SendResult.NotConfigured("no key")))
        assertNull(
            AuthoringRefusal.refusalOf(
                AuthoringChat.SendResult.Candidate(
                    reply = "{}",
                    gaugeJson = "{}",
                    gaugeName = "Gauge",
                ),
            ),
        )
        assertNull(
            AuthoringRefusal.refusalOf(
                AuthoringChat.SendResult.CandidateDashboard(
                    reply = "{}",
                    dashboardJson = "{}",
                    suggestedName = "Dashboard",
                ),
            ),
        )
    }
}
