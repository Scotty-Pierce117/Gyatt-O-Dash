package dev.gyattodash.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.gyattodash.decoder.LlmProviderConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext

/**
 * The settings store seam for **in-app authoring** (issue #69 re-scope): the
 * configured provider, base URL, model and API key, plus the #170 **AI
 * profiles** state. The real implementation keeps keys in
 * `EncryptedSharedPreferences` (Android Keystore); app unit tests substitute a
 * fake store with no Android dependency.
 */
interface AuthoringConfigStore {
    fun load(): LlmProviderConfig

    fun save(config: LlmProviderConfig)

    /**
     * Ordered AI profiles, active profile id and global reasoning effort
     * (issue #170). Defaults derive a single migrated profile from the legacy
     * config so existing fakes and callers keep working unchanged.
     */
    fun loadProfiles(): AuthoringProfilesState = AuthoringProfiles.migrate(load())

    /** Persists the profile state; the default stores the active combined config. */
    fun saveProfiles(state: AuthoringProfilesState) {
        AuthoringProfiles.activeConfig(state)?.let { save(it) }
    }
}

/** The provider selected on a fresh install, matching the provider layer's default. */
const val DEFAULT_AUTHORING_PROVIDER = "openai"

/**
 * The AI authoring page's profile mutations (issue #170), threaded beside the
 * live [AuthoringProfilesState] so Settings hosts and #171's AI screen share
 * one reusable binding.
 */
class AuthoringProfileActions(
    val select: (String) -> Unit = {},
    val saveAsNew: (String) -> Unit = {},
    val rename: (String, String) -> Unit = { _, _ -> },
    val deleteActive: () -> Unit = {},
)

/** The loaded authoring state plus edit/profile callbacks; fields are null until loaded. */
internal class AuthoringConfigBinding(
    val config: LlmProviderConfig?,
    val profiles: AuthoringProfilesState?,
    val update: (LlmProviderConfig) -> Unit,
    val profileActions: AuthoringProfileActions,
)

/**
 * Loads the Keystore-backed authoring profile state off the main thread (issue
 * #107, profiles #170). [AuthoringConfigBinding.config] and
 * [AuthoringConfigBinding.profiles] are null until that first read completes
 * so Settings never renders or saves blanks over stored data; once loaded,
 * edits and profile mutations are applied in order on Dispatchers.IO.
 */
@Composable
internal fun rememberAuthoringConfig(store: AuthoringConfigStore): AuthoringConfigBinding {
    var profiles by remember(store) { mutableStateOf<AuthoringProfilesState?>(null) }
    val saves = remember(store) { Channel<AuthoringProfilesState>(Channel.UNLIMITED) }
    LaunchedEffect(store) {
        val loaded = try {
            withContext(Dispatchers.IO) { store.loadProfiles() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A broken Keystore/preferences file must not leave Settings dead;
            // fall back to the editable fresh-install profile state.
            AuthoringProfiles.migrate(LlmProviderConfig(provider = ""))
        }
        // Edits are disabled until this completes, so there is no concurrent
        // user change for the initial read to overwrite.
        profiles = loaded
    }
    LaunchedEffect(store) {
        withContext(Dispatchers.IO) {
            for (next in saves) {
                runCatching { store.saveProfiles(next) }
            }
        }
    }
    DisposableEffect(store) {
        onDispose { saves.close() }
    }
    fun apply(next: AuthoringProfilesState) {
        if (profiles != null) {
            profiles = next
            saves.trySend(next)
        }
    }
    val update: (LlmProviderConfig) -> Unit = { next ->
        profiles?.let { current ->
            apply(AuthoringProfiles.updateActiveConfig(current, next))
        }
    }
    val actions = AuthoringProfileActions(
        select = { id ->
            profiles?.let { current -> apply(AuthoringProfiles.selectProfile(current, id)) }
        },
        saveAsNew = { name ->
            profiles?.let { current -> apply(AuthoringProfiles.saveAsNewProfile(current, name)) }
        },
        rename = { id, name ->
            profiles?.let { current -> apply(AuthoringProfiles.renameProfile(current, id, name)) }
        },
        deleteActive = {
            profiles?.let { current -> apply(AuthoringProfiles.deleteActiveProfile(current)) }
        },
    )
    val current = profiles
    return AuthoringConfigBinding(
        config = current?.activeConfig,
        profiles = current,
        update = update,
        profileActions = actions,
    )
}
