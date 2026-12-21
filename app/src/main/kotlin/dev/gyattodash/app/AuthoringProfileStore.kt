package dev.gyattodash.app

import dev.gyattodash.decoder.LlmProviderConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Plain-preferences metadata codec for **AI profiles** (issue #170). Only
 * non-secret profile fields are encoded; API keys live exclusively in
 * `EncryptedSharedPreferences` under `api_key_<profileId>`.
 */
internal object AuthoringProfileCodec {
    private const val KEY_VERSION = "version"
    private const val KEY_PROFILES = "profiles"
    private const val KEY_ACTIVE_ID = "active_id"
    private const val KEY_REASONING_EFFORT = "reasoning_effort"
    private const val KEY_ID = "id"
    private const val KEY_NAME = "name"
    private const val KEY_PROVIDER = "provider"
    private const val KEY_BASE_URL = "base_url"
    private const val KEY_MODEL = "model"
    private const val KEY_SUPPORTS_IMAGES = "supports_images"
    private const val KEY_SUPPORTS_THINKING = "supports_thinking"

    fun encode(state: AuthoringProfilesState): String = buildJsonObject {
        put(KEY_VERSION, 1)
        put(KEY_ACTIVE_ID, state.activeId)
        put(KEY_REASONING_EFFORT, state.reasoningEffort)
        put(
            KEY_PROFILES,
            buildJsonArray {
                for (profile in state.profiles) {
                    add(
                        buildJsonObject {
                            put(KEY_ID, profile.id)
                            put(KEY_NAME, profile.name)
                            put(KEY_PROVIDER, profile.provider)
                            put(KEY_BASE_URL, profile.baseUrl)
                            put(KEY_MODEL, profile.model)
                            put(KEY_SUPPORTS_IMAGES, profile.supportsImages)
                            put(KEY_SUPPORTS_THINKING, profile.supportsThinking)
                        },
                    )
                }
            },
        )
    }.toString()

    /** Decodes stored metadata (with blank API keys); null when unreadable/invalid. */
    fun decode(json: String): AuthoringProfilesState? {
        val root = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull()
            ?: return null
        val array = root[KEY_PROFILES] as? JsonArray ?: return null
        if (array.isEmpty()) return null
        val profiles = ArrayList<AiProfile>(array.size)
        for (element in array) {
            val obj = element as? JsonObject ?: return null
            val id = obj.string(KEY_ID)?.takeIf { it.isNotBlank() } ?: return null
            val name = obj.string(KEY_NAME)?.takeIf { it.isNotBlank() } ?: return null
            profiles += AiProfile(
                id = id,
                name = name,
                provider = obj.string(KEY_PROVIDER) ?: "",
                baseUrl = obj.string(KEY_BASE_URL) ?: "",
                apiKey = "",
                model = obj.string(KEY_MODEL) ?: "",
                supportsImages = obj.bool(KEY_SUPPORTS_IMAGES) ?: true,
                supportsThinking = obj.bool(KEY_SUPPORTS_THINKING) ?: true,
            )
        }
        if (profiles.map { it.id }.toSet().size != profiles.size) return null
        val requestedActive = root.string(KEY_ACTIVE_ID)
        val activeId = requestedActive?.takeIf { id -> profiles.any { it.id == id } }
            ?: profiles.first().id
        return AuthoringProfilesState(
            profiles = profiles,
            activeId = activeId,
            reasoningEffort = root.string(KEY_REASONING_EFFORT) ?: "",
        )
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull
}

/** Minimal plain/encrypted preferences seam behind the profile repository. */
internal interface AuthoringProfilePrefs {
    fun getString(key: String): String?
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putString(key: String, value: String)
    fun remove(keys: Collection<String>)
}

/**
 * Pure storage logic for [EncryptedAuthoringConfigStore] (issue #170): ordered
 * profile metadata in plain preferences, per-profile API keys in encrypted
 * preferences, and the one-time idempotent migration from the legacy
 * single-config keys. Every rule is JVM-testable through [AuthoringProfilePrefs].
 */
internal class AuthoringProfileRepository(
    private val plain: AuthoringProfilePrefs,
    private val secrets: AuthoringProfilePrefs,
) {
    @Synchronized
    fun loadProfiles(): AuthoringProfilesState {
        val metadataRead = runCatching { plain.getString(KEY_PROFILES_STATE) }
        if (metadataRead.isFailure) {
            // Plain preferences unreadable: stay usable transiently and never
            // overwrite or clear stored data from a failed read.
            return AuthoringProfiles.migrate(LlmProviderConfig(provider = ""))
        }
        val metadata = metadataRead.getOrNull()
        if (!metadata.isNullOrBlank()) {
            val decoded = runCatching { AuthoringProfileCodec.decode(metadata) }.getOrNull()
            if (decoded != null) return hydrate(decoded)
        }
        return migrateLegacy()
    }

    @Synchronized
    fun saveProfiles(state: AuthoringProfilesState) {
        if (state.profiles.isEmpty()) return
        val activeId = state.profiles.firstOrNull { it.id == state.activeId }?.id
            ?: state.profiles.first().id
        val normalized = state.copy(activeId = activeId)
        val previousIds = runCatching {
            plain.getString(KEY_PROFILES_STATE)
                ?.let { AuthoringProfileCodec.decode(it) }
                ?.profiles
                ?.map { it.id }
                ?.toSet()
        }.getOrNull().orEmpty()

        // New/updated secrets and metadata land first; secrets of deleted
        // profiles are removed only after the new metadata is stored.
        for (profile in normalized.profiles) {
            secrets.putString(secretKey(profile.id), profile.apiKey)
        }
        plain.putString(KEY_PROFILES_STATE, AuthoringProfileCodec.encode(normalized))

        val liveIds = normalized.profiles.mapTo(HashSet()) { it.id }
        val orphanedKeys = previousIds.filter { it !in liveIds }.map { secretKey(it) }
        if (orphanedKeys.isNotEmpty()) {
            runCatching { secrets.remove(orphanedKeys) }
        }
    }

    /** Legacy engine callers read the active profile's combined config. */
    @Synchronized
    fun load(): LlmProviderConfig =
        AuthoringProfiles.activeConfig(loadProfiles()) ?: LlmProviderConfig(provider = "")

    /** Legacy engine callers edit the active profile and global reasoning effort. */
    @Synchronized
    fun save(config: LlmProviderConfig) {
        val current = loadProfiles()
        saveProfiles(AuthoringProfiles.updateActiveConfig(current, config))
    }

    private fun hydrate(state: AuthoringProfilesState): AuthoringProfilesState =
        state.copy(
            profiles = state.profiles.map { profile ->
                profile.copy(apiKey = readSecret(secretKey(profile.id)))
            },
        )

    private fun readSecret(key: String): String =
        runCatching { secrets.getString(key) }.getOrNull() ?: ""

    private data class LegacyRead(
        val config: LlmProviderConfig,
        /** False when the encrypted key could not be read; migration must not clear legacy. */
        val secretsReadable: Boolean,
        /** False when a plain legacy field could not be read; migration must not clear legacy. */
        val plainReadable: Boolean,
    )

    private fun readLegacy(): LegacyRead {
        val provider = runCatching { plain.getString(KEY_PROVIDER) }
        val baseUrl = runCatching { plain.getString(KEY_BASE_URL) }
        val model = runCatching { plain.getString(KEY_MODEL) }
        val supportsImages = runCatching { plain.getBoolean(KEY_SUPPORTS_IMAGES, true) }
        val supportsThinking = runCatching { plain.getBoolean(KEY_SUPPORTS_THINKING, true) }
        val reasoningEffort = runCatching { plain.getString(KEY_REASONING_EFFORT) }
        val secretRead = runCatching { secrets.getString(KEY_API_KEY) ?: "" }
        val plainReadable = listOf(
            provider,
            baseUrl,
            model,
            supportsImages,
            supportsThinking,
            reasoningEffort,
        ).all { it.isSuccess }
        val config = LlmProviderConfig(
            provider = provider.getOrNull() ?: "",
            baseUrl = baseUrl.getOrNull() ?: "",
            apiKey = secretRead.getOrDefault(""),
            model = model.getOrNull() ?: "",
            supportsImages = supportsImages.getOrDefault(true),
            supportsThinking = supportsThinking.getOrDefault(true),
            reasoningEffort = reasoningEffort.getOrNull() ?: "",
        )
        return LegacyRead(
            config = config,
            secretsReadable = secretRead.isSuccess,
            plainReadable = plainReadable,
        )
    }

    private fun migrateLegacy(): AuthoringProfilesState {
        val legacy = readLegacy()
        val state = AuthoringProfiles.migrate(legacy.config)
        // A broken Keystore/prefs read must not brick the app or destroy the
        // only copy of the legacy config: return the transient migrated view only.
        if (!legacy.secretsReadable || !legacy.plainReadable) return state
        val profile = state.profiles.single()
        val wrote = runCatching {
            secrets.putString(secretKey(profile.id), profile.apiKey)
            plain.putString(KEY_PROFILES_STATE, AuthoringProfileCodec.encode(state))
        }.isSuccess
        if (!wrote) return state

        // Prove the new data is readable before deleting the legacy copy.
        val verified = runCatching {
            val decoded = plain.getString(KEY_PROFILES_STATE)
                ?.let { AuthoringProfileCodec.decode(it) }
            val key = secrets.getString(secretKey(profile.id)) ?: ""
            decoded != null &&
                decoded.profiles == state.profiles.map { it.copy(apiKey = "") } &&
                decoded.activeId == state.activeId &&
                decoded.reasoningEffort == state.reasoningEffort &&
                key == profile.apiKey
        }.getOrDefault(false)
        if (verified) {
            runCatching {
                plain.remove(LEGACY_PLAIN_KEYS)
                secrets.remove(listOf(KEY_API_KEY))
            }
        }
        return state
    }

    companion object {
        private const val KEY_PROFILES_STATE = "profiles_state"
        private const val KEY_PROVIDER = "provider"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_MODEL = "model"
        private const val KEY_SUPPORTS_IMAGES = "supports_images"
        private const val KEY_SUPPORTS_THINKING = "supports_thinking"
        private const val KEY_REASONING_EFFORT = "reasoning_effort"
        private const val KEY_API_KEY = "api_key"
        private val LEGACY_PLAIN_KEYS = listOf(
            KEY_PROVIDER,
            KEY_BASE_URL,
            KEY_MODEL,
            KEY_SUPPORTS_IMAGES,
            KEY_SUPPORTS_THINKING,
            KEY_REASONING_EFFORT,
        )

        internal fun secretKey(profileId: String): String = "api_key_$profileId"
    }
}
