package dev.gyattodash.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.gyattodash.decoder.LlmProviderConfig
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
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

    /**
     * Outcome-returning profile save (issue #171): production stores report
     * degraded storage, corrupt current metadata and write failures instead of
     * silently swallowing them. Defaults preserve older fakes by delegating to
     * [saveProfiles] and treating a throw as a failure.
     */
    fun saveProfilesOutcome(state: AuthoringProfilesState): AuthoringProfilesSaveResult =
        try {
            saveProfiles(state)
            AuthoringProfilesSaveResult.Saved
        } catch (e: Exception) {
            AuthoringProfilesSaveResult.Failed(
                e.message ?: "Stored AI settings could not be saved.",
            )
        }
}

/** Outcome of persisting [AuthoringProfilesState] (issue #171). */
sealed interface AuthoringProfilesSaveResult {
    data object Saved : AuthoringProfilesSaveResult

    data class Failed(val reason: String) : AuthoringProfilesSaveResult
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

/** The state published to a config host: loaded profiles or unavailable storage. */
internal data class AuthoringConfigSnapshot(
    val profiles: AuthoringProfilesState? = null,
    val unavailable: Boolean = false,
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
 * One profile/config mutation (issue #171). Worker-side mutations apply to the
 * **latest stored** state, never to a possibly stale in-memory snapshot, so a
 * standalone profile switch cannot be overwritten by a shell edit queued from
 * pre-refresh state.
 */
internal sealed interface AuthoringConfigMutation {
    data class Select(val profileId: String) : AuthoringConfigMutation

    data class SaveAsNew(val name: String) : AuthoringConfigMutation

    data class Rename(val profileId: String, val name: String) : AuthoringConfigMutation

    data object DeleteActive : AuthoringConfigMutation

    /**
     * A live Settings/chat edit. [base] is the state the UI built [config]
     * from; when storage changed meanwhile (e.g. a standalone switch), only the
     * fields that differ from [base] are rebased onto the latest state.
     */
    data class UpdateConfig(
        val base: AuthoringProfilesState?,
        val config: LlmProviderConfig,
    ) : AuthoringConfigMutation
}

internal object AuthoringConfigMutations {
    fun apply(
        state: AuthoringProfilesState,
        mutation: AuthoringConfigMutation,
    ): AuthoringProfilesState = when (mutation) {
        is AuthoringConfigMutation.Select ->
            AuthoringProfiles.selectProfile(state, mutation.profileId)
        is AuthoringConfigMutation.SaveAsNew ->
            AuthoringProfiles.saveAsNewProfile(state, mutation.name)
        is AuthoringConfigMutation.Rename ->
            AuthoringProfiles.renameProfile(state, mutation.profileId, mutation.name)
        AuthoringConfigMutation.DeleteActive ->
            AuthoringProfiles.deleteActiveProfile(state)
        is AuthoringConfigMutation.UpdateConfig ->
            applyUpdate(state, mutation.base, mutation.config)
    }

    private fun applyUpdate(
        state: AuthoringProfilesState,
        base: AuthoringProfilesState?,
        config: LlmProviderConfig,
    ): AuthoringProfilesState {
        if (base == null || base == state) {
            return AuthoringProfiles.updateActiveConfig(state, config)
        }
        val baseConfig = base.activeConfig
            ?: return AuthoringProfiles.updateActiveConfig(state, config)
        val active = state.activeProfile ?: return state
        val updated = active.copy(
            provider = config.provider.takeIf { it != baseConfig.provider } ?: active.provider,
            baseUrl = config.baseUrl.takeIf { it != baseConfig.baseUrl } ?: active.baseUrl,
            apiKey = config.apiKey.takeIf { it != baseConfig.apiKey } ?: active.apiKey,
            model = config.model.takeIf { it != baseConfig.model } ?: active.model,
            supportsImages = config.supportsImages.takeIf { it != baseConfig.supportsImages }
                ?: active.supportsImages,
            supportsThinking = config.supportsThinking.takeIf { it != baseConfig.supportsThinking }
                ?: active.supportsThinking,
        )
        val reasoningEffort = config.reasoningEffort
            .takeIf { it != baseConfig.reasoningEffort }
            ?: state.reasoningEffort
        return state.copy(
            profiles = state.profiles.map { if (it.id == active.id) updated else it },
            activeId = active.id,
            reasoningEffort = reasoningEffort,
        )
    }
}

/**
 * Pure UI-independent coordinator for AI config persistence (issue #171).
 * Every load and mutation runs on the shared FIFO worker ([executor]) and is
 * published through [post] so UI state is only mutated on its owner thread.
 *
 * Mutations are applied optimistically to [snapshot] for live typing, then
 * serialized behind any pending resume refresh: each mutation reloads the
 * latest stored state, applies itself there, saves and publishes the
 * reconciled result. A refresh result superseded by a later mutation is not
 * published (the mutation result carries the reconciled state), and an
 * already-active profile selection is a true no-op (no edit, no save).
 */
internal class AuthoringConfigCoordinator(
    private val store: AuthoringConfigStore,
    private val executor: (() -> Unit) -> Unit = { task -> AuthoringConfigPersistence.submit(task) },
    private val post: (() -> Unit) -> Unit = { it() },
    private val onSnapshot: (AuthoringConfigSnapshot) -> Unit = {},
) {
    private var current = AuthoringConfigSnapshot()
    val snapshot: AuthoringConfigSnapshot get() = current

    private var started = false
    private var initialLoadFinished = false
    private var reloadPending = false
    private var nextRequestId = 0L
    private var latestLoadId = 0L
    private var latestMutationId = 0L
    private var reloadFloorId = 0L
    // Set on the worker when a save fails so later queued mutations never
    // apply a delta built on an unsaved optimistic base; cleared by a healthy
    // load (reload/retry). Guarded by the single-worker FIFO executor.
    private val writeBlocked = java.util.concurrent.atomic.AtomicBoolean(false)

    private enum class LoadKind { Initial, Refresh, Reload }

    private fun publish(next: AuthoringConfigSnapshot) {
        if (next == current) return
        current = next
        onSnapshot(next)
    }

    private fun optimistic(next: AuthoringProfilesState, mutation: AuthoringConfigMutation) {
        publish(current.copy(profiles = next, unavailable = false))
        submitMutation(mutation)
    }

    private fun editableProfiles(): AuthoringProfilesState? =
        current.takeIf { !it.unavailable }?.profiles

    /** Initial off-main read; starts at most once per binding. */
    fun start() {
        if (started) return
        started = true
        submitLoad(LoadKind.Initial)
    }

    /**
     * Silent resume refresh: skipped while the initial read is still pending
     * (no duplicate cold-start read) or an explicit reload is loading.
     */
    fun refreshOnResume() {
        if (!initialLoadFinished || reloadPending) return
        submitLoad(LoadKind.Refresh)
    }

    /** Explicit Retry from the unavailable error card. */
    fun reload() {
        started = true
        reloadPending = true
        val nextId = nextRequestId + 1
        reloadFloorId = nextId
        publish(AuthoringConfigSnapshot(profiles = null, unavailable = false))
        submitLoad(LoadKind.Reload)
    }

    fun update(nextConfig: LlmProviderConfig) {
        val base = editableProfiles() ?: return
        val next = AuthoringProfiles.updateActiveConfig(base, nextConfig)
        if (next == base) return
        optimistic(next, AuthoringConfigMutation.UpdateConfig(base = base, config = nextConfig))
    }

    fun select(profileId: String) {
        val base = editableProfiles() ?: return
        if (profileId == base.activeProfile?.id) return
        val next = AuthoringProfiles.selectProfile(base, profileId)
        if (next == base) return
        optimistic(next, AuthoringConfigMutation.Select(profileId))
    }

    fun saveAsNew(name: String) {
        val base = editableProfiles() ?: return
        val next = AuthoringProfiles.saveAsNewProfile(base, name)
        if (next == base) return
        optimistic(next, AuthoringConfigMutation.SaveAsNew(name))
    }

    fun rename(profileId: String, name: String) {
        val base = editableProfiles() ?: return
        val next = AuthoringProfiles.renameProfile(base, profileId, name)
        if (next == base) return
        optimistic(next, AuthoringConfigMutation.Rename(profileId, name))
    }

    fun deleteActive() {
        val base = editableProfiles() ?: return
        val next = AuthoringProfiles.deleteActiveProfile(base)
        if (next == base) return
        optimistic(next, AuthoringConfigMutation.DeleteActive)
    }

    private fun submitLoad(kind: LoadKind) {
        val id = ++nextRequestId
        latestLoadId = id
        executor {
            val outcome = loadOutcome()
            if (outcome is AuthoringProfilesLoad.Healthy) writeBlocked.set(false)
            post { handleLoadResult(id, kind, outcome) }
        }
    }

    private fun submitMutation(mutation: AuthoringConfigMutation) {
        val id = ++nextRequestId
        latestMutationId = id
        executor {
            val outcome = mutateOutcome(mutation)
            post { handleMutationResult(id, outcome) }
        }
    }

    private fun handleLoadResult(id: Long, kind: LoadKind, outcome: AuthoringProfilesLoad) {
        if (kind == LoadKind.Reload) {
            if (id != reloadFloorId) return
            reloadPending = false
        } else {
            if (id < reloadFloorId) return
            // A mutation submitted after this load will reconcile the latest
            // stored state itself; publishing this older read would flash
            // stale data (or drop an optimistic edit) before it lands.
            if (id < latestMutationId) return
        }
        // Overlapping loads may deliver out of order; only the newest read wins.
        if (id < latestLoadId) return
        initialLoadFinished = true
        publish(outcome.toSnapshot())
    }

    private fun handleMutationResult(id: Long, outcome: AuthoringProfilesLoad) {
        if (id < reloadFloorId) return
        if (outcome is AuthoringProfilesLoad.Unavailable) {
            // Surface any failed queued save, including one superseded by a
            // newer optimistic edit, so a lost field cannot vanish silently.
            publish(outcome.toSnapshot())
            return
        }
        // A healthy save only wins when it is the newest mutation; an older
        // result cannot overwrite the newer optimistic state.
        if (id != latestMutationId) return
        publish(outcome.toSnapshot())
    }

    private fun loadOutcome(): AuthoringProfilesLoad = try {
        store.loadProfilesOutcome()
    } catch (e: Exception) {
        // A broken Keystore/preferences file must not leave Settings dead
        // or editable: report unreadable storage without writing anything.
        AuthoringProfilesLoad.Unavailable("Stored AI settings could not be read.")
    }

    private fun mutateOutcome(mutation: AuthoringConfigMutation): AuthoringProfilesLoad {
        if (writeBlocked.get()) {
            return AuthoringProfilesLoad.Unavailable("Stored AI settings could not be saved.")
        }
        val outcome = loadOutcome()
        if (outcome !is AuthoringProfilesLoad.Healthy) {
            // Degraded storage never takes a write (issue #170 invariant).
            return outcome
        }
        val latest = outcome.state
        val next = AuthoringConfigMutations.apply(latest, mutation)
        if (next == latest) return outcome
        val saved = runCatching {
            store.saveProfilesOutcome(next)
        }.getOrElse { error ->
            AuthoringProfilesSaveResult.Failed(
                error.message ?: "Stored AI settings could not be saved.",
            )
        }
        return when (saved) {
            AuthoringProfilesSaveResult.Saved -> AuthoringProfilesLoad.Healthy(next)
            is AuthoringProfilesSaveResult.Failed -> {
                writeBlocked.set(true)
                AuthoringProfilesLoad.Unavailable(saved.reason)
            }
        }
    }

    private fun AuthoringProfilesLoad.toSnapshot(): AuthoringConfigSnapshot = when (this) {
        is AuthoringProfilesLoad.Healthy -> AuthoringConfigSnapshot(
            profiles = state,
            unavailable = false,
        )
        is AuthoringProfilesLoad.Unavailable -> AuthoringConfigSnapshot(
            profiles = null,
            unavailable = true,
        )
    }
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
 * profile switch) silently refreshes behind pending saves and reconciles
 * mutations against the latest stored state (issue #171).
 */
@Composable
internal fun rememberAuthoringConfig(store: AuthoringConfigStore): AuthoringConfigBinding {
    val snapshotState = remember(store) { mutableStateOf(AuthoringConfigSnapshot()) }
    val deliveries = remember(store) { Channel<() -> Unit>(Channel.UNLIMITED) }
    val coordinator = remember(store) {
        AuthoringConfigCoordinator(
            store = store,
            // Worker results arrive on the config worker; deliver them to the
            // composition's main thread in FIFO order.
            post = { action -> deliveries.trySend(action) },
            onSnapshot = { next -> snapshotState.value = next },
        )
    }
    LaunchedEffect(store) {
        for (action in deliveries) action()
    }
    LaunchedEffect(coordinator) {
        coordinator.start()
    }
    DisposableEffect(store) {
        onDispose { deliveries.close() }
    }
    LifecycleResumeEffect(store) {
        coordinator.refreshOnResume()
        onPauseOrDispose { }
    }
    val actions = remember(coordinator) {
        AuthoringProfileActions(
            select = coordinator::select,
            saveAsNew = coordinator::saveAsNew,
            rename = coordinator::rename,
            deleteActive = coordinator::deleteActive,
            reload = coordinator::reload,
        )
    }
    val update: (LlmProviderConfig) -> Unit = remember(coordinator) { coordinator::update }
    val snapshot = snapshotState.value
    return AuthoringConfigBinding(
        config = snapshot.profiles?.activeConfig,
        profiles = snapshot.profiles,
        unavailable = snapshot.unavailable,
        update = update,
        profileActions = actions,
    )
}
