package dev.gyattodash.app

import dev.gyattodash.decoder.HttpRequest
import dev.gyattodash.decoder.HttpResponse
import dev.gyattodash.decoder.HttpTransport
import dev.gyattodash.decoder.LlmProviderConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Connection test probe, scrubbing and UI probe state (#170). */
class AuthoringConnectionProbeTest {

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

    private fun data(json: String): String = "data: $json"

    private fun sse(vararg lines: String): String = lines.joinToString("\n") + "\n"

    private fun quoted(text: String): String = JsonPrimitive(text).toString()

    private fun openAiCompleted(text: String): String = sse(
        "event: response.completed",
        data(
            """{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":${quoted(text)}}]}]}}""",
        ),
        "",
    )

    private fun compatibleCompleted(text: String): String = sse(
        data(
            """{"choices":[{"delta":{"content":${quoted(text)}},"finish_reason":"stop"}]}""",
        ),
        "",
        "data: [DONE]",
        "",
    )

    private fun anthropicCompleted(text: String): String = sse(
        "event: message_start",
        data("""{"type":"message_start","message":{"usage":{"input_tokens":1,"output_tokens":0}}}"""),
        "",
        "event: content_block_start",
        data("""{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}"""),
        "",
        "event: content_block_delta",
        data(
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":${quoted(text)}}}""",
        ),
        "",
        "event: message_delta",
        data("""{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":1}}"""),
        "",
        "event: message_stop",
        data("""{"type":"message_stop"}"""),
        "",
    )

    private fun googleCompleted(text: String): String = sse(
        data(
            """{"candidates":[{"content":{"parts":[{"text":${quoted(text)}}]},"finishReason":"STOP"}]}""",
        ),
        "",
    )

    private fun openAiConfig(
        apiKey: String = "sk-secret-key-12345",
        model: String = "gpt-5-mini",
    ) = LlmProviderConfig(
        provider = "openai",
        apiKey = apiKey,
        model = model,
        supportsImages = true,
        supportsThinking = true,
        reasoningEffort = "high",
    )

    private fun compatibleConfig(
        baseUrl: String = "http://localhost:11434/v1",
        apiKey: String = "",
    ) = LlmProviderConfig(
        provider = "compatible",
        baseUrl = baseUrl,
        apiKey = apiKey,
        model = "llama3.1",
        supportsThinking = true,
        reasoningEffort = "high",
    )

    private fun expectSuccess(result: ConnectionTestResult): ConnectionTestResult.Success {
        assertTrue("expected Success, got $result", result is ConnectionTestResult.Success)
        return result as ConnectionTestResult.Success
    }

    private fun expectFailed(result: ConnectionTestResult): ConnectionTestResult.Failed {
        assertTrue("expected Failed, got $result", result is ConnectionTestResult.Failed)
        return result as ConnectionTestResult.Failed
    }

    // -- Probe success paths --------------------------------------------------

    @Test
    fun `openai success uses the responses stream with a tiny no-reasoning probe request`() {
        val transport = FakeTransport { HttpResponse(200, openAiCompleted("OK.")) }
        val result = expectSuccess(
            AuthoringConnectionTest.probe(openAiConfig(), transport, nowMs = { 1000L }),
        )
        assertEquals("OK.", result.reply)

        val request = transport.requests.single()
        assertEquals("POST", request.method)
        assertEquals("https://api.openai.com/v1/responses", request.url)
        assertEquals("Bearer sk-secret-key-12345", request.headers["Authorization"])
        val body = jsonBody(request)
        assertEquals("gpt-5-mini", body["model"]!!.jsonPrimitive.content)
        assertEquals(true, body["stream"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(64, body["max_output_tokens"]!!.jsonPrimitive.content.toInt())
        assertNull("probe sends no reasoning parameters", body["reasoning"])
        assertNull("probe sends no authoring skill/system prompt", body["instructions"])
        val input = body["input"]!!.jsonArray
        assertEquals(1, input.size)
        val message = input[0].jsonObject
        assertEquals("user", message["role"]!!.jsonPrimitive.content)
        assertEquals("Reply with OK.", message["content"]!!.jsonPrimitive.content)
        assertFalse(request.body.contains("SKILL"))
        assertFalse(request.body.contains("authoring"))
    }

    @Test
    fun `anthropic success sends one user turn with max tokens tiny and no thinking system or history`() {
        val transport = FakeTransport { HttpResponse(200, anthropicCompleted("OK.")) }
        val result = expectSuccess(
            AuthoringConnectionTest.probe(
                LlmProviderConfig(
                    provider = "anthropic",
                    apiKey = "sk-ant-secret-12345",
                    model = "claude-sonnet-4-8",
                    supportsThinking = true,
                    reasoningEffort = "high",
                ),
                transport,
                nowMs = { 5000L },
            ),
        )
        assertEquals("OK.", result.reply)

        val request = transport.requests.single()
        assertEquals("https://api.anthropic.com/v1/messages", request.url)
        assertEquals("sk-ant-secret-12345", request.headers["x-api-key"])
        val body = jsonBody(request)
        assertEquals("claude-sonnet-4-8", body["model"]!!.jsonPrimitive.content)
        assertEquals(64, body["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(true, body["stream"]!!.jsonPrimitive.content.toBoolean())
        assertNull(body["thinking"])
        assertNull(body["system"])
        val messages = body["messages"]!!.jsonArray
        assertEquals(1, messages.size)
        val message = messages[0].jsonObject
        assertEquals("user", message["role"]!!.jsonPrimitive.content)
        val content = message["content"]!!.jsonArray
        assertEquals(1, content.size)
        assertEquals("text", content[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("Reply with OK.", content[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun `google success sends one user turn with tiny output tokens and no thinking config`() {
        val transport = FakeTransport { HttpResponse(200, googleCompleted("OK.")) }
        val result = expectSuccess(
            AuthoringConnectionTest.probe(
                LlmProviderConfig(
                    provider = "google",
                    apiKey = "g-secret-key-12345",
                    model = "gemini-3-pro-preview",
                    supportsThinking = true,
                    reasoningEffort = "high",
                ),
                transport,
                nowMs = { 7000L },
            ),
        )
        assertEquals("OK.", result.reply)

        val request = transport.requests.single()
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-pro-preview:streamGenerateContent?alt=sse&key=g-secret-key-12345",
            request.url,
        )
        val body = jsonBody(request)
        assertNull(body["systemInstruction"])
        val contents = body["contents"]!!.jsonArray
        assertEquals(1, contents.size)
        val content = contents[0].jsonObject
        assertEquals("user", content["role"]!!.jsonPrimitive.content)
        val parts = content["parts"]!!.jsonArray
        assertEquals(1, parts.size)
        assertEquals("Reply with OK.", parts[0].jsonObject["text"]!!.jsonPrimitive.content)
        val config = body["generationConfig"]!!.jsonObject
        assertEquals(64, config["maxOutputTokens"]!!.jsonPrimitive.content.toInt())
        assertNull(config["thinkingConfig"])
    }

    @Test
    fun `openai-compatible success sends one user turn without reasoning params or a key`() {
        val transport = FakeTransport { HttpResponse(200, compatibleCompleted("OK.")) }
        val result = expectSuccess(
            AuthoringConnectionTest.probe(compatibleConfig(), transport, nowMs = { 9000L }),
        )
        assertEquals("OK.", result.reply)

        val request = transport.requests.single()
        assertEquals("http://localhost:11434/v1/chat/completions", request.url)
        assertNull(request.headers["Authorization"])
        val body = jsonBody(request)
        assertEquals("llama3.1", body["model"]!!.jsonPrimitive.content)
        assertEquals(true, body["stream"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(64, body["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertNull(body["reasoning_effort"])
        assertNull(body["reasoning"])
        val messages = body["messages"]!!.jsonArray
        assertEquals(1, messages.size)
        assertEquals("user", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("Reply with OK.", messages[0].jsonObject["content"]!!.jsonPrimitive.content)
        assertFalse(request.body.contains("SKILL"))
    }

    @Test
    fun `probe trims the reply and measures injected clock latency nonnegatively`() {
        val transport = FakeTransport { HttpResponse(200, googleCompleted("  OK.  ")) }
        val ticks = ArrayDeque(listOf(1000L, 1342L))
        val first = expectSuccess(
            AuthoringConnectionTest.probe(
                LlmProviderConfig(
                    provider = "google",
                    apiKey = "g-key-12345",
                    model = "gemini-3-pro-preview",
                ),
                transport,
                nowMs = { ticks.removeFirst() },
            ),
        )
        assertEquals("OK.", first.reply)
        assertEquals(342L, first.latencyMs)

        val backwards = ArrayDeque(listOf(2000L, 1900L))
        val second = expectSuccess(
            AuthoringConnectionTest.probe(
                LlmProviderConfig(
                    provider = "google",
                    apiKey = "g-key-12345",
                    model = "gemini-3-pro-preview",
                ),
                FakeTransport { HttpResponse(200, googleCompleted("OK.")) },
                nowMs = { backwards.removeFirst() },
            ),
        )
        assertEquals(0L, second.latencyMs)
    }

    // -- Probe failures and scrubbing ----------------------------------------

    @Test
    fun `empty or whitespace replies are treated as failures`() {
        val empty = AuthoringConnectionTest.probe(
            compatibleConfig(),
            FakeTransport { HttpResponse(200, compatibleCompleted("")) },
        )
        val emptyFailed = expectFailed(empty)
        assertTrue(emptyFailed.message.contains("empty", ignoreCase = true))

        val blank = AuthoringConnectionTest.probe(
            compatibleConfig(),
            FakeTransport { HttpResponse(200, compatibleCompleted("   \n ")) },
        )
        assertTrue(expectFailed(blank).message.contains("empty", ignoreCase = true))
    }

    @Test
    fun `auth parse network and config errors fail cleanly with scrubbed secrets and urls`() {
        // Auth failure echoes the API key in the provider body.
        val authConfig = openAiConfig(apiKey = "sk-secret-key-12345")
        val auth = expectFailed(
            AuthoringConnectionTest.probe(
                authConfig,
                FakeTransport {
                    HttpResponse(
                        401,
                        """{"error":{"message":"Incorrect API key provided: sk-secret-key-12345"}}""",
                    )
                },
            ),
        )
        assertTrue(auth.message.contains("authentication failed"))
        assertFalse(auth.message.contains("sk-secret-key-12345"))

        // Parse failure on a malformed SSE payload.
        val parse = expectFailed(
            AuthoringConnectionTest.probe(
                openAiConfig(),
                FakeTransport { HttpResponse(200, "data: not-json\n\n") },
            ),
        )
        assertTrue(parse.message.contains("parse", ignoreCase = true))

        // Network failure message carries the base URL, a key= query and the key.
        val networkConfig = compatibleConfig(
            baseUrl = "http://localhost:11434/v1",
            apiKey = "sk-super-secret-1234",
        )
        val network = expectFailed(
            AuthoringConnectionTest.probe(
                networkConfig,
                FakeTransport {
                    throw RuntimeException(
                        "failed at http://localhost:11434/v1?key=SECRETQ and sk-super-secret-1234",
                    )
                },
            ),
        )
        assertFalse(network.message.contains("http://localhost:11434/v1"))
        assertFalse(network.message.contains("SECRETQ"))
        assertFalse(network.message.contains("sk-super-secret-1234"))
        assertTrue(network.message.contains("[endpoint]"))
        assertTrue(network.message.contains("key=[redacted]"))
        assertTrue(network.message.contains("[redacted]"))

        // Unknown provider config error.
        val configError = expectFailed(
            AuthoringConnectionTest.probe(
                LlmProviderConfig(provider = "acme", apiKey = "k", model = "m"),
                FakeTransport { error("no request expected") },
            ),
        )
        assertTrue(configError.message.contains("acme"))
    }

    @Test
    fun `scrub removes the key base url and key query values`() {
        val config = LlmProviderConfig(
            provider = "google",
            baseUrl = "https://generativelanguage.googleapis.com",
            apiKey = "AIza-secret-123456",
            model = "gemini",
        )
        val scrubbed = AuthoringConnectionTest.scrub(
            "boom https://generativelanguage.googleapis.com/v1beta?key=AIza-secret-123456 " +
                "AIza-secret-123456 Bearer AIza-secret-123456",
            config,
        )
        assertFalse(scrubbed.contains("AIza-secret-123456"))
        assertFalse(scrubbed.contains("https://generativelanguage.googleapis.com"))
        assertTrue(scrubbed.contains("[endpoint]"))
        assertTrue(scrubbed.contains("key=[redacted]"))

        // A configured base URL with a trailing slash and arbitrary URLs scrub too.
        val trailing = AuthoringConnectionTest.scrub(
            "POST https://api.example.com/v1/responses failed via https://other.example/x?key=zzz",
            LlmProviderConfig(
                provider = "openai",
                baseUrl = "https://api.example.com/v1/",
                apiKey = "sk-secret-key-12345",
                model = "m",
            ),
        )
        assertFalse(trailing.contains("https://api.example.com"))
        assertFalse(trailing.contains("https://other.example"))
        assertFalse(trailing.contains("zzz"))
    }

    @Test
    fun `readiness precheck fails fast without calling the transport or clock`() {
        val cases = listOf(
            Triple(
                LlmProviderConfig(provider = "openai", apiKey = "k", model = " "),
                "model",
                "blank model",
            ),
            Triple(
                LlmProviderConfig(provider = "openai", apiKey = " ", model = "gpt-5"),
                "API key",
                "hosted key",
            ),
            Triple(
                LlmProviderConfig(provider = "claude", apiKey = "", model = "claude"),
                "API key",
                "hosted alias key",
            ),
            Triple(
                LlmProviderConfig(provider = "compatible", baseUrl = " ", model = "llama3"),
                "base URL",
                "compatible base url",
            ),
            Triple(
                LlmProviderConfig(provider = "acme", apiKey = "k", model = "m"),
                "acme",
                "unknown provider",
            ),
        )
        for ((config, needle, label) in cases) {
            val transport = FakeTransport { error("transport must not be called for $label") }
            val result = expectFailed(
                AuthoringConnectionTest.probe(
                    config,
                    transport,
                    nowMs = { error("clock must not be called for $label") },
                ),
            )
            assertTrue("$label: ${result.message}", result.message.contains(needle, ignoreCase = true))
            assertTrue("$label made a request", transport.requests.isEmpty())
        }
    }

    // -- UI probe state cursor and copy --------------------------------------

    @Test
    fun `connection test state guards late results and disables the button while testing`() {
        val initial = ConnectionTestState()
        assertEquals(ConnectionTestPhase.Idle, initial.phase)
        assertTrue(initial.canTest)
        assertNull(initial.result)

        val started = initial.started("fingerprint")
        assertEquals(ConnectionTestPhase.Testing, started.phase)
        assertTrue(started.testing)
        assertFalse(started.canTest)
        assertNull(started.result)
        assertEquals(initial.token + 1, started.token)

        // A result for an older token is ignored entirely.
        val stale = started.finished(started.token - 1, ConnectionTestResult.Success(10, "OK."))
        assertEquals(started, stale)

        val success = started.finished(
            started.token,
            ConnectionTestResult.Success(342, "OK."),
        )
        assertEquals(ConnectionTestPhase.Success, success.phase)
        assertFalse(success.testing)
        assertTrue(success.canTest)
        assertEquals(342L, (success.result as ConnectionTestResult.Success).latencyMs)

        val failed = ConnectionTestState().started("fp").let { s ->
            s.finished(s.token, ConnectionTestResult.Failed("boom"))
        }
        assertEquals(ConnectionTestPhase.Failure, failed.phase)
        assertEquals("boom", (failed.result as ConnectionTestResult.Failed).message)

        // Invalidation clears the result and bumps the token so a late result
        // from the invalidated run cannot resurrect it.
        val invalidated = success.invalidate("next")
        assertEquals(ConnectionTestPhase.Idle, invalidated.phase)
        assertEquals("next", invalidated.fingerprint)
        assertFalse(invalidated.testing)
        assertNull(invalidated.result)
        assertEquals(success.token + 1, invalidated.token)
        assertEquals(
            invalidated,
            invalidated.finished(success.token, ConnectionTestResult.Success(1, "late")),
        )
        // Invalidation with the same fingerprint also resets (field edits that
        // leave identity unchanged still drop the prior result).
        val reset = success.invalidate()
        assertEquals(success.fingerprint, reset.fingerprint)
        assertEquals(ConnectionTestPhase.Idle, reset.phase)
        assertEquals(success.token + 1, reset.token)
    }

    @Test
    fun `profile fingerprint changes on profile switch name and every tested field`() {
        val base = AiProfile(
            id = "p1",
            name = "Work",
            provider = "openai",
            baseUrl = "",
            apiKey = "sk-key",
            model = "gpt-5-mini",
            supportsImages = true,
            supportsThinking = true,
        )
        val fingerprint = AuthoringConnectionTest.profileFingerprint(base)
        assertEquals(fingerprint, AuthoringConnectionTest.profileFingerprint(base.copy()))
        // The UI state must not retain a second raw copy of the API key.
        assertFalse("fingerprint leaked the API key", fingerprint.contains("sk-key"))
        assertFalse(fingerprint.contains(base.apiKey))
        val variants = listOf(
            base.copy(id = "p2"),
            base.copy(name = "Home"),
            base.copy(provider = "anthropic"),
            base.copy(baseUrl = "https://proxy.example"),
            base.copy(apiKey = "sk-other"),
            base.copy(model = "gpt-5"),
            base.copy(supportsImages = false),
            base.copy(supportsThinking = false),
        )
        for (variant in variants) {
            assertNotNull(variant)
            assertTrue(
                "fingerprint must change for $variant",
                AuthoringConnectionTest.profileFingerprint(variant) != fingerprint,
            )
        }
        // A profile-only ordering change (different id) is distinct, while the
        // same fields with a different reasoning effort (not stored on a profile)
        // are identical.
        assertEquals(
            AuthoringConnectionTest.profileFingerprint(base),
            AuthoringConnectionTest.profileFingerprint(base.copy()),
        )
    }

    @Test
    fun `forFingerprint clears stale result and testing state before rendering a new profile snapshot`() {
        val success = ConnectionTestState(fingerprint = "fp-a")
            .started("fp-a")
            .let { state ->
                state.finished(state.token, ConnectionTestResult.Success(120, "OK."))
            }
        assertEquals(ConnectionTestPhase.Success, success.phase)
        // The same fingerprint keeps the result visible.
        assertEquals(success, success.forFingerprint("fp-a"))

        // A profile switch / tested field or name edit clears the stale text
        // immediately and bumps the token so a late result is discarded.
        val changed = success.forFingerprint("fp-b")
        assertEquals(ConnectionTestPhase.Idle, changed.phase)
        assertEquals("fp-b", changed.fingerprint)
        assertNull(changed.result)
        assertFalse(changed.testing)
        assertEquals(success.token + 1, changed.token)
        assertEquals(
            changed,
            changed.finished(success.token, ConnectionTestResult.Success(1, "late")),
        )

        // A testing state is also cleared and disables nothing stale.
        val testing = ConnectionTestState(fingerprint = "fp-a").started("fp-a")
        val resetTesting = testing.forFingerprint("fp-b")
        assertEquals(ConnectionTestPhase.Idle, resetTesting.phase)
        assertFalse(resetTesting.testing)
        assertTrue(resetTesting.canTest)
        assertEquals(testing.token + 1, resetTesting.token)
        // And the state fingerprint itself never holds the raw key.
        val profile = AiProfile(
            id = "p1",
            name = "Work",
            provider = "openai",
            apiKey = "sk-raw-secret-12345",
            model = "gpt-5",
        )
        val started = ConnectionTestState().started(
            AuthoringConnectionTest.profileFingerprint(profile),
        )
        assertFalse(started.fingerprint.contains("sk-raw-secret-12345"))
        assertFalse(started.toString().contains("sk-raw-secret-12345"))
    }

    @Test
    fun `status copy matches testing connected and failed messages`() {
        assertEquals("Testing…", AuthoringConnectionTest.TESTING_MESSAGE)
        assertEquals(
            "Connected — OpenAI · gpt-5-mini replied in 412 ms.",
            AuthoringConnectionTest.connectedMessage("openai", " gpt-5-mini ", 412),
        )
        assertEquals(
            "Connected — Anthropic · claude-sonnet-4-8 replied in 0 ms.",
            AuthoringConnectionTest.connectedMessage("claude", "claude-sonnet-4-8", 0),
        )
        assertEquals(
            "Connected — OpenAI-compatible · llama3.1 replied in 65 ms.",
            AuthoringConnectionTest.connectedMessage("openai-compatible", "llama3.1", 65),
        )
        assertEquals(
            "Connection failed: authentication failed",
            AuthoringConnectionTest.failedMessage("authentication failed"),
        )
    }
}
