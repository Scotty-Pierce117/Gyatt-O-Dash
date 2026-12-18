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

/** The loaded authoring config plus the edit callback; [config] is null until loaded. */
internal class AuthoringConfigBinding(
    val config: LlmProviderConfig?,
    val update: (LlmProviderConfig) -> Unit,
)

/**
 * Loads the Keystore-backed authoring config off the main thread (issue #107).
 * [AuthoringConfigBinding.config] is null until that first read completes so
 * Settings never renders or saves a blank provider/key over the stored config;
 * once loaded, edits are applied in order on Dispatchers.IO.
 */
@Composable
internal fun rememberAuthoringConfig(store: AuthoringConfigStore): AuthoringConfigBinding {
    var config by remember(store) { mutableStateOf<LlmProviderConfig?>(null) }
    val saves = remember(store) { Channel<LlmProviderConfig>(Channel.UNLIMITED) }
    LaunchedEffect(store) {
        val loaded = try {
            withContext(Dispatchers.IO) { store.load() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A broken Keystore/preferences file must not leave Settings dead;
            // fall back to the editable fresh-install config.
            LlmProviderConfig(provider = "")
        }
        // Edits are disabled until this completes, so there is no concurrent
        // user change for the initial read to overwrite.
        config = loaded
    }
    LaunchedEffect(store) {
        withContext(Dispatchers.IO) {
            for (next in saves) {
                runCatching { store.save(next) }
            }
        }
    }
    DisposableEffect(store) {
        onDispose { saves.close() }
    }
    val update: (LlmProviderConfig) -> Unit = { next ->
        if (config != null) {
            config = next
            saves.trySend(next)
        }
    }
    return AuthoringConfigBinding(config = config, update = update)
}
