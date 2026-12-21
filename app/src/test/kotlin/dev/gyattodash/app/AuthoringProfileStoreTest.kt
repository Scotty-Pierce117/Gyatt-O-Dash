package dev.gyattodash.app

import dev.gyattodash.decoder.LlmProviderConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AI profile metadata codec and the pure encrypted-store repository (#170). */
class AuthoringProfileStoreTest {

    private class FakePrefs(
        val strings: MutableMap<String, String> = mutableMapOf(),
        val booleans: MutableMap<String, Boolean> = mutableMapOf(),
    ) : AuthoringProfilePrefs {
        var failReads = false
        val failReadKeys: MutableSet<String> = mutableSetOf()
        var failWrites = false
        var dropWrites = false
        val log = mutableListOf<String>()

        override fun getString(key: String): String? {
            if (failReads || key in failReadKeys) {
                throw IllegalStateException("preferences unavailable")
            }
            return strings[key]
        }

        override fun getBoolean(key: String, default: Boolean): Boolean {
            if (failReads) throw IllegalStateException("preferences unavailable")
            return booleans[key] ?: default
        }

        override fun putString(key: String, value: String) {
            log += "put:$key"
            if (failWrites) throw IllegalStateException("preferences unavailable")
            if (!dropWrites) strings[key] = value
        }

        override fun remove(keys: Collection<String>) {
            for (key in keys) {
                log += "remove:$key"
                strings.remove(key)
                booleans.remove(key)
            }
        }
    }

    private fun sampleState() = AuthoringProfilesState(
        profiles = listOf(
            AiProfile(
                id = "p1",
                name = "Work",
                provider = "openai",
                baseUrl = "https://proxy.example/v1",
                apiKey = "sk-work-secret-12345",
                model = "gpt-5-mini",
                supportsImages = false,
                supportsThinking = true,
            ),
            AiProfile(
                id = "p2",
                name = "Local",
                provider = "compatible",
                baseUrl = "http://localhost:11434/v1",
                apiKey = "",
                model = "llama3.1",
                supportsImages = true,
                supportsThinking = false,
            ),
        ),
        activeId = "p2",
        reasoningEffort = "high",
    )

    private fun legacyPlain() = FakePrefs(
        strings = mutableMapOf(
            "provider" to "anthropic",
            "base_url" to "",
            "model" to "claude-sonnet-4-8",
            "reasoning_effort" to "high",
        ),
        booleans = mutableMapOf(
            "supports_images" to false,
            "supports_thinking" to true,
        ),
    )

    private fun legacySecrets() = FakePrefs(
        strings = mutableMapOf("api_key" to "sk-ant-legacy-secret"),
    )

    private fun expectHealthy(outcome: AuthoringProfilesLoad): AuthoringProfilesState {
        assertTrue("expected Healthy, got $outcome", outcome is AuthoringProfilesLoad.Healthy)
        return (outcome as AuthoringProfilesLoad.Healthy).state
    }

    private fun expectUnavailable(outcome: AuthoringProfilesLoad) {
        assertTrue("expected Unavailable, got $outcome", outcome is AuthoringProfilesLoad.Unavailable)
    }

    /** Captures both preference stores so tests can prove a refused write touched nothing. */
    private fun stateSnapshot(plain: FakePrefs, secrets: FakePrefs): String =
        buildString {
            append("plain.strings=").append(plain.strings.toSortedMap()).append('\n')
            append("plain.booleans=").append(plain.booleans.toSortedMap()).append('\n')
            append("secrets.strings=").append(secrets.strings.toSortedMap())
        }

    private class StoredPrefs(val plain: FakePrefs, val secrets: FakePrefs)

    /** A healthy repository with [state] persisted and the initial fresh-install migration done. */
    private fun storedRepo(state: AuthoringProfilesState = sampleState()): StoredPrefs {
        val plain = FakePrefs()
        val secrets = FakePrefs()
        val repo = AuthoringProfileRepository(plain, secrets)
        expectHealthy(repo.loadProfilesOutcome())
        repo.saveProfiles(state)
        plain.log.clear()
        secrets.log.clear()
        return StoredPrefs(plain, secrets)
    }

    // -- Metadata codec -------------------------------------------------------

    @Test
    fun `metadata codec round trips profiles order active id and effort without API keys`() {
        val state = sampleState()
        val encoded = AuthoringProfileCodec.encode(state)
        assertFalse(encoded.contains("sk-work-secret-12345"))
        assertFalse(encoded.contains("api_key"))
        val decoded = AuthoringProfileCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(
            state.profiles.map { it.copy(apiKey = "") },
            decoded!!.profiles,
        )
        assertEquals("p2", decoded.activeId)
        assertEquals("high", decoded.reasoningEffort)
    }

    @Test
    fun `metadata codec refuses corrupt or empty metadata`() {
        assertNull(AuthoringProfileCodec.decode("not json"))
        assertNull(AuthoringProfileCodec.decode("{}"))
        assertNull(AuthoringProfileCodec.decode("""{"profiles":[]}"""))
        assertNull(
            AuthoringProfileCodec.decode(
                """{"profiles":[{"name":"No id","model":"m"}],"active_id":"x"}""",
            ),
        )
        assertNull(
            AuthoringProfileCodec.decode(
                """{"profiles":[{"id":"p1","name":"One"},{"id":"p1","name":"One"}],"active_id":"p1"}""",
            ),
        )
        // An unknown active id falls back to the first profile.
        val decoded = AuthoringProfileCodec.decode(
            """{"profiles":[{"id":"p1","name":"One","provider":"openai","base_url":"","model":"m","supports_images":true,"supports_thinking":true}],"active_id":"gone","reasoning_effort":"low"}""",
        )
        assertNotNull(decoded)
        assertEquals("p1", decoded!!.activeId)
        assertEquals("low", decoded.reasoningEffort)
    }

    // -- Legacy migration -----------------------------------------------------

    @Test
    fun `legacy single config migrates once with its key preserved and clears legacy only after proof`() {
        val plain = legacyPlain()
        val secrets = legacySecrets()
        val repo = AuthoringProfileRepository(plain, secrets)

        val loaded = expectHealthy(repo.loadProfilesOutcome())
        val profile = loaded.profiles.single()
        assertEquals("Anthropic · claude-sonnet-4-8", profile.name)
        assertEquals("anthropic", profile.provider)
        assertEquals("", profile.baseUrl)
        assertEquals("claude-sonnet-4-8", profile.model)
        assertEquals("sk-ant-legacy-secret", profile.apiKey)
        assertFalse(profile.supportsImages)
        assertTrue(profile.supportsThinking)
        assertEquals("high", loaded.reasoningEffort)
        assertEquals(profile.id, loaded.activeId)
        assertEquals(profile, loaded.activeProfile)

        // New metadata is plain (no key) and the key lives under its profile secret.
        assertNotNull(plain.strings["profiles_state"])
        assertFalse(plain.strings["profiles_state"]!!.contains("sk-ant-legacy-secret"))
        assertEquals("sk-ant-legacy-secret", secrets.strings["api_key_p1"])

        // Legacy keys are cleared only after the new data was proven readable.
        assertFalse("provider" in plain.strings)
        assertFalse("base_url" in plain.strings)
        assertFalse("model" in plain.strings)
        assertFalse("reasoning_effort" in plain.strings)
        assertFalse("supports_images" in plain.booleans)
        assertFalse("supports_thinking" in plain.booleans)
        assertFalse("api_key" in secrets.strings)
        val profilesPut = plain.log.indexOf("put:profiles_state")
        val legacyRemove = plain.log.indexOfFirst { it.startsWith("remove:provider") }
        assertTrue(profilesPut >= 0)
        assertTrue(legacyRemove > profilesPut)

        // Idempotent: repeated reads (and a fresh repository) keep the same
        // profile id, fields and key without duplicating profiles.
        assertEquals(loaded, expectHealthy(repo.loadProfilesOutcome()))
        assertEquals(
            loaded,
            expectHealthy(AuthoringProfileRepository(plain, secrets).loadProfilesOutcome()),
        )
        assertEquals(1, loaded.profiles.size)
    }

    @Test
    fun `legacy migration still runs when profiles_state is blank and on a fresh install`() {
        val plain = legacyPlain()
        plain.strings["profiles_state"] = "   "
        val secrets = legacySecrets()
        val migrated = expectHealthy(AuthoringProfileRepository(plain, secrets).loadProfilesOutcome())
        assertEquals("sk-ant-legacy-secret", migrated.profiles.single().apiKey)
        assertFalse("api_key" in secrets.strings)

        // Fresh install: neither metadata nor legacy keys.
        val freshPlain = FakePrefs()
        val freshSecrets = FakePrefs()
        val fresh = expectHealthy(
            AuthoringProfileRepository(freshPlain, freshSecrets).loadProfilesOutcome(),
        )
        assertEquals(1, fresh.profiles.size)
        assertEquals("Profile 1", fresh.profiles.single().name)
        assertEquals("", fresh.profiles.single().apiKey)
        assertNotNull(freshPlain.strings["profiles_state"])
        assertEquals("", freshSecrets.strings["api_key_p1"])
    }

    @Test
    fun `broken secret read during migration refuses writes and clears legacy only on recovery`() {
        val plain = legacyPlain()
        val secrets = legacySecrets()
        secrets.failReads = true
        val repo = AuthoringProfileRepository(plain, secrets)

        expectUnavailable(repo.loadProfilesOutcome())
        // Nothing may be written or cleared while the key could not be read.
        val before = stateSnapshot(plain, secrets)
        val plainLog = plain.log.toList()
        val secretLog = secrets.log.toList()
        assertNull(plain.strings["profiles_state"])
        assertTrue("api_key" in secrets.strings)
        assertEquals("anthropic", plain.strings["provider"])

        // Refused writes touch neither store even when called while degraded.
        repo.save(LlmProviderConfig(provider = "openai", apiKey = "blank", model = "m"))
        repo.saveProfiles(sampleState())
        assertEquals(before, stateSnapshot(plain, secrets))
        assertEquals(plainLog, plain.log)
        assertEquals(secretLog, secrets.log)

        // Once the Keystore recovers, the real key migrates exactly.
        secrets.failReads = false
        val migrated = expectHealthy(repo.loadProfilesOutcome())
        assertEquals("sk-ant-legacy-secret", migrated.profiles.single().apiKey)
        assertEquals("sk-ant-legacy-secret", secrets.strings["api_key_p1"])
        assertFalse("api_key" in secrets.strings)
        assertFalse("provider" in plain.strings)
    }

    @Test
    fun `broken plain preferences read refuses writes and recovers cleanly`() {
        val plain = legacyPlain()
        plain.failReads = true
        val secrets = legacySecrets()
        val repo = AuthoringProfileRepository(plain, secrets)

        expectUnavailable(repo.loadProfilesOutcome())
        val before = stateSnapshot(plain, secrets)
        val plainLog = plain.log.toList()
        val secretLog = secrets.log.toList()
        repo.save(LlmProviderConfig(provider = "openai", apiKey = "x", model = "m"))
        repo.saveProfiles(sampleState())
        assertEquals(before, stateSnapshot(plain, secrets))
        assertEquals(plainLog, plain.log)
        assertEquals(secretLog, secrets.log)
        assertTrue("api_key" in secrets.strings)
        assertEquals("anthropic", plain.strings["provider"])

        plain.failReads = false
        val migrated = expectHealthy(repo.loadProfilesOutcome())
        assertEquals("Anthropic · claude-sonnet-4-8", migrated.profiles.single().name)
        assertEquals("sk-ant-legacy-secret", migrated.profiles.single().apiKey)
        assertFalse("api_key" in secrets.strings)
    }

    @Test
    fun `failed migration write stays degraded and keeps legacy keys for a later retry`() {
        val plain = legacyPlain()
        val secrets = legacySecrets()
        plain.dropWrites = true
        val repo = AuthoringProfileRepository(plain, secrets)

        expectUnavailable(repo.loadProfilesOutcome())
        assertTrue("api_key" in secrets.strings)
        assertEquals("anthropic", plain.strings["provider"])
        assertNull(plain.strings["profiles_state"])

        plain.dropWrites = false
        val second = expectHealthy(repo.loadProfilesOutcome())
        assertEquals("sk-ant-legacy-secret", second.profiles.single().apiKey)
        assertEquals(
            second,
            expectHealthy(AuthoringProfileRepository(plain, secrets).loadProfilesOutcome()),
        )
        assertFalse("api_key" in secrets.strings)
    }

    // -- Corrupt metadata / degraded reads (review should-fix 1 & 2) ----------

    @Test
    fun `corrupt metadata stays degraded and never overwrites or removes stored profiles or keys`() {
        val stored = storedRepo()
        val plain = stored.plain
        val secrets = stored.secrets
        val originalMetadata = plain.strings["profiles_state"]!!
        val originalKeys = secrets.strings.toMap()
        assertEquals("sk-work-secret-12345", originalKeys["api_key_p1"])
        val repo = AuthoringProfileRepository(plain, secrets)

        val corruptVariants = listOf(
            "{not valid json",
            "[]",
            "{}",
            """{"profiles":[]}""",
            """{"profiles":[{"id":"p1","name":"One"},{"id":"p1","name":"Duplicate"}],"active_id":"p1"}""",
            """{"profiles":[{"name":"Missing id","model":"m"}],"active_id":"x"}""",
        )
        for (corrupt in corruptVariants) {
            plain.strings["profiles_state"] = corrupt
            expectUnavailable(repo.loadProfilesOutcome())
            expectUnavailable(repo.loadProfilesOutcome())

            val before = stateSnapshot(plain, secrets)
            val plainLog = plain.log.toList()
            val secretLog = secrets.log.toList()
            repo.save(LlmProviderConfig(provider = "openai", apiKey = "sk-blank", model = "m"))
            repo.saveProfiles(sampleState())
            assertEquals("corrupt=$corrupt", before, stateSnapshot(plain, secrets))
            assertEquals("corrupt=$corrupt", plainLog, plain.log)
            assertEquals("corrupt=$corrupt", secretLog, secrets.log)
            assertEquals(corrupt, plain.strings["profiles_state"])
            assertEquals(originalKeys, secrets.strings)
            // Legacy migration did not run against corrupt metadata.
            assertFalse("provider" in plain.strings)
        }

        // Restoring healthy metadata clears the degraded state and normal saves work.
        plain.strings["profiles_state"] = originalMetadata
        assertEquals(sampleState(), expectHealthy(repo.loadProfilesOutcome()))
        val afterDelete = AuthoringProfiles.deleteActiveProfile(sampleState())
        repo.saveProfiles(afterDelete)
        assertEquals(afterDelete, expectHealthy(repo.loadProfilesOutcome()))
        assertTrue("api_key_p1" in secrets.strings)
        assertFalse("api_key_p2" in secrets.strings)
    }

    @Test
    fun `any profile secret read failure makes the store unavailable and refuses writes`() {
        val stored = storedRepo()
        val plain = stored.plain
        val secrets = stored.secrets
        secrets.failReadKeys += "api_key_p1"
        val repo = AuthoringProfileRepository(plain, secrets)

        expectUnavailable(repo.loadProfilesOutcome())
        val before = stateSnapshot(plain, secrets)
        val plainLog = plain.log.toList()
        val secretLog = secrets.log.toList()
        repo.save(LlmProviderConfig(provider = "openai", apiKey = "", model = "m"))
        repo.saveProfiles(sampleState())
        assertEquals(before, stateSnapshot(plain, secrets))
        assertEquals(plainLog, plain.log)
        assertEquals(secretLog, secrets.log)
        assertEquals("sk-work-secret-12345", secrets.strings["api_key_p1"])

        // Recovery clears the degraded state; normal saves persist and clean orphans.
        secrets.failReadKeys.clear()
        assertEquals(sampleState(), expectHealthy(repo.loadProfilesOutcome()))
        val afterDelete = AuthoringProfiles.deleteActiveProfile(sampleState())
        repo.saveProfiles(afterDelete)
        assertEquals(afterDelete, expectHealthy(repo.loadProfilesOutcome()))
        assertFalse("api_key_p2" in secrets.strings)
    }

    @Test
    fun `plain metadata read failure on a stored store refuses writes until a healthy load`() {
        val stored = storedRepo()
        val plain = stored.plain
        val secrets = stored.secrets
        plain.failReads = true
        val repo = AuthoringProfileRepository(plain, secrets)

        expectUnavailable(repo.loadProfilesOutcome())
        val before = stateSnapshot(plain, secrets)
        val plainLog = plain.log.toList()
        val secretLog = secrets.log.toList()
        repo.save(LlmProviderConfig(provider = "anthropic", apiKey = "", model = "claude"))
        repo.saveProfiles(sampleState())
        assertEquals(before, stateSnapshot(plain, secrets))
        assertEquals(plainLog, plain.log)
        assertEquals(secretLog, secrets.log)

        plain.failReads = false
        assertEquals(sampleState(), expectHealthy(repo.loadProfilesOutcome()))
    }

    @Test
    fun `saveProfiles is refused before any healthy hydrated load`() {
        val plain = FakePrefs()
        val secrets = FakePrefs()
        val repo = AuthoringProfileRepository(plain, secrets)

        repo.saveProfiles(sampleState())
        assertTrue(plain.strings.isEmpty())
        assertTrue(plain.booleans.isEmpty())
        assertTrue(secrets.strings.isEmpty())
        assertTrue(plain.log.isEmpty())
        assertTrue(secrets.log.isEmpty())
    }

    // -- Profile persistence --------------------------------------------------

    @Test
    fun `saveProfiles stores per-profile encrypted keys and hydrates them in order`() {
        val stored = storedRepo()
        val plain = stored.plain
        val secrets = stored.secrets
        val repo = AuthoringProfileRepository(plain, secrets)
        val state = sampleState()

        repo.saveProfiles(state)
        assertEquals("sk-work-secret-12345", secrets.strings["api_key_p1"])
        assertEquals("", secrets.strings["api_key_p2"])
        val metadata = plain.strings["profiles_state"]!!
        assertFalse(metadata.contains("sk-work-secret-12345"))
        assertFalse(metadata.contains("api_key"))
        assertFalse(plain.strings.values.any { it.contains("sk-work-secret-12345") })

        val loaded = expectHealthy(repo.loadProfilesOutcome())
        assertEquals(state, loaded)
        assertEquals("sk-work-secret-12345", loaded.profiles[0].apiKey)
        assertEquals("p2", loaded.activeId)
        assertEquals("high", loaded.reasoningEffort)

        // Deleting a profile removes its encrypted key after the new metadata lands.
        val afterDelete = AuthoringProfiles.deleteActiveProfile(loaded)
        repo.saveProfiles(afterDelete)
        assertTrue("api_key_p1" in secrets.strings)
        assertFalse("api_key_p2" in secrets.strings)
        assertEquals(afterDelete, expectHealthy(repo.loadProfilesOutcome()))
        assertEquals(listOf("p1"), repo.loadProfiles().profiles.map { it.id })
    }

    @Test
    fun `load and save behave as the active profile config with global reasoning effort`() {
        val plain = legacyPlain()
        val secrets = legacySecrets()
        val repo = AuthoringProfileRepository(plain, secrets)

        val migrated = expectHealthy(repo.loadProfilesOutcome())
        val legacy = repo.load()
        assertEquals("anthropic", legacy.provider)
        assertEquals("sk-ant-legacy-secret", legacy.apiKey)
        assertEquals("high", legacy.reasoningEffort)

        // Add a second profile, then save edits through the legacy save(config).
        val second = AuthoringProfiles.saveAsNewProfile(migrated, "Second")
        repo.saveProfiles(second)
        val updated = LlmProviderConfig(
            provider = "google",
            baseUrl = "https://proxy.example",
            apiKey = "g-new-secret",
            model = "gemini-3-pro-preview",
            supportsImages = false,
            supportsThinking = false,
            reasoningEffort = "max",
        )
        repo.save(updated)
        assertEquals(updated, repo.load())

        val reloaded = expectHealthy(
            AuthoringProfileRepository(plain, secrets).loadProfilesOutcome(),
        )
        assertEquals(2, reloaded.profiles.size)
        assertEquals("p2", reloaded.activeId)
        assertEquals("Second", reloaded.profiles[1].name)
        assertEquals("gemini-3-pro-preview", reloaded.profiles[1].model)
        assertEquals("g-new-secret", reloaded.profiles[1].apiKey)
        assertFalse(reloaded.profiles[1].supportsImages)
        assertFalse(reloaded.profiles[1].supportsThinking)
        assertEquals("max", reloaded.reasoningEffort)
        // The non-active profile is untouched.
        assertEquals("anthropic", reloaded.profiles[0].provider)
        assertEquals("claude-sonnet-4-8", reloaded.profiles[0].model)
        assertEquals("sk-ant-legacy-secret", reloaded.profiles[0].apiKey)

        // Switching active preserves the global effort and round-trips through load().
        val switched = AuthoringProfiles.selectProfile(reloaded, "p1")
        repo.saveProfiles(switched)
        val active = repo.load()
        assertEquals("anthropic", active.provider)
        assertEquals("claude-sonnet-4-8", active.model)
        assertEquals("sk-ant-legacy-secret", active.apiKey)
        assertEquals("max", active.reasoningEffort)
    }

    @Test
    fun `saveProfilesOutcome reports degraded corrupt and write failures then recovers`() {
        val plain = FakePrefs()
        val secrets = FakePrefs()
        val repo = AuthoringProfileRepository(plain, secrets)

        // Before any healthy load the store refuses writes with a failure outcome.
        assertTrue(
            repo.saveProfilesOutcome(sampleState()) is AuthoringProfilesSaveResult.Failed,
        )
        assertTrue(plain.strings.isEmpty())
        assertTrue(secrets.strings.isEmpty())

        expectHealthy(repo.loadProfilesOutcome())
        assertEquals(AuthoringProfilesSaveResult.Saved, repo.saveProfilesOutcome(sampleState()))

        // Post-load write failure reports Failed, degrades and leaves stored data untouched.
        val beforeMetadata = plain.strings["profiles_state"]
        val beforeKeys = secrets.strings.toMap()
        val plainLog = plain.log.toList()
        secrets.failWrites = true
        val failed = repo.saveProfilesOutcome(sampleState().copy(reasoningEffort = "low"))
        assertTrue(failed is AuthoringProfilesSaveResult.Failed)
        assertEquals(beforeMetadata, plain.strings["profiles_state"])
        assertEquals(beforeKeys, secrets.strings)
        assertEquals(plainLog, plain.log)
        secrets.failWrites = false
        // Still degraded until a healthy read; refusal adds no writes at all.
        val secretLogAfterFailure = secrets.log.toList()
        assertTrue(
            repo.saveProfilesOutcome(sampleState().copy(reasoningEffort = "low"))
                is AuthoringProfilesSaveResult.Failed,
        )
        assertEquals(secretLogAfterFailure, secrets.log)
        assertEquals(plainLog, plain.log)

        // Recovery via a healthy load makes subsequent saves work.
        assertEquals(sampleState(), expectHealthy(repo.loadProfilesOutcome()))
        val updated = sampleState().copy(reasoningEffort = "low")
        assertEquals(AuthoringProfilesSaveResult.Saved, repo.saveProfilesOutcome(updated))
        assertEquals(updated, expectHealthy(repo.loadProfilesOutcome()))

        // Corrupt current metadata between load and save is refused without overwriting it.
        plain.strings["profiles_state"] = "{corrupt"
        val metadataLog = plain.log.toList()
        val secretSnapshot = secrets.strings.toMap()
        val corruptResult = repo.saveProfilesOutcome(sampleState())
        assertTrue(corruptResult is AuthoringProfilesSaveResult.Failed)
        assertEquals("{corrupt", plain.strings["profiles_state"])
        assertEquals(secretSnapshot, secrets.strings)
        assertEquals(metadataLog, plain.log)
    }

    @Test
    fun `existing stores without profile methods keep working through the default API`() {
        var stored = LlmProviderConfig(
            provider = "openai",
            apiKey = "sk-legacy-key",
            model = "gpt-5-mini",
            reasoningEffort = "low",
        )
        val fake = object : AuthoringConfigStore {
            override fun load(): LlmProviderConfig = stored
            override fun save(config: LlmProviderConfig) {
                stored = config
            }
        }
        val outcome = fake.loadProfilesOutcome()
        val migrated = expectHealthy(outcome)
        assertEquals(1, migrated.profiles.size)
        assertEquals("OpenAI · gpt-5-mini", migrated.profiles.single().name)
        assertEquals("sk-legacy-key", migrated.profiles.single().apiKey)
        assertEquals("low", migrated.reasoningEffort)

        val updated = migrated.activeConfig!!.copy(model = "gpt-5", reasoningEffort = "high")
        fake.saveProfiles(AuthoringProfiles.updateActiveConfig(migrated, updated))
        assertEquals(updated, stored)
        assertEquals(updated, fake.load())
    }
}
