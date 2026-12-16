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

    private val validGaugeJson = """
        {
          "schema_version": 2,
          "id": "g1",
          "name": "  Oil Pressure  ",
          "data": {"channel": "oilPressure", "range": {"min": 0, "max": 120}},
          "renderer": {"id": "analog-dial"}
        }
    """.trimIndent()

    private val validDashboardJson = """
        {
          "kind": "gdash",
          "format_version": 2,
          "min_reader": 2,
          "channels": {},
          "dash": {
            "schema_version": 2,
            "name": "  Track Dash  ",
            "pages": [{"id": "main", "name": "Main", "items": []}]
          },
          "gauges": []
        }
    """.trimIndent()

    @Test
    fun `candidate metadata derives valid gauge and dashboard replies and rejects prose or invalid json`() {
        val gaugeReply = "Sure — here is the gauge:\n```json\n$validGaugeJson\n```"
        assertEquals(
            ConversationCandidate(ConversationTargetKind.GAUGE, "Oil Pressure"),
            ConversationCandidates.derive(gaugeReply),
        )

        val dashboardReply = "Here is your dashboard bundle:\n$validDashboardJson"
        assertEquals(
            ConversationCandidate(ConversationTargetKind.DASHBOARD, "Track Dash"),
            ConversationCandidates.derive(dashboardReply),
        )

        // Prose, malformed JSON and a refused document are not candidates.
        assertNull(ConversationCandidates.derive("Just some advice about gauges."))
        assertNull(ConversationCandidates.derive("```json\n{ not json }\n```"))
        assertNull(
            ConversationCandidates.derive(
                validGaugeJson.replace("\"schema_version\": 2", "\"schema_version\": 3"),
            ),
        )
        assertNull(
            ConversationCandidates.derive(
                validDashboardJson.replace("\"format_version\": 2", "\"format_version\": 1"),
            ),
        )

        // The 64-character name cap is applied to stored metadata.
        val longGauge = validGaugeJson.replace("Oil Pressure", "g".repeat(90))
        assertEquals(
            64,
            ConversationCandidates.derive(longGauge)!!.name.length,
        )
    }

    @Test
    fun `candidate metadata round-trips through conversation json and old files hydrate once`() {
        val root = tempRoot()
        var clock = 1_000L
        val store = AuthoringConversations(root) { clock }
        val conversation = store.create()
        val appended = present(
            store.appendMessage(
                conversation.id,
                ConversationRole.ASSISTANT,
                "Here it is:\n$validGaugeJson",
            ),
        )
        val storedMessage = appended.messages.single()
        assertEquals(
            ConversationCandidate(ConversationTargetKind.GAUGE, "Oil Pressure"),
            storedMessage.candidate,
        )
        assertTrue(storedMessage.candidateChecked)
        val jsonFile = File(root, "${conversation.id}/conversation.json")
        assertTrue(jsonFile.readText().contains("\"candidate\""))

        // It survives a fresh store / reopen without re-deriving.
        var derivations = 0
        val reopened = present(
            AuthoringConversations(
                root,
                deriveCandidate = {
                    derivations += 1
                    ConversationCandidate(ConversationTargetKind.DASHBOARD, "Wrong")
                },
            ).load(conversation.id),
        )
        assertEquals(0, derivations)
        assertEquals(
            ConversationCandidate(ConversationTargetKind.GAUGE, "Oil Pressure"),
            reopened.messages.single().candidate,
        )

        // An old conversation file from before candidate metadata existed gets
        // cards lazily from its stored raw reply, cached so a second load does
        // not derive again. Prose caches as an explicit null.
        val oldId = "old-conversation"
        val oldDir = File(root, oldId).apply { mkdirs() }
        val oldFile = File(oldDir, "conversation.json")
        oldFile.writeText(
            """
            {
              "version": 1,
              "id": "$oldId",
              "title": "Old chat",
              "createdAt": 1,
              "updatedAt": 2,
              "target": {"kind": "unset"},
              "messages": [
                {"id":"m1","role":"user","content":"Make a gauge","createdAt":1},
                {"id":"m2","role":"assistant","content":"${"Gauge reply: "}${validGaugeJson.replace("\n", "\\n").replace("\"", "\\\"")}","createdAt":2},
                {"id":"m3","role":"assistant","content":"Plain prose reply","createdAt":2}
              ]
            }
            """.trimIndent(),
        )
        var oldDerivations = 0
        val migrating = AuthoringConversations(
            root,
            deriveCandidate = { reply ->
                oldDerivations += 1
                ConversationCandidates.derive(reply)
            },
        )
        val firstLoad = present(migrating.load(oldId))
        assertEquals(2, oldDerivations)
        assertEquals(
            ConversationCandidate(ConversationTargetKind.GAUGE, "Oil Pressure"),
            firstLoad.messages[1].candidate,
        )
        assertNull(firstLoad.messages[2].candidate)
        assertTrue(firstLoad.messages[2].candidateChecked)
        // Migration doesn't bump updatedAt (history order stays stable).
        assertEquals(2L, firstLoad.updatedAt)

        val secondLoad = present(migrating.load(oldId))
        assertEquals("once-only derivation", 2, oldDerivations)
        assertEquals(firstLoad.messages, secondLoad.messages)
        val persisted = oldFile.readText()
        assertTrue(persisted.contains("\"kind\":\"gauge\""))
        assertTrue(persisted.contains("\"candidate\":null"))
    }

    @Test
    fun `old conversations without candidate metadata hydrate working design cards and keep raw json for code view`() {
        val root = tempRoot()
        val oldId = "history-card"
        val oldDir = File(root, oldId).apply { mkdirs() }
        val oldFile = File(oldDir, "conversation.json")
        val gaugeReply = "Here is the gauge:\n```json\n$validGaugeJson\n```"
        val dashboardReply = "Whole dashboard:\n$validDashboardJson"
        val refusedReply = validGaugeJson.replace("\"schema_version\": 2", "\"schema_version\": 3")
        val proseReply = "Which channel should the dial use?"
        val escape: (String) -> String = { text ->
            text.replace("\n", "\\n").replace("\"", "\\\"")
        }
        oldFile.writeText(
            """
            {
              "version": 1,
              "id": "$oldId",
              "title": "Old chat",
              "createdAt": 1,
              "updatedAt": 2,
              "target": {"kind": "dashboard"},
              "messages": [
                {"id":"m1","role":"assistant","content":"${escape(gaugeReply)}","createdAt":1},
                {"id":"m2","role":"assistant","content":"${escape(dashboardReply)}","createdAt":2},
                {"id":"m3","role":"assistant","content":"${escape(refusedReply)}","createdAt":3},
                {"id":"m4","role":"assistant","content":"${escape(proseReply)}","createdAt":4}
              ]
            }
            """.trimIndent(),
        )
        val loaded = present(AuthoringConversations(root).load(oldId))
        assertEquals(4, loaded.messages.size)

        val gaugeMessage = loaded.messages[0]
        assertEquals(
            DesignCard(
                kind = ConversationTargetKind.GAUGE,
                name = "Oil Pressure",
                kindLabel = "Gauge",
            ),
            DesignCardMapper.forMessage(gaugeMessage),
        )
        // The raw reply (including JSON) survives for the preview's Code view.
        assertEquals(gaugeReply, gaugeMessage.content)
        val gaugeDoc = present(DesignCardDocuments.resolve(gaugeMessage.content, gaugeMessage.candidate))
        assertEquals(ConversationTargetKind.GAUGE, gaugeDoc.kind)
        assertEquals("Oil Pressure", gaugeDoc.name)
        assertTrue(gaugeDoc.json.contains("\"name\": \"  Oil Pressure  \""))

        val dashboardMessage = loaded.messages[1]
        assertEquals(
            DesignCard(
                kind = ConversationTargetKind.DASHBOARD,
                name = "Track Dash",
                kindLabel = "Dashboard",
            ),
            DesignCardMapper.forMessage(dashboardMessage),
        )
        val dashboardDoc = present(
            DesignCardDocuments.resolve(dashboardMessage.content, dashboardMessage.candidate),
        )
        assertEquals(ConversationTargetKind.DASHBOARD, dashboardDoc.kind)
        assertTrue(dashboardDoc.json.contains("\"format_version\": 2"))

        // Refused and prose replies render no card and keep their full prose.
        assertNull(DesignCardMapper.forMessage(loaded.messages[2]))
        assertNull(DesignCardDocuments.resolve(loaded.messages[2].content, loaded.messages[2].candidate))
        assertNull(DesignCardMapper.forMessage(loaded.messages[3]))
        assertEquals(proseReply, DesignCardDocuments.transcriptProse(proseReply, loaded.messages[3].candidate))
        // One design card per valid assistant reply, never duplicated.
        assertEquals(
            listOf(
                DesignCard(ConversationTargetKind.GAUGE, "Oil Pressure", "Gauge"),
                DesignCard(ConversationTargetKind.DASHBOARD, "Track Dash", "Dashboard"),
            ),
            loaded.messages.mapNotNull(DesignCardMapper::forMessage),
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
