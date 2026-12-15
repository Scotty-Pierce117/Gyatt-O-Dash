package dev.gyattodash.app

import dev.gyattodash.decoder.LlmProviderConfig

/**
 * The settings store seam for **in-app authoring** (issue #69 re-scope): the
 * configured provider, base URL, model and API key. The real implementation
 * keeps the key in `EncryptedSharedPreferences` (Android Keystore); app unit
 * tests substitute a fake store with no Android dependency.
 */
interface AuthoringConfigStore {
    fun load(): LlmProviderConfig

    fun save(config: LlmProviderConfig)
}

/** The provider selected on a fresh install, matching the provider layer's default. */
const val DEFAULT_AUTHORING_PROVIDER = "openai"
