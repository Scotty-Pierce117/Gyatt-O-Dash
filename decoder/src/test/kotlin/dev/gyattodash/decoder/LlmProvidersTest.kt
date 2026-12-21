package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The pure-JVM provider layer (issue #69 re-scope): request assembly per
 * provider, response parsing, and error surfacing, all against a fake
 * transport with no network.
 */
class LlmProvidersTest {

    private class FakeTransport(
        private val handler: (HttpRequest) -> HttpResponse,
    ) : HttpTransport {
        val requests = mutableListOf<HttpRequest>()
        override fun execute(request: HttpRequest): HttpResponse {
            requests += request
            return handler(request)
        }
    }

    private fun jsonBody(request: HttpRequest): JsonObject =
        Json.parseToJsonElement(request.body).jsonObject

    private fun conversation() = listOf(
        LlmMessage.system("You author gauges."),
        LlmMessage.user("Make an oil pressure dial."),
    )

    private val openAiOk = """
        {
          "choices": [{
            "message": { "role": "assistant", "content": "{\"schema_version\":2}" },
            "finish_reason": "stop"
          }],
          "usage": { "prompt_tokens": 100, "completion_tokens": 20, "total_tokens": 120 }
        }
    """.trimIndent()

    // -- OpenAI --------------------------------------------------------------

    @Test
    fun `openai assembles chat completions with bearer auth and parses the reply`() {
        val transport = FakeTransport { HttpResponse(200, openAiOk) }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "openai",
                apiKey = "sk-test",
                model = "gpt-4o",
            ),
            transport,
        )
        assertEquals("openai", provider.name)

        val response = provider.chat(
            LlmRequest(conversation(), temperature = 0.2, maxTokens = 2048),
        )

        val request = transport.requests.single()
        assertEquals("POST", request.method)
        assertEquals("https://api.openai.com/v1/chat/completions", request.url)
        assertEquals("Bearer sk-test", request.headers["Authorization"])
        assertEquals("application/json", request.headers["Content-Type"])
        val body = jsonBody(request)
        assertEquals("gpt-4o", body["model"]!!.jsonPrimitive.content)
        val messages = body["messages"]!!.jsonArray
        assertEquals(2, messages.size)
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("You author gauges.", messages[0].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("user", messages[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("Make an oil pressure dial.", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals(0.2, body["temperature"]!!.jsonPrimitive.content.toDouble())
        assertEquals(2048, body["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertNull(body["tools"])

        assertEquals("{\"schema_version\":2}", response.content)
        assertEquals(LlmFinishReason.STOP, response.finishReason)
        assertEquals(120, response.usage?.totalTokens)
        assertEquals(100, response.usage?.promptTokens)
    }

    @Test
    fun `openai base url is a parameter and a trailing slash is trimmed`() {
        val transport = FakeTransport { HttpResponse(200, openAiOk) }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "openai",
                baseUrl = "https://proxy.example/v1/",
                apiKey = "",
                model = "m",
            ),
            transport,
        )
        provider.chat(LlmRequest(conversation()))
        val request = transport.requests.single()
        assertEquals("https://proxy.example/v1/chat/completions", request.url)
        // A blank key sends no Authorization header.
        assertNull(request.headers["Authorization"])
    }

    // -- Generic OpenAI-compatible -------------------------------------------

    @Test
    fun `openai-compatible posts to the configured local base url without a key`() {
        val transport = FakeTransport { HttpResponse(200, openAiOk) }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "compatible",
                baseUrl = "http://localhost:11434/v1/",
                apiKey = "",
                model = "llama3.1",
            ),
            transport,
        )
        assertEquals("compatible", provider.name)

        val response = provider.chat(LlmRequest(conversation()))

        val request = transport.requests.single()
        assertEquals("http://localhost:11434/v1/chat/completions", request.url)
        assertNull(request.headers["Authorization"])
        assertEquals("llama3.1", jsonBody(request)["model"]!!.jsonPrimitive.content)
        assertEquals("{\"schema_version\":2}", response.content)
    }

    @Test
    fun `openai-compatible sends the bearer key when one is set`() {
        val transport = FakeTransport { HttpResponse(200, openAiOk) }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "compatible",
                baseUrl = "https://api.deepseek.com/v1",
                apiKey = "ds-key",
                model = "deepseek-flash",
            ),
            transport,
        )
        provider.chat(LlmRequest(conversation()))
        val request = transport.requests.single()
        assertEquals("https://api.deepseek.com/v1/chat/completions", request.url)
        assertEquals("Bearer ds-key", request.headers["Authorization"])
    }

    @Test
    fun `the compatible provider requires a base url`() {
        val transport = FakeTransport { HttpResponse(200, openAiOk) }
        val error = assertFailsWith<LlmError.Config> {
            LlmProviders.build(
                LlmProviderConfig(provider = "compatible", baseUrl = "", model = "m"),
                transport,
            )
        }
        assertTrue(error.message!!.contains("base URL"))
    }

    // -- Anthropic -----------------------------------------------------------

    @Test
    fun `anthropic hoists the system prompt and parses content blocks`() {
        val transport = FakeTransport {
            HttpResponse(
                200,
                """
                {
                  "content": [
                    {"type": "text", "text": "Part one. "},
                    {"type": "text", "text": "Part two."}
                  ],
                  "stop_reason": "end_turn",
                  "usage": {"input_tokens": 40, "output_tokens": 12}
                }
                """.trimIndent(),
            )
        }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "anthropic",
                apiKey = "ant-key",
                model = "claude-3-5-sonnet-20241022",
            ),
            transport,
        )
        assertEquals("anthropic", provider.name)

        val response = provider.chat(
            LlmRequest(
                messages = listOf(
                    LlmMessage.system("Rule one."),
                    LlmMessage.system("Rule two."),
                    LlmMessage.user("Make a gauge."),
                    LlmMessage.assistant("Which channel?"),
                    LlmMessage.user("rpm"),
                ),
                temperature = 0.1,
                maxTokens = 4096,
            ),
        )

        val request = transport.requests.single()
        assertEquals("POST", request.method)
        assertEquals("https://api.anthropic.com/v1/messages", request.url)
        assertEquals("ant-key", request.headers["x-api-key"])
        assertEquals("2023-06-01", request.headers["anthropic-version"])
        assertEquals("application/json", request.headers["Content-Type"])
        val body = jsonBody(request)
        assertEquals("claude-3-5-sonnet-20241022", body["model"]!!.jsonPrimitive.content)
        assertEquals("Rule one.\nRule two.", body["system"]!!.jsonPrimitive.content)
        assertEquals(4096, body["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(0.1, body["temperature"]!!.jsonPrimitive.content.toDouble())
        val messages = body["messages"]!!.jsonArray
        assertEquals(3, messages.size)
        assertEquals("user", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        val firstText = messages[0].jsonObject["content"]!!.jsonArray[0].jsonObject
        assertEquals("text", firstText["type"]!!.jsonPrimitive.content)
        assertEquals("Make a gauge.", firstText["text"]!!.jsonPrimitive.content)
        assertEquals("assistant", messages[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("user", messages[2].jsonObject["role"]!!.jsonPrimitive.content)

        assertEquals("Part one. Part two.", response.content)
        assertEquals(LlmFinishReason.STOP, response.finishReason)
        assertEquals(52, response.usage?.totalTokens)
    }

    @Test
    fun `anthropic defaults max_tokens and maps max_tokens stop to length`() {
        val transport = FakeTransport {
            HttpResponse(
                200,
                """{"content":[{"type":"text","text":"cut"}],"stop_reason":"max_tokens"}""",
            )
        }
        val provider = LlmProviders.build(
            LlmProviderConfig(provider = "anthropic", apiKey = "k", model = "claude"),
            transport,
        )
        val response = provider.chat(LlmRequest(conversation()))
        val body = jsonBody(transport.requests.single())
        assertEquals(1024, body["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(LlmFinishReason.LENGTH, response.finishReason)
    }

    @Test
    fun `anthropic base ending in v1 does not double the api version`() {
        val transport = FakeTransport {
            HttpResponse(200, """{"content":[{"type":"text","text":"ok"}],"stop_reason":"end_turn"}""")
        }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "anthropic",
                baseUrl = "https://api.minimax.io/anthropic/v1/",
                apiKey = "k",
                model = "claude",
            ),
            transport,
        )
        provider.chat(LlmRequest(conversation()))
        assertEquals(
            "https://api.minimax.io/anthropic/v1/messages",
            transport.requests.single().url,
        )

        // A bare `/v1` base (no trailing slash) is stripped the same way.
        val bareTransport = FakeTransport {
            HttpResponse(200, """{"content":[{"type":"text","text":"ok"}],"stop_reason":"end_turn"}""")
        }
        val bare = LlmProviders.build(
            LlmProviderConfig(
                provider = "anthropic",
                baseUrl = "https://proxy.example/v1",
                apiKey = "k",
                model = "claude",
            ),
            bareTransport,
        )
        bare.chat(LlmRequest(conversation()))
        assertEquals(
            "https://proxy.example/v1/messages",
            bareTransport.requests.single().url,
        )
    }

    // -- Google --------------------------------------------------------------

    @Test
    fun `google base ending in v1beta does not double the api version`() {
        val transport = FakeTransport {
            HttpResponse(200, """{"candidates":[{"content":{"parts":[{"text":"ok"}]}}]}""")
        }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "google",
                baseUrl = "https://proxy.example/v1beta/",
                apiKey = "g-key",
                model = "gemini-1.5-pro",
            ),
            transport,
        )
        provider.chat(LlmRequest(conversation()))
        assertEquals(
            "https://proxy.example/v1beta/models/gemini-1.5-pro:generateContent?key=g-key",
            transport.requests.single().url,
        )
    }

    @Test
    fun `google posts generateContent with systemInstruction and parses parts`() {
        val transport = FakeTransport {
            HttpResponse(
                200,
                """
                {
                  "candidates": [{
                    "content": { "parts": [{"text": "Hel"}, {"text": "lo"}] },
                    "finishReason": "STOP"
                  }],
                  "usageMetadata": {
                    "promptTokenCount": 30,
                    "candidatesTokenCount": 10,
                    "totalTokenCount": 40
                  }
                }
                """.trimIndent(),
            )
        }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "google",
                apiKey = "g-key",
                model = "gemini-1.5-pro",
            ),
            transport,
        )
        assertEquals("google", provider.name)

        val response = provider.chat(
            LlmRequest(
                messages = listOf(
                    LlmMessage.system("You author gauges."),
                    LlmMessage.user("Make a dial."),
                    LlmMessage.assistant("What range?"),
                    LlmMessage.user("0 to 120"),
                ),
                temperature = 0.3,
                maxTokens = 1500,
            ),
        )

        val request = transport.requests.single()
        assertEquals("POST", request.method)
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-1.5-pro:generateContent?key=g-key",
            request.url,
        )
        assertEquals("application/json", request.headers["Content-Type"])
        assertNull(request.headers["Authorization"])
        val body = jsonBody(request)
        val contents = body["contents"]!!.jsonArray
        assertEquals(3, contents.size)
        assertEquals("user", contents[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals(
            "Make a dial.",
            contents[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
        assertEquals("model", contents[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("user", contents[2].jsonObject["role"]!!.jsonPrimitive.content)
        val system = body["systemInstruction"]!!.jsonObject
        assertEquals(
            "You author gauges.",
            system["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
        val config = body["generationConfig"]!!.jsonObject
        assertEquals(0.3, config["temperature"]!!.jsonPrimitive.content.toDouble())
        assertEquals(1500, config["maxOutputTokens"]!!.jsonPrimitive.content.toInt())

        assertEquals("Hello", response.content)
        assertEquals(LlmFinishReason.STOP, response.finishReason)
        assertEquals(40, response.usage?.totalTokens)
    }

    @Test
    fun `google omits generationConfig when no sampling fields are set`() {
        val transport = FakeTransport {
            HttpResponse(200, """{"candidates":[{"content":{"parts":[{"text":"ok"}]}}]}""")
        }
        val provider = LlmProviders.build(
            LlmProviderConfig(provider = "google", apiKey = "k", model = "gemini"),
            transport,
        )
        provider.chat(LlmRequest(conversation()))
        val body = jsonBody(transport.requests.single())
        assertNull(body["generationConfig"])
    }

    // -- errors --------------------------------------------------------------

    @Test
    fun `http failures surface as typed errors`() {
        fun providerReturning(status: Int, body: String): LlmProvider = LlmProviders.build(
            LlmProviderConfig(provider = "openai", apiKey = "k", model = "m"),
            FakeTransport { HttpResponse(status, body) },
        )

        val auth = assertFailsWith<LlmError.Auth> {
            providerReturning(401, "bad key").chat(LlmRequest(conversation()))
        }
        assertTrue(auth.message!!.contains("authentication failed"))
        assertTrue(auth.message!!.contains("HTTP 401"))

        assertFailsWith<LlmError.Auth> {
            providerReturning(403, "forbidden").chat(LlmRequest(conversation()))
        }
        val rate = assertFailsWith<LlmError.RateLimit> {
            providerReturning(429, "slow down").chat(LlmRequest(conversation()))
        }
        assertTrue(rate.message!!.contains("rate limited"))
        val api = assertFailsWith<LlmError.ApiError> {
            providerReturning(500, "server error").chat(LlmRequest(conversation()))
        }
        assertTrue(api.message!!.contains("HTTP 500"))
        assertTrue(api.message!!.contains("server error"))
    }

    @Test
    fun `malformed responses and transport failures are named parse and network errors`() {
        val parse = LlmProviders.build(
            LlmProviderConfig(provider = "openai", apiKey = "k", model = "m"),
            FakeTransport { HttpResponse(200, "<html>not json</html>") },
        )
        assertFailsWith<LlmError.Parse> { parse.chat(LlmRequest(conversation())) }

        val notObject = LlmProviders.build(
            LlmProviderConfig(provider = "anthropic", apiKey = "k", model = "m"),
            FakeTransport { HttpResponse(200, "[1,2,3]") },
        )
        assertFailsWith<LlmError.Parse> { notObject.chat(LlmRequest(conversation())) }

        val network = LlmProviders.build(
            LlmProviderConfig(provider = "google", apiKey = "k", model = "m"),
            FakeTransport { throw java.io.IOException("connection refused") },
        )
        val error = assertFailsWith<LlmError.Network> { network.chat(LlmRequest(conversation())) }
        assertTrue(error.message!!.contains("network error"))
        assertTrue(error.message!!.contains("connection refused"))
    }

    @Test
    fun `bad configuration is refused before any transport call`() {
        val transport = FakeTransport { HttpResponse(200, openAiOk) }
        assertFailsWith<LlmError.Config> {
            LlmProviders.build(LlmProviderConfig("unknown", model = "m"), transport)
        }
        assertFailsWith<LlmError.Config> {
            LlmProviders.build(LlmProviderConfig("openai", model = "   "), transport)
        }
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `provider aliases route claude and gemini to their native transports`() {
        val claude = LlmProviders.build(
            LlmProviderConfig("claude", apiKey = "k", model = "m"),
            FakeTransport { HttpResponse(200, """{"content":[]}""") },
        )
        assertEquals("anthropic", claude.name)
        val gemini = LlmProviders.build(
            LlmProviderConfig("gemini", apiKey = "k", model = "m"),
            FakeTransport { HttpResponse(200, """{"candidates":[]}""") },
        )
        assertEquals("google", gemini.name)
        assertNotNull(LlmProviders.PROVIDERS.singleOrNull { it == "compatible" })
        assertFalse(LlmProviders.PROVIDERS.contains("deepseek"))
    }

    @Test
    fun `openai-compatible parses content returned as text parts`() {
        val body = """
            {
              "choices": [{
                "message": {
                  "content": [{"type": "text", "text": "A"}, {"type": "text", "text": "B"}]
                },
                "finish_reason": "length"
              }]
            }
        """.trimIndent()
        val provider = LlmProviders.build(
            LlmProviderConfig("compatible", baseUrl = "http://localhost:1234/v1", model = "m"),
            FakeTransport { HttpResponse(200, body) },
        )
        val response = provider.chat(LlmRequest(conversation()))
        assertEquals("AB", response.content)
        assertEquals(LlmFinishReason.LENGTH, response.finishReason)
    }
}
