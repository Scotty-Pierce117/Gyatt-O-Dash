package dev.gyattodash.app

import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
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
 * The settings surface: frame rate, poll rate, AI authoring, appearance,
 * diagnostics and about, grouped into Material 3 tonal cards.
 *
 * It is the Settings destination of the shell (its top-bar back arrow returns
 * to Dashboards home) and also the dashboard chrome's Settings overlay
 * ([onBack] non-null shows the back icon so the user returns to the
 * dashboard). Diagnostics — the rolling log,
 * Share diagnostics, the last crash report and Clear crash log — live here,
 * not in a Library top-bar button or an About dialog.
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
    /** Null while the off-main Keystore config read is still in flight (issue #107). */
    authoringConfig: LlmProviderConfig?,
    onFrameRate: (Int?) -> Unit,
    onPollHz: (Int?) -> Unit,
    onDynamicColor: (Boolean) -> Unit,
    onAuthoringConfig: (LlmProviderConfig) -> Unit,
    onBack: (() -> Unit)? = null,
    onCrashLogCleared: () -> Unit = {},
    /** Bumped by the shell when the crash report changed elsewhere. */
    refreshToken: Int = 0,
    /** False while the shell tab is hidden behind another tab/full-screen surface. */
    visible: Boolean = true,
    /** False while launch store maintenance is still running (issue #107). */
    definitionsEnabled: Boolean = true,
    /** Opens Settings → Definitions (Spec #98, Ticket B). */
    onOpenDefinitions: () -> Unit = {},
    /** The active definition's signature, when one is set. */
    activeDefinitionSignature: String? = null,
    /** Unmapped-channel warnings (Spec #98 Ticket D), on unless turned off. */
    unmappedWarningsEnabled: Boolean = true,
    onUnmappedWarnings: (Boolean) -> Unit = {},
    /** The global Orientation setting (Spec #112): sensor | portrait | landscape. */
    orientation: String = ORIENTATION_SENSOR,
    onOrientation: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val maxFps = remember(context) { frameRateCeiling(displayRefreshRate(context)) }
    val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE -> resumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Hidden tabs stay composed in the shell; the crash report and diagnostics
    // stats are read off the main thread only while Settings is visible and
    // resumed, refreshed on each return/resume with the previous values kept
    // until the new read lands (issue #107).
    var crashText by remember { mutableStateOf<String?>(null) }
    var diagSummary by remember { mutableStateOf<DiagnosticsSummary?>(null) }
    var diagnosticsLoaded by remember { mutableStateOf(false) }
    var diagnosticsToken by remember { mutableStateOf(0) }
    var clearingCrash by remember { mutableStateOf(false) }
    var diagMessage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(visible, resumed, refreshToken) {
        if (!visible || !resumed) return@LaunchedEffect
        val token = diagnosticsToken + 1
        diagnosticsToken = token
        val loaded = withContext(Dispatchers.IO) {
            val crash = CrashLog.read(context)
            crash to diagnosticsSummary(Diag.file(context), crash)
        }
        if (diagnosticsToken == token) {
            crashText = loaded.first
            diagSummary = loaded.second
            diagnosticsLoaded = true
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Scaffold(
            contentWindowInsets = ScaffoldDefaults.contentWindowInsets.union(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
            ),
            topBar = {
                TopAppBar(
                    windowInsets = TopAppBarDefaults.windowInsets.union(
                        WindowInsets.displayCutout.only(
                            WindowInsetsSides.Horizontal + WindowInsetsSides.Top,
                        ),
                    ),
                    title = {
                        Text(
                            "Settings",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                    navigationIcon = {
                        if (onBack != null) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    // Scaffold's padding already reserves the navigation-bar
                    // inset; consume it before adding IME padding so the
                    // keyboard and gesture bar do not stack.
                    .consumeWindowInsets(padding)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SettingsCard(
                    title = "Frame rate",
                    icon = { Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    hint = {
                        InfoHint(
                            title = "Frame rate",
                            detail = "The top of the range matches the display refresh rate and is the " +
                                "default. Lower values reduce rendering load; below $FRAME_RATE_MIN fps " +
                                "the dashboard reads as frozen.",
                        )
                    },
                ) {
                    Text(
                        "Caps how often the dashboard redraws.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FrameRateSlider(
                        current = frameRateFps,
                        maxFps = maxFps,
                        onFrameRate = onFrameRate,
                    )
                }

                SettingsCard(
                    title = "Poll rate",
                    icon = { Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    hint = {
                        InfoHint(
                            title = "Poll rate",
                            detail = "Unpaced sends requests back-to-back, as earlier versions did. " +
                                "The chrome bar shows the achieved rate, which can be lower than the " +
                                "selected rate on slow transports.",
                        )
                    },
                ) {
                    Text(
                        "Caps how often the ECU is asked for data.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        SettingsChip(
                            label = "Unpaced",
                            selected = pollHz == null,
                            onClick = { onPollHz(null) },
                        )
                        for (hz in listOf(1, 2, 5, 10, 20)) {
                            SettingsChip(
                                label = "$hz Hz",
                                selected = pollHz == hz,
                                onClick = { onPollHz(hz) },
                            )
                        }
                    }
                }

                SettingsCard(
                    title = "AI authoring",
                    icon = {
                        Icon(
                            painterResource(R.drawable.ic_auto_awesome),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    hint = {
                        InfoHint(
                            title = "AI authoring",
                            detail = "In-app gauge and dashboard authoring sends prompts and " +
                                "reference photos only to the provider endpoint you configure.",
                        )
                    },
                ) authoringSection@ {
                    if (authoringConfig == null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Loading AI settings…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        return@authoringSection
                    }
                    Text(
                        "Bring your own provider and API key.",
                        style = MaterialTheme.typography.bodySmall,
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
                            SettingsChip(
                                label = providerLabel(id),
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
                            )
                        }
                    }
                    AnimatedVisibility(
                        visible = currentProvider == LlmProviders.PROVIDER_COMPATIBLE,
                        enter = fadeIn(tween(durationMillis = 180)) + expandVertically(
                            animationSpec = tween(
                                durationMillis = 220,
                                easing = FastOutSlowInEasing,
                            ),
                            expandFrom = Alignment.Top,
                        ),
                        exit = fadeOut(tween(durationMillis = 120)) + shrinkVertically(
                            animationSpec = tween(
                                durationMillis = 180,
                                easing = FastOutLinearInEasing,
                            ),
                            shrinkTowards = Alignment.Top,
                        ),
                    ) {
                        OutlinedTextField(
                            value = authoringConfig.baseUrl,
                            onValueChange = {
                                onAuthoringConfig(authoringConfig.copy(baseUrl = it))
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                            singleLine = true,
                            shape = MaterialTheme.shapes.medium,
                            label = { Text("Base URL") },
                            supportingText = {
                                Text(
                                    "Required for OpenAI-compatible endpoints, e.g. " +
                                        "https://api.deepseek.com/v1",
                                )
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    val modelOptions = AuthoringSettingsLogic.modelOptions(
                        currentProvider,
                        fetchedModels,
                    )
                    val modelArrowTint by animateColorAsState(
                        targetValue = if (modelOptions.isNotEmpty()) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        },
                        animationSpec = tween(durationMillis = 180),
                        label = "modelArrowTint",
                    )
                    Box(modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = authoringConfig.model,
                            onValueChange = {
                                onAuthoringConfig(authoringConfig.copy(model = it))
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = MaterialTheme.shapes.medium,
                            label = { Text("Model") },
                            supportingText = { Text(modelHint(currentProvider)) },
                            trailingIcon = {
                                IconButton(
                                    onClick = { modelMenuOpen = true },
                                    // Keep the dropdown affordance permanently
                                    // present; it is disabled (with animated
                                    // tint) until models have been fetched.
                                    enabled = modelOptions.isNotEmpty(),
                                ) {
                                    Icon(
                                        Icons.Filled.ArrowDropDown,
                                        contentDescription = "Choose from loaded models",
                                        tint = modelArrowTint,
                                    )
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
                                    leadingIcon = if (id == authoringConfig.model) {
                                        {
                                            Icon(
                                                Icons.Filled.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        modelMenuOpen = false
                                        onAuthoringConfig(authoringConfig.copy(model = id))
                                    },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    val fetchInteraction = remember { MutableInteractionSource() }
                    OutlinedButton(
                        enabled = !fetching,
                        modifier = Modifier.pressScale(fetchInteraction, enabled = !fetching),
                        interactionSource = fetchInteraction,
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
                        AnimatedContent(
                            targetState = fetching,
                            transitionSpec = {
                                fadeIn(tween(durationMillis = 180)) togetherWith
                                    fadeOut(tween(durationMillis = 100))
                            },
                            label = "fetchModelsButton",
                        ) { isFetching ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (isFetching) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("Fetching…")
                                } else {
                                    Icon(
                                        Icons.Filled.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("Fetch models")
                                }
                            }
                        }
                    }
                    var lastFetchMessage by remember(currentProvider) {
                        mutableStateOf<String?>(null)
                    }
                    var lastFetchError by remember(currentProvider) { mutableStateOf(false) }
                    if (fetchMessage != null) {
                        lastFetchMessage = fetchMessage
                        lastFetchError = fetchError
                    }
                    AnimatedVisibility(
                        visible = fetchMessage != null,
                        enter = fadeIn(tween(durationMillis = 160)) + expandVertically(
                            animationSpec = tween(
                                durationMillis = 200,
                                easing = FastOutSlowInEasing,
                            ),
                        ),
                        exit = fadeOut(tween(durationMillis = 100)) + shrinkVertically(
                            animationSpec = tween(
                                durationMillis = 160,
                                easing = FastOutLinearInEasing,
                            ),
                        ),
                    ) {
                        lastFetchMessage?.let { message ->
                            FetchMessageCard(text = message, isError = lastFetchError)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = authoringConfig.apiKey,
                        onValueChange = {
                            onAuthoringConfig(authoringConfig.copy(apiKey = it))
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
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
                        detail = "Attach reference photos to requests.",
                        hint = "Assert this model accepts image input; turn off if the endpoint " +
                            "rejects image content.",
                        checked = authoringConfig.supportsImages,
                        onCheckedChange = {
                            onAuthoringConfig(authoringConfig.copy(supportsImages = it))
                        },
                    )
                    Spacer(Modifier.height(6.dp))
                    CapabilityToggle(
                        title = "Show thinking",
                        detail = "Display reasoning summaries in replies.",
                        hint = "Ask for reasoning summaries when the model supports them; turn off " +
                            "for endpoints that reject reasoning parameters.",
                        checked = authoringConfig.supportsThinking,
                        onCheckedChange = {
                            onAuthoringConfig(authoringConfig.copy(supportsThinking = it))
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Reasoning effort",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        InfoHint(
                            title = "Reasoning effort",
                            detail = "Auto leaves the effort unset so the provider uses the model's " +
                                "default, and falls back when a model has no reasoning support. Low, " +
                                "Medium and High are hints sent only when configured.",
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    val currentEffort = AuthoringSettingsLogic.normalizeEffort(
                        authoringConfig.reasoningEffort,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for (option in AuthoringSettingsLogic.reasoningOptions) {
                            SettingsChip(
                                label = option.label,
                                selected = currentEffort == option.value,
                                onClick = {
                                    onAuthoringConfig(
                                        authoringConfig.copy(reasoningEffort = option.value),
                                    )
                                },
                            )
                        }
                    }
                }

                SettingsCard(
                    title = "Appearance",
                    icon = {
                        Icon(
                            painterResource(R.drawable.ic_background),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Dynamic color", style = MaterialTheme.typography.titleSmall)
                                InfoHint(
                                    title = "Dynamic color",
                                    detail = if (dynamicSupported) {
                                        "Uses the system Material You palette for the app theme. " +
                                            "The dashboard stays dark either way."
                                    } else {
                                        "Material You requires Android 12 or newer. The fixed " +
                                            "dark scheme stays on, and the dashboard stays dark " +
                                            "either way."
                                    },
                                )
                            }
                            Text(
                                if (dynamicSupported) {
                                    "Use the system Material You palette."
                                } else {
                                    "Requires Android 12 or newer."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = dynamicColor,
                            enabled = dynamicSupported,
                            onCheckedChange = onDynamicColor,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Orientation", style = MaterialTheme.typography.titleSmall)
                        InfoHint(
                            title = "Orientation",
                            detail = "Locks the opened dashboard viewer to portrait or landscape. " +
                                "Sensor follows the device and the system auto-rotate setting. Edit " +
                                "mode, full-screen overlays and every other screen follow the sensor.",
                        )
                    }
                    Text(
                        "Locks the dashboard viewer only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    val currentOrientation = normalizeOrientationSetting(orientation)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for (value in ORIENTATION_VALUES) {
                            SettingsChip(
                                label = orientationLabel(value),
                                selected = currentOrientation == value,
                                onClick = { onOrientation(value) },
                            )
                        }
                    }
                }

                SettingsCard(
                    title = "ECU definitions",
                    icon = {
                        Icon(
                            painterResource(R.drawable.ic_tune),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    hint = {
                        InfoHint(
                            title = "ECU definitions",
                            detail = "The active definition drives authoring validation, channel " +
                                "lists and definition conversion. Existing dashboards keep the " +
                                "Manifest they were authored against.",
                        )
                    },
                ) {
                    Text(
                        if (activeDefinitionSignature != null) {
                            "Active definition: $activeDefinitionSignature"
                        } else {
                            "No active definition is set yet."
                        },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                    )
                    Spacer(Modifier.height(10.dp))
                    FilledTonalButton(
                        onClick = onOpenDefinitions,
                        enabled = definitionsEnabled,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Text("Open definitions")
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            painterResource(R.drawable.ic_chevron_right),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Unmapped channel warnings",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                InfoHint(
                                    title = "Unmapped channel warnings",
                                    detail = "Turning this off disables the dashboard banner and " +
                                        "palette badges permanently until it is turned back on.",
                                )
                            }
                            Text(
                                "Flag channels missing from the active definition.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = unmappedWarningsEnabled,
                            onCheckedChange = onUnmappedWarnings,
                        )
                    }
                }

                SettingsCard(
                    title = "Diagnostics",
                    icon = { Icon(Icons.Filled.Build, contentDescription = null, modifier = Modifier.size(18.dp)) },
                ) {
                    val summaryText = diagSummary?.text ?: "Loading diagnostics…"
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Filled.Info,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(8.dp))
                            Crossfade(
                                targetState = summaryText,
                                modifier = Modifier.weight(1f),
                                animationSpec = tween(
                                    durationMillis = 180,
                                    easing = FastOutSlowInEasing,
                                ),
                                label = "diagnosticsSummaryText",
                            ) { summaryText ->
                                Text(
                                    summaryText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                diagMessage = null
                                shareDiagnostics(context) { diagMessage = NO_DIAGNOSTICS_MESSAGE }
                            },
                        ) {
                            Icon(
                                Icons.Filled.Share,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Share diagnostics")
                        }
                        OutlinedButton(
                            enabled = diagnosticsLoaded && crashText != null && !clearingCrash,
                            onClick = {
                                if (!clearingCrash) {
                                    clearingCrash = true
                                    scope.launch {
                                        val cleared = withContext(Dispatchers.IO) {
                                            CrashLog.clear(context)
                                            val crash = CrashLog.read(context)
                                            crash to diagnosticsSummary(Diag.file(context), crash)
                                        }
                                        // Invalidate any refresh that raced the clear,
                                        // then publish the single post-clear read.
                                        diagnosticsToken += 1
                                        clearingCrash = false
                                        crashText = cleared.first
                                        diagSummary = cleared.second
                                        diagnosticsLoaded = true
                                        diagMessage = "Crash log cleared."
                                        onCrashLogCleared()
                                    }
                                }
                            },
                        ) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Clear crash log")
                        }
                    }
                    var lastDiagMessage by remember { mutableStateOf<String?>(null) }
                    if (diagMessage != null) lastDiagMessage = diagMessage
                    AnimatedVisibility(
                        visible = diagMessage != null,
                        enter = fadeIn(tween(durationMillis = 160)) + expandVertically(
                            animationSpec = tween(
                                durationMillis = 200,
                                easing = FastOutSlowInEasing,
                            ),
                        ),
                        exit = fadeOut(tween(durationMillis = 100)) + shrinkVertically(
                            animationSpec = tween(
                                durationMillis = 160,
                                easing = FastOutLinearInEasing,
                            ),
                        ),
                    ) {
                        lastDiagMessage?.let { message ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                Text(
                                    message,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("Last crash report", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateContentSize(
                                animationSpec = tween(
                                    durationMillis = 220,
                                    easing = FastOutSlowInEasing,
                                ),
                            ),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 200.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp),
                            ) {
                                val crashView = when {
                                    !diagnosticsLoaded -> "Loading crash report…"
                                    else -> crashText ?: "No crash has been recorded."
                                }
                                Crossfade(
                                    targetState = crashView,
                                    modifier = Modifier.fillMaxWidth(),
                                    animationSpec = tween(
                                        durationMillis = 200,
                                        easing = FastOutSlowInEasing,
                                    ),
                                    label = "crashViewerText",
                                ) { report ->
                                    Text(
                                        report,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    enabled = diagnosticsLoaded &&
                                        crashReportClipboardText(crashText) != null &&
                                        !clearingCrash,
                                    onClick = {
                                        val report = crashReportClipboardText(crashText)
                                        if (report != null) {
                                            clipboard.setText(AnnotatedString(report))
                                            diagMessage = "Crash report copied."
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_content_copy),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("Copy report")
                                }
                            }
                        }
                    }
                }

                SettingsCard(
                    title = "About",
                    icon = { Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    hint = {
                        InfoHint(
                            title = "About Gyatt-O-Dash",
                            detail = "Imports .gdash bundles, tunes gauges and dashboards on the " +
                                "phone, and authors new ones with AI; edits export back as a bundle.",
                        )
                    },
                ) {
                    Text(
                        "Gyatt-O-Dash ${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "Peer editor and author for LibreTune dashboard clusters. " +
                            "Never writes to the ECU.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Definition licences: see NOTICE.md.",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        InfoHint(
                            title = "Definition licences",
                            detail = "Bundled Speeduino definition is GPL-2.0 from " +
                                "speeduino/speeduino. rusEFI and FOME definitions are " +
                                "GPL-3.0-or-later and fetched from upstream at runtime. " +
                                "MegaSquirt MS2/MS3 definitions are proprietary and imported " +
                                "from your own copy.",
                        )
                    }
                }
            }
        }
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

/**
 * The fetch-models result card: expands/fades in and out, and animates its
 * colours if a newer result flips success ↔ error while it stays visible.
 */
@Composable
private fun FetchMessageCard(text: String, isError: Boolean) {
    val container by animateColorAsState(
        targetValue = if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = tween(durationMillis = 180),
        label = "fetchMessageContainer",
    )
    val content by animateColorAsState(
        targetValue = if (isError) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(durationMillis = 180),
        label = "fetchMessageContent",
    )
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        shape = MaterialTheme.shapes.medium,
        color = container,
        contentColor = content,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (isError) Icons.Filled.Info else Icons.Filled.Check,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun CapabilityToggle(
    title: String,
    detail: String,
    hint: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (hint != null) {
                    InfoHint(title = title, detail = hint)
                }
            }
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
        modifier = Modifier.fillMaxWidth(),
        valueRange = FRAME_RATE_MIN.toFloat()..maxFps.toFloat(),
        steps = (maxFps - FRAME_RATE_MIN - 1).coerceAtLeast(0),
    )
}

/** One Material 3 tonal group card in [SettingsScreen], with an icon header. */
@Composable
private fun SettingsCard(
    title: String,
    icon: @Composable () -> Unit,
    hint: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    modifier = Modifier.size(32.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) { icon() }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (hint != null) hint()
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

/** One Material 3 filter chip; selected chips carry a check leading icon. */
@Composable
private fun SettingsChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = if (selected) {
            {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                )
            }
        } else {
            null
        },
    )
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
