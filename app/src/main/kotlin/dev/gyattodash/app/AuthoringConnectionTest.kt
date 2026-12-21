package dev.gyattodash.app

import dev.gyattodash.decoder.HttpTransport
import dev.gyattodash.decoder.LlmError
import dev.gyattodash.decoder.LlmMessage
import dev.gyattodash.decoder.LlmProviderConfig
import dev.gyattodash.decoder.LlmProviders
import dev.gyattodash.decoder.LlmRequest

/**
 * Result of the **connection test** probe (issue #170): a non-blank reply
 * completed through the streaming provider path, measured with an injectable
 * clock, or a scrubbed failure message.
 */
sealed interface ConnectionTestResult {
    data class Success(val latencyMs: Long, val reply: String) : ConnectionTestResult

    data class Failed(val message: String) : ConnectionTestResult
}

/**
 * Pure-JVM **connection test** probe (issue #170). A minimal `Reply with OK.`
 * request goes through the same streaming provider path authoring uses, with
 * reasoning off and a tiny max-token budget, using the supplied config (the
 * on-screen active profile captured at click). It never reads or writes
 * conversations/history, never touches a config store and never logs a key.
 */
object AuthoringConnectionTest {
    const val PROBE_PROMPT = "Reply with OK."
    const val PROBE_MAX_TOKENS = 64
    const val TESTING_MESSAGE = "Testing…"

    /**
     * Runs the probe. Readiness is checked first (same rules as the authoring
     * chat); invalid configs fail without calling [transport]. Success requires
     * the stream to complete with a non-blank reply.
     */
    fun probe(
        config: LlmProviderConfig,
        transport: HttpTransport,
        nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    ): ConnectionTestResult {
        AuthoringReadiness.error(config)?.let { return ConnectionTestResult.Failed(it) }
        val started = nowMs()
        // Capture the on-screen values with reasoning off; never send the
        // profile's or chat's reasoning effort through the probe.
        val probeConfig = config.copy(reasoningEffort = "")
        val provider = try {
            LlmProviders.build(probeConfig, transport)
        } catch (e: LlmError) {
            return ConnectionTestResult.Failed(
                scrub(e.message ?: "The provider request failed.", config),
            )
        } catch (e: Exception) {
            return ConnectionTestResult.Failed(
                scrub(e.message ?: e.javaClass.simpleName, config),
            )
        }
        val request = LlmRequest(
            messages = listOf(LlmMessage.user(PROBE_PROMPT)),
            maxTokens = PROBE_MAX_TOKENS,
            reasoningEnabled = false,
            reasoningEffort = "",
        )
        return try {
            val response = provider.stream(request, onEvent = {})
            val reply = response.content.trim()
            if (reply.isEmpty()) {
                ConnectionTestResult.Failed("The provider returned an empty reply.")
            } else {
                val latencyMs = (nowMs() - started).coerceAtLeast(0L)
                ConnectionTestResult.Success(latencyMs = latencyMs, reply = reply)
            }
        } catch (e: LlmError.Cancelled) {
            ConnectionTestResult.Failed("The connection test was cancelled.")
        } catch (e: LlmError) {
            ConnectionTestResult.Failed(
                scrub(e.message ?: "The provider request failed.", config),
            )
        } catch (e: Exception) {
            ConnectionTestResult.Failed(
                scrub(e.message ?: e.javaClass.simpleName, config),
            )
        }
    }

    /** Scrubs the API key, configured base URL, any URL and `key=` query values from an error. */
    fun scrub(message: String, config: LlmProviderConfig): String {
        var out = message
        val baseUrl = config.baseUrl.trim()
        if (baseUrl.isNotEmpty()) {
            out = out.replace(baseUrl, "[endpoint]")
            val trimmed = baseUrl.trimEnd('/')
            if (trimmed.isNotEmpty() && trimmed != baseUrl) {
                out = out.replace(trimmed, "[endpoint]")
            }
        }
        val key = config.apiKey.trim()
        if (key.isNotEmpty()) out = out.replace(key, "[redacted]")
        out = out.replace(Regex("https?://[^\\s\"']+"), "[endpoint]")
        out = out.replace(Regex("key=[^&\\s]+"), "key=[redacted]")
        out = out.replace(Regex("(?i)Bearer\\s+\\S+"), "Bearer [redacted]")
        return out
    }

    /** Success status card copy: `Connected — Provider · model replied in N ms.` */
    fun connectedMessage(provider: String, model: String, latencyMs: Long): String =
        "Connected — ${AuthoringSettingsLogic.providerLabel(provider)} · ${model.trim()} " +
            "replied in $latencyMs ms."

    fun failedMessage(error: String): String = "Connection failed: $error"

    /**
     * Stable identity of everything the probe sends. The UI invalidates its
     * probe state (and drops late results) whenever this changes: profile
     * switch, rename or any tested field edit.
     */
    fun profileFingerprint(profile: AiProfile): String = listOf(
        profile.id,
        profile.name,
        profile.provider,
        profile.baseUrl,
        profile.apiKey,
        profile.model,
        profile.supportsImages.toString(),
        profile.supportsThinking.toString(),
    ).joinToString("\u0000")
}

enum class ConnectionTestPhase { Idle, Testing, Success, Failure }

/**
 * Pure UI cursor for the AI authoring page's connection test (issue #170),
 * mirroring [ModelFetchState]: one token-guarded test at a time, the Test
 * button is disabled while [testing], and [invalidate] clears any result and
 * bumps [token] so a late result from an old profile/field snapshot is dropped.
 */
data class ConnectionTestState(
    val fingerprint: String = "",
    val testing: Boolean = false,
    val result: ConnectionTestResult? = null,
    val token: Int = 0,
) {
    val phase: ConnectionTestPhase
        get() = when {
            testing -> ConnectionTestPhase.Testing
            result is ConnectionTestResult.Success -> ConnectionTestPhase.Success
            result is ConnectionTestResult.Failed -> ConnectionTestPhase.Failure
            else -> ConnectionTestPhase.Idle
        }

    val canTest: Boolean get() = !testing

    fun invalidate(nextFingerprint: String = fingerprint): ConnectionTestState = copy(
        fingerprint = nextFingerprint,
        testing = false,
        result = null,
        token = token + 1,
    )

    fun started(fingerprint: String = this.fingerprint): ConnectionTestState = copy(
        fingerprint = fingerprint,
        testing = true,
        result = null,
        token = token + 1,
    )

    /** Applies a result only when it belongs to the current [token]. */
    fun finished(token: Int, result: ConnectionTestResult): ConnectionTestState {
        if (token != this.token) return this
        return copy(testing = false, result = result)
    }
}
