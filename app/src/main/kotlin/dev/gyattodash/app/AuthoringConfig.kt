package dev.gyattodash.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.gyattodash.decoder.LlmProviderConfig
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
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

    /**
     * Healthy-vs-degraded profile load (issue #170 review). Legacy/default
     * stores are always healthy; stores backed by Keystore/prefs override this
     * to report unreadable storage so callers never render or save over blanks.
     */
    fun loadProfilesOutcome(): AuthoringProfilesLoad =
        AuthoringProfilesLoad.Healthy(loadProfiles())
}

/** The provider selected on a fresh install, matching the provider layer's default. */
const val DEFAULT_AUTHORING_PROVIDER = "openai"

/**
 * The AI authoring page's profile mutations (issue #170), threaded beside the
 * live [AuthoringProfilesState] so Settings hosts and #171's AI screen share
 * one reusable binding. [reload] retries an unavailable read after storage
 * recovers, and every edit action is a no-op while the store is unavailable.
 */
class AuthoringProfileActions(
    val select: (String) -> Unit = {},
    val saveAsNew: (String) -> Unit = {},
    val rename: (String, String) -> Unit = { _, _ -> },
    val deleteActive: () -> Unit = {},
    val reload: () -> Unit = {},
)

/**
 * The loaded authoring state plus edit/profile callbacks; fields are null until
 * loaded or while [unavailable] is true.
 */
internal class AuthoringConfigBinding(
    val config: LlmProviderConfig?,
    val profiles: AuthoringProfilesState?,
    /** True when stored AI settings could not be read; edits/saves are refused. */
    val unavailable: Boolean,
    val update: (LlmProviderConfig) -> Unit,
    val profileActions: AuthoringProfileActions,
)

/**
 * Serializes every AI config read and write across hosts (the shell AI screen,
 * Settings and standalone `AuthoringActivity`) on one FIFO worker: a profile
 * switch persisted in a standalone window lands before the shell's resume
 * refresh reads storage, and a save is never cancelled when a composition
 * leaves (issue #171).
 */
internal object AuthoringConfigPersistence {
    private val dispatcher = Executors
        .newSingleThreadExecutor { runnable ->
            Thread(runnable, "authoring-config").apply { isDaemon = true }
        }
        .asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    fun submit(block: () -> Unit) {
        scope.launch { runCatching(block) }
    }

    suspend fun <T> onWorker(block: () -> T): T = withContext(dispatcher) { block() }
}

/**
 * Pure load/edit ordering guard (issue #171): only the newest load may publish,
 * and a load that started before a local edit must not overwrite that newer
 * in-memory state (the edit's queued save wins instead).
 */
internal class AuthoringConfigLoadGate {
    private var loads: Long = 0L
    private var edits: Long = 0L

    fun recordEdit() {
        edits += 1
    }

    fun beginLoad(): Pair<Long, Long> {
        loads += 1
        return loads to edits
    }

    fun invalidateLoads() {
        loads += 1
    }

    fun shouldPublish(loadToken: Long, editsAtRequest: Long): Boolean =
        loadToken == loads && editsAtRequest == edits
}

private suspend fun readAuthoringProfilesOutcome(store: AuthoringConfigStore): AuthoringProfilesLoad =
    try {
        AuthoringConfigPersistence.onWorker { store.loadProfilesOutcome() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A broken Keystore/preferences file must not leave Settings dead
        // or editable: report unreadable storage without writing anything.
        AuthoringProfilesLoad.Unavailable("Stored AI settings could not be read.")
    }

/**
 * Loads the Keystore-backed authoring profile state off the main thread (issue
 * #107, profiles #170). [AuthoringConfigBinding.config] and
 * [AuthoringConfigBinding.profiles] are null until that first read completes
 * so Settings never renders or saves blanks over stored data; once loaded
 * healthy, edits and profile mutations are applied in order on the shared
 * config worker. An unreadable/corrupt store keeps both null and sets
 * [AuthoringConfigBinding.unavailable] so the UI shows an error state and
 * ignores edits until a healthy reload.
 *
 * Returning to a host (e.g. the shell after a standalone [AuthoringActivity]
 * profile switch) silently re-reads storage behind any pending saves, and a
 * stale read can never overwrite a newer local edit (issue #171).
 */
@Composable
internal fun rememberAuthoringConfig(store: AuthoringConfigStore): AuthoringConfigBinding {
    var profiles by remember(store) { mutableStateOf<AuthoringProfilesState?>(null) }
    var unavailable by remember(store) { mutableStateOf(false) }
    var reloadToken by remember(store) { mutableStateOf(0) }
    var refreshToken by remember(store) { mutableStateOf(0) }
    val gate = remember(store) { AuthoringConfigLoadGate() }

    fun publish(outcome: AuthoringProfilesLoad) {
        when (outcome) {
            is AuthoringProfilesLoad.Healthy -> {
                profiles = outcome.state
                unavailable = false
            }
            is AuthoringProfilesLoad.Unavailable -> {
                profiles = null
                unavailable = true
            }
        }
    }

    LaunchedEffect(store, reloadToken) {
        val (token, editsAtRequest) = gate.beginLoad()
        val outcome = readAuthoringProfilesOutcome(store)
        if (gate.shouldPublish(token, editsAtRequest)) publish(outcome)
    }
    LaunchedEffect(store, refreshToken) {
        if (refreshToken == 0) return@LaunchedEffect
        val (token, editsAtRequest) = gate.beginLoad()
        val outcome = readAuthoringProfilesOutcome(store)
        if (gate.shouldPublish(token, editsAtRequest)) publish(outcome)
    }

    val refresh: () -> Unit = { refreshToken += 1 }
    LifecycleResumeEffect(store) {
        refresh()
        onPauseOrDispose { }
    }

    fun apply(next: AuthoringProfilesState) {
        if (profiles != null && !unavailable) {
            profiles = next
            gate.recordEdit()
            AuthoringConfigPersistence.submit { store.saveProfiles(next) }
        }
    }
    val update: (LlmProviderConfig) -> Unit = { next ->
        profiles?.takeIf { !unavailable }?.let { current ->
            apply(AuthoringProfiles.updateActiveConfig(current, next))
        }
    }
    val reload: () -> Unit = {
        // Show the loading state while the retry read runs; the effect below
        // resolves to Healthy or back to Unavailable. Invalidate in-flight
        // reads now so a late refresh cannot flash stale profiles first.
        gate.invalidateLoads()
        profiles = null
        unavailable = false
        reloadToken += 1
    }
    val actions = AuthoringProfileActions(
        select = { id ->
            profiles?.takeIf { !unavailable }?.let { current ->
                apply(AuthoringProfiles.selectProfile(current, id))
            }
        },
        saveAsNew = { name ->
            profiles?.takeIf { !unavailable }?.let { current ->
                apply(AuthoringProfiles.saveAsNewProfile(current, name))
            }
        },
        rename = { id, name ->
            profiles?.takeIf { !unavailable }?.let { current ->
                apply(AuthoringProfiles.renameProfile(current, id, name))
            }
        },
        deleteActive = {
            profiles?.takeIf { !unavailable }?.let { current ->
                apply(AuthoringProfiles.deleteActiveProfile(current))
            }
        },
        reload = reload,
    )
    val current = profiles
    return AuthoringConfigBinding(
        config = current?.activeConfig,
        profiles = current,
        unavailable = unavailable,
        update = update,
        profileActions = actions,
    )
}
