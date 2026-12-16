package dev.gyattodash.app

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dev.gyattodash.decoder.LlmProviderConfig

/**
 * The Android implementation of [AuthoringConfigStore] (issue #69 re-scope).
 *
 * Non-secret fields (provider, base URL, model) live in a small plain
 * preferences file; the **API key** lives only in [EncryptedSharedPreferences]
 * backed by an Android Keystore master key (AES-256-GCM values). It is never
 * written to `settings.json` or plain preferences, never logged, and is wiped
 * with the app's data (uninstall / Clear storage).
 */
class EncryptedAuthoringConfigStore(context: Context) : AuthoringConfigStore {

    private val appContext = context.applicationContext
    private val plain: SharedPreferences =
        appContext.getSharedPreferences(PLAIN_PREFS, Context.MODE_PRIVATE)

    private val secrets: SharedPreferences by lazy { openEncrypted() }

    private fun openEncrypted(): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appContext,
            SECRET_PREFS,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun load(): LlmProviderConfig {
        val apiKey = runCatching { secrets.getString(KEY_API_KEY, "") ?: "" }
            .getOrDefault("")
        return LlmProviderConfig(
            provider = plain.getString(KEY_PROVIDER, "") ?: "",
            baseUrl = plain.getString(KEY_BASE_URL, "") ?: "",
            apiKey = apiKey,
            model = plain.getString(KEY_MODEL, "") ?: "",
            supportsImages = plain.getBoolean(KEY_SUPPORTS_IMAGES, true),
            supportsThinking = plain.getBoolean(KEY_SUPPORTS_THINKING, true),
            reasoningEffort = plain.getString(KEY_REASONING_EFFORT, "") ?: "",
        )
    }

    override fun save(config: LlmProviderConfig) {
        plain.edit()
            .putString(KEY_PROVIDER, config.provider)
            .putString(KEY_BASE_URL, config.baseUrl)
            .putString(KEY_MODEL, config.model)
            .putBoolean(KEY_SUPPORTS_IMAGES, config.supportsImages)
            .putBoolean(KEY_SUPPORTS_THINKING, config.supportsThinking)
            .putString(KEY_REASONING_EFFORT, config.reasoningEffort)
            .apply()
        secrets.edit()
            .putString(KEY_API_KEY, config.apiKey)
            .apply()
    }

    companion object {
        private const val PLAIN_PREFS = "authoring_config"
        private const val SECRET_PREFS = "authoring_secrets"
        private const val KEY_PROVIDER = "provider"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_MODEL = "model"
        private const val KEY_SUPPORTS_IMAGES = "supports_images"
        private const val KEY_SUPPORTS_THINKING = "supports_thinking"
        private const val KEY_REASONING_EFFORT = "reasoning_effort"
        private const val KEY_API_KEY = "api_key"
    }
}
