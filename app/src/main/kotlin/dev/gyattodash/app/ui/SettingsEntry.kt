package dev.gyattodash.app

import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.LlmModelsResult
import dev.gyattodash.decoder.LlmProviderConfig
import dev.gyattodash.decoder.LlmProviders
import dev.gyattodash.decoder.UrlConnectionTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** The lowest cap the settings offer; below it a dash reads as frozen. */
internal const val FRAME_RATE_MIN = 30

/**
 * The top of the frame-rate slider: the display's own refresh rate, which is
 * also the default. A display that reports something implausible (zero, a
 * ridiculous lab setting) falls back to the floor rather than a dead slider.
 */
internal fun frameRateCeiling(refreshHz: Float): Int =
    if (refreshHz.isFinite() && refreshHz >= FRAME_RATE_MIN) refreshHz.roundToInt() else FRAME_RATE_MIN

/**
 * The settings surface: frame rate, poll rate, appearance and about.
 *
 * Inline English strings on purpose — the app is one screen of a car cluster
 * and has never had a resource catalogue.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(
    frameRateFps: Int?,
    pollHz: Int?,
    dynamicColor: Boolean,
    authoringConfig: LlmProviderConfig,
    onFrameRate: (Int?) -> Unit,
    onPollHz: (Int?) -> Unit,
    onDynamicColor: (Boolean) -> Unit,
    onAuthoringConfig: (LlmProviderConfig) -> Unit,
    onShareDiagnostics: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val maxFps = remember(context) { frameRateCeiling(displayRefreshRate(context)) }
    val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    var crashOpen by remember { mutableStateOf(false) }
    var crashLog by remember { mutableStateOf<String?>(null) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Settings") },
                    navigationIcon = {
                        TextButton(onClick = onBack) { Text("Back") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
            ) {
                SettingsSection("Frame rate") {
                    Text(
                        "How often the dash redraws. The display's own rate is the default.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FrameRateSlider(
                        current = frameRateFps,
                        maxFps = maxFps,
                        onFrameRate = onFrameRate,
                    )
                }

                SettingsDivider()

                SettingsSection("Poll rate") {
                    Text(
                        "How often the ECU is asked for data. The chrome bar shows the " +
                            "achieved rate; unpaced is how the link has always run.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        FilterChip(
                            selected = pollHz == null,
                            onClick = { onPollHz(null) },
                            label = { Text("Unpaced") },
                        )
                        for (hz in listOf(1, 2, 5, 10, 20)) {
                            FilterChip(
                                selected = pollHz == hz,
                                onClick = { onPollHz(hz) },
                                label = { Text("$hz Hz") },
                            )
                        }
                    }
                }

                SettingsDivider()

                SettingsSection("AI authoring") {
                    Text(
                        "Bring your own API key for in-app gauge and dashboard authoring. " +
                            "The key is stored encrypted on this device and sent only to the " +
                            "provider endpoint you choose.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    val currentProvider = authoringConfig.provider
                        .trim()
                        .lowercase()
                        .ifEmpty { LlmProviders.PROVIDER_OPENAI }
                    var fetchedModels by remember(currentProvider) {
                        mutableStateOf<List<String>>(emptyList())
                    }
                    var fetchMessage by remember(currentProvider) {
                        mutableStateOf<String?>(null)
                    }
                    var fetchError by remember(currentProvider) { mutableStateOf(false) }
                    var fetching by remember(currentProvider) { mutableStateOf(false) }
                    var modelMenuOpen by remember { mutableStateOf(false) }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for (id in LlmProviders.PROVIDERS) {
                            FilterChip(
                                selected = currentProvider == id ||
                                    (id == LlmProviders.PROVIDER_OPENAI && currentProvider == ""),
                                onClick = {
                                    onAuthoringConfig(
                                        authoringConfig.copy(
                                            provider = id,
                                            // A compatible base URL is only meaningful for
                                            // that provider; clear it when leaving so a hidden
                                            // value cannot redirect a native provider.
                                            baseUrl = if (id == LlmProviders.PROVIDER_COMPATIBLE) {
                                                authoringConfig.baseUrl
                                            } else {
                                                ""
                                            },
                                        ),
                                    )
                                },
                                label = { Text(providerLabel(id)) },
                            )
                        }
                    }
                    if (currentProvider == LlmProviders.PROVIDER_COMPATIBLE) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = authoringConfig.baseUrl,
                            onValueChange = {
                                onAuthoringConfig(authoringConfig.copy(baseUrl = it))
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("Base URL") },
                            supportingText = {
                                Text(
                                    "Required for OpenAI-compatible endpoints, e.g. " +
                                        "https://api.deepseek.com/v1 or http://localhost:11434/v1",
                                )
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    val modelOptions = AuthoringSettingsLogic.modelOptions(
                        currentProvider,
                        fetchedModels,
                    )
                    Box(modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = authoringConfig.model,
                            onValueChange = {
                                onAuthoringConfig(authoringConfig.copy(model = it))
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("Model") },
                            supportingText = { Text(modelHint(currentProvider)) },
                            trailingIcon = {
                                TextButton(
                                    onClick = { modelMenuOpen = true },
                                    enabled = modelOptions.isNotEmpty(),
                                ) {
                                    Text("▾")
                                }
                            },
                        )
                        DropdownMenu(
                            expanded = modelMenuOpen,
                            onDismissRequest = { modelMenuOpen = false },
                        ) {
                            modelOptions.forEach { id ->
                                DropdownMenuItem(
                                    text = { Text(id) },
                                    onClick = {
                                        modelMenuOpen = false
                                        onAuthoringConfig(authoringConfig.copy(model = id))
                                    },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            enabled = !fetching,
                            onClick = {
                                fetching = true
                                fetchMessage = null
                                fetchError = false
                                val config = authoringConfig
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            LlmProviders.fetchModels(
                                                config,
                                                UrlConnectionTransport(),
                                            )
                                        }.getOrElse {
                                            LlmModelsResult.Failed(
                                                it.message ?: "Could not fetch models.",
                                            )
                                        }
                                    }
                                    fetching = false
                                    when (result) {
                                        is LlmModelsResult.Ok -> {
                                            fetchedModels = result.models
                                            fetchError = false
                                            fetchMessage = if (result.models.isEmpty()) {
                                                "The provider returned no models."
                                            } else {
                                                "Fetched ${result.models.size} models."
                                            }
                                        }
                                        is LlmModelsResult.Failed -> {
                                            fetchError = true
                                            fetchMessage = result.message
                                        }
                                    }
                                }
                            },
                        ) {
                            if (fetching) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(if (fetching) "Fetching…" else "Fetch models")
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Loads this provider's model list (no key is shown or logged).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    fetchMessage?.let {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (fetchError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = authoringConfig.apiKey,
                        onValueChange = {
                            onAuthoringConfig(authoringConfig.copy(apiKey = it))
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("API key") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        supportingText = {
                            Text(
                                if (currentProvider == LlmProviders.PROVIDER_COMPATIBLE) {
                                    "Optional for local endpoints. Stored encrypted " +
                                        "(Android Keystore); never logged."
                                } else {
                                    "Stored encrypted (Android Keystore); never logged."
                                },
                            )
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    CapabilityToggle(
                        title = "Model accepts images",
                        detail = "Attach reference photos to authoring requests. Turn off if " +
                            "this endpoint or model rejects image input.",
                        checked = authoringConfig.supportsImages,
                        onCheckedChange = {
                            onAuthoringConfig(authoringConfig.copy(supportsImages = it))
                        },
                    )
                    Spacer(Modifier.height(6.dp))
                    CapabilityToggle(
                        title = "Show thinking",
                        detail = "Ask for reasoning summaries when the model supports them. " +
                            "Turn off for endpoints that reject reasoning parameters.",
                        checked = authoringConfig.supportsThinking,
                        onCheckedChange = {
                            onAuthoringConfig(authoringConfig.copy(supportsThinking = it))
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Reasoning effort",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(Modifier.height(4.dp))
                    val currentEffort = AuthoringSettingsLogic.normalizeEffort(
                        authoringConfig.reasoningEffort,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for (option in AuthoringSettingsLogic.reasoningOptions) {
                            FilterChip(
                                selected = currentEffort == option.value,
                                onClick = {
                                    onAuthoringConfig(
                                        authoringConfig.copy(reasoningEffort = option.value),
                                    )
                                },
                                label = { Text(option.label) },
                            )
                        }
                    }
                    Text(
                        "Auto leaves the effort unset so the provider uses its model default " +
                            "and falls back when a model has no reasoning support; low, medium " +
                            "and high are hints sent only when configured. Capability toggles " +
                            "are assertions about this model — turn them off if a request is " +
                            "rejected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                SettingsDivider()

                SettingsSection("Appearance") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Dynamic color", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (dynamicSupported) {
                                    "Use the system's Material You palette; the dash stays " +
                                        "dark either way."
                                } else {
                                    "Material You needs Android 12 or newer; the fixed dark " +
                                        "scheme stays on."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = dynamicColor,
                            enabled = dynamicSupported,
                            onCheckedChange = onDynamicColor,
                        )
                    }
                }

                SettingsDivider()

                SettingsSection("About") {
                    Text(
                        "Gyatt-O-Dash ${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        "A peer editor and viewer for LibreTune dashboard clusters: import a " +
                            ".gdash bundle, tune gauges and dashboards on the phone, and export " +
                            "it back — or author new ones with AI.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(onClick = onShareDiagnostics) {
                            Text("Share diagnostics")
                        }
                        OutlinedButton(
                            onClick = {
                                crashLog = CrashLog.read(context)
                                crashOpen = true
                            },
                        ) {
                            Text("Crash log")
                        }
                    }
                }
            }
        }
    }

    if (crashOpen) {
        AlertDialog(
            onDismissRequest = { crashOpen = false },
            title = { Text("Crash log") },
            text = {
                Box(
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        crashLog ?: "No crash has been recorded.",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { crashOpen = false }) { Text("Close") }
            },
        )
    }
}

private fun providerLabel(id: String): String = when (id) {
    LlmProviders.PROVIDER_OPENAI -> "OpenAI"
    LlmProviders.PROVIDER_ANTHROPIC -> "Anthropic"
    LlmProviders.PROVIDER_GOOGLE -> "Google"
    LlmProviders.PROVIDER_COMPATIBLE -> "OpenAI-compatible"
    else -> id
}

private fun modelHint(provider: String): String = when (provider) {
    LlmProviders.PROVIDER_OPENAI -> "Pick a model or type any id, e.g. gpt-5-mini"
    LlmProviders.PROVIDER_ANTHROPIC -> "Pick a model or type any Claude id"
    LlmProviders.PROVIDER_GOOGLE -> "Pick a model or type any Gemini id"
    LlmProviders.PROVIDER_COMPATIBLE -> "Type the endpoint's model id, e.g. deepseek-chat or llama3.1"
    else -> ""
}

@Composable
private fun CapabilityToggle(
    title: String,
    detail: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** The cap, as a slider from the floor to the display's rate; the top is default. */
@Composable
private fun FrameRateSlider(current: Int?, maxFps: Int, onFrameRate: (Int?) -> Unit) {
    val stored = current?.coerceIn(FRAME_RATE_MIN, maxFps) ?: maxFps
    // Dragging writes repeatedly; only the released value is committed, so a
    // gesture cannot rewrite the settings file per pixel.
    var draft by remember(current, maxFps) { mutableStateOf(stored.toFloat()) }

    Text(
        if (current == null) "Display (${maxFps} fps)" else "$stored fps",
        modifier = Modifier.padding(top = 8.dp),
        style = MaterialTheme.typography.titleMedium,
    )
    Slider(
        value = draft,
        onValueChange = { draft = it },
        onValueChangeFinished = {
            val fps = draft.roundToInt().coerceIn(FRAME_RATE_MIN, maxFps)
            // The top of the range *is* the display default, so no separate
            // "default" control is needed to get back to it.
            onFrameRate(if (fps >= maxFps) null else fps)
        },
        valueRange = FRAME_RATE_MIN.toFloat()..maxFps.toFloat(),
        steps = (maxFps - FRAME_RATE_MIN - 1).coerceAtLeast(0),
    )
}

@Composable
private fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(6.dp))
        content()
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/**
 * The display's refresh rate, in Hz. The deprecated `defaultDisplay` still
 * answers on every API the app supports; on 30+ the context's own display is
 * the exact one the dash is laid out on.
 */
private fun displayRefreshRate(context: Context): Float {
    val display = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) context.display else null
    }.getOrNull() ?: runCatching {
        context.getSystemService(WindowManager::class.java)?.let { windowManager ->
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay
        }
    }.getOrNull()
    val rate = runCatching { display?.refreshRate ?: 0f }.getOrDefault(0f)
    return if (rate.isFinite() && rate > 0f) rate else 60f
}
