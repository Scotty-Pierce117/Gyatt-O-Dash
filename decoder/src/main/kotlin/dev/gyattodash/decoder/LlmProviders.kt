package dev.gyattodash.decoder

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * The bring-your-own-LLM provider layer behind **in-app authoring** (issue #69
 * re-scope, extended by #77), pure JVM so every wire contract tests
 * off-device against a fake [HttpTransport].
 *
 * Mirrors the desktop LibreTune provider roster's semantics:
 *  - OpenAI: non-streaming [LlmProvider.chat] stays on Chat Completions
 *    (`POST {base}/chat/completions`), while [LlmProvider.stream] uses the
 *    **Responses API** (`POST {base}/responses`) so reasoning summaries,
 *    encrypted reasoning replay and image inputs are available. The UI always
 *    uses `stream()`; `chat()` remains for the legacy synchronous path.
 *  - a generic **OpenAI-compatible** provider with a required configurable
 *    base URL (DeepSeek, Ollama/LM Studio local endpoints, any vendor that
 *    speaks the same chat-completions wire format; a blank key sends no
 *    Authorization header). Its stream is Chat Completions SSE with defensive
 *    parsing of `reasoning_content` / `reasoning` / `reasoning_details`;
 *    reasoning request parameters are only sent when explicitly configured.
 *  - Anthropic over `POST {base}/v1/messages` with the system prompt hoisted
 *    to a top-level `system` field, content blocks (images before text),
 *    adaptive summarized thinking and raw thinking-block/signature replay.
 *  - Google over `POST {base}/v1beta/models/{model}:generateContent` (or
 *    `:streamGenerateContent?alt=sse`) with `contents`, `systemInstruction`,
 *    `generationConfig.thinkingConfig.includeThoughts`, inline image parts and
 *    `thought`-part partitioning + `thoughtSignature` replay.
 *
 * Model name and base URL are parameters; errors are typed ([LlmError]) and
 * never carry the API key. Every textual error path scrubs a Google `?key=`
 * query value and the configured key when it is long enough to be meaningful.
 */
data class LlmAttachment(
    val mimeType: String,
    val base64: String,
)

data class LlmMessage(
    val role: String,
    val content: String,
    /** Image attachments for a user turn (base64, pre-compressed by the app). */
    val attachments: List<LlmAttachment> = emptyList(),
    /**
     * Opaque provider reasoning metadata from a completed assistant turn.
     * It is a JSON string namespaced by provider so a conversation that
     * switches providers never feeds one provider's opaque item to another.
     */
    val reasoningMeta: String? = null,
    /** Visible reasoning summary text kept for transcript/UI convenience. */
    val thinking: String? = null,
) {
    companion object {
        fun system(content: String) = LlmMessage("system", content)
        fun user(content: String, attachments: List<LlmAttachment> = emptyList()) =
            LlmMessage("user", content, attachments = attachments)
        fun assistant(
            content: String,
            thinking: String? = null,
            reasoningMeta: String? = null,
        ) = LlmMessage(
            role = "assistant",
            content = content,
            reasoningMeta = reasoningMeta,
            thinking = thinking,
        )
    }
}

/** One chat-completion request in provider-agnostic form. */
data class LlmRequest(
    val messages: List<LlmMessage>,
    val temperature: Double? = null,
    val maxTokens: Int? = null,
    /**
     * Overrides the provider config's thinking capability for this request.
     * `null` means "use the provider/config default" for `stream()`; the
     * legacy `chat()` path only enables thinking when this is explicitly
     * `true`, preserving the pre-streaming wire contracts.
     */
    val reasoningEnabled: Boolean? = null,
    /**
     * Overrides the config's reasoning effort (for example `"low"`,
     * `"medium"`, `"high"`, `"xhigh"`, `"max"`). Tri-state: `null` falls back
     * to the provider config's effort; `""` is an explicit Auto that suppresses
     * any configured effort; a non-empty value overrides the config.
     */
    val reasoningEffort: String? = null,
)

enum class LlmFinishReason { STOP, TOOL_CALLS, LENGTH, CONTENT_FILTER, OTHER }

data class LlmUsage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val totalTokens: Int = 0,
    val reasoningTokens: Int = 0,
)

data class LlmResponse(
    val content: String,
    val finishReason: LlmFinishReason = LlmFinishReason.OTHER,
    val usage: LlmUsage? = null,
    /** Reasoning summary text, kept out of [content] for extraction. */
    val thinking: String? = null,
    /** Opaque replay metadata for the provider's reasoning items/blocks. */
    val reasoningMeta: String? = null,
)

/** Streaming deltas delivered while a provider response is being generated. */
sealed interface LlmStreamEvent {
    data class ThinkingDelta(val text: String) : LlmStreamEvent
    data class TextDelta(val text: String) : LlmStreamEvent
}

/** Provider errors, in the desktop layer's shape and wording. */
sealed class LlmError(message: String) : Exception(message) {
    class Network(detail: String) : LlmError("network error: $detail")
    class Auth(detail: String) : LlmError("authentication failed (check API key): $detail")
    class RateLimit(detail: String) : LlmError("rate limited by provider: $detail")
    class Parse(detail: String) : LlmError("could not parse provider response: $detail")
    class ApiError(detail: String) : LlmError("provider returned an error: $detail")
    class Config(detail: String) : LlmError("invalid configuration: $detail")

    /** The caller's [StreamCancellation] stopped the request (not a failure). */
    class Cancelled : LlmError("request cancelled")
}

/**
 * One provider's configuration, read from the user's settings.
 *
 * [supportsImages] and [supportsThinking] are explicit capability toggles: the
 * app never guesses support from a model name (especially for compatible
 * endpoints). When [supportsImages] is false providers omit attachments.
 * When [supportsThinking] is false providers do not request reasoning or
 * summaries. [reasoningEffort] is blank (or `""`, Auto) for the provider
 * default; accepted values are `"minimal"`, `"low"`, `"medium"`, `"high"`,
 * `"xhigh"` and `"max"` where the endpoint/model supports them. The app offers
 * provider-aware options (Google excludes `"max"`, Anthropic has Auto only).
 * For the compatible provider reasoning request parameters are only sent when
 * this effort is explicitly configured.
 */
data class LlmProviderConfig(
    val provider: String,
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val supportsImages: Boolean = true,
    val supportsThinking: Boolean = true,
    val reasoningEffort: String = "",
)

/** A wire-level HTTP request, independent of the concrete transport. */
data class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: String,
)

data class HttpResponse(val status: Int, val body: String)

/**
 * Cancellation handle for a streaming provider call (the UI's Stop button).
 *
 * The UI creates one handle per send, passes it to
 * [LlmProvider.stream], and calls [cancel] from any thread to stop promptly.
 * [UrlConnectionTransport] registers the active [HttpURLConnection] so
 * [cancel] calls `disconnect()`, which unblocks a pending `readLine` on the
 * request thread. Providers also check [isCancelled] between SSE events and
 * throw [LlmError.Cancelled]. A cancelled send never commits a turn.
 */
class StreamCancellation {
    @Volatile
    private var cancelled = false

    private val lock = Any()
    private val connections = LinkedHashSet<HttpURLConnection>()

    val isCancelled: Boolean get() = cancelled

    fun cancel() {
        cancelled = true
        val snapshot = synchronized(lock) {
            val active = connections.toList()
            connections.clear()
            active
        }
        for (connection in snapshot) {
            runCatching { connection.disconnect() }
        }
    }

    internal fun register(connection: HttpURLConnection): Boolean = synchronized(lock) {
        if (cancelled) return@synchronized false
        connections.add(connection)
        true
    }

    internal fun unregister(connection: HttpURLConnection) {
        synchronized(lock) { connections.remove(connection) }
    }
}

/**
 * The only network seam: tests inject a fake, the app uses
 * [UrlConnectionTransport].
 *
 * Implementations that only need request/response behavior may keep
 * implementing just [execute]; the default [executeStream] replays the
 * buffered body line-by-line so existing fakes work with SSE providers. The
 * real transport overrides it to read incrementally and support cancellation.
 */
interface HttpTransport {
    fun execute(request: HttpRequest): HttpResponse

    fun executeStream(
        request: HttpRequest,
        cancellation: StreamCancellation? = null,
        onLine: (String) -> Unit,
    ): HttpResponse {
        if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
        val response = execute(request)
        if (response.status in 200..299) {
            for (line in response.body.lineSequence()) {
                if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
                onLine(line)
            }
        }
        return response
    }
}

/**
 * Android/JVM transport over `HttpURLConnection`. Runs wherever the caller
 * puts it (the app calls it on `Dispatchers.IO`); timeouts mirror the desktop
 * layer (120 s request, 10 s connect). Exception text is scrubbed so a Google
 * `?key=` URL can never reach a message or a log line.
 */
class UrlConnectionTransport(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 120_000,
) : HttpTransport {
    override fun execute(request: HttpRequest): HttpResponse {
        val connection = try {
            URI(request.url).toURL().openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw LlmError.Network(redact(e.message ?: e.javaClass.simpleName, request.url))
        }
        try {
            prepare(connection, request)
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return HttpResponse(status, body)
        } catch (e: IOException) {
            throw LlmError.Network(redact(e.message ?: e.javaClass.simpleName, request.url))
        } finally {
            connection.disconnect()
        }
    }

    override fun executeStream(
        request: HttpRequest,
        cancellation: StreamCancellation?,
        onLine: (String) -> Unit,
    ): HttpResponse {
        if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
        val connection = try {
            URI(request.url).toURL().openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw LlmError.Network(redact(e.message ?: e.javaClass.simpleName, request.url))
        }
        if (cancellation != null && !cancellation.register(connection)) {
            connection.disconnect()
            throw LlmError.Cancelled()
        }
        try {
            prepare(connection, request)
            val status = connection.responseCode
            if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
            if (status !in 200..299) {
                val body = connection.errorStream
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
                    ?: ""
                return HttpResponse(status, body)
            }
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
                    val line = reader.readLine() ?: break
                    if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
                    onLine(line)
                }
            }
            return HttpResponse(status, "")
        } catch (e: LlmError) {
            throw e
        } catch (e: IOException) {
            if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
            throw LlmError.Network(redact(e.message ?: e.javaClass.simpleName, request.url))
        } catch (e: Exception) {
            if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
            throw LlmError.Network(redact(e.message ?: e.javaClass.simpleName, request.url))
        } finally {
            cancellation?.unregister(connection)
            connection.disconnect()
        }
    }

    private fun prepare(connection: HttpURLConnection, request: HttpRequest) {
        connection.requestMethod = request.method
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        for ((name, value) in request.headers) {
            connection.setRequestProperty(name, value)
        }
        val method = request.method.uppercase()
        if (method != "GET" && method != "HEAD") {
            connection.doOutput = true
            connection.outputStream.use { out ->
                out.write(request.body.toByteArray(Charsets.UTF_8))
            }
        }
    }

    private fun redact(message: String, url: String): String =
        message.replace(url, "[endpoint]")
            .replace(Regex("key=[^&\\s]+"), "key=[redacted]")
}

/** A chat-completion provider: translates [LlmRequest] to its wire format. */
interface LlmProvider {
    val name: String
    fun chat(request: LlmRequest): LlmResponse

    /**
     * Stream one request, invoking [onEvent] for every visible delta and
     * returning the final complete response. A transport/API error throws
     * [LlmError]; cancelling [cancellation] throws [LlmError.Cancelled].
     * The default implementation wraps [chat] for non-streaming providers.
     */
    fun stream(
        request: LlmRequest,
        onEvent: (LlmStreamEvent) -> Unit,
        cancellation: StreamCancellation? = null,
    ): LlmResponse {
        if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
        val response = chat(request)
        response.thinking?.takeIf { it.isNotEmpty() }?.let {
            onEvent(LlmStreamEvent.ThinkingDelta(it))
        }
        if (response.content.isNotEmpty()) {
            onEvent(LlmStreamEvent.TextDelta(response.content))
        }
        if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
        return response
    }
}

private const val ANTHROPIC_VERSION_LEGACY = "2023-06-01"
private const val ANTHROPIC_VERSION_CURRENT = "2026-10-21"
private const val DEFAULT_ANTHROPIC_MAX_TOKENS = 1024
private const val DEFAULT_ANTHROPIC_THINKING_MAX_TOKENS = 16000

object LlmProviders {

    const val PROVIDER_OPENAI = "openai"
    const val PROVIDER_ANTHROPIC = "anthropic"
    const val PROVIDER_GOOGLE = "google"
    const val PROVIDER_COMPATIBLE = "compatible"

    const val DEFAULT_OPENAI_BASE = "https://api.openai.com/v1"
    const val DEFAULT_ANTHROPIC_BASE = "https://api.anthropic.com"
    const val DEFAULT_GOOGLE_BASE = "https://generativelanguage.googleapis.com"

    /** The picker's provider ids in display order. */
    val PROVIDERS: List<String> = listOf(
        PROVIDER_OPENAI,
        PROVIDER_ANTHROPIC,
        PROVIDER_GOOGLE,
        PROVIDER_COMPATIBLE,
    )

    /** Build the concrete provider for [config], or throw [LlmError.Config]. */
    fun build(config: LlmProviderConfig, transport: HttpTransport): LlmProvider {
        val model = config.model.trim()
        if (model.isEmpty()) {
            throw LlmError.Config("a model name is required")
        }
        return when (config.provider.trim().lowercase()) {
            "", PROVIDER_OPENAI -> OpenAiProvider(
                transport = transport,
                defaultBaseUrl = DEFAULT_OPENAI_BASE,
                baseUrl = config.baseUrl,
                apiKey = config.apiKey,
                model = model,
                name = PROVIDER_OPENAI,
                supportsImages = config.supportsImages,
                supportsThinking = config.supportsThinking,
                reasoningEffort = config.reasoningEffort,
                useResponsesApi = true,
            )
            PROVIDER_ANTHROPIC, "claude" -> AnthropicProvider(
                transport = transport,
                defaultBaseUrl = DEFAULT_ANTHROPIC_BASE,
                baseUrl = config.baseUrl,
                apiKey = config.apiKey,
                model = model,
                supportsImages = config.supportsImages,
                supportsThinking = config.supportsThinking,
                reasoningEffort = config.reasoningEffort,
            )
            PROVIDER_GOOGLE, "gemini" -> GoogleProvider(
                transport = transport,
                defaultBaseUrl = DEFAULT_GOOGLE_BASE,
                baseUrl = config.baseUrl,
                apiKey = config.apiKey,
                model = model,
                supportsImages = config.supportsImages,
                supportsThinking = config.supportsThinking,
                reasoningEffort = config.reasoningEffort,
            )
            PROVIDER_COMPATIBLE, "openai-compatible" -> {
                if (config.baseUrl.isBlank()) {
                    throw LlmError.Config("an OpenAI-compatible provider needs a base URL")
                }
                OpenAiProvider(
                    transport = transport,
                    defaultBaseUrl = "",
                    baseUrl = config.baseUrl,
                    apiKey = config.apiKey,
                    model = model,
                    name = PROVIDER_COMPATIBLE,
                    supportsImages = config.supportsImages,
                    supportsThinking = config.supportsThinking,
                    reasoningEffort = config.reasoningEffort,
                    useResponsesApi = false,
                )
            }
            else -> throw LlmError.Config(
                "unknown provider '${config.provider}' (expected: openai, anthropic, google, compatible)",
            )
        }
    }

    /** Fetches the available model ids for [config] from the provider endpoint. */
    fun fetchModels(config: LlmProviderConfig, transport: HttpTransport): LlmModelsResult =
        LlmModels.fetch(config, transport)

    /** Curated, editable fallback model ids for a provider (see [LlmModels]). */
    fun curatedModels(provider: String): List<String> = LlmModels.curatedDefaults(provider)

    /** Fetches the models.dev base-URL catalogue (ADR 0011, see [LlmBaseUrls]). */
    fun fetchBaseUrls(transport: HttpTransport): LlmBaseUrlsResult =
        LlmBaseUrls.fetch(transport)
}

// -- shared JSON/SSE helpers --------------------------------------------------

private val wireJson = Json { ignoreUnknownKeys = true }

private fun parseWireObject(body: String): JsonObject {
    val parsed = runCatching { wireJson.parseToJsonElement(body) }.getOrElse {
        throw LlmError.Parse(it.message ?: "response is not JSON")
    }
    return parsed as? JsonObject
        ?: throw LlmError.Parse("response is not a JSON object")
}

private fun parseSseObject(data: String): JsonObject = parseWireObject(data)

private fun checkStatus(response: HttpResponse) {
    val status = response.status
    if (status in 200..299) return
    when (status) {
        401, 403 -> throw LlmError.Auth("HTTP $status: ${response.body}")
        429 -> throw LlmError.RateLimit("HTTP $status: ${response.body}")
        else -> throw LlmError.ApiError("HTTP $status: ${response.body}")
    }
}

private fun JsonObjectBuilder.putIfPresent(key: String, value: Double?) {
    if (value != null) put(key, JsonPrimitive(value))
}

private fun JsonObjectBuilder.putIfPresent(key: String, value: Int?) {
    if (value != null) put(key, JsonPrimitive(value))
}

private fun normalizeBase(configured: String, default: String): String {
    val chosen = configured.trim().ifEmpty { default }
    return chosen.trimEnd('/')
}

/**
 * Anthropic base normalisation: a user-typed base ending in `/v1` (or a
 * models.dev catalogue URL that kept it) must not double `/v1/messages` or
 * `/v1/models` — the adapter appends `/v1` itself.
 */
internal fun normalizeAnthropicBase(
    configured: String,
    default: String = LlmProviders.DEFAULT_ANTHROPIC_BASE,
): String {
    val base = normalizeBase(configured, default)
    return if (base.endsWith("/v1")) base.removeSuffix("/v1").trimEnd('/') else base
}

/**
 * Google base normalisation: tolerates a manually typed trailing `/v1beta`
 * so the adapter's own `/v1beta/models/...` path is not doubled.
 */
internal fun normalizeGoogleBase(
    configured: String,
    default: String = LlmProviders.DEFAULT_GOOGLE_BASE,
): String {
    val base = normalizeBase(configured, default)
    return if (base.endsWith("/v1beta")) base.removeSuffix("/v1beta").trimEnd('/') else base
}

private fun JsonObject.intField(key: String): Int =
    (this[key] as? JsonPrimitive)?.intOrNull ?: 0

private fun JsonObject.intOrNullField(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull

private fun JsonObject.stringField(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.boolField(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull

private fun JsonObject.objField(key: String): JsonObject? = this[key] as? JsonObject

private fun JsonObject.arrayField(key: String): JsonArray? = this[key] as? JsonArray

private fun redactSecrets(message: String, url: String = "", apiKey: String = ""): String {
    var out = message
    if (url.isNotEmpty()) out = out.replace(url, "[endpoint]")
    out = out.replace(Regex("key=[^&\\s]+"), "key=[redacted]")
    if (apiKey.length >= 8) out = out.replace(apiKey, "[redacted]")
    return out
}

/** Namespaced opaque metadata persisted on an assistant [LlmMessage]. */
internal fun encodeReasoningMeta(provider: String, data: JsonElement): String =
    buildJsonObject {
        put("provider", provider)
        put("data", data)
    }.toString()

internal fun decodeReasoningMeta(provider: String, meta: String?): JsonElement? {
    if (meta.isNullOrBlank()) return null
    val root = runCatching { wireJson.parseToJsonElement(meta) as? JsonObject }.getOrNull()
        ?: return null
    if (root.stringField("provider") != provider) return null
    return root["data"]
}

private fun emitEvent(
    cancellation: StreamCancellation?,
    onEvent: (LlmStreamEvent) -> Unit,
    event: LlmStreamEvent,
) {
    if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
    onEvent(event)
    if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
}

private class SseParser(private val onEvent: (event: String?, data: String) -> Unit) {
    private var eventName: String? = null
    private val dataLines = mutableListOf<String>()

    fun feed(line: String) {
        if (line.isEmpty()) {
            dispatch()
            return
        }
        if (line.startsWith(":")) return
        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        var value = if (colon < 0) "" else line.substring(colon + 1)
        if (value.startsWith(" ")) value = value.substring(1)
        when (field) {
            "event" -> eventName = value
            "data" -> dataLines.add(value)
            else -> Unit
        }
    }

    fun finish() {
        dispatch()
    }

    private fun dispatch() {
        if (dataLines.isEmpty()) {
            eventName = null
            return
        }
        val data = dataLines.joinToString("\n")
        val name = eventName
        dataLines.clear()
        eventName = null
        onEvent(name, data)
    }
}

private fun executeSse(
    transport: HttpTransport,
    request: HttpRequest,
    cancellation: StreamCancellation?,
    onEvent: (event: String?, data: String) -> Unit,
): HttpResponse {
    if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
    val parser = SseParser { event, data -> if (data.isNotBlank()) onEvent(event, data) }
    val response = try {
        transport.executeStream(request, cancellation) { line ->
            if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
            parser.feed(line)
            if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
        }
    } catch (e: LlmError) {
        throw e
    } catch (e: Exception) {
        if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
        throw LlmError.Network(e.message ?: e.javaClass.simpleName)
    }
    if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
    parser.finish()
    if (cancellation?.isCancelled == true) throw LlmError.Cancelled()
    checkStatus(response)
    return response
}

private fun dataUrl(mimeType: String, base64: String): String =
    "data:${mimeType.trim().ifEmpty { "image/jpeg" }};base64,$base64"

private fun mapOpenAiFinish(raw: String?): LlmFinishReason = when (raw) {
    "stop", "completed" -> LlmFinishReason.STOP
    "tool_calls" -> LlmFinishReason.TOOL_CALLS
    "length", "max_tokens", "max_output_tokens" -> LlmFinishReason.LENGTH
    "content_filter", "refusal" -> LlmFinishReason.CONTENT_FILTER
    else -> LlmFinishReason.OTHER
}

private fun parseOpenAiUsage(obj: JsonObject?): LlmUsage? {
    if (obj == null) return null
    val prompt = obj.intField("prompt_tokens").let { if (it != 0) it else obj.intField("input_tokens") }
    val completion = obj.intField("completion_tokens").let { if (it != 0) it else obj.intField("output_tokens") }
    val totalRaw = obj.intField("total_tokens")
    val total = if (totalRaw != 0) totalRaw else prompt + completion
    val reasoning = obj.objField("completion_tokens_details")?.intField("reasoning_tokens")
        ?: obj.objField("output_tokens_details")?.intField("reasoning_tokens")
        ?: 0
    return LlmUsage(prompt, completion, total, reasoning)
}

// -- OpenAI + generic OpenAI-compatible --------------------------------------

private class OpenAiProvider(
    private val transport: HttpTransport,
    defaultBaseUrl: String,
    baseUrl: String,
    private val apiKey: String,
    private val model: String,
    override val name: String,
    private val supportsImages: Boolean = true,
    private val supportsThinking: Boolean = true,
    private val reasoningEffort: String = "",
    private val useResponsesApi: Boolean = false,
) : LlmProvider {

    private val baseUrl = normalizeBase(baseUrl, defaultBaseUrl)

    private val endpoint: String get() = "$baseUrl/chat/completions"
    private val responsesEndpoint: String get() = "$baseUrl/responses"

    private fun authHeaders(): MutableMap<String, String> {
        val headers = linkedMapOf("Content-Type" to "application/json")
        if (apiKey.isNotEmpty()) headers["Authorization"] = "Bearer $apiKey"
        return headers
    }

    private fun effortFor(request: LlmRequest): String? {
        val raw = request.reasoningEffort ?: reasoningEffort
        return raw.trim().takeIf { it.isNotEmpty() }
    }

    private fun chatReasoningEnabled(request: LlmRequest): Boolean =
        supportsThinking && request.reasoningEnabled == true

    private fun streamReasoningEnabled(request: LlmRequest): Boolean =
        supportsThinking && (request.reasoningEnabled ?: true)

    // -- non-streaming Chat Completions (legacy path + compatible) -----------

    override fun chat(request: LlmRequest): LlmResponse {
        val messages = buildChatCompletionsMessages(request, replayReasoning = chatReasoningEnabled(request))
        val body = buildJsonObject {
            put("model", model)
            put("messages", messages)
            putIfPresent("temperature", request.temperature)
            putIfPresent("max_tokens", request.maxTokens)
            if (name == LlmProviders.PROVIDER_COMPATIBLE && chatReasoningEnabled(request)) {
                effortFor(request)?.let { put("reasoning_effort", it) }
            }
        }.toString()
        val response = try {
            transport.execute(HttpRequest("POST", endpoint, authHeaders(), body))
        } catch (e: LlmError) {
            throw e
        } catch (e: Exception) {
            throw LlmError.Network(e.message ?: e.javaClass.simpleName)
        }
        checkStatus(response)
        return parseOpenAiResponse(response.body)
    }

    // -- streaming -----------------------------------------------------------

    override fun stream(
        request: LlmRequest,
        onEvent: (LlmStreamEvent) -> Unit,
        cancellation: StreamCancellation?,
    ): LlmResponse {
        if (useResponsesApi) return streamResponses(request, onEvent, cancellation)
        return streamChatCompletions(request, onEvent, cancellation)
    }

    private fun streamResponses(
        request: LlmRequest,
        onEvent: (LlmStreamEvent) -> Unit,
        cancellation: StreamCancellation?,
    ): LlmResponse {
        val systemParts = request.messages
            .filter { it.role.equals("system", ignoreCase = true) }
            .map { it.content }
            .filter { it.isNotEmpty() }
        val reasoningEnabled = streamReasoningEnabled(request)
        val effort = effortFor(request)
        val input = buildJsonArray {
            for (message in request.messages) {
                when (message.role.lowercase()) {
                    "system" -> Unit
                    "assistant" -> {
                        if (reasoningEnabled) {
                            val meta = decodeReasoningMeta(LlmProviders.PROVIDER_OPENAI, message.reasoningMeta)
                            if (meta is JsonArray) {
                                for (item in meta) {
                                    if (item is JsonObject) add(item)
                                }
                            }
                        }
                        add(
                            buildJsonObject {
                                put("role", "assistant")
                                put("content", message.content)
                            },
                        )
                    }
                    else -> {
                        val images = if (supportsImages) message.attachments else emptyList()
                        if (images.isEmpty()) {
                            add(
                                buildJsonObject {
                                    put("role", message.role.lowercase())
                                    put("content", message.content)
                                },
                            )
                        } else {
                            add(
                                buildJsonObject {
                                    put("role", message.role.lowercase())
                                    put(
                                        "content",
                                        buildJsonArray {
                                            if (message.content.isNotEmpty()) {
                                                add(
                                                    buildJsonObject {
                                                        put("type", "input_text")
                                                        put("text", message.content)
                                                    },
                                                )
                                            }
                                            for (attachment in images) {
                                                add(
                                                    buildJsonObject {
                                                        put("type", "input_image")
                                                        put(
                                                            "image_url",
                                                            dataUrl(attachment.mimeType, attachment.base64),
                                                        )
                                                    },
                                                )
                                            }
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
        val body = buildJsonObject {
            put("model", model)
            if (systemParts.isNotEmpty()) put("instructions", systemParts.joinToString("\n"))
            put("input", input)
            put("stream", true)
            putIfPresent("temperature", request.temperature)
            putIfPresent("max_output_tokens", request.maxTokens)
            if (reasoningEnabled) {
                put(
                    "reasoning",
                    buildJsonObject {
                        if (effort != null) put("effort", effort)
                        put("summary", "auto")
                    },
                )
            }
        }.toString()
        val requestWire = HttpRequest("POST", responsesEndpoint, authHeaders(), body)
        val content = StringBuilder()
        val thinking = StringBuilder()
        val reasoningItems = mutableListOf<JsonElement>()
        var finish = LlmFinishReason.OTHER
        var usage: LlmUsage? = null
        var thinkingDeltasByIndex = HashMap<Int, Int>()
        executeSse(transport, requestWire, cancellation) { event, data ->
            if (data.trim() == "[DONE]") return@executeSse
            val obj = parseSseObject(data)
            val type = obj.stringField("type") ?: event ?: ""
            when (type) {
                "response.output_text.delta" -> {
                    val delta = obj.stringField("delta") ?: ""
                    if (delta.isNotEmpty()) {
                        content.append(delta)
                        emitEvent(cancellation, onEvent, LlmStreamEvent.TextDelta(delta))
                    }
                }
                "response.reasoning_summary_text.delta" -> {
                    val delta = obj.stringField("delta") ?: ""
                    if (delta.isNotEmpty()) {
                        val index = obj.intField("summary_index")
                        thinkingDeltasByIndex[index] = (thinkingDeltasByIndex[index] ?: 0) + 1
                        thinking.append(delta)
                        emitEvent(cancellation, onEvent, LlmStreamEvent.ThinkingDelta(delta))
                    }
                }
                "response.reasoning_summary_part.done" -> {
                    val index = obj.intField("summary_index")
                    val part = obj.objField("part")
                    val text = part?.stringField("text") ?: ""
                    if (text.isNotEmpty() && (thinkingDeltasByIndex[index] ?: 0) == 0) {
                        thinking.append(text)
                        emitEvent(cancellation, onEvent, LlmStreamEvent.ThinkingDelta(text))
                    }
                }
                "response.output_item.done" -> {
                    val item = obj.objField("item")
                    if (item != null && item.stringField("type") == "reasoning") {
                        addReasoningItem(reasoningItems, item)
                    }
                }
                "response.completed", "response.incomplete" -> {
                    val responseObj = obj.objField("response")
                    if (responseObj != null) {
                        usage = parseOpenAiUsage(responseObj.objField("usage")) ?: usage
                        val outputItems = responseObj.arrayField("output")
                        if (outputItems != null) {
                            val finalReasoning = outputItems.filterIsInstance<JsonObject>()
                                .filter { it.stringField("type") == "reasoning" }
                            if (finalReasoning.isNotEmpty()) {
                                reasoningItems.clear()
                                reasoningItems.addAll(finalReasoning)
                            }
                            if (content.isEmpty() || thinking.isEmpty()) {
                                val fallbackText = collectOpenAiOutputText(outputItems)
                                if (content.isEmpty() && fallbackText.isNotEmpty()) {
                                    content.append(fallbackText)
                                    emitEvent(cancellation, onEvent, LlmStreamEvent.TextDelta(fallbackText))
                                }
                                val fallbackThinking = collectOpenAiReasoningText(outputItems)
                                if (thinking.isEmpty() && fallbackThinking.isNotEmpty()) {
                                    thinking.append(fallbackThinking)
                                    emitEvent(
                                        cancellation,
                                        onEvent,
                                        LlmStreamEvent.ThinkingDelta(fallbackThinking),
                                    )
                                }
                            }
                        }
                        val status = responseObj.stringField("status")
                        val incomplete = responseObj.objField("incomplete_details")
                        finish = when (status) {
                            "completed" -> LlmFinishReason.STOP
                            "incomplete" -> mapOpenAiFinish(incomplete?.stringField("reason"))
                            "failed" -> throw LlmError.ApiError(
                                responseObj.objField("error")?.stringField("message")
                                    ?: "response failed",
                            )
                            else -> if (content.isNotEmpty()) LlmFinishReason.STOP else LlmFinishReason.OTHER
                        }
                        if (status == "failed") {
                            throw LlmError.ApiError(
                                responseObj.objField("error")?.stringField("message")
                                    ?: "response failed",
                            )
                        }
                    }
                }
                "response.failed" -> {
                    val responseObj = obj.objField("response")
                    val message = responseObj?.objField("error")?.stringField("message")
                        ?: obj.objField("error")?.stringField("message")
                        ?: "response failed"
                    throw LlmError.ApiError(redactSecrets(message, responsesEndpoint, apiKey))
                }
                "error" -> {
                    val message = obj.objField("error")?.stringField("message")
                        ?: obj.stringField("message")
                        ?: data
                    throw LlmError.ApiError(redactSecrets(message, responsesEndpoint, apiKey))
                }
            }
        }
        if (finish == LlmFinishReason.OTHER && content.isNotEmpty()) finish = LlmFinishReason.STOP
        val meta = if (reasoningItems.isEmpty()) {
            null
        } else {
            encodeReasoningMeta(LlmProviders.PROVIDER_OPENAI, JsonArray(reasoningItems))
        }
        return LlmResponse(
            content = content.toString(),
            finishReason = finish,
            usage = usage,
            thinking = thinking.toString().ifEmpty { null },
            reasoningMeta = meta,
        )
    }

    private fun addReasoningItem(items: MutableList<JsonElement>, item: JsonObject) {
        val rendered = item.toString()
        if (items.none { it.toString() == rendered }) items.add(item)
    }

    private fun collectOpenAiOutputText(output: JsonArray): String {
        val sb = StringBuilder()
        for (element in output) {
            val item = element as? JsonObject ?: continue
            if (item.stringField("type") != "message") continue
            for (partElement in item.arrayField("content").orEmpty()) {
                val part = partElement as? JsonObject ?: continue
                if (part.stringField("type") == "output_text") {
                    sb.append(part.stringField("text") ?: "")
                }
            }
        }
        return sb.toString()
    }

    private fun collectOpenAiReasoningText(output: JsonArray): String {
        val sb = StringBuilder()
        for (element in output) {
            val item = element as? JsonObject ?: continue
            if (item.stringField("type") != "reasoning") continue
            for (partElement in item.arrayField("summary").orEmpty()) {
                val part = partElement as? JsonObject ?: continue
                val text = part.stringField("text") ?: continue
                if (sb.isNotEmpty()) sb.append("\n")
                sb.append(text)
            }
        }
        return sb.toString()
    }

    private fun buildChatCompletionsMessages(request: LlmRequest, replayReasoning: Boolean): JsonArray =
        buildJsonArray {
            for (message in request.messages) {
                val role = message.role.lowercase()
                val images = if (supportsImages) message.attachments else emptyList()
                add(
                    buildJsonObject {
                        put("role", role)
                        if (images.isNotEmpty()) {
                            put(
                                "content",
                                buildJsonArray {
                                    if (message.content.isNotEmpty()) {
                                        add(
                                            buildJsonObject {
                                                put("type", "text")
                                                put("text", message.content)
                                            },
                                        )
                                    }
                                    for (attachment in images) {
                                        add(
                                            buildJsonObject {
                                                put("type", "image_url")
                                                put(
                                                    "image_url",
                                                    buildJsonObject {
                                                        put(
                                                            "url",
                                                            dataUrl(attachment.mimeType, attachment.base64),
                                                        )
                                                    },
                                                )
                                            },
                                        )
                                    }
                                },
                            )
                        } else {
                            put("content", message.content)
                        }
                        if (role == "assistant" && replayReasoning) {
                            val meta = decodeReasoningMeta(LlmProviders.PROVIDER_COMPATIBLE, message.reasoningMeta)
                                ?: decodeReasoningMeta(LlmProviders.PROVIDER_OPENAI, message.reasoningMeta)
                            val details = meta as? JsonObject
                            val reasoning = details?.stringField("reasoning_content")
                                ?: details?.stringField("reasoning")
                            if (!reasoning.isNullOrEmpty()) put("reasoning_content", reasoning)
                        }
                    },
                )
            }
        }

    private fun streamChatCompletions(
        request: LlmRequest,
        onEvent: (LlmStreamEvent) -> Unit,
        cancellation: StreamCancellation?,
    ): LlmResponse {
        val replayReasoning = streamReasoningEnabled(request)
        val body = buildJsonObject {
            put("model", model)
            put("messages", buildChatCompletionsMessages(request, replayReasoning = replayReasoning))
            put("stream", true)
            put("stream_options", buildJsonObject { put("include_usage", true) })
            putIfPresent("temperature", request.temperature)
            putIfPresent("max_tokens", request.maxTokens)
            // Compatible endpoints only get reasoning params when explicitly configured.
            if (replayReasoning) {
                effortFor(request)?.let { put("reasoning_effort", it) }
            }
        }.toString()
        val requestWire = HttpRequest("POST", endpoint, authHeaders(), body)
        val content = StringBuilder()
        val thinking = StringBuilder()
        var finish = LlmFinishReason.OTHER
        var usage: LlmUsage? = null
        var done = false
        executeSse(transport, requestWire, cancellation) { _, data ->
            if (done) return@executeSse
            if (data.trim() == "[DONE]") {
                done = true
                return@executeSse
            }
            val root = parseSseObject(data)
            root.objField("error")?.let { err ->
                val message = err.stringField("message") ?: err.toString()
                throw LlmError.ApiError(redactSecrets(message, endpoint, apiKey))
            }
            parseOpenAiUsage(root.objField("usage"))?.let { usage = it }
            val choice = root.arrayField("choices")?.firstOrNull() as? JsonObject ?: return@executeSse
            val delta = choice.objField("delta") ?: choice.objField("message")
            if (delta != null) {
                val reasoning = compatibleReasoningText(delta)
                if (reasoning.isNotEmpty()) {
                    thinking.append(reasoning)
                    emitEvent(cancellation, onEvent, LlmStreamEvent.ThinkingDelta(reasoning))
                }
                val text = openAiText(delta["content"])
                if (text.isNotEmpty()) {
                    content.append(text)
                    emitEvent(cancellation, onEvent, LlmStreamEvent.TextDelta(text))
                }
            }
            choice.stringField("finish_reason")?.let { finish = mapOpenAiFinish(it) }
        }
        if (finish == LlmFinishReason.OTHER && content.isNotEmpty()) finish = LlmFinishReason.STOP
        val meta = if (thinking.isNotEmpty()) {
            encodeReasoningMeta(
                LlmProviders.PROVIDER_COMPATIBLE,
                buildJsonObject { put("reasoning_content", thinking.toString()) },
            )
        } else {
            null
        }
        return LlmResponse(
            content = content.toString(),
            finishReason = finish,
            usage = usage,
            thinking = thinking.toString().ifEmpty { null },
            reasoningMeta = meta,
        )
    }
}

private fun compatibleReasoningText(delta: JsonObject): String {
    val reasoningContent = delta.stringField("reasoning_content")
    if (!reasoningContent.isNullOrEmpty()) return reasoningContent
    val reasoning = delta["reasoning"]
    if (reasoning is JsonPrimitive && reasoning.isString) {
        val value = reasoning.contentOrNull ?: ""
        if (value.isNotEmpty()) return value
    }
    val details = delta.arrayField("reasoning_details") ?: return ""
    val sb = StringBuilder()
    for (element in details) {
        val detail = element as? JsonObject ?: continue
        val piece = detail.stringField("text") ?: detail.stringField("summary") ?: continue
        sb.append(piece)
    }
    return sb.toString()
}

private fun parseOpenAiResponse(body: String): LlmResponse {
    val root = parseWireObject(body)
    val choice = root.arrayField("choices")?.firstOrNull() as? JsonObject
    if (choice == null) {
        return LlmResponse(content = "", finishReason = LlmFinishReason.OTHER)
    }
    val message = choice.objField("message")
    val content = openAiText(message?.get("content"))
    val thinking = message?.let { compatibleReasoningText(it) }.orEmpty()
    val meta = if (thinking.isNotEmpty()) {
        encodeReasoningMeta(
            LlmProviders.PROVIDER_COMPATIBLE,
            buildJsonObject { put("reasoning_content", thinking) },
        )
    } else {
        null
    }
    val finish = mapOpenAiFinish(choice.stringField("finish_reason"))
    val usage = parseOpenAiUsage(root.objField("usage"))
    return LlmResponse(
        content = content,
        finishReason = finish,
        usage = usage,
        thinking = thinking.ifEmpty { null },
        reasoningMeta = meta,
    )
}

private fun openAiText(element: JsonElement?): String = when (element) {
    is JsonPrimitive -> element.contentOrNull ?: ""
    is JsonArray -> element.joinToString("") { part ->
        val obj = part as? JsonObject
        (obj?.get("text") as? JsonPrimitive)?.contentOrNull ?: ""
    }
    else -> ""
}

// -- Anthropic Messages -------------------------------------------------------

private class AnthropicProvider(
    private val transport: HttpTransport,
    defaultBaseUrl: String,
    baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val supportsImages: Boolean = true,
    private val supportsThinking: Boolean = true,
    private val reasoningEffort: String = "",
) : LlmProvider {

    override val name: String = LlmProviders.PROVIDER_ANTHROPIC

    private val baseUrl = normalizeAnthropicBase(baseUrl, defaultBaseUrl)

    private val endpoint: String get() = "$baseUrl/v1/messages"

    private fun chatThinkingEnabled(request: LlmRequest): Boolean =
        supportsThinking && request.reasoningEnabled == true

    private fun streamThinkingEnabled(request: LlmRequest): Boolean =
        supportsThinking && (request.reasoningEnabled ?: true)

    private fun headers(version: String): Map<String, String> = linkedMapOf(
        "Content-Type" to "application/json",
        "x-api-key" to apiKey,
        "anthropic-version" to version,
    )

    override fun chat(request: LlmRequest): LlmResponse {
        val thinkingEnabled = chatThinkingEnabled(request)
        val body = buildRequestBody(request, thinkingEnabled = thinkingEnabled, streaming = false)
        val version = if (thinkingEnabled) ANTHROPIC_VERSION_CURRENT else ANTHROPIC_VERSION_LEGACY
        val response = try {
            transport.execute(HttpRequest("POST", endpoint, headers(version), body))
        } catch (e: LlmError) {
            throw e
        } catch (e: Exception) {
            throw LlmError.Network(e.message ?: e.javaClass.simpleName)
        }
        checkStatus(response)
        return parseAnthropicResponse(response.body)
    }

    override fun stream(
        request: LlmRequest,
        onEvent: (LlmStreamEvent) -> Unit,
        cancellation: StreamCancellation?,
    ): LlmResponse {
        val thinkingEnabled = streamThinkingEnabled(request)
        val body = buildRequestBody(request, thinkingEnabled = thinkingEnabled, streaming = true)
        val requestWire = HttpRequest("POST", endpoint, headers(ANTHROPIC_VERSION_CURRENT), body)
        val content = StringBuilder()
        val thinking = StringBuilder()
        val blocks = sortedMapOf<Int, MutableAnthropicBlock>()
        var finish = LlmFinishReason.OTHER
        var inputTokens = 0
        var outputTokens = 0
        var reasoningTokens = 0
        executeSse(transport, requestWire, cancellation) { event, data ->
            if (data.trim() == "[DONE]") return@executeSse
            val obj = parseSseObject(data)
            val type = obj.stringField("type") ?: event ?: ""
            when (type) {
                "message_start" -> {
                    val message = obj.objField("message")
                    message?.objField("usage")?.let { usage ->
                        inputTokens = usage.intField("input_tokens")
                        outputTokens = usage.intField("output_tokens")
                        reasoningTokens = usage.objField("output_tokens_details")
                            ?.intField("thinking_tokens") ?: reasoningTokens
                    }
                }
                "content_block_start" -> {
                    val index = obj.intField("index")
                    val block = obj.objField("content_block") ?: return@executeSse
                    val blockType = block.stringField("type") ?: ""
                    when (blockType) {
                        "thinking" -> {
                            val item = MutableAnthropicBlock(blockType)
                            val initial = block.stringField("thinking") ?: ""
                            if (initial.isNotEmpty()) {
                                item.thinking.append(initial)
                                thinking.append(initial)
                                emitEvent(
                                    cancellation,
                                    onEvent,
                                    LlmStreamEvent.ThinkingDelta(initial),
                                )
                            }
                            item.signature.append(block.stringField("signature") ?: "")
                            blocks[index] = item
                        }
                        "redacted_thinking" -> {
                            blocks[index] = MutableAnthropicBlock(
                                type = blockType,
                                rawJson = block,
                            )
                        }
                        "text" -> {
                            val item = MutableAnthropicBlock(blockType)
                            val initial = block.stringField("text") ?: ""
                            if (initial.isNotEmpty()) {
                                item.text.append(initial)
                                content.append(initial)
                                emitEvent(cancellation, onEvent, LlmStreamEvent.TextDelta(initial))
                            }
                            blocks[index] = item
                        }
                    }
                }
                "content_block_delta" -> {
                    val index = obj.intField("index")
                    val delta = obj.objField("delta") ?: return@executeSse
                    when (delta.stringField("type")) {
                        "thinking_delta" -> {
                            val text = delta.stringField("thinking") ?: ""
                            if (text.isNotEmpty()) {
                                blocks.getOrPut(index) { MutableAnthropicBlock("thinking") }
                                    .thinking.append(text)
                                thinking.append(text)
                                emitEvent(
                                    cancellation,
                                    onEvent,
                                    LlmStreamEvent.ThinkingDelta(text),
                                )
                            }
                        }
                        "signature_delta" -> {
                            val signature = delta.stringField("signature") ?: ""
                            blocks.getOrPut(index) { MutableAnthropicBlock("thinking") }
                                .signature.append(signature)
                        }
                        "text_delta" -> {
                            val text = delta.stringField("text") ?: ""
                            if (text.isNotEmpty()) {
                                blocks.getOrPut(index) { MutableAnthropicBlock("text") }
                                    .text.append(text)
                                content.append(text)
                                emitEvent(cancellation, onEvent, LlmStreamEvent.TextDelta(text))
                            }
                        }
                    }
                }
                "message_delta" -> {
                    obj.objField("delta")?.stringField("stop_reason")?.let {
                        finish = mapAnthropicFinish(it)
                    }
                    obj.objField("usage")?.let { usage ->
                        usage.intOrNullField("input_tokens")?.let { inputTokens = it }
                        usage.intOrNullField("output_tokens")?.let { outputTokens = it }
                        usage.objField("output_tokens_details")
                            ?.intOrNullField("thinking_tokens")
                            ?.let { reasoningTokens = it }
                    }
                }
                "error" -> {
                    val error = obj.objField("error")
                    val errorType = error?.stringField("type") ?: ""
                    val message = redactSecrets(
                        error?.stringField("message") ?: obj.toString(),
                        endpoint,
                        apiKey,
                    )
                    throw when {
                        errorType.contains("rate_limit", ignoreCase = true) ->
                            LlmError.RateLimit(message)
                        errorType.contains("auth", ignoreCase = true) ||
                            errorType.contains("permission", ignoreCase = true) ->
                            LlmError.Auth(message)
                        else -> LlmError.ApiError(message)
                    }
                }
                "ping", "content_block_stop", "message_stop" -> Unit
            }
        }
        val metaBlocks = JsonArray(
            blocks.toSortedMap().values.mapNotNull { block ->
                when (block.type) {
                    "thinking" -> buildJsonObject {
                        put("type", "thinking")
                        put("thinking", block.thinking.toString())
                        put("signature", block.signature.toString())
                    }
                    "redacted_thinking" -> block.rawJson
                    else -> null
                }
            },
        )
        val meta = if (metaBlocks.isNotEmpty()) {
            encodeReasoningMeta(LlmProviders.PROVIDER_ANTHROPIC, metaBlocks)
        } else {
            null
        }
        val usage = if (inputTokens != 0 || outputTokens != 0) {
            LlmUsage(
                promptTokens = inputTokens,
                completionTokens = outputTokens,
                totalTokens = inputTokens + outputTokens,
                reasoningTokens = reasoningTokens,
            )
        } else {
            null
        }
        return LlmResponse(
            content = content.toString(),
            finishReason = finish,
            usage = usage,
            thinking = thinking.toString().ifEmpty { null },
            reasoningMeta = meta,
        )
    }

    private class MutableAnthropicBlock(
        val type: String,
        val rawJson: JsonObject? = null,
    ) {
        val thinking = StringBuilder()
        val text = StringBuilder()
        val signature = StringBuilder()
    }

    private fun buildRequestBody(
        request: LlmRequest,
        thinkingEnabled: Boolean,
        streaming: Boolean,
    ): String {
        val systemParts = request.messages
            .filter { it.role.equals("system", ignoreCase = true) }
            .map { it.content }
        val system = if (systemParts.isEmpty()) null else systemParts.joinToString("\n")
        val messages = buildJsonArray {
            for (message in request.messages) {
                when (message.role.lowercase()) {
                    "system" -> Unit
                    "user" -> add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "content",
                                buildJsonArray {
                                    val images = if (supportsImages) message.attachments else emptyList()
                                    for (attachment in images) {
                                        add(
                                            buildJsonObject {
                                                put("type", "image")
                                                put(
                                                    "source",
                                                    buildJsonObject {
                                                        put("type", "base64")
                                                        put(
                                                            "media_type",
                                                            attachment.mimeType.trim()
                                                                .ifEmpty { "image/jpeg" },
                                                        )
                                                        put("data", attachment.base64)
                                                    },
                                                )
                                            },
                                        )
                                    }
                                    if (message.content.isNotEmpty() || images.isEmpty()) {
                                        add(
                                            buildJsonObject {
                                                put("type", "text")
                                                put("text", message.content)
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                    "assistant" -> add(
                        buildJsonObject {
                            put("role", "assistant")
                            put(
                                "content",
                                buildJsonArray {
                                    if (thinkingEnabled) {
                                        val meta = decodeReasoningMeta(
                                            LlmProviders.PROVIDER_ANTHROPIC,
                                            message.reasoningMeta,
                                        )
                                        if (meta is JsonArray) {
                                            for (block in meta) {
                                                if (block is JsonObject) add(block)
                                            }
                                        }
                                    }
                                    if (message.content.isNotEmpty()) {
                                        add(
                                            buildJsonObject {
                                                put("type", "text")
                                                put("text", message.content)
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                    else -> throw LlmError.Config("unsupported message role '${message.role}'")
                }
            }
        }
        return buildJsonObject {
            put("model", model)
            if (system != null) put("system", system)
            put("messages", messages)
            put(
                "max_tokens",
                request.maxTokens
                    ?: if (thinkingEnabled) {
                        DEFAULT_ANTHROPIC_THINKING_MAX_TOKENS
                    } else {
                        DEFAULT_ANTHROPIC_MAX_TOKENS
                    },
            )
            putIfPresent("temperature", request.temperature)
            if (thinkingEnabled) {
                put(
                    "thinking",
                    buildJsonObject {
                        put("type", "adaptive")
                        put("display", "summarized")
                    },
                )
            }
            if (streaming) put("stream", true)
        }.toString()
    }
}

private fun mapAnthropicFinish(raw: String?): LlmFinishReason = when (raw) {
    "end_turn", "stop_sequence" -> LlmFinishReason.STOP
    "tool_use" -> LlmFinishReason.TOOL_CALLS
    "max_tokens" -> LlmFinishReason.LENGTH
    "refusal" -> LlmFinishReason.CONTENT_FILTER
    else -> LlmFinishReason.OTHER
}

private fun parseAnthropicResponse(body: String): LlmResponse {
    val root = parseWireObject(body)
    val content = StringBuilder()
    val thinking = StringBuilder()
    val metaBlocks = ArrayList<JsonElement>()
    for (block in root.arrayField("content").orEmpty()) {
        val obj = block as? JsonObject ?: continue
        val type = obj.stringField("type")
        when (type) {
            null, "text" -> {
                val text = obj.stringField("text") ?: continue
                content.append(text)
            }
            "thinking" -> {
                val text = obj.stringField("thinking") ?: ""
                thinking.append(text)
                metaBlocks.add(obj)
            }
            "redacted_thinking" -> metaBlocks.add(obj)
        }
    }
    val finish = mapAnthropicFinish(root.stringField("stop_reason"))
    val usage = root.objField("usage")?.let {
        val input = it.intField("input_tokens")
        val output = it.intField("output_tokens")
        val reasoning = it.objField("output_tokens_details")
            ?.intField("thinking_tokens") ?: 0
        LlmUsage(input, output, input + output, reasoning)
    }
    val meta = if (metaBlocks.isNotEmpty()) {
        encodeReasoningMeta(LlmProviders.PROVIDER_ANTHROPIC, JsonArray(metaBlocks))
    } else {
        null
    }
    return LlmResponse(
        content = content.toString(),
        finishReason = finish,
        usage = usage,
        thinking = thinking.toString().ifEmpty { null },
        reasoningMeta = meta,
    )
}

// -- Google Gemini generateContent -------------------------------------------

private class GoogleProvider(
    private val transport: HttpTransport,
    defaultBaseUrl: String,
    baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val supportsImages: Boolean = true,
    private val supportsThinking: Boolean = true,
    private val reasoningEffort: String = "",
) : LlmProvider {

    override val name: String = LlmProviders.PROVIDER_GOOGLE

    private val baseUrl = normalizeGoogleBase(baseUrl, defaultBaseUrl)

    private val encodedKey: String get() = URLEncoder.encode(apiKey, "UTF-8")

    private val endpoint: String
        get() = "$baseUrl/v1beta/models/$model:generateContent?key=$encodedKey"

    private val streamEndpoint: String
        get() = "$baseUrl/v1beta/models/$model:streamGenerateContent?alt=sse&key=$encodedKey"

    private fun chatThinkingEnabled(request: LlmRequest): Boolean =
        supportsThinking && request.reasoningEnabled == true

    private fun streamThinkingEnabled(request: LlmRequest): Boolean =
        supportsThinking && (request.reasoningEnabled ?: true)

    override fun chat(request: LlmRequest): LlmResponse {
        val thinkingEnabled = chatThinkingEnabled(request)
        val body = buildBody(request, thinkingEnabled)
        val headers = linkedMapOf("Content-Type" to "application/json")
        val response = try {
            transport.execute(HttpRequest("POST", endpoint, headers, body))
        } catch (e: LlmError) {
            throw e
        } catch (e: Exception) {
            throw LlmError.Network(e.message ?: e.javaClass.simpleName)
        }
        checkStatus(response)
        return parseGoogleResponse(response.body)
    }

    override fun stream(
        request: LlmRequest,
        onEvent: (LlmStreamEvent) -> Unit,
        cancellation: StreamCancellation?,
    ): LlmResponse {
        val thinkingEnabled = streamThinkingEnabled(request)
        val body = buildBody(request, thinkingEnabled)
        val headers = linkedMapOf("Content-Type" to "application/json")
        val requestWire = HttpRequest("POST", streamEndpoint, headers, body)
        val content = StringBuilder()
        val thinking = StringBuilder()
        val rawParts = mutableListOf<JsonElement>()
        var hasReplayablePart = false
        var finish = LlmFinishReason.OTHER
        var usage: LlmUsage? = null
        executeSse(transport, requestWire, cancellation) { _, data ->
            if (data.trim() == "[DONE]") return@executeSse
            val root = parseSseObject(data)
            root.objField("error")?.let { err ->
                val message = redactSecrets(
                    err.stringField("message") ?: err.toString(),
                    streamEndpoint,
                    apiKey,
                )
                throw LlmError.ApiError(message)
            }
            val candidate = root.arrayField("candidates")?.firstOrNull() as? JsonObject
            val parts = candidate?.objField("content")?.arrayField("parts")
            if (parts != null) {
                for (element in parts) {
                    val part = element as? JsonObject ?: continue
                    val thought = part.boolField("thought") == true
                    val text = part.stringField("text")
                    val signature = part.stringField("thoughtSignature")
                    if (text != null || thought || !signature.isNullOrBlank()) {
                        rawParts.add(part)
                    }
                    if (thought) hasReplayablePart = true
                    if (!signature.isNullOrBlank()) hasReplayablePart = true
                    if (text != null) {
                        if (thought) {
                            if (text.isNotEmpty()) {
                                thinking.append(text)
                                emitEvent(
                                    cancellation,
                                    onEvent,
                                    LlmStreamEvent.ThinkingDelta(text),
                                )
                            }
                        } else if (text.isNotEmpty()) {
                            content.append(text)
                            emitEvent(cancellation, onEvent, LlmStreamEvent.TextDelta(text))
                        }
                    }
                }
            }
            candidate?.stringField("finishReason")?.let {
                finish = mapGoogleFinish(it)
            }
            root.objField("usageMetadata")?.let { usage = parseGoogleUsage(it) }
            root.objField("promptFeedback")?.stringField("blockReason")?.let {
                finish = LlmFinishReason.CONTENT_FILTER
            }
        }
        if (finish == LlmFinishReason.OTHER && content.isNotEmpty()) finish = LlmFinishReason.STOP
        val meta = if (hasReplayablePart && rawParts.isNotEmpty()) {
            encodeReasoningMeta(LlmProviders.PROVIDER_GOOGLE, JsonArray(rawParts))
        } else {
            null
        }
        return LlmResponse(
            content = content.toString(),
            finishReason = finish,
            usage = usage,
            thinking = thinking.toString().ifEmpty { null },
            reasoningMeta = meta,
        )
    }

    private fun buildBody(request: LlmRequest, thinkingEnabled: Boolean): String {
        val systemParts = request.messages
            .filter { it.role.equals("system", ignoreCase = true) }
            .map { it.content }
        val contents = buildJsonArray {
            for (message in request.messages) {
                when (message.role.lowercase()) {
                    "system" -> Unit
                    "user" -> add(geminiUserContent(message))
                    "assistant" -> add(geminiModelContent(message, thinkingEnabled))
                    else -> throw LlmError.Config("unsupported message role '${message.role}'")
                }
            }
        }
        val generationConfig = buildJsonObject {
            putIfPresent("temperature", request.temperature)
            putIfPresent("maxOutputTokens", request.maxTokens)
            if (thinkingEnabled) {
                put(
                    "thinkingConfig",
                    buildJsonObject {
                        put("includeThoughts", true)
                        val effort = (request.reasoningEffort ?: reasoningEffort)
                            .trim()
                            .lowercase()
                            .takeIf { it.isNotEmpty() && it in GOOGLE_THINKING_LEVELS }
                        if (effort != null) {
                            put("thinkingLevel", effort)
                        }
                    },
                )
            }
        }
        return buildJsonObject {
            put("contents", contents)
            if (systemParts.isNotEmpty()) {
                put(
                    "systemInstruction",
                    buildJsonObject {
                        put("role", "user")
                        put(
                            "parts",
                            buildJsonArray {
                                for (part in systemParts) {
                                    add(buildJsonObject { put("text", part) })
                                }
                            },
                        )
                    },
                )
            }
            if (generationConfig.isNotEmpty()) put("generationConfig", generationConfig)
        }.toString()
    }

    private fun geminiUserContent(message: LlmMessage): JsonObject =
        buildJsonObject {
            put("role", "user")
            put(
                "parts",
                buildJsonArray {
                    val images = if (supportsImages) message.attachments else emptyList()
                    if (message.content.isNotEmpty() || images.isEmpty()) {
                        add(buildJsonObject { put("text", message.content) })
                    }
                    for (attachment in images) {
                        add(
                            buildJsonObject {
                                put(
                                    "inlineData",
                                    buildJsonObject {
                                        put(
                                            "mimeType",
                                            attachment.mimeType.trim().ifEmpty { "image/jpeg" },
                                        )
                                        put("data", attachment.base64)
                                    },
                                )
                            },
                        )
                    }
                },
            )
        }

    private fun geminiModelContent(message: LlmMessage, thinkingEnabled: Boolean): JsonObject =
        buildJsonObject {
            put("role", "model")
            val meta = if (thinkingEnabled) {
                decodeReasoningMeta(LlmProviders.PROVIDER_GOOGLE, message.reasoningMeta)
            } else {
                null
            }
            if (meta is JsonArray && meta.isNotEmpty()) {
                put("parts", JsonArray(meta))
            } else {
                put(
                    "parts",
                    buildJsonArray {
                        add(buildJsonObject { put("text", message.content) })
                    },
                )
            }
        }
}

private val GOOGLE_THINKING_LEVELS = setOf("minimal", "low", "medium", "high", "xhigh")

private fun mapGoogleFinish(raw: String): LlmFinishReason = when (raw.uppercase()) {
    "STOP" -> LlmFinishReason.STOP
    "MAX_TOKENS" -> LlmFinishReason.LENGTH
    "SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII" ->
        LlmFinishReason.CONTENT_FILTER
    else -> LlmFinishReason.OTHER
}

private fun parseGoogleUsage(obj: JsonObject): LlmUsage = LlmUsage(
    promptTokens = obj.intField("promptTokenCount"),
    completionTokens = obj.intField("candidatesTokenCount"),
    totalTokens = obj.intField("totalTokenCount"),
    reasoningTokens = obj.intField("thoughtsTokenCount"),
)

private fun parseGoogleResponse(body: String): LlmResponse {
    val root = parseWireObject(body)
    val candidate = root.arrayField("candidates")?.firstOrNull() as? JsonObject
    val content = StringBuilder()
    val thinking = StringBuilder()
    val parts = candidate?.objField("content")?.arrayField("parts").orEmpty()
    val metaParts = ArrayList<JsonElement>()
    var hasReplayablePart = false
    for (part in parts) {
        val obj = part as? JsonObject ?: continue
        val thought = obj.boolField("thought") == true
        val text = obj.stringField("text")
        val signature = obj.stringField("thoughtSignature")
        if (thought) hasReplayablePart = true
        if (!signature.isNullOrBlank()) hasReplayablePart = true
        if (text != null || thought || !signature.isNullOrBlank()) metaParts.add(obj)
        if (text == null) continue
        if (thought) thinking.append(text) else content.append(text)
    }
    val finishRaw = candidate?.stringField("finishReason") ?: ""
    val finish = if (finishRaw.isEmpty()) LlmFinishReason.OTHER else mapGoogleFinish(finishRaw)
    val usage = root.objField("usageMetadata")?.let { parseGoogleUsage(it) }
    val meta = if (hasReplayablePart && metaParts.isNotEmpty()) {
        encodeReasoningMeta(LlmProviders.PROVIDER_GOOGLE, JsonArray(metaParts))
    } else {
        null
    }
    return LlmResponse(
        content = content.toString(),
        finishReason = finish,
        usage = usage,
        thinking = thinking.toString().ifEmpty { null },
        reasoningMeta = meta,
    )
}
