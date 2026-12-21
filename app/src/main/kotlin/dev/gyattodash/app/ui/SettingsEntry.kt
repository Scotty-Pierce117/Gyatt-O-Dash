package dev.gyattodash.app

import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.LlmBaseUrlEntry
import dev.gyattodash.decoder.LlmBaseUrls
import dev.gyattodash.decoder.LlmBaseUrlsResult
import dev.gyattodash.decoder.LlmModelsResult
import dev.gyattodash.decoder.LlmProviderConfig
import dev.gyattodash.decoder.LlmProviders
import dev.gyattodash.decoder.UrlConnectionTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    var aiAuthoringOpen by rememberSaveable { mutableStateOf(false) }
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
        if (aiAuthoringOpen) {
            AiAuthoringPage(
                authoringConfig = authoringConfig,
                onAuthoringConfig = onAuthoringConfig,
                onBack = { aiAuthoringOpen = false },
            )
            return@Surface
        }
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
                            detail = "Sets the dashboard's redraw cap, from $FRAME_RATE_MIN fps up " +
                                "to the display refresh rate (MAX), which is the default. The slider " +
                                "snaps to 24, 30, 50, 60, 90, 120 and MAX; stops above the display rate " +
                                "are hidden. The box accepts any whole number from $FRAME_RATE_MIN to " +
                                "MAX. Lower values reduce rendering load.",
                        )
                    },
                ) {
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

                SettingsNavigationCard(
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
                                "reference photos only to the provider endpoint you configure. " +
                                "Fetch base URLs reads the public models.dev catalogue on demand.",
                        )
                    },
                    status = authoringConfig?.let { AuthoringSettingsLogic.providerSummary(it) },
                    loading = authoringConfig == null,
                    onClick = { aiAuthoringOpen = true },
                )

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
                                "phone, and authors new ones with AI; edits export back as a bundle. " +
                                "Never writes to the ECU.",
                        )
                    },
                ) {
                    Text(
                        "Gyatt-O-Dash ${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.titleMedium,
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

/**
 * The compact Settings row for the AI authoring page: icon + title + InfoHint
 * + functional provider/model status + chevron, with no descriptive caption.
 */
@Composable
private fun SettingsNavigationCard(
    title: String,
    icon: @Composable () -> Unit,
    hint: (@Composable () -> Unit)? = null,
    status: String?,
    loading: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.size(32.dp),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) { icon() }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (hint != null) hint()
                }
                Spacer(Modifier.height(2.dp))
                if (loading) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Loading AI settings…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (status != null) {
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The full-screen Settings → AI authoring subpage (issue #168): Back arrow and
 * title, provider controls that still save live through [onAuthoringConfig],
 * and the models.dev base-URL catalogue picker. Its own BackHandler wins over
 * both Settings hosts' Back while the page is open.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AiAuthoringPage(
    authoringConfig: LlmProviderConfig?,
    onAuthoringConfig: (LlmProviderConfig) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    Scaffold(
        modifier = Modifier.fillMaxSize(),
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
                        "AI authoring",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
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
                .consumeWindowInsets(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (authoringConfig == null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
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
                }
            } else {
                AuthoringProviderControls(
                    config = authoringConfig,
                    onAuthoringConfig = onAuthoringConfig,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AuthoringProviderControls(
    config: LlmProviderConfig,
    onAuthoringConfig: (LlmProviderConfig) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentProvider = AuthoringSettingsLogic.normalizeProvider(config.provider)
    val endpointKey = config.provider.trim().lowercase() to config.baseUrl.trim()

    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var fetchMessage by remember { mutableStateOf<String?>(null) }
    var fetchError by remember { mutableStateOf(false) }
    var fetching by remember { mutableStateOf(false) }
    var fetchToken by remember { mutableStateOf(0) }
    var modelMenuOpen by remember { mutableStateOf(false) }

    // Changing the provider or base URL invalidates suggestions fetched from
    // the previous endpoint; an in-flight fetch for that endpoint is dropped.
    LaunchedEffect(endpointKey) {
        fetchedModels = emptyList()
        fetchMessage = null
        fetchError = false
        fetching = false
        fetchToken += 1
    }

    var baseUrlEntries by remember { mutableStateOf<List<LlmBaseUrlEntry>>(emptyList()) }
    var baseFetching by remember { mutableStateOf(false) }
    var baseFetchMessage by remember { mutableStateOf<String?>(null) }
    var baseFetchError by remember { mutableStateOf(false) }
    var baseFetchToken by remember { mutableStateOf(0) }
    var basePickerOpen by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for (id in LlmProviders.PROVIDERS) {
                    SettingsChip(
                        label = AuthoringSettingsLogic.providerLabel(id),
                        selected = currentProvider == id,
                        onClick = {
                            // A manual provider switch clears the base URL so a
                            // stale wrong-protocol endpoint cannot redirect it.
                            fetchedModels = emptyList()
                            fetchMessage = null
                            fetchError = false
                            fetchToken += 1
                            onAuthoringConfig(AuthoringSettingsLogic.switchProvider(config, id))
                        },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            LabelWithInfo(
                label = "Base URL",
                detail = "Required for OpenAI-compatible endpoints, e.g. " +
                    "https://api.deepseek.com/v1. Leave blank to use the provider's default " +
                    "for OpenAI, Anthropic and Google. Fetch base URLs reads the public " +
                    "models.dev catalogue on demand.",
            )
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                value = config.baseUrl,
                onValueChange = {
                    onAuthoringConfig(config.copy(baseUrl = it))
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
            )
            Spacer(Modifier.height(8.dp))
            FetchActionButton(
                label = "Fetch base URLs",
                fetching = baseFetching,
                onClick = {
                    baseFetching = true
                    baseFetchMessage = null
                    baseFetchError = false
                    baseFetchToken += 1
                    val token = baseFetchToken
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                LlmProviders.fetchBaseUrls(UrlConnectionTransport())
                            }.getOrElse {
                                LlmBaseUrlsResult.Failed(
                                    it.message ?: "Could not fetch base URLs.",
                                )
                            }
                        }
                        if (baseFetchToken != token) return@launch
                        baseFetching = false
                        when (result) {
                            is LlmBaseUrlsResult.Ok -> {
                                baseFetchError = false
                                if (result.entries.isEmpty()) {
                                    baseFetchMessage = "The catalogue returned no base URLs."
                                } else {
                                    baseUrlEntries = result.entries
                                    baseFetchMessage = "Fetched ${result.entries.size} base URLs."
                                    basePickerOpen = true
                                }
                            }
                            is LlmBaseUrlsResult.Failed -> {
                                baseFetchError = true
                                baseFetchMessage = result.message
                            }
                        }
                    }
                },
            )
            FetchStatus(message = baseFetchMessage, isError = baseFetchError)
            Spacer(Modifier.height(12.dp))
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
            LabelWithInfo(
                label = "Model",
                detail = modelHint(currentProvider),
            )
            Spacer(Modifier.height(4.dp))
            Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = config.model,
                    onValueChange = {
                        onAuthoringConfig(config.copy(model = it))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    trailingIcon = {
                        IconButton(
                            onClick = { modelMenuOpen = true },
                            // Keep the dropdown affordance permanently present;
                            // it is disabled (with animated tint) until models
                            // have been fetched.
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
                            leadingIcon = if (id == config.model) {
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
                                onAuthoringConfig(config.copy(model = id))
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            FetchActionButton(
                label = "Fetch models",
                fetching = fetching,
                onClick = {
                    fetching = true
                    fetchMessage = null
                    fetchError = false
                    fetchToken += 1
                    val token = fetchToken
                    val requestConfig = config
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                LlmProviders.fetchModels(
                                    requestConfig,
                                    UrlConnectionTransport(),
                                )
                            }.getOrElse {
                                LlmModelsResult.Failed(
                                    it.message ?: "Could not fetch models.",
                                )
                            }
                        }
                        if (fetchToken != token) return@launch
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
            )
            FetchStatus(message = fetchMessage, isError = fetchError)
            Spacer(Modifier.height(8.dp))
            LabelWithInfo(
                label = "API key",
                detail = "Stored encrypted (Android Keystore); never logged. " +
                    "Optional for local OpenAI-compatible endpoints.",
            )
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                value = config.apiKey,
                onValueChange = {
                    onAuthoringConfig(config.copy(apiKey = it))
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Spacer(Modifier.height(8.dp))
            CapabilityToggle(
                title = "Model accepts images",
                hint = "Assert this model accepts image input; turn off if the endpoint " +
                    "rejects image content.",
                checked = config.supportsImages,
                onCheckedChange = {
                    onAuthoringConfig(config.copy(supportsImages = it))
                },
            )
            Spacer(Modifier.height(6.dp))
            CapabilityToggle(
                title = "Show thinking",
                hint = "Ask for reasoning summaries when the model supports them; turn off " +
                    "for endpoints that reject reasoning parameters.",
                checked = config.supportsThinking,
                onCheckedChange = {
                    onAuthoringConfig(config.copy(supportsThinking = it))
                },
            )
        }
    }

    if (basePickerOpen) {
        BaseUrlPickerSheet(
            entries = baseUrlEntries,
            onDismiss = { basePickerOpen = false },
            onPick = { entry ->
                basePickerOpen = false
                fetchedModels = emptyList()
                fetchMessage = null
                fetchError = false
                fetchToken += 1
                onAuthoringConfig(AuthoringSettingsLogic.applyBaseUrlEntry(config, entry))
            },
        )
    }
}

/** Searchable Material 3 sheet listing the fetched models.dev base URLs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BaseUrlPickerSheet(
    entries: List<LlmBaseUrlEntry>,
    onDismiss: () -> Unit,
    onPick: (LlmBaseUrlEntry) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    val filtered = remember(entries, query) { LlmBaseUrls.search(entries, query) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp),
        ) {
            Text("Base URLs", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                placeholder = { Text("Search providers") },
            )
            Spacer(Modifier.height(8.dp))
            if (filtered.isEmpty()) {
                Text(
                    "No matching providers.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(filtered, key = { it.id }) { entry ->
                        BaseUrlPickerRow(entry = entry, onClick = { onPick(entry) })
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun BaseUrlPickerRow(entry: LlmBaseUrlEntry, onClick: () -> Unit) {
    val isAnthropic = entry.protocol == LlmBaseUrls.PROTOCOL_ANTHROPIC
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    entry.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    entry.baseUrl,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = MaterialTheme.shapes.small,
                color = if (isAnthropic) {
                    MaterialTheme.colorScheme.tertiaryContainer
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                },
                contentColor = if (isAnthropic) {
                    MaterialTheme.colorScheme.onTertiaryContainer
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                },
            ) {
                Text(
                    entry.protocol,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/** One OutlinedButton fetch action with its fetching spinner state. */
@Composable
private fun FetchActionButton(
    label: String,
    fetching: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    OutlinedButton(
        enabled = !fetching,
        modifier = Modifier.pressScale(interaction, enabled = !fetching),
        interactionSource = interaction,
        onClick = onClick,
    ) {
        AnimatedContent(
            targetState = fetching,
            transitionSpec = {
                fadeIn(tween(durationMillis = 180)) togetherWith
                    fadeOut(tween(durationMillis = 100))
            },
            label = "fetchButton_$label",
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
                    Text(label)
                }
            }
        }
    }
}

/** The animated fetch result/error card shared by both fetch actions. */
@Composable
private fun FetchStatus(message: String?, isError: Boolean) {
    var lastMessage by remember { mutableStateOf<String?>(null) }
    var lastError by remember { mutableStateOf(false) }
    if (message != null) {
        lastMessage = message
        lastError = isError
    }
    AnimatedVisibility(
        visible = message != null,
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
        lastMessage?.let { text ->
            FetchMessageCard(text = text, isError = lastError)
        }
    }
}

private fun modelHint(provider: String): String = when (provider) {
    LlmProviders.PROVIDER_OPENAI -> "Pick a model or type any id, e.g. gpt-5-mini"
    LlmProviders.PROVIDER_ANTHROPIC -> "Pick a model or type any Claude id"
    LlmProviders.PROVIDER_GOOGLE -> "Pick a model or type any Gemini id"
    LlmProviders.PROVIDER_COMPATIBLE -> "Type the endpoint's model id, e.g. deepseek-chat or llama3.1"
    else -> "Pick a model or type any model id"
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
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/**
 * The cap, as a continuous slider (no ticks) plus an editable numeric box.
 * Dragging snaps the thumb and box to the nearest stop and commits the stop
 * on release; a non-stop value keeps its thumb position until the next drag.
 * The box commits on IME Done or focus loss and reverts invalid input.
 */
@Composable
private fun FrameRateSlider(current: Int?, maxFps: Int, onFrameRate: (Int?) -> Unit) {
    val displayed = frameRateDisplayed(current, maxFps)
    // Dragging updates the draft every move; only the released value is
    // written, so a gesture cannot rewrite the settings file per pixel.
    var draft by remember(current, maxFps) { mutableStateOf(displayed.toFloat()) }
    var text by remember(current, maxFps) { mutableStateOf(displayed.toString()) }
    var hadFocus by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current

    fun commitText() {
        when (val result = commitFrameRateText(text, maxFps)) {
            is FrameRateCommit.Save -> {
                val shown = frameRateDisplayed(result.setting, maxFps)
                draft = shown.toFloat()
                text = shown.toString()
                if (result.setting != current) onFrameRate(result.setting)
            }
            FrameRateCommit.Revert -> {
                draft = displayed.toFloat()
                text = displayed.toString()
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Slider(
            value = draft,
            onValueChange = { raw ->
                val snapped = snapFrameRate(raw, maxFps)
                draft = snapped.toFloat()
                text = snapped.toString()
            },
            onValueChangeFinished = {
                val snapped = snapFrameRate(draft, maxFps)
                draft = snapped.toFloat()
                text = snapped.toString()
                onFrameRate(frameRateSettingFor(snapped, maxFps))
            },
            modifier = Modifier.weight(1f),
            valueRange = FRAME_RATE_MIN.toFloat()..maxFps.toFloat(),
            steps = 0,
        )
        Spacer(Modifier.width(12.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier
                .width(96.dp)
                .onFocusChanged { state ->
                    if (hadFocus && !state.isFocused) commitText()
                    hadFocus = state.isFocused
                },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            label = { Text("FPS") },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    commitText()
                    focusManager.clearFocus()
                },
            ),
        )
    }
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
