package dev.gyattodash.app

import dev.gyattodash.decoder.HttpRequest
import dev.gyattodash.decoder.HttpResponse
import dev.gyattodash.decoder.HttpTransport
import dev.gyattodash.decoder.LlmAttachment
import dev.gyattodash.decoder.LlmProviderConfig
import dev.gyattodash.decoder.LlmStreamEvent
import dev.gyattodash.decoder.StreamCancellation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The #77 streaming/multimodal authoring engine: streamed thinking/content
 * events, image attachments, current-design context, whole-dashboard
 * acceptance/refusal, and completed-turn-only history semantics.
 */
class AuthoringChatStreamingTest {

    private class FakeStore(var config: LlmProviderConfig) : AuthoringConfigStore {
        override fun load(): LlmProviderConfig = config
        override fun save(config: LlmProviderConfig) {
            this.config = config
        }
    }

    private class FakeTransport(
        private val handler: (HttpRequest) -> HttpResponse,
    ) : HttpTransport {
        val requests = mutableListOf<HttpRequest>()
        override fun execute(request: HttpRequest): HttpResponse {
            requests += request
            return handler(request)
        }
    }

    private fun <T> expect(result: Any?, type: Class<T>): T {
        assertTrue("expected ${type.simpleName}, got $result", type.isInstance(result))
        return type.cast(result)
    }

    private val skill = "SKILL: author gauges and dashboards."

    private val validGauge = """
        {
          "schema_version": 2,
          "id": "01J8DASHGAGE00000000000000",
          "name": "Oil Pressure Dial",
          "data": {
            "channel": "oilPressure",
            "range": {"min": 0, "max": 120},
            "low_warn": 20,
            "warn": 90
          },
          "renderer": {"id": "analog-dial"}
        }
    """.trimIndent()

    private val validDashboard = """
        {
          "kind": "gdash",
          "format_version": 2,
          "min_reader": 2,
          "dash": {
            "schema_version": 2,
            "name": "Track Dash",
            "pages": [{"id": "main", "name": "Main", "items": []}]
          },
          "gauges": [],
          "channels": {}
        }
    """.trimIndent()

    private fun chunk(json: String): String = "data: $json\n\n"

    private fun contentChunk(text: String): String =
        chunk("""{"choices":[{"delta":{"content":${JsonPrimitive(text)}}}]}""")

    private fun reasoningChunk(text: String): String =
        chunk("""{"choices":[{"delta":{"reasoning_content":${JsonPrimitive(text)}}}]}""")

    private fun finishChunk(reason: String = "stop"): String =
        chunk("""{"choices":[{"delta":{},"finish_reason":"$reason"}]}""")

    private fun sse(vararg pieces: String): String =
        pieces.joinToString("") + "data: [DONE]\n\n"

    private fun compatibleStore(
        baseUrl: String = "http://localhost:11434/v1",
        supportsImages: Boolean = true,
        supportsThinking: Boolean = true,
        reasoningEffort: String = "",
    ) = FakeStore(
        LlmProviderConfig(
            provider = "compatible",
            baseUrl = baseUrl,
            apiKey = "",
            model = "llama3.1",
            supportsImages = supportsImages,
            supportsThinking = supportsThinking,
            reasoningEffort = reasoningEffort,
        ),
    )

    private fun requestJson(request: HttpRequest): JsonObject =
        Json.parseToJsonElement(request.body).jsonObject

    @Test
    fun `streaming send emits thinking and content deltas and extracts the gauge only at completion`() {
        val reply = sse(
            reasoningChunk("plan "),
            contentChunk("Here it is:\n```json\n{\"schema_version\":"),
            contentChunk("2,\"id\":\"01J8DASHGAGE00000000000000\",\"name\":\"Oil Pressure Dial\",\"data\":{\"channel\":\"oilPressure\",\"range\":{\"min\":0,\"max\":120}},\"renderer\":{\"id\":\"analog-dial\"}}\n```"),
            finishChunk(),
        )
        val transport = FakeTransport { HttpResponse(200, reply) }
        val chat = AuthoringChat(compatibleStore(), skill, transport)
        val events = mutableListOf<LlmStreamEvent>()

        val result = expect(
            chat.sendStreaming("Make an oil pressure dial", onEvent = { events += it }),
            AuthoringChat.SendResult.Candidate::class.java,
        )
        assertEquals("Oil Pressure Dial", result.gaugeName)
        assertEquals("plan ", result.thinking)
        assertTrue(events.any { it is LlmStreamEvent.ThinkingDelta && it.text == "plan " })
        assertTrue(events.count { it is LlmStreamEvent.TextDelta } >= 2)
        assertTrue(result.reasoningMeta!!.contains("plan "))
        assertEquals(2, chat.history().size)
        assertEquals(ConversationRole.USER.wire, chat.history()[0].role)
        assertEquals("plan ", chat.history()[1].thinking)
    }

    @Test
    fun `attachments and current design context are serialized into the provider request`() {
        val transport = FakeTransport {
            HttpResponse(200, sse(contentChunk(validGauge), finishChunk()))
        }
        val chat = AuthoringChat(compatibleStore(supportsImages = true), skill, transport)
        val result = expect(
            chat.sendStreaming(
                "Make it red",
                AuthoringChat.StreamOptions(
                    attachments = listOf(LlmAttachment("image/jpeg", "FFEE")),
                    currentDesignJson = validGauge,
                    currentDesignKind = "gauge",
                    fallbackName = "Fallback Name",
                ),
            ),
            AuthoringChat.SendResult.Candidate::class.java,
        )
        assertEquals("Oil Pressure Dial", result.gaugeName)
        val body = requestJson(transport.requests.single())
        assertEquals(true, body["stream"]!!.jsonPrimitive.content.toBoolean())
        val messages = body["messages"]!!.jsonArray
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals(skill, messages[0].jsonObject["content"]!!.jsonPrimitive.content)
        val user = messages[1].jsonObject
        val content = user["content"]!!.jsonArray
        val textPart = content[0].jsonObject
        assertEquals("text", textPart["type"]!!.jsonPrimitive.content)
        val promptText = textPart["text"]!!.jsonPrimitive.content
        assertTrue(promptText.contains("Make it red"))
        assertTrue(promptText.contains("Oil Pressure Dial"))
        assertTrue(promptText.contains("complete revised", ignoreCase = true))
        val imagePart = content[1].jsonObject
        assertEquals("image_url", imagePart["type"]!!.jsonPrimitive.content)
        assertEquals(
            "data:image/jpeg;base64,FFEE",
            imagePart["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content,
        )
        // History keeps the user's original prompt and attachment, not the ephemeral design wrapper.
        assertEquals("Make it red", chat.history()[0].content)
        assertEquals(1, chat.history()[0].attachments.size)
    }

    @Test
    fun `images are omitted when the config disables image capability`() {
        val transport = FakeTransport {
            HttpResponse(200, sse(contentChunk(validGauge), finishChunk()))
        }
        val chat = AuthoringChat(compatibleStore(supportsImages = false), skill, transport)
        expect(
            chat.sendStreaming(
                "Look",
                AuthoringChat.StreamOptions(attachments = listOf(LlmAttachment("image/jpeg", "SECRETBASE64"))),
            ),
            AuthoringChat.SendResult.Candidate::class.java,
        )
        val body = transport.requests.single().body
        assertFalse(body.contains("SECRETBASE64"))
        val messages = requestJson(transport.requests.single())["messages"]!!.jsonArray
        assertEquals("Look", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `valid dashboard bundles are accepted as candidate dashboards and malformed bundles are refused`() {
        val replies = ArrayDeque(
            listOf(
                sse(contentChunk("```json\n"), contentChunk(validDashboard), contentChunk("\n```"), finishChunk()),
                sse(contentChunk("""{"kind":"gdash","format_version":2}"""), finishChunk()),
            ),
        )
        val transport = FakeTransport { HttpResponse(200, replies.removeFirst()) }
        val chat = AuthoringChat(compatibleStore(), skill, transport)

        val accepted = expect(
            chat.sendStreaming("Make a dashboard"),
            AuthoringChat.SendResult.CandidateDashboard::class.java,
        )
        assertEquals(validDashboard, accepted.dashboardJson)
        assertEquals("Track Dash", accepted.suggestedName)
        assertTrue(accepted.dashboardJson.contains("\"kind\": \"gdash\""))

        val refused = expect(
            chat.sendStreaming("Make another dashboard"),
            AuthoringChat.SendResult.Refused::class.java,
        )
        assertTrue(refused.message, refused.message.contains("missing"))
        assertTrue(refused.message, refused.message.contains("channels"))
        assertEquals(ConversationTargetKind.DASHBOARD, refused.kind)
    }

    @Test
    fun `a refused streaming gauge reply carries the gauge kind and keeps the refused turn in history`() {
        val bad = validGauge.replace("\"warn\": 90", "\"warn\": 1e400")
        val replies = ArrayDeque(
            listOf(
                sse(contentChunk("```json\n$bad\n```"), finishChunk()),
                sse(contentChunk("```json\n$validGauge\n```"), finishChunk()),
            ),
        )
        val transport = FakeTransport { HttpResponse(200, replies.removeFirst()) }
        val chat = AuthoringChat(compatibleStore(), skill, transport)

        val refused = expect(
            chat.sendStreaming("Make a dial"),
            AuthoringChat.SendResult.Refused::class.java,
        )
        assertEquals(ConversationTargetKind.GAUGE, refused.kind)
        assertTrue(refused.message, refused.message.contains("finite"))
        assertTrue(refused.message, refused.message.contains("gauge document"))
        // The refused turn stays in provider history so the repair turn has context.
        assertEquals(2, chat.history().size)
        assertEquals("assistant", chat.history()[1].role)
        assertTrue(chat.history()[1].content.contains("1e400"))

        expect(
            chat.sendStreaming("Fix the threshold"),
            AuthoringChat.SendResult.Candidate::class.java,
        )
        assertEquals(4, requestJson(transport.requests[1])["messages"]!!.jsonArray.size)
    }

    @Test
    fun `cancelled and failed turns leave history unchanged and retry is clean`() {
        var call = 0
        val transport = FakeTransport {
            when (call++) {
                0 -> HttpResponse(
                    200,
                    sse(
                        contentChunk(validGauge), // valid JSON already complete, but cancelled mid-stream
                        contentChunk("more prose"),
                        finishChunk(),
                    ),
                )
                1 -> HttpResponse(401, "bad key")
                else -> HttpResponse(200, sse(contentChunk(validGauge), finishChunk()))
            }
        }
        val chat = AuthoringChat(compatibleStore(), skill, transport)

        val cancellation = StreamCancellation()
        val events = mutableListOf<LlmStreamEvent>()
        val cancelled = expect(
            chat.sendStreaming(
                "Make a dial",
                AuthoringChat.StreamOptions(cancellation = cancellation),
                onEvent = { event ->
                    events += event
                    if (event is LlmStreamEvent.TextDelta) cancellation.cancel()
                },
            ),
            AuthoringChat.SendResult.Cancelled::class.java,
        )
        assertEquals("Stopped.", cancelled.message)
        assertEquals(0, chat.history().size)
        // The partial valid JSON was never parsed/validated into a candidate.
        assertEquals(1, events.size)

        val failed = expect(
            chat.sendStreaming("Make a dial"),
            AuthoringChat.SendResult.Failed::class.java,
        )
        assertTrue(failed.message!!.contains("authentication failed"))
        assertEquals(0, chat.history().size)

        expect(
            chat.sendStreaming("Make a dial"),
            AuthoringChat.SendResult.Candidate::class.java,
        )
        assertEquals(2, chat.history().size)
        // The retried request only carries the successful turn, not cancelled/failed ones.
        val lastBody = requestJson(transport.requests[2])
        assertEquals(2, lastBody["messages"]!!.jsonArray.size)
    }

    @Test
    fun `streaming options reasoning effort reaches the request with explicit Auto and config fallback`() {
        val replies = ArrayDeque(
            listOf(
                sse(contentChunk(validGauge), finishChunk()),
                sse(contentChunk(validGauge), finishChunk()),
                sse(contentChunk(validGauge), finishChunk()),
            ),
        )
        val transport = FakeTransport { HttpResponse(200, replies.removeFirst()) }
        val chat = AuthoringChat(
            compatibleStore(reasoningEffort = "high"),
            skill,
            transport,
        )

        expect(
            chat.sendStreaming("first", AuthoringChat.StreamOptions(reasoningEffort = "")),
            AuthoringChat.SendResult.Candidate::class.java,
        )
        assertNull(
            "explicit Auto must suppress the configured effort",
            requestJson(transport.requests[0])["reasoning_effort"],
        )

        expect(
            chat.sendStreaming("second"),
            AuthoringChat.SendResult.Candidate::class.java,
        )
        assertEquals(
            "high",
            requestJson(transport.requests[1])["reasoning_effort"]!!.jsonPrimitive.content,
        )

        expect(
            chat.sendStreaming("third", AuthoringChat.StreamOptions(reasoningEffort = "low")),
            AuthoringChat.SendResult.Candidate::class.java,
        )
        assertEquals(
            "low",
            requestJson(transport.requests[2])["reasoning_effort"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `reopened history can be loaded and continued with its reasoning metadata`() {
        val replies = ArrayDeque(
            listOf(
                sse(reasoningChunk("first plan"), contentChunk(validGauge), finishChunk()),
                sse(contentChunk(validGauge), finishChunk()),
            ),
        )
        val transport = FakeTransport { HttpResponse(200, replies.removeFirst()) }
        val chat = AuthoringChat(compatibleStore(), skill, transport)
        expect(chat.sendStreaming("First"), AuthoringChat.SendResult.Candidate::class.java)
        val savedHistory = chat.history()
        assertEquals(2, savedHistory.size)
        assertTrue(savedHistory[1].reasoningMeta!!.contains("first plan"))

        val reopened = AuthoringChat(compatibleStore(), skill, transport)
        reopened.setHistory(savedHistory)
        assertEquals(2, reopened.history().size)
        expect(reopened.sendStreaming("Second"), AuthoringChat.SendResult.Candidate::class.java)
        // The replayed assistant turn carries its reasoning_content metadata.
        val replayed = requestJson(transport.requests[1])["messages"]!!.jsonArray
        assertEquals(4, replayed.size)
        assertEquals("assistant", replayed[2].jsonObject["role"]!!.jsonPrimitive.content)
        assertTrue(
            replayed[2].jsonObject["reasoning_content"]!!.jsonPrimitive.content
                .contains("first plan"),
        )
        assertEquals(4, reopened.history().size)
    }
}
