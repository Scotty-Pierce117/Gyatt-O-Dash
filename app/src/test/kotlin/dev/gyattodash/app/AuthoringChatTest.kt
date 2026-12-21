package dev.gyattodash.app

import dev.gyattodash.decoder.HttpRequest
import dev.gyattodash.decoder.HttpResponse
import dev.gyattodash.decoder.HttpTransport
import dev.gyattodash.decoder.LlmProviderConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The in-app authoring conversation (issue #69 re-scope) exercised with a
 * fake config store and a fake HTTP transport: skill lead prompt, multi-turn
 * context, defensive extraction, the exact paste reader's refusals, and the
 * candidate hand-off to the preview window (nothing written here).
 */
class AuthoringChatTest {

    private class FakeStore(var config: LlmProviderConfig) : AuthoringConfigStore {
        var saves = 0
        override fun load(): LlmProviderConfig = config
        override fun save(config: LlmProviderConfig) {
            saves += 1
            this.config = config
        }
    }

    private class FakeTransport(
        private val reply: (HttpRequest) -> HttpResponse,
    ) : HttpTransport {
        val requests = mutableListOf<HttpRequest>()
        override fun execute(request: HttpRequest): HttpResponse {
            requests += request
            return reply(request)
        }
    }

    private fun <T> expect(result: Any?, type: Class<T>): T {
        assertTrue("expected ${type.simpleName}, got $result", type.isInstance(result))
        return type.cast(result)
    }

    private val skill = "SKILL: author one gauge. reply with the complete .ltgauge JSON and nothing else."

    private val validGauge = """
        {
          "schema_version": 2,
          "id": "01J8DASHGAGE00000000000000",
          "name": "Oil Pressure Dial",
          "data": {
            "channel": "oilPressure",
            "fallbacks": ["oilPress", "sensor01"],
            "units": "psi",
            "range": {"min": 0, "max": 120},
            "low_crit": 10,
            "low_warn": 20,
            "warn": 90,
            "crit": 110
          },
          "renderer": {"id": "analog-dial"},
          "style": {"palette": {"needle": "#34d399"}}
        }
    """.trimIndent()

    private fun chatReply(content: String): HttpResponse {
        val quoted = kotlinx.serialization.json.JsonPrimitive(content).toString()
        return HttpResponse(
            200,
            """{"choices":[{"message":{"role":"assistant","content":$quoted},"finish_reason":"stop"}]}""",
        )
    }

    private fun configuredStore(
        provider: String = "openai",
        apiKey: String = "sk-test",
        model: String = "gpt-4o",
        baseUrl: String = "",
    ) = FakeStore(
        LlmProviderConfig(provider = provider, baseUrl = baseUrl, apiKey = apiKey, model = model),
    )

    @Test
    fun `missing configuration is reported before any request`() {
        val store = FakeStore(LlmProviderConfig(provider = "openai", model = ""))
        val transport = FakeTransport { error("no request expected") }
        val chat = AuthoringChat(store, skill, transport)
        val result = expect(
            chat.send("Make a dial"),
            AuthoringChat.SendResult.NotConfigured::class.java,
        )
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `hosted provider with no api key is not configured, while local compatible needs none`() {
        val noKey = AuthoringChat(
            configuredStore(apiKey = ""),
            skill,
            FakeTransport { error("no request expected") },
        )
        val refused = expect(
            noKey.send("Make a dial"),
            AuthoringChat.SendResult.NotConfigured::class.java,
        )
        assertTrue(refused.message!!.contains("API key"))

        val localStore = configuredStore(
            provider = "compatible",
            apiKey = "",
            model = "llama3",
            baseUrl = "http://localhost:11434/v1",
        )
        val transport = FakeTransport { chatReply(validGauge) }
        val local = AuthoringChat(localStore, skill, transport)
        expect(local.send("Make a dial"), AuthoringChat.SendResult.Candidate::class.java)
        assertEquals("http://localhost:11434/v1/chat/completions", transport.requests.single().url)
    }

    @Test
    fun `captured config snapshot wins over a later store change`() {
        val store = configuredStore(provider = "openai", apiKey = "k", model = "gpt-4o")
        val snapshot = LlmProviderConfig(
            provider = "compatible",
            baseUrl = "http://localhost:11434/v1",
            apiKey = "",
            model = "llama3.1",
        )
        val transport = FakeTransport { chatReply(validGauge) }
        val chat = AuthoringChat(store, skill, transport, configOverride = snapshot)
        // Switching the active profile after the send must not change the run.
        store.config = configuredStore(provider = "openai", apiKey = "other", model = "gpt-5").config
        expect(chat.send("Make a dial"), AuthoringChat.SendResult.Candidate::class.java)
        val request = transport.requests.single()
        assertEquals("http://localhost:11434/v1/chat/completions", request.url)
        val body = Json.parseToJsonElement(request.body).jsonObject
        assertEquals("llama3.1", body["model"]!!.jsonPrimitive.content)
    }

    @Test
    fun `sends the skill as the system prompt and returns a validated candidate without writing`() {
        val store = configuredStore()
        val transport = FakeTransport { chatReply("Here you go:\n```json\n$validGauge\n```\nEnjoy!") }
        val chat = AuthoringChat(store, skill, transport)

        val result = expect(
            chat.send("An oil pressure dial"),
            AuthoringChat.SendResult.Candidate::class.java,
        )

        assertEquals("Oil Pressure Dial", result.gaugeName)
        assertEquals(validGauge, result.gaugeJson)
        val request = transport.requests.single()
        assertEquals("https://api.openai.com/v1/chat/completions", request.url)
        val body = Json.parseToJsonElement(request.body).jsonObject
        val messages = body["messages"]!!.jsonArray
        assertEquals(2, messages.size)
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals(skill, messages[0].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("user", messages[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("An oil pressure dial", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
        // The fake store is the seam used for settings; the conversation never saves.
        assertEquals(0, store.saves)
    }

    @Test
    fun `a prose reply without JSON is reported honestly and the conversation continues`() {
        var turn = 0
        val transport = FakeTransport {
            val index = turn++
            if (index == 0) {
                chatReply("Which channel should I bind?")
            } else {
                chatReply("```json\n$validGauge\n```")
            }
        }
        val chat = AuthoringChat(configuredStore(), skill, transport)

        val first = expect(
            chat.send("Make a gauge"),
            AuthoringChat.SendResult.NoJson::class.java,
        )
        assertEquals("Which channel should I bind?", first.reply)
        assertTrue(first.message.contains("did not contain a valid JSON object"))

        expect(chat.send("oilPressure"), AuthoringChat.SendResult.Candidate::class.java)
        // The second request carries the skill, both turns so far, and the new user turn.
        val secondBody = Json.parseToJsonElement(transport.requests[1].body).jsonObject
        val messages = secondBody["messages"]!!.jsonArray
        assertEquals(4, messages.size)
        assertEquals("assistant", messages[2].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("Which channel should I bind?", messages[2].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("user", messages[3].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("oilPressure", messages[3].jsonObject["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a refused gauge names the paste reader error and keeps the conversation`() {
        val bad = validGauge.replace("\"warn\": 90", "\"warn\": 1e400")
        val replies = ArrayDeque(
            listOf(
                "```json\n$bad\n```",
                "```json\n$validGauge\n```",
            ),
        )
        val transport = FakeTransport { chatReply(replies.removeFirst()) }
        val chat = AuthoringChat(configuredStore(), skill, transport)

        val refused = expect(
            chat.send("Make an oil pressure dial"),
            AuthoringChat.SendResult.Refused::class.java,
        )
        assertTrue(refused.message, refused.message.contains("finite"))
        assertTrue(refused.message, refused.message.contains("gauge document"))
        assertEquals(ConversationTargetKind.GAUGE, refused.kind)

        // The next turn still has context and can succeed after the model fixes it.
        expect(
            chat.send("Fix the threshold to a finite number"),
            AuthoringChat.SendResult.Candidate::class.java,
        )
        val body = Json.parseToJsonElement(transport.requests[1].body).jsonObject
        val messages = body["messages"]!!.jsonArray
        assertEquals(4, messages.size)
        assertEquals("assistant", messages[2].jsonObject["role"]!!.jsonPrimitive.content)
        assertTrue(messages[2].jsonObject["content"]!!.jsonPrimitive.content.contains("1e400"))
    }

    @Test
    fun `a valid whole-dashboard reply is accepted as a dashboard candidate while a malformed bundle is refused`() {
        val bundle = """
            {
              "kind": "gdash",
              "format_version": 2,
              "min_reader": 2,
              "dash": {
                "schema_version": 2,
                "name": "Dash",
                "pages": [{"id": "main", "name": "Main", "items": []}]
              },
              "gauges": [],
              "channels": {}
            }
        """.trimIndent()
        val pagesOnly = """{"pages":[{"id":"main","name":"Main","items":[]}]}"""
        val replies = ArrayDeque(
            listOf(
                "```json\n$bundle\n```",
                "```json\n$pagesOnly\n```",
            ),
        )
        val transport = FakeTransport { chatReply(replies.removeFirst()) }
        val chat = AuthoringChat(configuredStore(), skill, transport)

        val first = expect(
            chat.send("Make a whole dashboard"),
            AuthoringChat.SendResult.CandidateDashboard::class.java,
        )
        assertEquals(bundle, first.dashboardJson)
        assertEquals("Dash", first.suggestedName)
        // The conversation stays open for another turn.
        val second = expect(
            chat.send("What about one gauge?"),
            AuthoringChat.SendResult.Refused::class.java,
        )
        assertTrue(second.message, second.message.contains("kind"))
        assertEquals(ConversationTargetKind.DASHBOARD, second.kind)
        val body = Json.parseToJsonElement(transport.requests[1].body).jsonObject
        assertEquals(4, body["messages"]!!.jsonArray.size)
    }

    @Test
    fun `a provider failure surfaces the named error and does not poison the history`() {
        var fail = true
        val transport = FakeTransport {
            if (fail) {
                HttpResponse(401, "bad key")
            } else {
                chatReply("```json\n$validGauge\n```")
            }
        }
        val chat = AuthoringChat(configuredStore(), skill, transport)

        val failed = expect(
            chat.send("Make a dial"),
            AuthoringChat.SendResult.Failed::class.java,
        )
        assertTrue(failed.message!!.contains("authentication failed"))
        assertEquals(0, chat.history().size)

        fail = false
        expect(chat.send("Make a dial"), AuthoringChat.SendResult.Candidate::class.java)
        val body = Json.parseToJsonElement(transport.requests[1].body).jsonObject
        assertEquals(2, body["messages"]!!.jsonArray.size)
    }

    @Test
    fun `the config store interface round-trips provider settings for the conversation`() {
        val store = FakeStore(LlmProviderConfig(provider = "openai", model = ""))
        val transport = FakeTransport { chatReply("```json\n$validGauge\n```") }
        val chat = AuthoringChat(store, skill, transport)
        store.save(
            LlmProviderConfig(
                provider = "compatible",
                baseUrl = "http://localhost:1234/v1",
                apiKey = "local-key",
                model = "qwen2.5",
            ),
        )
        assertEquals(1, store.saves)
        expect(chat.send("Make a gauge"), AuthoringChat.SendResult.Candidate::class.java)
        val request = transport.requests.single()
        assertEquals("http://localhost:1234/v1/chat/completions", request.url)
        assertEquals("Bearer local-key", request.headers["Authorization"])
        assertTrue(
            Json.parseToJsonElement(request.body).jsonObject["model"]!!.jsonPrimitive.content == "qwen2.5",
        )
    }

    @Test
    fun `the compatible provider posts to the user-configured endpoint with its key`() {
        val store = FakeStore(
            LlmProviderConfig(
                provider = "compatible",
                baseUrl = "https://api.deepseek.com/v1",
                apiKey = "ds-key",
                model = "deepseek-flash",
            ),
        )
        val transport = FakeTransport { chatReply("```json\n$validGauge\n```") }
        val chat = AuthoringChat(store, skill, transport)
        expect(chat.send("Make a gauge"), AuthoringChat.SendResult.Candidate::class.java)
        val request = transport.requests.single()
        assertEquals("https://api.deepseek.com/v1/chat/completions", request.url)
        assertEquals("Bearer ds-key", request.headers["Authorization"])
        assertFalse(request.body.contains("ds-key"))
    }
}
