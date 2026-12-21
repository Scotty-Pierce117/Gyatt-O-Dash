package dev.gyattodash.app

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dev.gyattodash.decoder.LlmProviderConfig

/**
 * The Android implementation of [AuthoringConfigStore] (issue #69 re-scope,
 * extended by #170 with **AI profiles**).
 *
 * Non-secret profile metadata (ordered profiles, active id, global reasoning
 * effort) lives as JSON in a small plain preferences file; each profile's
 * **API key** lives only in [EncryptedSharedPreferences] backed by an Android
 * Keystore master key (AES-256-GCM values) under `api_key_<profileId>`. Keys
 * are never written to `settings.json` or plain preferences, never logged, and
 * are wiped with the app's data (uninstall / Clear storage). The first read
 * migrates the legacy single-config keys into the first profile idempotently.
 */
class EncryptedAuthoringConfigStore(context: Context) : AuthoringConfigStore {

    private val appContext = context.applicationContext
    private val plain: SharedPreferences =
        appContext.getSharedPreferences(PLAIN_PREFS, Context.MODE_PRIVATE)

    private val secrets: SharedPreferences by lazy { openEncrypted() }

    private val repository: AuthoringProfileRepository by lazy {
        AuthoringProfileRepository(
            plain = SharedPreferencesProfilePrefs { plain },
            secrets = SharedPreferencesProfilePrefs { secrets },
        )
    }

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

    override fun load(): LlmProviderConfig = repository.load()

    override fun save(config: LlmProviderConfig) = repository.save(config)

    override fun loadProfiles(): AuthoringProfilesState = repository.loadProfiles()

    override fun loadProfilesOutcome(): AuthoringProfilesLoad = repository.loadProfilesOutcome()

    override fun saveProfiles(state: AuthoringProfilesState) = repository.saveProfiles(state)

    override fun saveProfilesOutcome(state: AuthoringProfilesState): AuthoringProfilesSaveResult =
        repository.saveProfilesOutcome(state)

    companion object {
        private const val PLAIN_PREFS = "authoring_config"
        private const val SECRET_PREFS = "authoring_secrets"
    }
}

/** Adapts [SharedPreferences] to [AuthoringProfilePrefs]; open errors propagate to the repository. */
private class SharedPreferencesProfilePrefs(
    private val prefs: () -> SharedPreferences,
) : AuthoringProfilePrefs {
    override fun getString(key: String): String? = prefs().getString(key, null)

    override fun getBoolean(key: String, default: Boolean): Boolean =
        prefs().getBoolean(key, default)

    override fun putString(key: String, value: String) {
        val committed = prefs().edit().putString(key, value).commit()
        if (!committed) error("Stored AI settings could not be saved.")
    }

    override fun remove(keys: Collection<String>) {
        val editor = prefs().edit()
        for (key in keys) editor.remove(key)
        if (!editor.commit()) error("Stored AI settings could not be removed.")
    }
}
