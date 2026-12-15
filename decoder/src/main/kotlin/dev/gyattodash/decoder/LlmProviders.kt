package dev.gyattodash.decoder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

/**
 * The bring-your-own-LLM provider layer behind **in-app authoring** (issue
 * #69 re-scope), pure JVM so every wire contract tests off-device against a
 * fake [HttpTransport].
 *
 * Mirrors the desktop LibreTune provider roster's semantics:
 *  - OpenAI over `POST {base}/chat/completions` (`Authorization: Bearer` when a
 *    key is set; a blank base URL selects OpenAI's default);
 *  - a generic **OpenAI-compatible** provider with a required configurable
 *    base URL (DeepSeek, Ollama/LM Studio local endpoints, any vendor that
 *    speaks the same chat-completions wire format; a blank key sends no
 *    Authorization header);
 *  - Anthropic over `POST {base}/v1/messages` with the system prompt hoisted
 *    to a top-level `system` field, content blocks, `x-api-key` and
 *    `anthropic-version: 2023-06-01`;
 *  - Google over `POST {base}/v1beta/models/{model}:generateContent` with
 *    `contents`, `systemInstruction`, `generationConfig` and the API key as
 *    the `key` query parameter.
 *
 * Model name and base URL are parameters; errors are typed ([LlmError]) and
 * never carry the API key.
 */
data class LlmMessage(val role: String, val content: String) {
    companion object {
        fun system(content: String) = LlmMessage("system", content)
        fun user(content: String) = LlmMessage("user", content)
        fun assistant(content: String) = LlmMessage("assistant", content)
    }
}

/** One chat-completion request in provider-agnostic form. */
data class LlmRequest(
    val messages: List<LlmMessage>,
    val temperature: Double? = null,
    val maxTokens: Int? = null,
)

enum class LlmFinishReason { STOP, TOOL_CALLS, LENGTH, CONTENT_FILTER, OTHER }

data class LlmUsage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val totalTokens: Int = 0,
)

data class LlmResponse(
    val content: String,
    val finishReason: LlmFinishReason = LlmFinishReason.OTHER,
    val usage: LlmUsage? = null,
)

/** Provider errors, in the desktop layer's shape and wording. */
sealed class LlmError(message: String) : Exception(message) {
    class Network(detail: String) : LlmError("network error: $detail")
    class Auth(detail: String) : LlmError("authentication failed (check API key): $detail")
    class RateLimit(detail: String) : LlmError("rate limited by provider: $detail")
    class Parse(detail: String) : LlmError("could not parse provider response: $detail")
    class ApiError(detail: String) : LlmError("provider returned an error: $detail")
    class Config(detail: String) : LlmError("invalid configuration: $detail")
}

/** One provider's configuration, read from the user's settings. */
data class LlmProviderConfig(
    val provider: String,
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
)

/** A wire-level HTTP request, independent of the concrete transport. */
data class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: String,
)

data class HttpResponse(val status: Int, val body: String)

/** The only network seam: tests inject a fake, the app uses [UrlConnectionTransport]. */
interface HttpTransport {
    fun execute(request: HttpRequest): HttpResponse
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
            connection.requestMethod = request.method
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.doOutput = true
            for ((name, value) in request.headers) {
                connection.setRequestProperty(name, value)
            }
            connection.outputStream.use { out ->
                out.write(request.body.toByteArray(Charsets.UTF_8))
            }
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

    private fun redact(message: String, url: String): String =
        message.replace(url, "[endpoint]")
            .replace(Regex("key=[^&\\s]+"), "key=[redacted]")
}

/** A chat-completion provider: translates [LlmRequest] to its wire format. */
interface LlmProvider {
    val name: String
    fun chat(request: LlmRequest): LlmResponse
}

private const val ANTHROPIC_VERSION = "2023-06-01"
private const val DEFAULT_ANTHROPIC_MAX_TOKENS = 1024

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
            )
            PROVIDER_ANTHROPIC, "claude" -> AnthropicProvider(
                transport = transport,
                defaultBaseUrl = DEFAULT_ANTHROPIC_BASE,
                baseUrl = config.baseUrl,
                apiKey = config.apiKey,
                model = model,
            )
            PROVIDER_GOOGLE, "gemini" -> GoogleProvider(
                transport = transport,
                defaultBaseUrl = DEFAULT_GOOGLE_BASE,
                baseUrl = config.baseUrl,
                apiKey = config.apiKey,
                model = model,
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
                )
            }
            else -> throw LlmError.Config(
                "unknown provider '${config.provider}' (expected: openai, anthropic, google, compatible)",
            )
        }
    }
}

// -- shared JSON helpers ------------------------------------------------------

private val wireJson = Json { ignoreUnknownKeys = true }

private fun parseWireObject(body: String): JsonObject {
    val parsed = runCatching { wireJson.parseToJsonElement(body) }.getOrElse {
        throw LlmError.Parse(it.message ?: "response is not JSON")
    }
    return parsed as? JsonObject
        ?: throw LlmError.Parse("response is not a JSON object")
}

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

private fun JsonObject.intField(key: String): Int =
    (this[key] as? JsonPrimitive)?.intOrNull ?: 0

// -- OpenAI + generic OpenAI-compatible --------------------------------------

private class OpenAiProvider(
    private val transport: HttpTransport,
    defaultBaseUrl: String,
    baseUrl: String,
    private val apiKey: String,
    private val model: String,
    override val name: String,
) : LlmProvider {

    private val baseUrl = normalizeBase(baseUrl, defaultBaseUrl)

    private val endpoint: String get() = "$baseUrl/chat/completions"

    override fun chat(request: LlmRequest): LlmResponse {
        val messages = buildJsonArray {
            for (message in request.messages) {
                add(
                    buildJsonObject {
                        put("role", message.role.lowercase())
                        put("content", message.content)
                    },
                )
            }
        }
        val body = buildJsonObject {
            put("model", model)
            put("messages", messages)
            putIfPresent("temperature", request.temperature)
            putIfPresent("max_tokens", request.maxTokens)
        }.toString()
        val headers = linkedMapOf(
            "Content-Type" to "application/json",
        )
        if (apiKey.isNotEmpty()) {
            headers["Authorization"] = "Bearer $apiKey"
        }
        val response = try {
            transport.execute(HttpRequest("POST", endpoint, headers, body))
        } catch (e: LlmError) {
            throw e
        } catch (e: Exception) {
            throw LlmError.Network(e.message ?: e.javaClass.simpleName)
        }
        checkStatus(response)
        return parseOpenAiResponse(response.body)
    }
}

private fun parseOpenAiResponse(body: String): LlmResponse {
    val root = parseWireObject(body)
    val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
    if (choice == null) {
        return LlmResponse(content = "", finishReason = LlmFinishReason.OTHER)
    }
    val message = choice["message"] as? JsonObject
    val content = openAiText(message?.get("content"))
    val finish = when ((choice["finish_reason"] as? JsonPrimitive)?.contentOrNull) {
        "stop" -> LlmFinishReason.STOP
        "tool_calls" -> LlmFinishReason.TOOL_CALLS
        "length" -> LlmFinishReason.LENGTH
        "content_filter" -> LlmFinishReason.CONTENT_FILTER
        else -> LlmFinishReason.OTHER
    }
    val usage = (root["usage"] as? JsonObject)?.let {
        LlmUsage(
            promptTokens = it.intField("prompt_tokens"),
            completionTokens = it.intField("completion_tokens"),
            totalTokens = it.intField("total_tokens"),
        )
    }
    return LlmResponse(content = content, finishReason = finish, usage = usage)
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
) : LlmProvider {

    override val name: String = LlmProviders.PROVIDER_ANTHROPIC

    private val baseUrl = normalizeBase(baseUrl, defaultBaseUrl)

    private val endpoint: String get() = "$baseUrl/v1/messages"

    override fun chat(request: LlmRequest): LlmResponse {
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
                                    add(
                                        buildJsonObject {
                                            put("type", "text")
                                            put("text", message.content)
                                        },
                                    )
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
        val body = buildJsonObject {
            put("model", model)
            if (system != null) put("system", system)
            put("messages", messages)
            put("max_tokens", request.maxTokens ?: DEFAULT_ANTHROPIC_MAX_TOKENS)
            putIfPresent("temperature", request.temperature)
        }.toString()
        val headers = linkedMapOf(
            "Content-Type" to "application/json",
            "x-api-key" to apiKey,
            "anthropic-version" to ANTHROPIC_VERSION,
        )
        val response = try {
            transport.execute(HttpRequest("POST", endpoint, headers, body))
        } catch (e: LlmError) {
            throw e
        } catch (e: Exception) {
            throw LlmError.Network(e.message ?: e.javaClass.simpleName)
        }
        checkStatus(response)
        return parseAnthropicResponse(response.body)
    }
}

private fun parseAnthropicResponse(body: String): LlmResponse {
    val root = parseWireObject(body)
    val content = StringBuilder()
    for (block in (root["content"] as? JsonArray).orEmpty()) {
        val obj = block as? JsonObject ?: continue
        val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
        val text = (obj["text"] as? JsonPrimitive)?.contentOrNull
        if ((type == null || type == "text") && text != null) content.append(text)
    }
    val finish = when ((root["stop_reason"] as? JsonPrimitive)?.contentOrNull) {
        "end_turn" -> LlmFinishReason.STOP
        "tool_use" -> LlmFinishReason.TOOL_CALLS
        "max_tokens" -> LlmFinishReason.LENGTH
        else -> LlmFinishReason.OTHER
    }
    val usage = (root["usage"] as? JsonObject)?.let {
        val input = it.intField("input_tokens")
        val output = it.intField("output_tokens")
        LlmUsage(input, output, input + output)
    }
    return LlmResponse(content = content.toString(), finishReason = finish, usage = usage)
}

// -- Google Gemini generateContent -------------------------------------------

private class GoogleProvider(
    private val transport: HttpTransport,
    defaultBaseUrl: String,
    baseUrl: String,
    private val apiKey: String,
    private val model: String,
) : LlmProvider {

    override val name: String = LlmProviders.PROVIDER_GOOGLE

    private val baseUrl = normalizeBase(baseUrl, defaultBaseUrl)

    private val endpoint: String
        get() = "$baseUrl/v1beta/models/$model:generateContent" +
            "?key=${URLEncoder.encode(apiKey, "UTF-8")}"

    override fun chat(request: LlmRequest): LlmResponse {
        val systemParts = request.messages
            .filter { it.role.equals("system", ignoreCase = true) }
            .map { it.content }
        val contents = buildJsonArray {
            for (message in request.messages) {
                when (message.role.lowercase()) {
                    "system" -> Unit
                    "user" -> add(geminiContent("user", message.content))
                    "assistant" -> add(geminiContent("model", message.content))
                    else -> throw LlmError.Config("unsupported message role '${message.role}'")
                }
            }
        }
        val body = buildJsonObject {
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
            if (request.temperature != null || request.maxTokens != null) {
                put(
                    "generationConfig",
                    buildJsonObject {
                        putIfPresent("temperature", request.temperature)
                        putIfPresent("maxOutputTokens", request.maxTokens)
                    },
                )
            }
        }.toString()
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

    private fun geminiContent(role: String, text: String): JsonObject =
        buildJsonObject {
            put("role", role)
            put(
                "parts",
                buildJsonArray {
                    add(buildJsonObject { put("text", text) })
                },
            )
        }
}

private fun parseGoogleResponse(body: String): LlmResponse {
    val root = parseWireObject(body)
    val candidate = (root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject
    val content = StringBuilder()
    val parts = ((candidate?.get("content") as? JsonObject)?.get("parts") as? JsonArray).orEmpty()
    for (part in parts) {
        val obj = part as? JsonObject ?: continue
        val text = (obj["text"] as? JsonPrimitive)?.contentOrNull
        if (text != null) content.append(text)
    }
    val finishRaw = (candidate?.get("finishReason") as? JsonPrimitive)?.contentOrNull ?: ""
    val finish = when (finishRaw.uppercase()) {
        "STOP" -> LlmFinishReason.STOP
        "MAX_TOKENS" -> LlmFinishReason.LENGTH
        "SAFETY", "RECITATION" -> LlmFinishReason.CONTENT_FILTER
        else -> LlmFinishReason.OTHER
    }
    val usage = (root["usageMetadata"] as? JsonObject)?.let {
        LlmUsage(
            promptTokens = it.intField("promptTokenCount"),
            completionTokens = it.intField("candidatesTokenCount"),
            totalTokens = it.intField("totalTokenCount"),
        )
    }
    return LlmResponse(content = content.toString(), finishReason = finish, usage = usage)
}
