package dev.gyattodash.decoder

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Streaming/multimodal provider contracts (#77): SSE parsing for all four
 * providers, image input shapes, thinking summaries, reasoning replay metadata,
 * cancellation, and the model-list helper.
 */
class LlmStreamingTest {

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

    private fun sse(vararg lines: String): String =
        lines.joinToString("\n", postfix = "\n")

    private fun data(json: String): String = "data: $json"

    // -- OpenAI Responses -----------------------------------------------------

    @Test
    fun `openai stream uses the responses api with image input and reasoning summaries`() {
        val sseBody = listOf(
            "event: response.reasoning_summary_text.delta",
            data("""{"type":"response.reasoning_summary_text.delta","delta":"Plan "}"""),
            "",
            "event: response.reasoning_summary_text.delta",
            data("""{"type":"response.reasoning_summary_text.delta","delta":"dial"}"""),
            "",
            "event: response.output_text.delta",
            data("""{"type":"response.output_text.delta","delta":"{\"schema"}"""),
            "",
            "event: response.output_text.delta",
            data("""{"type":"response.output_text.delta","delta":"_version\":2}"}"""),
            "",
            "event: response.output_item.done",
            data(
                """{"type":"response.output_item.done","item":{"type":"reasoning","id":"rs_1","summary":[{"type":"summary_text","text":"Plan dial"}],"encrypted_content":"enc-123"}}""",
            ),
            "",
            "event: response.completed",
            data(
                """{"type":"response.completed","response":{"status":"completed","output":[{"type":"reasoning","id":"rs_1","summary":[{"type":"summary_text","text":"Plan dial"}],"encrypted_content":"enc-123"}],"usage":{"input_tokens":10,"output_tokens":5,"total_tokens":15,"output_tokens_details":{"reasoning_tokens":2}}}}""",
            ),
            "",
        ).joinToString("\n")
        val transport = FakeTransport { HttpResponse(200, sseBody) }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "openai",
                apiKey = "sk-test",
                model = "gpt-5",
                reasoningEffort = "high",
            ),
            transport,
        )
        val events = mutableListOf<LlmStreamEvent>()
        val response = provider.stream(
            LlmRequest(
                messages = listOf(
                    LlmMessage.system("You author gauges."),
                    LlmMessage.user(
                        "Make this",
                        attachments = listOf(LlmAttachment("image/jpeg", "AAAA")),
                    ),
                ),
                maxTokens = 900,
            ),
            onEvent = { events += it },
        )
        val request = transport.requests.single()
        assertEquals("POST", request.method)
        assertEquals("https://api.openai.com/v1/responses", request.url)
        assertEquals("Bearer sk-test", request.headers["Authorization"])
        val body = jsonBody(request)
        assertEquals("gpt-5", body["model"]!!.jsonPrimitive.content)
        assertEquals(true, body["stream"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("You author gauges.", body["instructions"]!!.jsonPrimitive.content)
        assertEquals(900, body["max_output_tokens"]!!.jsonPrimitive.content.toInt())
        val reasoningParam = body["reasoning"]!!.jsonObject
        assertEquals("high", reasoningParam["effort"]!!.jsonPrimitive.content)
        assertEquals("auto", reasoningParam["summary"]!!.jsonPrimitive.content)
        val input = body["input"]!!.jsonArray
        assertEquals(1, input.size)
        val user = input[0].jsonObject
        assertEquals("user", user["role"]!!.jsonPrimitive.content)
        val content = user["content"]!!.jsonArray
        assertEquals("input_text", content[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("Make this", content[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("input_image", content[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(
            "data:image/jpeg;base64,AAAA",
            content[1].jsonObject["image_url"]!!.jsonPrimitive.content,
        )

        assertEquals(
            listOf<LlmStreamEvent>(
                LlmStreamEvent.ThinkingDelta("Plan "),
                LlmStreamEvent.ThinkingDelta("dial"),
                LlmStreamEvent.TextDelta("{\"schema"),
                LlmStreamEvent.TextDelta("_version\":2}"),
            ),
            events,
        )
        assertEquals("{\"schema_version\":2}", response.content)
        assertEquals("Plan dial", response.thinking)
        assertEquals(LlmFinishReason.STOP, response.finishReason)
        assertEquals(15, response.usage?.totalTokens)
        assertEquals(2, response.usage?.reasoningTokens)
        val meta = assertNotNull(response.reasoningMeta)
        assertTrue(meta.contains("enc-123"))

        // Replay: the opaque reasoning item goes back into the next request input.
        val replyTransport = FakeTransport { HttpResponse(200, sseBody) }
        val replayProvider = LlmProviders.build(
            LlmProviderConfig(provider = "openai", apiKey = "sk-test", model = "gpt-5"),
            replyTransport,
        )
        replayProvider.stream(
            LlmRequest(
                messages = listOf(
                    LlmMessage.system("You author gauges."),
                    LlmMessage.user("Make this"),
                    LlmMessage.assistant("{\"schema_version\":2}", reasoningMeta = meta),
                    LlmMessage.user("make it red"),
                ),
            ),
            onEvent = {},
        )
        val replayInput = jsonBody(replyTransport.requests.single())["input"]!!.jsonArray
        assertEquals("user", replayInput[0].jsonObject["role"]!!.jsonPrimitive.content)
        val reasoningItem = replayInput[1].jsonObject
        assertEquals("reasoning", reasoningItem["type"]!!.jsonPrimitive.content)
        assertEquals("enc-123", reasoningItem["encrypted_content"]!!.jsonPrimitive.content)
        assertEquals("assistant", replayInput[2].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("user", replayInput[3].jsonObject["role"]!!.jsonPrimitive.content)
    }

    @Test
    fun `openai responses completed output is used as a fallback when no deltas arrived`() {
        val transport = FakeTransport {
            HttpResponse(
                200,
                sse(
                    "event: response.completed",
                    data(
                        """{"type":"response.completed","response":{"status":"completed","output":[{"type":"reasoning","id":"r","summary":[{"type":"summary_text","text":"why"}],"encrypted_content":"e"},{"type":"message","role":"assistant","content":[{"type":"output_text","text":"hello"}]}],"usage":{"input_tokens":2,"output_tokens":1,"total_tokens":3}}}""",
                    ),
                ),
            )
        }
        val provider = LlmProviders.build(
            LlmProviderConfig(provider = "openai", apiKey = "k", model = "gpt-5"),
            transport,
        )
        val events = mutableListOf<LlmStreamEvent>()
        val response = provider.stream(
            LlmRequest(messages = listOf(LlmMessage.user("hi"))),
            onEvent = { events += it },
        )
        assertEquals("hello", response.content)
        assertEquals("why", response.thinking)
        assertTrue(events.contains(LlmStreamEvent.TextDelta("hello")))
        assertTrue(events.contains(LlmStreamEvent.ThinkingDelta("why")))
        assertTrue(response.reasoningMeta!!.contains("\"encrypted_content\""))
    }

    @Test
    fun `openai reasoning effort override treats empty as explicit Auto while null falls back to config`() {
        val sseBody = sse(
            "event: response.completed",
            data("""{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"ok"}]}]}}"""),
            "",
        )
        val transport = FakeTransport { HttpResponse(200, sseBody) }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "openai",
                apiKey = "sk-test",
                model = "gpt-5",
                reasoningEffort = "high",
            ),
            transport,
        )
        fun effortFor(request: LlmRequest): String? {
            provider.stream(request, onEvent = {})
            val body = jsonBody(transport.requests.last())
            val reasoning = body["reasoning"]!!.jsonObject
            return reasoning["effort"]?.jsonPrimitive?.content
        }
        val messages = listOf(LlmMessage.user("hi"))

        // Explicit Auto ("") suppresses the configured effort but keeps summaries.
        assertEquals(null, effortFor(LlmRequest(messages = messages, reasoningEffort = "")))
        val autoBody = jsonBody(transport.requests.last())
        assertEquals("auto", autoBody["reasoning"]!!.jsonObject["summary"]!!.jsonPrimitive.content)
        // null still falls back to the configured effort.
        assertEquals("high", effortFor(LlmRequest(messages = messages, reasoningEffort = null)))
        assertEquals("high", effortFor(LlmRequest(messages = messages)))
        // A non-empty override wins over config.
        assertEquals("low", effortFor(LlmRequest(messages = messages, reasoningEffort = "low")))
        // OpenAI Responses primary wire carries the new provider-extras values.
        assertEquals("max", effortFor(LlmRequest(messages = messages, reasoningEffort = "max")))
        assertEquals("xhigh", effortFor(LlmRequest(messages = messages, reasoningEffort = "xhigh")))

        // A stored max value sends through the same reasoning.effort field.
        val maxTransport = FakeTransport { HttpResponse(200, sseBody) }
        val maxProvider = LlmProviders.build(
            LlmProviderConfig(
                provider = "openai",
                apiKey = "sk-test",
                model = "gpt-5",
                reasoningEffort = "max",
            ),
            maxTransport,
        )
        maxProvider.stream(LlmRequest(messages = messages), onEvent = {})
        val maxReasoning = jsonBody(maxTransport.requests.single())["reasoning"]!!.jsonObject
        assertEquals("max", maxReasoning["effort"]!!.jsonPrimitive.content)
    }

    // -- OpenAI-compatible ----------------------------------------------------

    @Test
    fun `compatible stream sends chat completions sse with image data urls and parses reasoning defensively`() {
        val sseBody = sse(
            data("""{"choices":[{"delta":{"reasoning_content":"Think"}}]}"""),
            "",
            data("""{"choices":[{"delta":{"content":"{\"schema"}}]}"""),
            "",
            data("""{"choices":[{"delta":{"content":"_version\":2}","reasoning":" more"},"finish_reason":"stop"}]}"""),
            "",
            data("""{"choices":[],"usage":{"prompt_tokens":7,"completion_tokens":3,"total_tokens":10}}"""),
            "",
            "data: [DONE]",
            "",
        )
        val transport = FakeTransport { HttpResponse(200, sseBody) }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "compatible",
                baseUrl = "https://api.deepseek.com/v1",
                apiKey = "ds-key",
                model = "deepseek-reasoner",
            ),
            transport,
        )
        val events = mutableListOf<LlmStreamEvent>()
        val response = provider.stream(
            LlmRequest(
                messages = listOf(
                    LlmMessage.system("sys"),
                    LlmMessage.user("look", listOf(LlmAttachment("image/png", "BBBB"))),
                ),
            ),
            onEvent = { events += it },
        )
        val request = transport.requests.single()
        assertEquals("https://api.deepseek.com/v1/chat/completions", request.url)
        assertEquals("Bearer ds-key", request.headers["Authorization"])
        val body = jsonBody(request)
        assertEquals(true, body["stream"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(true, body["stream_options"]!!.jsonObject["include_usage"]!!.jsonPrimitive.content.toBoolean())
        assertNull(body["reasoning_effort"], "compatible gets no reasoning param unless configured")
        assertNull(body["reasoning"])
        val user = body["messages"]!!.jsonArray[1].jsonObject
        val parts = user["content"]!!.jsonArray
        assertEquals("text", parts[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("image_url", parts[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(
            "data:image/png;base64,BBBB",
            parts[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content,
        )
        assertEquals(
            listOf<LlmStreamEvent>(
                LlmStreamEvent.ThinkingDelta("Think"),
                LlmStreamEvent.TextDelta("{\"schema"),
                LlmStreamEvent.ThinkingDelta(" more"),
                LlmStreamEvent.TextDelta("_version\":2}"),
            ),
            events,
        )
        assertEquals("{\"schema_version\":2}", response.content)
        assertEquals("Think more", response.thinking)
        assertEquals(LlmFinishReason.STOP, response.finishReason)
        assertEquals(10, response.usage?.totalTokens)
        assertTrue(response.reasoningMeta!!.contains("Think more"))
    }

    @Test
    fun `compatible parses openrouter reasoning_details and sends configured effort only`() {
        val sseBody = sse(
            data("""{"choices":[{"delta":{"reasoning_details":[{"type":"reasoning.summary","summary":"A"},{"type":"reasoning.text","text":"B"}]}}]}"""),
            "",
            data("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""),
            "",
            "data: [DONE]",
            "",
        )
        val transport = FakeTransport { HttpResponse(200, sseBody) }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "compatible",
                baseUrl = "https://openrouter.ai/api/v1",
                model = "m",
                reasoningEffort = "medium",
            ),
            transport,
        )
        val response = provider.stream(
            LlmRequest(messages = listOf(LlmMessage.user("hi"))),
            onEvent = {},
        )
        assertEquals("AB", response.thinking)
        assertEquals("ok", response.content)
        val body = jsonBody(transport.requests.single())
        assertEquals("medium", body["reasoning_effort"]!!.jsonPrimitive.content)
    }

    @Test
    fun `compatible reasoning effort override treats empty as explicit Auto and passes through max`() {
        val sseBody = sse(
            data("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""),
            "",
            "data: [DONE]",
            "",
        )
        val transport = FakeTransport { HttpResponse(200, sseBody) }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "compatible",
                baseUrl = "https://api.deepseek.com/v1",
                model = "deepseek-reasoner",
                reasoningEffort = "medium",
            ),
            transport,
        )
        fun effortFor(request: LlmRequest): String? {
            provider.stream(request, onEvent = {})
            return jsonBody(transport.requests.last())["reasoning_effort"]?.jsonPrimitive?.content
        }
        val messages = listOf(LlmMessage.user("hi"))

        assertEquals(null, effortFor(LlmRequest(messages = messages, reasoningEffort = "")))
        assertEquals("medium", effortFor(LlmRequest(messages = messages, reasoningEffort = null)))
        assertEquals("max", effortFor(LlmRequest(messages = messages, reasoningEffort = "max")))
        assertEquals("xhigh", effortFor(LlmRequest(messages = messages, reasoningEffort = "xhigh")))
    }

    // -- Anthropic ------------------------------------------------------------

    @Test
    fun `anthropic stream sends adaptive summarized thinking images before text and preserves signatures`() {
        val sseBody = sse(
            "event: message_start",
            data("""{"type":"message_start","message":{"usage":{"input_tokens":20,"output_tokens":0}}}"""),
            "",
            "event: content_block_start",
            data("""{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}"""),
            "",
            "event: content_block_delta",
            data("""{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Consider "}}"""),
            "",
            "event: content_block_delta",
            data("""{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"dial"}}"""),
            "",
            "event: content_block_delta",
            data("""{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig-1"}}"""),
            "",
            "event: content_block_stop",
            data("""{"type":"content_block_stop","index":0}"""),
            "",
            "event: content_block_start",
            data("""{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}"""),
            "",
            "event: content_block_delta",
            data("""{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"{\"schema_version\":2}"}}"""),
            "",
            "event: message_delta",
            data("""{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":30,"output_tokens_details":{"thinking_tokens":5}}}"""),
            "",
            "event: message_stop",
            data("""{"type":"message_stop"}"""),
            "",
        )
        val transport = FakeTransport { HttpResponse(200, sseBody) }
        val provider = LlmProviders.build(
            LlmProviderConfig(provider = "anthropic", apiKey = "ant-key", model = "claude-sonnet-4-8"),
            transport,
        )
        val events = mutableListOf<LlmStreamEvent>()
        val response = provider.stream(
            LlmRequest(
                messages = listOf(
                    LlmMessage.system("Rules"),
                    LlmMessage.user("Make a dial", listOf(LlmAttachment("image/jpeg", "CCCC"))),
                ),
            ),
            onEvent = { events += it },
        )
        val request = transport.requests.single()
        assertEquals("https://api.anthropic.com/v1/messages", request.url)
        assertEquals("ant-key", request.headers["x-api-key"])
        assertEquals("2026-10-21", request.headers["anthropic-version"])
        val body = jsonBody(request)
        assertEquals(true, body["stream"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(16000, body["max_tokens"]!!.jsonPrimitive.content.toInt())
        val thinking = body["thinking"]!!.jsonObject
        assertEquals("adaptive", thinking["type"]!!.jsonPrimitive.content)
        assertEquals("summarized", thinking["display"]!!.jsonPrimitive.content)
        assertEquals("Rules", body["system"]!!.jsonPrimitive.content)
        val userContent = body["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals("image", userContent[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(
            "image/jpeg",
            userContent[0].jsonObject["source"]!!.jsonObject["media_type"]!!.jsonPrimitive.content,
        )
        assertEquals(
            "CCCC",
            userContent[0].jsonObject["source"]!!.jsonObject["data"]!!.jsonPrimitive.content,
        )
        assertEquals("text", userContent[1].jsonObject["type"]!!.jsonPrimitive.content)

        assertEquals("{\"schema_version\":2}", response.content)
        assertEquals("Consider dial", response.thinking)
        assertEquals(LlmFinishReason.STOP, response.finishReason)
        assertEquals(20, response.usage?.promptTokens)
        assertEquals(30, response.usage?.completionTokens)
        assertEquals(50, response.usage?.totalTokens)
        assertEquals(
            listOf<LlmStreamEvent>(
                LlmStreamEvent.ThinkingDelta("Consider "),
                LlmStreamEvent.ThinkingDelta("dial"),
                LlmStreamEvent.TextDelta("{\"schema_version\":2}"),
            ),
            events,
        )
        val meta = assertNotNull(response.reasoningMeta)
        assertTrue(meta.contains("sig-1"))

        // Replay the thinking block unmodified ahead of the assistant text.
        val replayTransport = FakeTransport { HttpResponse(200, sseBody) }
        val replayProvider = LlmProviders.build(
            LlmProviderConfig(provider = "anthropic", apiKey = "ant-key", model = "claude-sonnet-4-8"),
            replayTransport,
        )
        replayProvider.stream(
            LlmRequest(
                messages = listOf(
                    LlmMessage.user("Make a dial"),
                    LlmMessage.assistant("{\"schema_version\":2}", reasoningMeta = meta),
                    LlmMessage.user("make it blue"),
                ),
            ),
            onEvent = {},
        )
        val replayBody = jsonBody(replayTransport.requests.single())
        val assistantContent = replayBody["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
        assertEquals("thinking", assistantContent[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("Consider dial", assistantContent[0].jsonObject["thinking"]!!.jsonPrimitive.content)
        assertEquals("sig-1", assistantContent[0].jsonObject["signature"]!!.jsonPrimitive.content)
        assertEquals("text", assistantContent[1].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `anthropic respects request maxTokens and non-streaming parse separates thinking blocks`() {
        val transport = FakeTransport {
            HttpResponse(
                200,
                """{"content":[{"type":"thinking","thinking":"secret plan","signature":"sig-9"},{"type":"text","text":"visible"}],"stop_reason":"end_turn","usage":{"input_tokens":3,"output_tokens":4}}""",
            )
        }
        val provider = LlmProviders.build(
            LlmProviderConfig(provider = "anthropic", apiKey = "k", model = "claude"),
            transport,
        )
        val response = provider.chat(
            LlmRequest(
                messages = listOf(LlmMessage.user("hi")),
                maxTokens = 2048,
                reasoningEnabled = true,
            ),
        )
        val body = jsonBody(transport.requests.single())
        assertEquals(2048, body["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals("2026-10-21", transport.requests.single().headers["anthropic-version"])
        assertEquals("visible", response.content)
        assertEquals("secret plan", response.thinking)
        assertTrue(response.reasoningMeta!!.contains("sig-9"))
    }

    @Test
    fun `anthropic ignores reasoning effort override`() {
        val sseBody = sse(
            "event: message_start",
            data("""{"type":"message_start","message":{"usage":{"input_tokens":1,"output_tokens":0}}}"""),
            "",
            "event: content_block_start",
            data("""{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}"""),
            "",
            "event: content_block_delta",
            data("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"ok"}}"""),
            "",
            "event: message_delta",
            data("""{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":1}}"""),
            "",
            "event: message_stop",
            data("""{"type":"message_stop"}"""),
            "",
        )
        val transport = FakeTransport { HttpResponse(200, sseBody) }
        val provider = LlmProviders.build(
            LlmProviderConfig(provider = "anthropic", apiKey = "k", model = "claude"),
            transport,
        )
        val messages = listOf(LlmMessage.user("hi"))

        provider.stream(LlmRequest(messages = messages), onEvent = {})
        val plainBody = jsonBody(transport.requests.last())
        provider.stream(
            LlmRequest(messages = messages, reasoningEffort = "max"),
            onEvent = {},
        )
        val overrideBody = jsonBody(transport.requests.last())
        assertEquals(plainBody, overrideBody)
        assertNull(overrideBody["reasoning_effort"])
        assertNull(overrideBody["effort"])
        assertNull(overrideBody["reasoning"])
    }

    // -- Google ---------------------------------------------------------------

    @Test
    fun `google stream uses sse endpoint thinking config inline images and thought partitioning`() {
        val sseBody = sse(
            data(
                """{"candidates":[{"content":{"parts":[{"text":"plan ","thought":true},{"text":"{\"schema","thoughtSignature":"gsig"}]}}]}""",
            ),
            "",
            data(
                """{"candidates":[{"content":{"parts":[{"text":"_version\":2}"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":11,"candidatesTokenCount":7,"totalTokenCount":18,"thoughtsTokenCount":3}}""",
            ),
            "",
        )
        val transport = FakeTransport { HttpResponse(200, sseBody) }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "google",
                apiKey = "g-key",
                model = "gemini-3-pro-preview",
                reasoningEffort = "medium",
            ),
            transport,
        )
        val events = mutableListOf<LlmStreamEvent>()
        val response = provider.stream(
            LlmRequest(
                messages = listOf(
                    LlmMessage.system("Rules"),
                    LlmMessage.user("Look", listOf(LlmAttachment("image/webp", "DDDD"))),
                ),
            ),
            onEvent = { events += it },
        )
        val request = transport.requests.single()
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-pro-preview:streamGenerateContent?alt=sse&key=g-key",
            request.url,
        )
        val body = jsonBody(request)
        val config = body["generationConfig"]!!.jsonObject
        val thinkingConfig = config["thinkingConfig"]!!.jsonObject
        assertEquals(true, thinkingConfig["includeThoughts"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("medium", thinkingConfig["thinkingLevel"]!!.jsonPrimitive.content)
        val parts = body["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertEquals("Look", parts[0].jsonObject["text"]!!.jsonPrimitive.content)
        val inline = parts[1].jsonObject["inlineData"]!!.jsonObject
        assertEquals("image/webp", inline["mimeType"]!!.jsonPrimitive.content)
        assertEquals("DDDD", inline["data"]!!.jsonPrimitive.content)

        assertEquals("{\"schema_version\":2}", response.content)
        assertEquals("plan ", response.thinking)
        assertEquals(LlmFinishReason.STOP, response.finishReason)
        assertEquals(18, response.usage?.totalTokens)
        assertEquals(3, response.usage?.reasoningTokens)
        assertEquals(
            listOf<LlmStreamEvent>(
                LlmStreamEvent.ThinkingDelta("plan "),
                LlmStreamEvent.TextDelta("{\"schema"),
                LlmStreamEvent.TextDelta("_version\":2}"),
            ),
            events,
        )
        val meta = assertNotNull(response.reasoningMeta)
        assertTrue(meta.contains("gsig"))

        // Replay preserves the thought part and thoughtSignature.
        val replayTransport = FakeTransport { HttpResponse(200, sseBody) }
        val replayProvider = LlmProviders.build(
            LlmProviderConfig(provider = "google", apiKey = "g-key", model = "gemini-3-pro-preview"),
            replayTransport,
        )
        replayProvider.stream(
            LlmRequest(
                messages = listOf(
                    LlmMessage.user("Look"),
                    LlmMessage.assistant("{\"schema_version\":2}", reasoningMeta = meta),
                    LlmMessage.user("change it"),
                ),
            ),
            onEvent = {},
        )
        val replayBody = jsonBody(replayTransport.requests.single())
        val modelParts = replayBody["contents"]!!.jsonArray[1].jsonObject["parts"]!!.jsonArray
        assertEquals(true, modelParts[0].jsonObject["thought"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("gsig", modelParts[1].jsonObject["thoughtSignature"]!!.jsonPrimitive.content)
    }

    @Test
    fun `google non-streaming parse partitions thought parts out of content`() {
        val transport = FakeTransport {
            HttpResponse(
                200,
                """{"candidates":[{"content":{"parts":[{"text":"why","thought":true},{"text":"answer","thoughtSignature":"s"}]},"finishReason":"STOP"}]}""",
            )
        }
        val provider = LlmProviders.build(
            LlmProviderConfig(provider = "google", apiKey = "k", model = "gemini"),
            transport,
        )
        val response = provider.chat(LlmRequest(messages = listOf(LlmMessage.user("hi"))))
        assertEquals("answer", response.content)
        assertEquals("why", response.thinking)
        assertTrue(response.reasoningMeta!!.contains("\"s\""))
    }

    @Test
    fun `google reasoning effort override suppresses configured effort on Auto and keeps its allow-list`() {
        val sseBody = sse(
            data("""{"candidates":[{"content":{"parts":[{"text":"ok"}]},"finishReason":"STOP"}]}"""),
            "",
        )
        fun thinkingLevelFor(configEffort: String, requestEffort: String?): String? {
            val transport = FakeTransport { HttpResponse(200, sseBody) }
            val provider = LlmProviders.build(
                LlmProviderConfig(
                    provider = "google",
                    apiKey = "g-key",
                    model = "gemini-3-pro-preview",
                    reasoningEffort = configEffort,
                ),
                transport,
            )
            provider.stream(
                LlmRequest(
                    messages = listOf(LlmMessage.user("hi")),
                    reasoningEffort = requestEffort,
                ),
                onEvent = {},
            )
            val thinkingConfig = jsonBody(transport.requests.single())["generationConfig"]!!
                .jsonObject["thinkingConfig"]!!.jsonObject
            assertEquals(true, thinkingConfig["includeThoughts"]!!.jsonPrimitive.content.toBoolean())
            return thinkingConfig["thinkingLevel"]?.jsonPrimitive?.content
        }

        assertEquals(null, thinkingLevelFor("medium", ""))
        assertEquals("medium", thinkingLevelFor("medium", null))
        assertEquals("xhigh", thinkingLevelFor("medium", "xhigh"))
        assertEquals("minimal", thinkingLevelFor("medium", "minimal"))
        // Max is not in Google's allow-list, whether configured or overridden.
        assertEquals(null, thinkingLevelFor("max", null))
        assertEquals(null, thinkingLevelFor("medium", "max"))
        assertEquals(null, thinkingLevelFor("medium", "ultra"))
    }

    @Test
    fun `supports flags omit images and thinking parameters`() {
        val transport = FakeTransport {
            HttpResponse(
                200,
                sse(
                    data("""{"candidates":[{"content":{"parts":[{"text":"ok"}]},"finishReason":"STOP"}]}"""),
                ),
            )
        }
        val provider = LlmProviders.build(
            LlmProviderConfig(
                provider = "google",
                apiKey = "k",
                model = "gemini",
                supportsImages = false,
                supportsThinking = false,
            ),
            transport,
        )
        provider.stream(
            LlmRequest(
                messages = listOf(
                    LlmMessage.user("Look", listOf(LlmAttachment("image/jpeg", "AAAA"))),
                ),
            ),
            onEvent = {},
        )
        val body = jsonBody(transport.requests.single())
        val parts = body["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertEquals(1, parts.size)
        assertEquals("Look", parts[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertNull(body["generationConfig"])
    }

    @Test
    fun `supportsThinking false suppresses openai and compatible effort overrides`() {
        val openAiSse = sse(
            "event: response.completed",
            data("""{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"ok"}]}]}}"""),
            "",
        )
        val openAiTransport = FakeTransport { HttpResponse(200, openAiSse) }
        val openAi = LlmProviders.build(
            LlmProviderConfig(
                provider = "openai",
                apiKey = "sk-test",
                model = "gpt-5",
                supportsThinking = false,
                reasoningEffort = "high",
            ),
            openAiTransport,
        )
        openAi.stream(
            LlmRequest(
                messages = listOf(LlmMessage.user("hi")),
                reasoningEnabled = true,
                reasoningEffort = "max",
            ),
            onEvent = {},
        )
        val openAiBody = jsonBody(openAiTransport.requests.single())
        assertNull(openAiBody["reasoning"])
        assertNull(openAiBody["reasoning_effort"])

        val compatibleSse = sse(
            data("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""),
            "",
            "data: [DONE]",
            "",
        )
        val compatibleTransport = FakeTransport { HttpResponse(200, compatibleSse) }
        val compatible = LlmProviders.build(
            LlmProviderConfig(
                provider = "compatible",
                baseUrl = "http://localhost/v1",
                model = "m",
                supportsThinking = false,
                reasoningEffort = "high",
            ),
            compatibleTransport,
        )
        compatible.stream(
            LlmRequest(
                messages = listOf(LlmMessage.user("hi")),
                reasoningEnabled = true,
                reasoningEffort = "max",
            ),
            onEvent = {},
        )
        val compatibleBody = jsonBody(compatibleTransport.requests.single())
        assertNull(compatibleBody["reasoning_effort"])
        assertNull(compatibleBody["reasoning"])
    }

    // -- cancellation/errors --------------------------------------------------

    @Test
    fun `stream cancellation stops promptly and throws Cancelled`() {
        val sseBody = sse(
            data("""{"choices":[{"delta":{"content":"one"}}]}"""),
            "",
            data("""{"choices":[{"delta":{"content":"two"}}]}"""),
            "",
            "data: [DONE]",
            "",
        )
        val transport = FakeTransport { HttpResponse(200, sseBody) }
        val provider = LlmProviders.build(
            LlmProviderConfig(provider = "compatible", baseUrl = "http://localhost/v1", model = "m"),
            transport,
        )
        val cancellation = StreamCancellation()
        val events = mutableListOf<LlmStreamEvent>()
        assertFailsWith<LlmError.Cancelled> {
            provider.stream(
                LlmRequest(messages = listOf(LlmMessage.user("hi"))),
                onEvent = {
                    events += it
                    cancellation.cancel()
                },
                cancellation = cancellation,
            )
        }
        assertEquals(listOf<LlmStreamEvent>(LlmStreamEvent.TextDelta("one")), events)
        assertTrue(cancellation.isCancelled)
    }

    @Test
    fun `streaming api errors surface as typed errors without the key`() {
        val transport = FakeTransport {
            HttpResponse(
                401,
                """{"error":{"message":"bad key for g-secret-key-123"}}""",
            )
        }
        val provider = LlmProviders.build(
            LlmProviderConfig(provider = "google", apiKey = "g-secret-key-123", model = "m"),
            transport,
        )
        val error = assertFailsWith<LlmError.Auth> {
            provider.stream(
                LlmRequest(messages = listOf(LlmMessage.user("hi"))),
                onEvent = {},
            )
        }
        assertTrue(error.message!!.contains("authentication failed"))
        assertTrue(error.message!!.contains("HTTP 401"))
    }

    // -- model lists ----------------------------------------------------------

    @Test
    fun `model list fetch parses each provider endpoint and scrubs keys`() {
        val openAi = FakeTransport {
            HttpResponse(200, """{"data":[{"id":"gpt-5"},{"id":"gpt-4.1"},{"object":"x"}]}""")
        }
        val openAiResult = LlmModels.fetch(
            LlmProviderConfig(provider = "openai", apiKey = "sk-key-123"),
            openAi,
        )
        assertEquals(LlmModelsResult.Ok(listOf("gpt-5", "gpt-4.1")), openAiResult)
        assertEquals("GET", openAi.requests.single().method)
        assertEquals("https://api.openai.com/v1/models", openAi.requests.single().url)
        assertEquals("Bearer sk-key-123", openAi.requests.single().headers["Authorization"])

        val anthropic = FakeTransport {
            HttpResponse(200, """{"data":[{"id":"claude-sonnet-4-8"},{"id":"claude-opus-4-8"}]}""")
        }
        val anthropicResult = LlmModels.fetch(
            LlmProviderConfig(provider = "claude", apiKey = "ant-key"),
            anthropic,
        )
        assertEquals(
            LlmModelsResult.Ok(listOf("claude-sonnet-4-8", "claude-opus-4-8")),
            anthropicResult,
        )
        assertEquals("https://api.anthropic.com/v1/models", anthropic.requests.single().url)
        assertEquals("ant-key", anthropic.requests.single().headers["x-api-key"])

        val anthropicV1 = FakeTransport { HttpResponse(200, """{"data":[{"id":"claude"}]}""") }
        LlmModels.fetch(
            LlmProviderConfig(
                provider = "anthropic",
                baseUrl = "https://api.minimax.io/anthropic/v1/",
                apiKey = "k",
            ),
            anthropicV1,
        )
        assertEquals(
            "https://api.minimax.io/anthropic/v1/models",
            anthropicV1.requests.single().url,
        )

        val anthropicBareV1 = FakeTransport { HttpResponse(200, """{"data":[{"id":"claude"}]}""") }
        LlmModels.fetch(
            LlmProviderConfig(
                provider = "anthropic",
                baseUrl = "https://proxy.example/v1",
                apiKey = "k",
            ),
            anthropicBareV1,
        )
        assertEquals(
            "https://proxy.example/v1/models",
            anthropicBareV1.requests.single().url,
        )

        val google = FakeTransport {
            HttpResponse(
                200,
                """{"models":[{"name":"models/gemini-3-pro-preview","supportedGenerationMethods":["generateContent"]},{"name":"models/text-embedding-004","supportedGenerationMethods":["embedContent"]},{"name":"models/gemini-2.5-flash"}]}""",
            )
        }
        val googleResult = LlmModels.fetch(
            LlmProviderConfig(provider = "gemini", apiKey = "g-key"),
            google,
        )
        assertEquals(
            LlmModelsResult.Ok(listOf("gemini-3-pro-preview", "gemini-2.5-flash")),
            googleResult,
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models?key=g-key",
            google.requests.single().url,
        )

        val googleV1Beta = FakeTransport {
            HttpResponse(200, """{"models":[{"name":"models/gemini-2.5-flash"}]}""")
        }
        LlmModels.fetch(
            LlmProviderConfig(
                provider = "google",
                baseUrl = "https://proxy.example/v1beta/",
                apiKey = "g-key",
            ),
            googleV1Beta,
        )
        assertEquals(
            "https://proxy.example/v1beta/models?key=g-key",
            googleV1Beta.requests.single().url,
        )

        val compatible = FakeTransport {
            HttpResponse(200, """{"data":[{"id":"deepseek-chat"}]}""")
        }
        val compatibleResult = LlmModels.fetch(
            LlmProviderConfig(
                provider = "compatible",
                baseUrl = "http://localhost:11434/v1",
                model = "",
            ),
            compatible,
        )
        assertEquals(LlmModelsResult.Ok(listOf("deepseek-chat")), compatibleResult)
        assertEquals("http://localhost:11434/v1/models", compatible.requests.single().url)
        assertNull(compatible.requests.single().headers["Authorization"])

        val missingBase = LlmModels.fetch(
            LlmProviderConfig(provider = "compatible", baseUrl = ""),
            FakeTransport { error("no request") },
        )
        assertTrue(missingBase is LlmModelsResult.Failed)
        assertTrue((missingBase as LlmModelsResult.Failed).message.contains("base URL"))

        val leaky = FakeTransport {
            throw IOException("connect failed key=g-secret-key-123 url=https://example/models?key=g-secret-key-123")
        }
        val failed = LlmModels.fetch(
            LlmProviderConfig(provider = "google", apiKey = "g-secret-key-123"),
            leaky,
        )
        assertTrue(failed is LlmModelsResult.Failed)
        val message = (failed as LlmModelsResult.Failed).message
        assertFalse(message.contains("g-secret-key-123"), message)
    }

    @Test
    fun `curated model defaults cover hosted providers and allow aliases`() {
        assertTrue(LlmModels.curatedDefaults("openai").isNotEmpty())
        assertTrue(LlmModels.curatedDefaults("claude").isNotEmpty())
        assertTrue(LlmModels.curatedDefaults("gemini").isNotEmpty())
        assertTrue(LlmModels.curatedDefaults("compatible").isEmpty())
        assertTrue(LlmProviders.curatedModels("anthropic").isNotEmpty())
    }
}
