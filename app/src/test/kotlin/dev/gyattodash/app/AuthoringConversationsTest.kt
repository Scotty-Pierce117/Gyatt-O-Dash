package dev.gyattodash.app

import dev.gyattodash.decoder.LlmMessage
import java.io.File
import java.nio.file.Files
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app-private conversation/history store (#77), pure JVM on a temp dir. */
class AuthoringConversationsTest {

    private fun tempRoot(): File = Files.createTempDirectory("authoring-conversations").toFile()

    private fun <T : Any> present(value: T?): T {
        assertNotNull(value)
        return value!!
    }

    @Test
    fun `create list load auto-title update and rename round-trip through JSON`() {
        val root = tempRoot()
        var clock = 1_000L
        val store = AuthoringConversations(root) { clock }

        val lineage = ConversationTarget(
            kind = ConversationTargetKind.GAUGE,
            linkedEntryId = "entry-1",
            linkedName = "Oil Pressure Dial",
            currentDesignJson = """{"schema_version":2}""",
        )
        val first = store.create(target = lineage, title = "Custom title")
        assertEquals("Custom title", first.title)
        assertEquals(ConversationTargetKind.GAUGE, first.target.kind)
        assertEquals("entry-1", first.linkedEntryId)
        assertEquals("Oil Pressure Dial", first.linkedName)
        assertEquals("""{"schema_version":2}""", first.currentDesignJson)

        clock = 2_000L
        val second = store.create()
        assertEquals(AuthoringConversations.DEFAULT_TITLE, second.title)
        val titled = present(
            store.appendMessage(
                second.id,
                ConversationRole.USER,
                "  Make an oil pressure dial for my turbo Miata with warning lights  ",
            ),
        )
        assertTrue(titled.title.length <= AuthoringConversations.AUTO_TITLE_LENGTH)
        assertTrue(titled.title.startsWith("Make an oil pressure dial"))
        assertTrue(titled.title.endsWith("…"))
        assertEquals(2_000L, titled.updatedAt)

        val userMessage = titled.messages.single()
        clock = 3_000L
        val withAssistant = present(
            store.appendMessage(
                second.id,
                ConversationRole.ASSISTANT,
                "Here is the gauge JSON",
                thinking = "reasoning summary",
                reasoningMeta = """{"provider":"anthropic","data":[]}""",
            ),
        )
        assertEquals(2, withAssistant.messages.size)
        assertEquals(ConversationRole.ASSISTANT, withAssistant.messages[1].role)
        assertEquals("reasoning summary", withAssistant.messages[1].thinking)
        assertEquals("""{"provider":"anthropic","data":[]}""", withAssistant.messages[1].reasoningMeta)

        clock = 4_000L
        val updated = present(
            store.updateMessage(second.id, userMessage.id) { it.copy(content = "Edited prompt") },
        )
        assertEquals("Edited prompt", updated.messages[0].content)
        assertEquals(4_000L, updated.updatedAt)

        clock = 5_000L
        val renamed = present(store.rename(second.id, "  Miata dial  "))
        assertEquals("Miata dial", renamed.title)

        // Newest-first by updatedAt.
        val summaries = store.list()
        assertEquals(listOf(second.id, first.id), summaries.map { it.id })
        assertEquals(2, summaries[0].messageCount)
        assertEquals(ConversationTargetKind.UNSET, summaries[0].targetKind)
        assertEquals(ConversationTargetKind.GAUGE, summaries[1].targetKind)

        // Reopen through a fresh store instance.
        val reloaded = present(AuthoringConversations(root).load(second.id))
        assertEquals("Miata dial", reloaded.title)
        assertEquals(2, reloaded.messages.size)
        assertEquals("Edited prompt", reloaded.messages[0].content)
        assertEquals("reasoning summary", reloaded.messages[1].thinking)
        assertEquals("""{"provider":"anthropic","data":[]}""", reloaded.messages[1].reasoningMeta)

        val loadedFirst = present(store.load(first.id))
        assertEquals(lineage, loadedFirst.target)
        // Atomic writes leave no temp sidecar behind.
        assertFalse(File(root, "${second.id}/conversation.json.tmp").exists())
    }

    @Test
    fun `images are stored under the conversation folder read back for requests and deleted with it`() {
        val root = tempRoot()
        val store = AuthoringConversations(root) { 100L }
        val conversation = store.create(title = "Photos")
        val bytes = byteArrayOf(1, 2, 3, 4, 5)
        val attachment = present(
            store.storeImage(
                conversation.id,
                bytes,
                mimeType = "image/jpeg",
                fileName = "photo.jpg",
                thumbnailPath = "thumb.jpg",
            ),
        )
        assertTrue(attachment.fileName.endsWith(".jpg"))
        assertEquals("photo.jpg", attachment.originalName)
        assertEquals("image/jpeg", attachment.mimeType)
        assertEquals("thumb.jpg", attachment.thumbnailPath)

        val storedFile = present(store.imageFile(conversation.id, attachment))
        assertTrue(storedFile.isFile)
        assertTrue(storedFile.parentFile!!.name == "images")
        assertArrayEquals(bytes, store.readImage(conversation.id, attachment))

        val llmAttachments = store.readLlmAttachments(conversation.id, listOf(attachment))
        assertEquals(1, llmAttachments.size)
        assertEquals("image/jpeg", llmAttachments[0].mimeType)
        assertEquals(Base64.getEncoder().encodeToString(bytes), llmAttachments[0].base64)

        val message = present(
            store.appendMessage(
                conversation.id,
                ConversationRole.USER,
                "Analyze this",
                attachments = listOf(attachment),
            ),
        ).messages.single()
        assertEquals("Analyze this", message.content)
        val history = store.llmHistory(conversation.id, present(store.load(conversation.id)))
        assertEquals(1, history.size)
        assertEquals("user", history[0].role)
        assertEquals(1, history[0].attachments.size)
        assertEquals(Base64.getEncoder().encodeToString(bytes), history[0].attachments[0].base64)

        // A missing conversation cannot receive images.
        assertNull(store.storeImage("missing", bytes, "image/png"))

        val dir = File(root, conversation.id)
        assertTrue(dir.isDirectory)
        assertTrue(store.delete(conversation.id))
        assertFalse(dir.exists())
        assertFalse(storedFile.exists())
        assertNull(store.load(conversation.id))
        assertTrue(store.list().isEmpty())
        assertFalse(store.delete(conversation.id))
        assertNull(store.load("../escape"))
    }

    @Test
    fun `notices stay in the transcript but are excluded from provider history`() {
        val root = tempRoot()
        val store = AuthoringConversations(root) { 10L }
        val conversation = store.create()
        store.appendMessage(conversation.id, ConversationRole.USER, "Hi")
        store.appendMessage(conversation.id, ConversationRole.NOTICE, "The gauge was refused.")
        store.appendMessage(conversation.id, ConversationRole.ASSISTANT, "Sorry")
        val loaded = present(store.load(conversation.id))
        assertEquals(3, loaded.messages.size)
        val history = store.llmHistory(conversation.id, loaded)
        assertEquals(2, history.size)
        assertEquals(
            listOf(LlmMessage.user("Hi"), LlmMessage.assistant("Sorry")),
            history,
        )
    }

    @Test
    fun `name helpers suggest from candidate name or fallback and collapse auto titles`() {
        assertEquals("Track Dash", AuthoringConversations.suggestedName("  Track Dash  ", "fallback"))
        assertEquals("fallback", AuthoringConversations.suggestedName("", "fallback"))
        assertEquals("Design", AuthoringConversations.suggestedName(null, null))
        val longName = "x".repeat(80)
        assertEquals(64, AuthoringConversations.suggestedName(longName, null).length)
        assertEquals("one two three", AuthoringConversations.autoTitle("  one\n two\tthree "))
        assertEquals(40, AuthoringConversations.autoTitle("a".repeat(100)).length)
        assertEquals("", AuthoringConversations.autoTitle("   "))
    }
}
