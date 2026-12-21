package dev.gyattodash.app

import dev.gyattodash.decoder.LlmProviderConfig

/**
 * One saved **AI profile** (issue #170): an editable, case-insensitively unique
 * name plus one **authoring provider** setup. Reasoning effort is deliberately
 * not part of a profile — it is the app-wide chat choice and lives on
 * [AuthoringProfilesState].
 */
data class AiProfile(
    val id: String,
    val name: String,
    val provider: String = "",
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val supportsImages: Boolean = true,
    val supportsThinking: Boolean = true,
) {
    /** The combined in-memory config [dev.gyattodash.decoder.LlmProviders] consumes. */
    fun toConfig(reasoningEffort: String = ""): LlmProviderConfig = LlmProviderConfig(
        provider = provider,
        baseUrl = baseUrl,
        apiKey = apiKey,
        model = model,
        supportsImages = supportsImages,
        supportsThinking = supportsThinking,
        reasoningEffort = reasoningEffort,
    )
}

/** Ordered saved profiles, the active profile id and the global reasoning effort. */
data class AuthoringProfilesState(
    val profiles: List<AiProfile> = emptyList(),
    val activeId: String = "",
    val reasoningEffort: String = "",
) {
    val activeProfile: AiProfile?
        get() = profiles.firstOrNull { it.id == activeId } ?: profiles.firstOrNull()

    /** Active profile fields plus the global reasoning effort. */
    val activeConfig: LlmProviderConfig?
        get() = activeProfile?.toConfig(reasoningEffort)
}

/**
 * Outcome of loading the persisted AI profiles (issue #170 review): a
 * [Healthy] state is fully hydrated from an intact store, while [Unavailable]
 * marks a degraded/unreadable store whose writes must be refused so transient
 * failures can never overwrite the stored profiles or keys.
 */
sealed interface AuthoringProfilesLoad {
    data class Healthy(val state: AuthoringProfilesState) : AuthoringProfilesLoad

    data class Unavailable(val reason: String) : AuthoringProfilesLoad
}

/**
 * Pure AI profile naming, validation and state operations (issue #170). Kept
 * out of Compose and Android types so every rule tests on the plain JVM.
 */
object AuthoringProfiles {
    const val MAX_NAME_LENGTH = 64
    private const val NAME_SEPARATOR = " · "

    /** Auto-suggested name: `Provider · model`, else the next unused `Profile N`. */
    fun suggestName(
        provider: String,
        model: String,
        existingNames: Collection<String>,
    ): String {
        val cleanModel = model.trim()
        val base = if (cleanModel.isNotEmpty()) {
            AuthoringSettingsLogic.providerLabel(provider) + NAME_SEPARATOR + cleanModel
        } else {
            nextProfileName(existingNames)
        }
        val capped = capName(base)
        if (!isTaken(capped, existingNames)) return capped
        var suffixIndex = 2
        while (true) {
            val suffix = " $suffixIndex"
            val room = MAX_NAME_LENGTH - suffix.length
            val prefix = capped.take(room).trimEnd()
            val candidate = prefix + suffix
            if (!isTaken(candidate, existingNames)) return candidate
            suffixIndex += 1
        }
    }

    fun suggestName(config: LlmProviderConfig, existingNames: Collection<String>): String =
        suggestName(config.provider, config.model, existingNames)

    /**
     * Inline name validation: trimmed non-blank, at most [MAX_NAME_LENGTH]
     * characters, and case-insensitively unique excluding [excludeId] (the
     * profile being renamed). Returns an error message or null when valid.
     */
    fun validateName(
        raw: String,
        profiles: List<AiProfile>,
        excludeId: String? = null,
    ): String? {
        val clean = raw.trim()
        if (clean.isEmpty()) return "Enter a profile name."
        if (clean.length > MAX_NAME_LENGTH) {
            return "Profile names can have at most $MAX_NAME_LENGTH characters."
        }
        val duplicate = profiles.any {
            it.id != excludeId && it.name.trim().equals(clean, ignoreCase = true)
        }
        if (duplicate) return "A profile named \"$clean\" already exists."
        return null
    }

    /** Migrates the legacy single config into the first active profile. */
    fun migrate(config: LlmProviderConfig, id: String = "p1"): AuthoringProfilesState {
        val profile = AiProfile(
            id = id,
            name = suggestName(config.provider, config.model, emptyList()),
            provider = config.provider,
            baseUrl = config.baseUrl,
            apiKey = config.apiKey,
            model = config.model,
            supportsImages = config.supportsImages,
            supportsThinking = config.supportsThinking,
        )
        return AuthoringProfilesState(
            profiles = listOf(profile),
            activeId = id,
            reasoningEffort = config.reasoningEffort,
        )
    }

    /** Updates the active profile's provider fields and the global reasoning effort. */
    fun updateActiveConfig(
        state: AuthoringProfilesState,
        config: LlmProviderConfig,
    ): AuthoringProfilesState {
        if (state.profiles.isEmpty()) return migrate(config)
        val index = state.profiles.indexOfFirst { it.id == state.activeId }
            .takeIf { it >= 0 } ?: 0
        val updated = state.profiles.mapIndexed { i, profile ->
            if (i != index) {
                profile
            } else {
                profile.copy(
                    provider = config.provider,
                    baseUrl = config.baseUrl,
                    apiKey = config.apiKey,
                    model = config.model,
                    supportsImages = config.supportsImages,
                    supportsThinking = config.supportsThinking,
                )
            }
        }
        return state.copy(
            profiles = updated,
            activeId = state.profiles[index].id,
            reasoningEffort = config.reasoningEffort,
        )
    }

    /**
     * Copies the active profile (including its API key and capability toggles)
     * into a new profile with a stable new id and switches active to it. The
     * new profile's name follows the same trimmed/non-blank/<=64/case-insensitive
     * unique validation as [renameProfile]; an invalid name refuses the copy.
     */
    fun saveAsNewProfile(state: AuthoringProfilesState, name: String): AuthoringProfilesState {
        val active = state.activeProfile ?: return state
        if (validateName(name, state.profiles) != null) return state
        val newId = nextProfileId(state.profiles)
        val copy = active.copy(id = newId, name = name.trim())
        return state.copy(profiles = state.profiles + copy, activeId = newId)
    }

    /** Switches the active profile immediately, preserving global reasoning effort. */
    fun selectProfile(state: AuthoringProfilesState, id: String): AuthoringProfilesState {
        if (state.profiles.none { it.id == id }) return state
        return state.copy(activeId = id)
    }

    /** Renames a profile when the trimmed name is valid; invalid names are refused. */
    fun renameProfile(
        state: AuthoringProfilesState,
        id: String,
        name: String,
    ): AuthoringProfilesState {
        if (state.profiles.none { it.id == id }) return state
        if (validateName(name, state.profiles, excludeId = id) != null) return state
        val clean = name.trim()
        return state.copy(
            profiles = state.profiles.map { if (it.id == id) it.copy(name = clean) else it },
        )
    }

    /**
     * Deletes the active profile and selects the next remaining profile in
     * creation order (same index, else the previous/one before it). The last
     * profile cannot be deleted.
     */
    fun deleteActiveProfile(state: AuthoringProfilesState): AuthoringProfilesState {
        if (state.profiles.size <= 1) return state
        val index = state.profiles.indexOfFirst { it.id == state.activeId }
            .takeIf { it >= 0 } ?: 0
        val remaining = state.profiles.filterIndexed { i, _ -> i != index }
        val nextIndex = index.coerceAtMost(remaining.lastIndex)
        return state.copy(profiles = remaining, activeId = remaining[nextIndex].id)
    }

    fun activeConfig(state: AuthoringProfilesState): LlmProviderConfig? = state.activeConfig

    private fun nextProfileName(existingNames: Collection<String>): String {
        var n = 1
        while (isTaken("Profile $n", existingNames)) n += 1
        return "Profile $n"
    }

    private fun nextProfileId(profiles: List<AiProfile>): String {
        val taken = profiles.mapTo(HashSet()) { it.id }
        var n = 1
        while ("p$n" in taken) n += 1
        return "p$n"
    }

    private fun capName(name: String): String = name.trim().take(MAX_NAME_LENGTH).trimEnd()

    private fun isTaken(candidate: String, existingNames: Collection<String>): Boolean {
        val clean = candidate.trim()
        return existingNames.any { it.trim().equals(clean, ignoreCase = true) }
    }
}

/**
 * Readiness check shared by the authoring chat, the connection test and the
 * #171 AI setup prompt: a profile is usable when it satisfies the same rules
 * AI chat already enforces. Capability toggles do not affect readiness.
 */
object AuthoringReadiness {
    private val SUPPORTED = setOf("openai", "anthropic", "google", "compatible")

    fun hostedProvider(provider: String): Boolean =
        AuthoringSettingsLogic.normalizeProvider(provider) in setOf("openai", "anthropic", "google")

    /** Returns a clear reason when [config] is not usable, else null. */
    fun error(config: LlmProviderConfig): String? {
        val normalized = AuthoringSettingsLogic.normalizeProvider(config.provider)
        if (normalized !in SUPPORTED) {
            return "Unknown provider \"${config.provider.trim()}\" " +
                "(expected: openai, anthropic, google, compatible)."
        }
        if (config.model.trim().isEmpty()) return "A model name is required."
        if (normalized == "compatible" && config.baseUrl.isBlank()) {
            return "An OpenAI-compatible provider needs a base URL."
        }
        if (hostedProvider(normalized) && config.apiKey.isBlank()) {
            return "An API key is required for ${AuthoringSettingsLogic.providerLabel(normalized)}."
        }
        return null
    }

    fun profileError(profile: AiProfile): String? = error(profile.toConfig(""))

    fun isUsable(profile: AiProfile): Boolean = profileError(profile) == null

    /** First usable profile in creation order, for #171's automatic switch. */
    fun firstUsableProfile(state: AuthoringProfilesState): AiProfile? =
        state.profiles.firstOrNull { isUsable(it) }
}

/**
 * What a gated AI entry point (the Dashboards home AI icon and standalone
 * [AuthoringActivity] launches) should do once the saved profiles are loaded
 * (issue #171).
 */
sealed interface AuthoringEntryDecision {
    /** Active profile is usable: open authoring normally. */
    data object Open : AuthoringEntryDecision

    /** Active profile is unusable but another is usable: switch to it, persist, then open. */
    data class SelectFirstUsable(val profileId: String) : AuthoringEntryDecision

    /** No saved profile is usable: show the **AI setup prompt** and write nothing. */
    data object ShowSetupPrompt : AuthoringEntryDecision

    companion object {
        /** Decision over loaded saved profiles + active id. */
        fun forState(state: AuthoringProfilesState): AuthoringEntryDecision {
            val active = state.activeProfile ?: return ShowSetupPrompt
            if (AuthoringReadiness.isUsable(active)) return Open
            val usable = AuthoringReadiness.firstUsableProfile(state) ?: return ShowSetupPrompt
            return SelectFirstUsable(usable.id)
        }

        /**
         * Decision once the off-main profile read settles; null while it is
         * still loading so callers defer the tap instead of showing a false
         * prompt. Unavailable storage can offer no usable profile, so it opens
         * the setup prompt (whose Settings page surfaces the retry).
         */
        fun whenLoaded(
            profiles: AuthoringProfilesState?,
            unavailable: Boolean,
        ): AuthoringEntryDecision? = when {
            profiles != null -> forState(profiles)
            unavailable -> ShowSetupPrompt
            else -> null
        }
    }
}
