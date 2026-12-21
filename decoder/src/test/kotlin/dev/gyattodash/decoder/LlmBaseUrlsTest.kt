package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The pure-JVM models.dev base-URL catalogue (ADR 0011, issue #168): protocol
 * mapping, `/v1` stripping, defensive parsing and scrubbed failures against a
 * fake transport, with no network.
 */
class LlmBaseUrlsTest {

    private class FakeTransport(
        private val handler: (HttpRequest) -> HttpResponse,
    ) : HttpTransport {
        val requests = mutableListOf<HttpRequest>()
        override fun execute(request: HttpRequest): HttpResponse {
            requests += request
            return handler(request)
        }
    }

    private val catalogue = """
        {
          "anthropic": {
            "id": "anthropic",
            "name": "Anthropic",
            "npm": "@ai-sdk/anthropic",
            "api": "https://api.anthropic.com/v1"
          },
          "minimax": {
            "name": "MiniMax",
            "npm": "@ai-sdk/anthropic",
            "api": " https://api.minimax.io/anthropic/v1 "
          },
          "slash-anthropic": {
            "name": "Slash Anthropic",
            "npm": "@ai-sdk/anthropic",
            "api": "https://slash.example/anthropic/v1/"
          },
          "openai": {
            "name": "OpenAI",
            "npm": "@ai-sdk/openai",
            "api": "https://api.openai.com/v1"
          },
          "deepseek": {
            "name": "DeepSeek",
            "npm": "@ai-sdk/openai-compatible",
            "api": "https://api.deepseek.com/v1"
          },
          "openrouter": {
            "name": "OpenRouter",
            "npm": "@openrouter/ai-sdk-provider",
            "api": "https://openrouter.ai/api/v1"
          },
          "gateway": {
            "name": "Merge Gateway",
            "npm": "merge-gateway-ai-sdk-provider",
            "api": "https://gateway.example/v1"
          },
          "unknown-npm": {
            "name": "Mystery",
            "npm": "@ai-sdk/whatever",
            "api": "https://mystery.example/v1"
          },
          "no-npm": {
            "name": "Bare",
            "api": "https://bare.example/v1/"
          },
          "no-api": {
            "name": "Hidden",
            "npm": "@ai-sdk/openai"
          },
          "blank-api": {
            "name": "Blank",
            "npm": "@ai-sdk/openai",
            "api": "   "
          },
          "non-string-api": {
            "name": "Numeric",
            "npm": "@ai-sdk/openai",
            "api": 42
          },
          "malformed-value": "not an object",
          "null-value": null,
          "missing-name": {
            "npm": "@ai-sdk/openai",
            "api": "https://noname.example/v1"
          }
        }
    """.trimIndent()

    @Test
    fun `fetch maps protocols, strips anthropic trailing v1 and hides entries without api`() {
        val transport = FakeTransport { HttpResponse(200, catalogue) }
        val result = LlmBaseUrls.fetch(transport)

        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals("https://models.dev/api.json", request.url)
        assertEquals("application/json", request.headers["Accept"])

        assertTrue(result is LlmBaseUrlsResult.Ok)
        val entries = (result as LlmBaseUrlsResult.Ok).entries
        assertEquals(
            listOf(
                "anthropic",
                "minimax",
                "slash-anthropic",
                "openai",
                "deepseek",
                "openrouter",
                "gateway",
                "unknown-npm",
                "no-npm",
                "missing-name",
            ),
            entries.map { it.id },
        )

        val anthropic = entries.first { it.id == "anthropic" }
        assertEquals("Anthropic", anthropic.name)
        assertEquals("https://api.anthropic.com", anthropic.baseUrl)
        assertEquals(LlmProviders.PROVIDER_ANTHROPIC, anthropic.provider)
        assertEquals("Anthropic", anthropic.protocol)

        assertEquals("https://api.minimax.io/anthropic", entries.first { it.id == "minimax" }.baseUrl)
        assertEquals("https://slash.example/anthropic", entries.first { it.id == "slash-anthropic" }.baseUrl)

        for (id in listOf("openai", "deepseek", "openrouter", "gateway", "unknown-npm", "no-npm", "missing-name")) {
            val entry = entries.first { it.id == id }
            assertEquals(LlmProviders.PROVIDER_COMPATIBLE, entry.provider, "$id should map to the compatible provider")
            assertEquals("OpenAI-compatible", entry.protocol)
        }
        assertEquals("https://api.openai.com/v1", entries.first { it.id == "openai" }.baseUrl)
        assertEquals("https://api.deepseek.com/v1", entries.first { it.id == "deepseek" }.baseUrl)
        assertEquals("https://bare.example/v1/", entries.first { it.id == "no-npm" }.baseUrl)
        assertEquals("https://noname.example/v1", entries.first { it.id == "missing-name" }.baseUrl)
        assertEquals("missing-name", entries.first { it.id == "missing-name" }.name)
        assertFalse(entries.any { it.id == "no-api" || it.id == "blank-api" || it.id == "non-string-api" })
        assertFalse(entries.any { it.id == "malformed-value" || it.id == "null-value" })
    }

    @Test
    fun `facade delegates to the catalogue helper`() {
        val transport = FakeTransport { HttpResponse(200, catalogue) }
        val result = LlmProviders.fetchBaseUrls(transport)
        assertTrue(result is LlmBaseUrlsResult.Ok)
        assertTrue((result as LlmBaseUrlsResult.Ok).entries.isNotEmpty())
    }

    @Test
    fun `catalogue with no usable entries is an empty success`() {
        val transport = FakeTransport {
            HttpResponse(200, """{"a": {"name": "A"}, "b": {"name": "B", "api": "  "}}""")
        }
        assertEquals(LlmBaseUrlsResult.Ok(emptyList()), LlmBaseUrls.fetch(transport))
    }

    @Test
    fun `search matches id, name and url case-insensitively and blank returns all`() {
        val entries = listOf(
            LlmBaseUrlEntry("one-id", "Alpha", "https://u1.example/v1", "compatible", "OpenAI-compatible"),
            LlmBaseUrlEntry("two-id", "Beta", "https://u2.example/v1", "anthropic", "Anthropic"),
            LlmBaseUrlEntry("three-id", "Gamma", "https://u3.example/v1", "compatible", "OpenAI-compatible"),
        )
        assertEquals(entries, LlmBaseUrls.search(entries, "  "))
        // Each query matches exactly one field of one entry.
        assertEquals(listOf("one-id"), LlmBaseUrls.search(entries, "ONE-ID").map { it.id })
        assertEquals(listOf("two-id"), LlmBaseUrls.search(entries, "beta").map { it.id })
        assertEquals(listOf("three-id"), LlmBaseUrls.search(entries, "U3.EXAMPLE").map { it.id })
        // Search covers id, name and URL — not the protocol tag.
        assertEquals(emptyList(), LlmBaseUrls.search(entries, "openai-compatible"))
        assertEquals(emptyList(), LlmBaseUrls.search(entries, "nope"))
    }

    @Test
    fun `trimmed ids are de-duplicated in catalogue order`() {
        val transport = FakeTransport {
            HttpResponse(
                200,
                """
                    {
                      "x": {"name": "First X", "npm": "@ai-sdk/openai", "api": "https://first-x.example/v1"},
                      " x ": {"name": "Second X", "npm": "@ai-sdk/openai", "api": "https://second-x.example/v1"},
                      "y": {"name": "Y", "npm": "@ai-sdk/openai", "api": "https://y.example/v1"},
                      "   ": {"name": "Blank id", "api": "https://blank.example/v1"}
                    }
                """.trimIndent(),
            )
        }
        val result = LlmBaseUrls.fetch(transport)
        assertTrue(result is LlmBaseUrlsResult.Ok)
        val entries = (result as LlmBaseUrlsResult.Ok).entries
        assertEquals(listOf("x", "y"), entries.map { it.id })
        assertEquals("First X", entries.first { it.id == "x" }.name)
    }

    @Test
    fun `hidden or malformed first key does not consume an id from a later valid entry`() {
        val transport = FakeTransport {
            HttpResponse(
                200,
                """
                    {
                      "x": {"name": "Hidden X", "npm": "@ai-sdk/openai"},
                      " x ": {"name": "Malformed X", "npm": "@ai-sdk/openai", "api": 42},
                      "  x  ": {"name": "Valid X", "npm": "@ai-sdk/openai", "api": "https://valid-x.example/v1"}
                    }
                """.trimIndent(),
            )
        }
        val result = LlmBaseUrls.fetch(transport)
        assertTrue(result is LlmBaseUrlsResult.Ok)
        val entries = (result as LlmBaseUrlsResult.Ok).entries
        assertEquals(listOf("x"), entries.map { it.id })
        assertEquals("Valid X", entries.single().name)
        assertEquals("https://valid-x.example/v1", entries.single().baseUrl)
    }

    @Test
    fun `http errors are scrubbed of the catalogue url and query keys`() {
        val transport = FakeTransport {
            HttpResponse(
                503,
                "upstream https://models.dev/api.json failed?key=super-secret-value",
            )
        }
        val result = LlmBaseUrls.fetch(transport)
        assertTrue(result is LlmBaseUrlsResult.Failed)
        val message = (result as LlmBaseUrlsResult.Failed).message
        assertTrue(message.contains("HTTP 503"), message)
        assertFalse(message.contains("models.dev"), message)
        assertFalse(message.contains("super-secret-value"), message)
        assertTrue(message.contains("[endpoint]"), message)
        assertTrue(message.contains("key=[redacted]"), message)
    }

    @Test
    fun `http auth and rate-limit branches are named and scrubbed`() {
        val unauthorised = LlmBaseUrls.fetch(
            FakeTransport { HttpResponse(401, "denied https://models.dev/api.json?key=leak-me") },
        )
        assertTrue(unauthorised is LlmBaseUrlsResult.Failed)
        val authMessage = (unauthorised as LlmBaseUrlsResult.Failed).message
        assertTrue(authMessage.contains("HTTP 401"), authMessage)
        assertFalse(authMessage.contains("leak-me"), authMessage)
        assertTrue(authMessage.contains("[endpoint]"), authMessage)

        val forbidden = LlmBaseUrls.fetch(FakeTransport { HttpResponse(403, "forbidden") })
        assertTrue(forbidden is LlmBaseUrlsResult.Failed)
        assertTrue((forbidden as LlmBaseUrlsResult.Failed).message.contains("HTTP 403"))

        val rateLimited = LlmBaseUrls.fetch(FakeTransport { HttpResponse(429, "slow down") })
        assertTrue(rateLimited is LlmBaseUrlsResult.Failed)
        val rateMessage = (rateLimited as LlmBaseUrlsResult.Failed).message
        assertTrue(rateMessage.contains("rate limited"), rateMessage)
        assertTrue(rateMessage.contains("HTTP 429"), rateMessage)
    }

    @Test
    fun `network exceptions become scrubbed failures`() {
        val transport = FakeTransport {
            throw LlmError.Network("connect to https://models.dev/api.json?key=abc failed")
        }
        val result = LlmBaseUrls.fetch(transport)
        assertTrue(result is LlmBaseUrlsResult.Failed)
        val message = (result as LlmBaseUrlsResult.Failed).message
        assertTrue(message.startsWith("network error"), message)
        assertFalse(message.contains("models.dev"), message)
        assertFalse(message.contains("abc"), message)
    }

    @Test
    fun `generic exceptions become scrubbed network failures`() {
        val result = LlmBaseUrls.fetch(
            FakeTransport {
                throw IllegalStateException("socket died for https://models.dev/api.json?key=xyz")
            },
        )
        assertTrue(result is LlmBaseUrlsResult.Failed)
        val message = (result as LlmBaseUrlsResult.Failed).message
        assertTrue(message.startsWith("network error: "), message)
        assertFalse(message.contains("models.dev"), message)
        assertFalse(message.contains("xyz"), message)
    }

    @Test
    fun `non-json and non-object bodies fail with a parse message`() {
        val badJson = LlmBaseUrls.fetch(FakeTransport { HttpResponse(200, "not json") })
        assertTrue(badJson is LlmBaseUrlsResult.Failed)
        assertTrue((badJson as LlmBaseUrlsResult.Failed).message.contains("could not parse base URL catalogue"))

        val arrayRoot = LlmBaseUrls.fetch(FakeTransport { HttpResponse(200, "[1, 2, 3]") })
        assertTrue(arrayRoot is LlmBaseUrlsResult.Failed)
        assertTrue((arrayRoot as LlmBaseUrlsResult.Failed).message.contains("could not parse base URL catalogue"))
    }
}
