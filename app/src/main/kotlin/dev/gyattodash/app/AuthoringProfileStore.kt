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
 *
 * Reads are explicit: [loadProfilesOutcome] returns [AuthoringProfilesLoad.Healthy]
 * only after every metadata/secret read succeeded, and otherwise marks the
 * store degraded. While degraded (or before the first healthy load) every
 * write is refused so a transient Keystore/prefs failure can never overwrite
 * the stored profiles or blank their API keys.
 */
internal class AuthoringProfileRepository(
    private val plain: AuthoringProfilePrefs,
    private val secrets: AuthoringProfilePrefs,
) {
    /** True only after a healthy, fully hydrated load; guards every write. */
    @Volatile
    private var healthy: Boolean = false

    @Synchronized
    fun loadProfilesOutcome(): AuthoringProfilesLoad {
        val metadataRead = runCatching { plain.getString(KEY_PROFILES_STATE) }
        if (metadataRead.isFailure) {
            return degrade("Stored AI settings could not be read.")
        }
        val metadata = metadataRead.getOrNull()
        if (!metadata.isNullOrBlank()) {
            // Present-but-corrupt metadata is degraded storage: never fall
            // through to legacy migration or touch stored keys/orphans.
            val decoded = runCatching { AuthoringProfileCodec.decode(metadata) }.getOrNull()
                ?: return degrade("Stored AI settings could not be read.")
            return hydrate(decoded)
        }
        // profiles_state is genuinely absent/blank: migrate the legacy single
        // config (or initialize Profile 1 on a fresh install).
        return migrateLegacy()
    }

    /** Compatibility accessor; degraded reads return a safe non-editable fallback. */
    @Synchronized
    fun loadProfiles(): AuthoringProfilesState =
        when (val outcome = loadProfilesOutcome()) {
            is AuthoringProfilesLoad.Healthy -> outcome.state
            is AuthoringProfilesLoad.Unavailable ->
                AuthoringProfiles.migrate(LlmProviderConfig(provider = ""))
        }

    @Synchronized
    fun saveProfiles(state: AuthoringProfilesState) {
        saveProfilesOutcome(state)
    }

    /**
     * Outcome-returning save (issue #171): reports degraded storage, corrupt
     * current metadata and any write failure instead of swallowing them, while
     * preserving #170's no-write invariants and write-new-before-cleanup order.
     */
    @Synchronized
    fun saveProfilesOutcome(state: AuthoringProfilesState): AuthoringProfilesSaveResult {
        if (!healthy) return AuthoringProfilesSaveResult.Failed(SAVE_FAILED)
        if (state.profiles.isEmpty()) return AuthoringProfilesSaveResult.Failed(SAVE_FAILED)
        val activeId = state.profiles.firstOrNull { it.id == state.activeId }?.id
            ?: state.profiles.first().id
        val normalized = state.copy(activeId = activeId)

        // Re-check the current metadata before writing: if it became unreadable
        // or corrupt, degrade instead of overwriting it.
        val previousRead = runCatching { plain.getString(KEY_PROFILES_STATE) }
        if (previousRead.isFailure) {
            degrade(READ_FAILED)
            return AuthoringProfilesSaveResult.Failed(READ_FAILED)
        }
        val previousJson = previousRead.getOrNull()
        val previousIds: Set<String> = if (previousJson.isNullOrBlank()) {
            emptySet()
        } else {
            val decoded = AuthoringProfileCodec.decode(previousJson) ?: run {
                degrade(READ_FAILED)
                return AuthoringProfilesSaveResult.Failed(READ_FAILED)
            }
            decoded.profiles.mapTo(HashSet()) { it.id }
        }

        // New/updated secrets and metadata land first; secrets of deleted
        // profiles are removed only after the new metadata is stored.
        val wrote = runCatching {
            for (profile in normalized.profiles) {
                secrets.putString(secretKey(profile.id), profile.apiKey)
            }
            plain.putString(KEY_PROFILES_STATE, AuthoringProfileCodec.encode(normalized))
        }.isSuccess
        if (!wrote) {
            degrade(SAVE_FAILED)
            return AuthoringProfilesSaveResult.Failed(SAVE_FAILED)
        }

        val liveIds = normalized.profiles.mapTo(HashSet()) { it.id }
        val orphanedKeys = previousIds.filter { it !in liveIds }.map { secretKey(it) }
        if (orphanedKeys.isNotEmpty()) {
            runCatching { secrets.remove(orphanedKeys) }
        }
        return AuthoringProfilesSaveResult.Saved
    }

    /** Legacy engine callers read the active profile's combined config. */
    @Synchronized
    fun load(): LlmProviderConfig =
        when (val outcome = loadProfilesOutcome()) {
            is AuthoringProfilesLoad.Healthy ->
                outcome.state.activeConfig ?: LlmProviderConfig(provider = "")
            is AuthoringProfilesLoad.Unavailable -> LlmProviderConfig(provider = "")
        }

    /** Legacy engine callers edit the active profile; refused while degraded. */
    @Synchronized
    fun save(config: LlmProviderConfig) {
        val outcome = loadProfilesOutcome()
        if (outcome !is AuthoringProfilesLoad.Healthy) return
        saveProfiles(AuthoringProfiles.updateActiveConfig(outcome.state, config))
    }

    private fun hydrate(state: AuthoringProfilesState): AuthoringProfilesLoad {
        val hydrated = ArrayList<AiProfile>(state.profiles.size)
        for (profile in state.profiles) {
            val secretRead = runCatching { secrets.getString(secretKey(profile.id)) }
            if (secretRead.isFailure) {
                // ANY profile key read failure marks the entire store
                // unavailable; a partial/blank-key state must never be saved.
                return degrade("An API key could not be read.")
            }
            hydrated += profile.copy(apiKey = secretRead.getOrNull() ?: "")
        }
        healthy = true
        return AuthoringProfilesLoad.Healthy(state.copy(profiles = hydrated))
    }

    private fun migrateLegacy(): AuthoringProfilesLoad {
        val provider = runCatching { plain.getString(KEY_PROVIDER) }
        val baseUrl = runCatching { plain.getString(KEY_BASE_URL) }
        val model = runCatching { plain.getString(KEY_MODEL) }
        val supportsImages = runCatching { plain.getBoolean(KEY_SUPPORTS_IMAGES, true) }
        val supportsThinking = runCatching { plain.getBoolean(KEY_SUPPORTS_THINKING, true) }
        val reasoningEffort = runCatching { plain.getString(KEY_REASONING_EFFORT) }
        val secretRead = runCatching { secrets.getString(KEY_API_KEY) }
        val plainReadable = listOf(
            provider,
            baseUrl,
            model,
            supportsImages,
            supportsThinking,
            reasoningEffort,
        ).all { it.isSuccess }
        if (!plainReadable || secretRead.isFailure) {
            // A broken Keystore/prefs read must not brick the app or destroy the
            // only copy of the legacy config: degrade with no writes at all.
            return degrade("Stored AI settings could not be read.")
        }
        val config = LlmProviderConfig(
            provider = provider.getOrNull() ?: "",
            baseUrl = baseUrl.getOrNull() ?: "",
            apiKey = secretRead.getOrNull() ?: "",
            model = model.getOrNull() ?: "",
            supportsImages = supportsImages.getOrDefault(true),
            supportsThinking = supportsThinking.getOrDefault(true),
            reasoningEffort = reasoningEffort.getOrNull() ?: "",
        )
        val state = AuthoringProfiles.migrate(config)
        val profile = state.profiles.single()
        val wrote = runCatching {
            secrets.putString(secretKey(profile.id), profile.apiKey)
            plain.putString(KEY_PROFILES_STATE, AuthoringProfileCodec.encode(state))
        }.isSuccess
        if (!wrote) return degrade("Stored AI settings could not be saved.")

        // Prove the new data is readable before deleting the legacy copy.
        val verified = runCatching {
            val decoded = plain.getString(KEY_PROFILES_STATE)
                ?.let { AuthoringProfileCodec.decode(it) }
            val key = secrets.getString(secretKey(profile.id))
            decoded != null &&
                decoded.profiles == state.profiles.map { it.copy(apiKey = "") } &&
                decoded.activeId == state.activeId &&
                decoded.reasoningEffort == state.reasoningEffort &&
                key == profile.apiKey
        }.getOrDefault(false)
        if (!verified) return degrade("Stored AI settings could not be verified.")
        runCatching {
            plain.remove(LEGACY_PLAIN_KEYS)
            secrets.remove(listOf(KEY_API_KEY))
        }
        healthy = true
        return AuthoringProfilesLoad.Healthy(state)
    }

    private fun degrade(reason: String): AuthoringProfilesLoad {
        healthy = false
        return AuthoringProfilesLoad.Unavailable(reason)
    }

    companion object {
        private const val READ_FAILED = "Stored AI settings could not be read."
        private const val SAVE_FAILED = "Stored AI settings could not be saved."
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
