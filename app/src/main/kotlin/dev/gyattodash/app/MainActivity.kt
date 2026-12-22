package dev.gyattodash.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.gyattodash.decoder.ConnectedDecision
import dev.gyattodash.decoder.DefinitionAcquisition
import dev.gyattodash.decoder.DefinitionFetcher
import dev.gyattodash.decoder.DefinitionUpdateStore
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.LlmProviderConfig
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    /** A paste request from a standalone AuthoringActivity menu (onNewIntent safe). */
    private val openPasteRequest = mutableStateOf(false)

    /** A dashboard-open request from a standalone AuthoringActivity design card (onNewIntent safe). */
    private val openEntryRequest = mutableStateOf<String?>(null)

    /** A Settings → Definitions request from a standalone authoring prompt. */
    private val openDefinitionsRequest = mutableStateOf(false)

    /** A Settings → AI authoring page request (setup prompt or standalone window, #171). */
    private val openAiAuthoringRequest = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableGyattEdgeToEdge()
        if (intent?.getBooleanExtra(EXTRA_OPEN_PASTE, false) == true) {
            openPasteRequest.value = true
            intent.removeExtra(EXTRA_OPEN_PASTE)
        }
        intent?.getStringExtra(EXTRA_OPEN_DASHBOARD)?.takeIf { it.isNotBlank() }?.let { id ->
            openEntryRequest.value = id
            intent.removeExtra(EXTRA_OPEN_DASHBOARD)
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_DEFINITIONS, false) == true) {
            openDefinitionsRequest.value = true
            intent.removeExtra(EXTRA_OPEN_DEFINITIONS)
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_AI_AUTHORING, false) == true) {
            openAiAuthoringRequest.value = true
            intent.removeExtra(EXTRA_OPEN_AI_AUTHORING)
        }
        if (savedInstanceState?.getBoolean(STATE_OPEN_AI_AUTHORING, false) == true) {
            openAiAuthoringRequest.value = true
        }
        // Crash-sweep maintenance, migrations and bundled seeding all run on
        // Dispatchers.IO in prepareLibrary before entries/definitions load;
        // the store starts without main-thread sweeps (issue #107).
        val store = LibraryStore(this, sweepOnInit = false)
        val settingsStore = SettingsStore(this)
        val initialSettings = settingsStore.load()
        applyGyattWindowBackground(initialSettings.dynamicColor)
        val authoringConfigStore = EncryptedAuthoringConfigStore(this)
        val authoringRuns = (application as GyattApp).authoringRuns
        // The embedded AI screen shares its persisted conversation store, skill,
        // config and process-lifetime run manager with the standalone wrapper.
        val authoringState = AuthoringHostState(
            skillPrompt = null,
            skillLoaded = false,
            store = store,
            conversations = authoringRuns.conversations,
            configStore = authoringConfigStore,
            runManager = authoringRuns,
            hostKey = "main",
        )
        setContent {
            var settings by remember { mutableStateOf(initialSettings) }
            // Keystore-backed config load can be slow on cold launch; stay
            // explicitly unloaded until the off-main read completes so
            // editors neither misrender nor save a blank config (issue #107).
            val configBinding = rememberAuthoringConfig(authoringConfigStore)
            GyattTheme(dynamicColor = settings.dynamicColor) {
                LaunchedEffect(Unit) {
                    val skill = withContext(Dispatchers.IO) {
                        AuthoringPack.read(this@MainActivity)
                    }
                    authoringState.skillPrompt = skill
                    authoringState.skillLoaded = true
                }
                LaunchedEffect(settings.dynamicColor) {
                    applyGyattWindowBackground(settings.dynamicColor)
                }
                App(
                    store = store,
                    settings = settings,
                    authoringConfig = configBinding.config,
                    onAuthoringConfig = configBinding.update,
                    authoringProfiles = configBinding.profiles,
                    authoringProfilesUnavailable = configBinding.unavailable,
                    authoringProfileActions = configBinding.profileActions,
                    activity = this,
                    onSettings = { next ->
                        settings = next
                        // A settings file is a few hundred bytes; writing it in
                        // place keeps the stored order identical to the taps.
                        settingsStore.save(next)
                    },
                    authoringState = authoringState,
                    openPasteRequest = openPasteRequest,
                    openEntryRequest = openEntryRequest,
                    openDefinitionsRequest = openDefinitionsRequest,
                    openAiAuthoringRequest = openAiAuthoringRequest,
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_OPEN_AI_AUTHORING, openAiAuthoringRequest.value)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_PASTE, false)) {
            openPasteRequest.value = true
            intent.removeExtra(EXTRA_OPEN_PASTE)
        }
        intent.getStringExtra(EXTRA_OPEN_DASHBOARD)?.takeIf { it.isNotBlank() }?.let { id ->
            openEntryRequest.value = id
            intent.removeExtra(EXTRA_OPEN_DASHBOARD)
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_DEFINITIONS, false)) {
            openDefinitionsRequest.value = true
            intent.removeExtra(EXTRA_OPEN_DEFINITIONS)
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_AI_AUTHORING, false)) {
            openAiAuthoringRequest.value = true
            intent.removeExtra(EXTRA_OPEN_AI_AUTHORING)
        }
    }

    companion object {
        private const val EXTRA_OPEN_PASTE = "dev.gyattodash.app.OPEN_PASTE_DASHBOARD"
        private const val EXTRA_OPEN_DASHBOARD = "dev.gyattodash.app.OPEN_DASHBOARD"
        private const val EXTRA_OPEN_DEFINITIONS = "dev.gyattodash.app.OPEN_DEFINITIONS"
        internal const val EXTRA_OPEN_AI_AUTHORING = "dev.gyattodash.app.OPEN_AI_AUTHORING"
        private const val STATE_OPEN_AI_AUTHORING =
            "dev.gyattodash.app.STATE_OPEN_AI_AUTHORING"

        /** Opens MainActivity directly on the full-screen Paste dashboard JSON flow. */
        fun pasteIntent(context: Context): Intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_OPEN_PASTE, true)
        }

        /** Opens MainActivity on one library dashboard (e.g. saved from a standalone chat card). */
        fun openDashboardIntent(context: Context, entryId: String): Intent =
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_OPEN_DASHBOARD, entryId)
            }

        /** Opens MainActivity on Settings → Definitions (from a standalone authoring prompt). */
        fun definitionsIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_OPEN_DEFINITIONS, true)
            }

        /** Opens MainActivity on Settings → AI authoring page (issue #171). */
        fun aiAuthoringIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_OPEN_AI_AUTHORING, true)
            }
    }
}

/**
 * One destination slot of the shell. Inactive destinations stay composed so AI
 * chat streaming and home search state survive switches; focus is dropped
 * when a slot hides.
 *
 * Hidden tabs stay at full size with alpha 0 and input/semantics cleared rather
 * than collapsing to `Modifier.size(0.dp)`: measuring a whole hidden tab at
 * zero width can hand its Material components a negative maxWidth constraint
 * (the crash class in #105). Compose honours the system animator duration
 * scale, so reduced-motion settings collapse the transition automatically.
 */
@Composable
private fun TabSlot(
    active: Boolean,
    direction: Int,
    /** A live destination composed lazily (the AI screen) fades in on its first mount. */
    enterOnFirstMount: Boolean = false,
    content: @Composable () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    LaunchedEffect(active) {
        if (!active) focusManager.clearFocus()
    }
    val density = LocalDensity.current
    val slidePx = with(density) { 24.dp.toPx() }
    val startVisible = active && !enterOnFirstMount
    val visibilityAlpha = remember { Animatable(if (startVisible) 1f else 0f) }
    val slideProgress = remember { Animatable(if (startVisible) 1f else 0f) }
    var slideSign by remember { mutableStateOf(if (startVisible) 0 else direction) }
    // Once a hidden tab has finished fading out, place it outside the window
    // while keeping its full-size measure (issue #105). A full-size inert tab
    // left in place still carries an input-clearing pointerInput node, which
    // can shadow the full-screen dashboard's WebView against dashboard gestures
    // such as the swipe-down chrome reveal; offscreen placement cannot hit.
    var hiddenOffscreen by remember { mutableStateOf(!active) }

    LaunchedEffect(active) {
        if (active) {
            hiddenOffscreen = false
            if (visibilityAlpha.value >= 1f && slideProgress.value >= 1f) {
                return@LaunchedEffect
            }
            slideSign = direction
            coroutineScope {
                launch {
                    visibilityAlpha.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = 210,
                            delayMillis = 60,
                            easing = FastOutSlowInEasing,
                        ),
                    )
                }
                launch {
                    slideProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = 260,
                            easing = FastOutSlowInEasing,
                        ),
                    )
                }
            }
        } else {
            slideSign = -direction
            coroutineScope {
                launch {
                    visibilityAlpha.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(
                            durationMillis = 110,
                            easing = FastOutLinearInEasing,
                        ),
                    )
                }
                launch {
                    slideProgress.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(
                            durationMillis = 190,
                            easing = FastOutLinearInEasing,
                        ),
                    )
                }
            }
            hiddenOffscreen = true
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    placeable.place(
                        x = tabSlotPlacementX(
                            active = active,
                            hiddenOffscreen = hiddenOffscreen,
                            widthPx = placeable.width,
                        ),
                        y = 0,
                    )
                }
            }
            .clipToBounds()
            .zIndex(if (active) 1f else 0f)
            .graphicsLayer {
                alpha = visibilityAlpha.value
                translationX = (1f - slideProgress.value) * slideSign * slidePx
            }
            // Keep hidden tabs laid out at full size (issue #105) without
            // rasterizing their content once their fade-out has finished.
            .drawWithContent {
                if (visibilityAlpha.value > 0f) drawContent()
            }
            .then(
                if (!active) {
                    Modifier
                        .clearAndSetSemantics {}
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                        }
                } else {
                    Modifier
                },
            ),
    ) {
        content()
    }
}

/**
 * Swaps a full-screen surface in over the shell with a brief Material
 * fade-through: an opaque scrim in the surface's own background colour fades
 * out while the surface is already composed underneath. The fade is a Compose
 * overlay, never an alpha/scale transform on the dashboard WebView, so the
 * AndroidView keeps painting, measuring and hit-testing exactly as before; the
 * return to Dashboards home is the [TabSlot]'s own fade/slide.
 */
@Composable
private fun FullScreenReveal(scrim: Color, content: @Composable () -> Unit) {
    val reveal = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        reveal.animateTo(
            targetValue = 0f,
            animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        )
    }
    Box(modifier = Modifier.fillMaxSize()) {
        content()
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = reveal.value }
                .background(scrim),
        )
    }
}

private fun crashBannerText(report: String): String =
    "The last run crashed:\n" + report.lineSequence().take(6).joinToString("\n")

/**
 * Launch-time store maintenance, run on Dispatchers.IO before entries or
 * definitions are read (issue #107): legacy thaw migration, factory gauge
 * seeding, bundled definition and dashboard seeding and definition-link
 * migration.
 */
private fun prepareLibrary(context: Context, store: LibraryStore) {
    store.sweepAtLaunch()
    // ADR 0004's one-time upgrade: every frozen <id>.gdash +
    // <id>.overrides.json pair thaws into documents with its patches
    // baked in. Idempotent and interrupt-safe, so it runs at every
    // launch and only acts when the old files are still there. Every skip
    // is logged with its reason: a silently skipped entry is a dashboard
    // the user will find frozen on the next launch with no explanation.
    val migration = runCatching { store.migrate() }
        .onFailure { Diag.event("library", "migration failed: $it") }
        .getOrNull()
    migration?.migrated?.forEach { id ->
        Diag.event("library", "migrated $id")
    }
    migration?.skipped?.forEach { skip ->
        Diag.event("library", "migration skipped ${skip.id}: ${skip.reason}")
    }
    // Issue #68: every launch seeds the curated factory gauges, filling
    // only missing files. Never overwrites a factory file or a user copy;
    // a damaged asset is logged and skipped rather than aborting launch.
    val seeded = runCatching { FactoryGauges.seed(context, store) }
        .onFailure { Diag.event("palette", "factory gauge seeding failed: $it") }
        .getOrNull()
    seeded?.added?.forEach { id -> Diag.event("palette", "seeded factory gauge $id") }
    seeded?.refused?.forEach { (id, why) ->
        Diag.event("palette", "factory gauge $id refused: $why")
    }
    // Spec #98: seed the bundled Speeduino definition (fill-missing only)
    // and link existing unlinked dashboards to matching stored definitions.
    runCatching { BundledDefinitions.seed(context, store.definitions) }
        .onFailure { Diag.event("definitions", "bundled definition seeding failed: $it") }
        .getOrNull()
        ?.let { report ->
            report.added.forEach { id -> Diag.event("definitions", "seeded bundled definition $id") }
            report.refused.forEach { (name, why) ->
                Diag.event("definitions", "bundled definition $name refused: $why")
            }
        }
    // Bundled starter dashboards (Z31_NB): installed through the ordinary
    // import/thaw path, fill-missing only. Seeded after definitions so each
    // new entry can resolve its definition link immediately.
    runCatching { BundledDashboards.seed(context, store) }
        .onFailure { Diag.event("library", "bundled dashboard seeding failed: $it") }
        .getOrNull()
        ?.let { report ->
            report.added.forEach { id -> Diag.event("library", "seeded bundled dashboard $id") }
            report.refused.forEach { (name, why) ->
                Diag.event("library", "bundled dashboard $name refused: $why")
            }
        }
    runCatching { store.migrateDefinitionLinks() }
        .onFailure { Diag.event("definitions", "definition link migration failed: $it") }
        .getOrNull()
        ?.takeIf { it > 0 }
        ?.let { count -> Diag.event("definitions", "linked $count dashboard(s) to stored definitions") }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun App(
    store: LibraryStore,
    settings: Settings,
    authoringConfig: LlmProviderConfig?,
    onAuthoringConfig: (LlmProviderConfig) -> Unit,
    authoringProfiles: AuthoringProfilesState?,
    authoringProfilesUnavailable: Boolean,
    authoringProfileActions: AuthoringProfileActions,
    activity: ComponentActivity,
    onSettings: (Settings) -> Unit,
    authoringState: AuthoringHostState,
    openPasteRequest: MutableState<Boolean> = remember { mutableStateOf(false) },
    openEntryRequest: MutableState<String?> = remember { mutableStateOf(null) },
    openDefinitionsRequest: MutableState<Boolean> = remember { mutableStateOf(false) },
    openAiAuthoringRequest: MutableState<Boolean> = remember { mutableStateOf(false) },
    definitionFetcher: DefinitionFetcher = remember { UrlConnectionDefinitionFetcher() },
) {
    // The index and thumbnails are read off the main thread (issue #107);
    // libraryLoaded keeps the home tab from flashing "No dashboards yet"
    // while the first read is in flight.
    var entries by remember { mutableStateOf<List<LibraryEntry>>(emptyList()) }
    var libraryLoaded by remember { mutableStateOf(false) }
    var storeReady by remember { mutableStateOf(false) }
    // Per-entry state so one rendered thumbnail recomposes only its own row;
    // deleted entry keys are pruned when the reloaded index lands (issue #107).
    val thumbnailRevisions = remember { mutableStateMapOf<String, MutableState<Int>>() }
    // Cold launch lands on Dashboards home (issue #46); opening still uses
    // the library state switch below rather than a navigation library.
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    // Dashboard close is a two-step fade-through scrim instead of an alpha or
    // scale transform on the dashboard WebView (transforming the AndroidView
    // layer is unsafe and can flicker on re-raster). The close request is
    // saveable so a rotation during the fade restarts and still clears openId
    // instead of stranding the dashboard open; after clear, the same scrim
    // fades off the returning tab. Touches are consumed only while the
    // dashboard is still closing, not while the revealed tab is tappable. Back
    // while closing re-enters onBack, which ignores an in-flight close; any
    // unsaved-changes dialog stays inside DashboardScreen before onBack runs.
    var closingId by rememberSaveable { mutableStateOf<String?>(null) }
    var closeReveal by remember { mutableStateOf(false) }
    val closeScrim = remember { Animatable(0f) }
    var selectedTab by rememberSaveable { mutableStateOf(AppTab.Dashboards) }
    // Previous top-level tab for the shared-axis transition direction. A
    // dashboard open/close or a full-screen takeover leaves selectedTab alone,
    // so those fades carry direction 0; only an actual tab switch slides.
    var lastTab by remember { mutableStateOf(selectedTab) }
    val tabDirection = tabTransitionDirection(lastTab, selectedTab)
    SideEffect { lastTab = selectedTab }
    var aiVisited by rememberSaveable { mutableStateOf(false) }
    // AI entry gating (issue #171): a tap while profiles are still loading is
    // deferred here; once loaded the decision opens, auto-selects or prompts.
    var pendingAiOpen by rememberSaveable { mutableStateOf(false) }
    var aiSetupPromptOpen by rememberSaveable { mutableStateOf(false) }
    // Set when an external AI-authoring request must reveal Settings after an
    // open dashboard finishes its normal close fade (issue #171).
    var openAiAuthoringAfterDashboard by rememberSaveable { mutableStateOf(false) }
    // Dashboard leave routing for the external request (saveable across recreate).
    var dashboardExternalLeaveActive by rememberSaveable { mutableStateOf(false) }
    var dashboardExternalLeaveToken by rememberSaveable { mutableStateOf(0) }
    var newDashboardOpen by rememberSaveable { mutableStateOf(false) }
    var speedDialOpen by rememberSaveable { mutableStateOf(false) }
    var authoringFullScreen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    // A failed export names the gauge and the channel; it is not a snackbar.
    var exportError by remember { mutableStateOf<String?>(null) }
    // The export text waits here for the system's create-document picker: the
    // user names the file and chooses the destination (issue #56). A dismissed
    // picker drops it and writes nothing.
    var pendingExport by remember { mutableStateOf<PendingPreviewExport?>(null) }
    // A re-import waits here for ADR 0004's decision; until answered, the
    // bundle is not installed and dismissing it installs nothing.
    var pendingImport by remember { mutableStateOf<PendingImport?>(null) }
    // Whole-dashboard authoring (issue #73): the full-screen paste editor, its
    // kept text/error, and the staged preview waiting for Accept or Discard.
    var pasteOpen by rememberSaveable { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var pasteError by remember { mutableStateOf<String?>(null) }
    var pasteBusy by remember { mutableStateOf(false) }
    var staged by remember { mutableStateOf<StagedDashboard?>(null) }
    var previewBusy by remember { mutableStateOf(false) }
    var previewMessage by remember { mutableStateOf<String?>(null) }
    var previewMessageIsError by remember { mutableStateOf(true) }
    var pendingPreviewSave by remember { mutableStateOf<PendingPreviewExport?>(null) }
    // A crash in the car has no adb: home shows the previous report until
    // dismissed, and its dismiss clears CrashLog. Ordinary messages never
    // touch CrashLog (overhaul phase 1A note); they are snackbars below.
    var crashBanner by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var conversionNotice by remember { mutableStateOf<ConversionSummaryNotice?>(null) }
    var pendingUndo by remember { mutableStateOf<PendingUndo?>(null) }
    var crashLogEpoch by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    // Single-worker, coalesced index reloads (issue #107): only the newest read
    // publishes, concurrent requests share one trailing read, and failures end
    // the loading state with the current entries plus a user-visible message.
    val reloader = remember(store) {
        LibraryEntryReloader(
            read = { withContext(Dispatchers.IO) { store.entries() } },
            publish = { outcome ->
                when (outcome) {
                    is LibraryReloadOutcome.Loaded -> {
                        entries = outcome.entries
                        libraryLoaded = true
                        val liveIds = outcome.entries.mapTo(HashSet()) { it.id }
                        thumbnailRevisions.keys.retainAll { it in liveIds }
                    }
                    is LibraryReloadOutcome.Failed -> {
                        libraryLoaded = true
                        message = outcome.message
                    }
                }
            },
        )
    }
    // Spec #98 Ticket B: Settings → Definitions, the connected ECU's reported
    // signature and the mismatch offer (never silently switching the active definition).
    val definitionUpdateStore = remember(context) {
        DefinitionUpdateStore(File(context.filesDir, "definitions"))
    }
    var definitionsOpen by rememberSaveable { mutableStateOf(false) }
    var definitionsRevision by remember { mutableStateOf(0) }
    var definitionsAutoAdd by remember { mutableStateOf<String?>(null) }
    var connectedSignature by remember { mutableStateOf<String?>(null) }
    var definitionsById by remember { mutableStateOf<Map<String, EcuDefinition>>(emptyMap()) }
    var activeDefinition by remember { mutableStateOf<EcuDefinition?>(null) }
    var mismatchDecision by remember { mutableStateOf<ConnectedDecision?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var appResumed by remember {
        mutableStateOf(
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
        )
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> appResumed = true
                Lifecycle.Event.ON_PAUSE -> appResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Issue #104: library thumbnails render from stored documents off the
    // library screen, not from a timed capture of the live dashboard surface.
    // Hidden/backgrounded tabs pause rendering so offscreen WebViews do not
    // compete with the visible tab (issue #107).
    LibraryThumbnailEffects(
        store = store,
        entries = entries,
        visible = storeReady &&
            selectedTab == AppTab.Dashboards &&
            appResumed &&
            openId == null &&
            !pasteOpen &&
            staged == null &&
            !definitionsOpen &&
            !authoringFullScreen,
        backgroundArgb = MaterialTheme.colorScheme.background.toArgb(),
        onChanged = { id ->
            val revision = thumbnailRevisions.getOrPut(id) { mutableStateOf(0) }
            revision.value += 1
        },
    )

    LaunchedEffect(reloader) { reloader.run() }

    suspend fun reloadEntries() {
        if (!storeReady) return
        reloader.reload()
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { prepareLibrary(context, store) }
        definitionsRevision += 1
        storeReady = true
    }
    LaunchedEffect(selectedTab) {
        if (selectedTab == AppTab.AI) aiVisited = true
    }
    LaunchedEffect(settings.activeDefinitionId, definitionsRevision, storeReady) {
        if (!storeReady) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            val all = runCatching { store.definitions.definitions(includeHidden = true) }
                .getOrDefault(emptyList())
            all to ActiveDefinition.resolve(settings.activeDefinitionId, all)
        }
        definitionsById = loaded.first.associateBy { it.id }
        activeDefinition = loaded.second
    }
    LaunchedEffect(
        connectedSignature,
        settings.activeDefinitionId,
        definitionsRevision,
        storeReady,
    ) {
        if (!storeReady) return@LaunchedEffect
        val signature = connectedSignature?.trim()?.takeIf { it.isNotEmpty() }
        if (signature == null) {
            mismatchDecision = null
        } else {
            val decision = withContext(Dispatchers.IO) {
                val all = runCatching { store.definitions.definitions(includeHidden = true) }
                    .getOrDefault(emptyList())
                DefinitionAcquisition.decide(signature, all, settings.activeDefinitionId)
            }
            mismatchDecision = decision.takeIf { it.needsOffer }
        }
    }
    val reportConnectedSignature: (String?) -> Unit = { signature ->
        val clean = signature?.trim()?.takeIf { it.isNotEmpty() }
        if (connectedSignature != clean) connectedSignature = clean
    }
    // The first entries read runs unconditionally once launch maintenance is
    // ready (so a restored open dashboard resolves instead of stranding home
    // on a spinner); returning to the visible Dashboards list keeps the Spec
    // #93 resume refresh (covers standalone AuthoringActivity accepts).
    LaunchedEffect(
        selectedTab,
        appResumed,
        openId,
        pasteOpen,
        staged?.stagedId,
        storeReady,
    ) {
        val initial = LibraryRefreshPolicy.shouldLoadInitial(storeReady, libraryLoaded)
        val returning = LibraryRefreshPolicy.shouldRefreshOnReturn(
            selectedTab = selectedTab,
            resumed = appResumed,
            dashboardOpen = openId != null,
            pasteOpen = pasteOpen,
            stagedPreview = staged != null,
        )
        if (storeReady && (initial || returning)) reloadEntries()
    }
    // Re-read the crash report when returning to the home tab so a crash log
    // cleared from Settings → Diagnostics does not leave a stale banner. Keyed
    // on the crash-log epoch so a dismissed clear cannot be re-read stale on a
    // fast tab switch; a stale in-flight read is dropped.
    LaunchedEffect(selectedTab, openId, pasteOpen, staged?.stagedId, crashLogEpoch) {
        if (selectedTab == AppTab.Dashboards && openId == null && !pasteOpen && staged == null) {
            val epoch = crashLogEpoch
            val report = withContext(Dispatchers.IO) { CrashLog.read(context) }
            if (crashLogEpoch == epoch) crashBanner = report?.let(::crashBannerText)
        }
    }
    LaunchedEffect(openPasteRequest.value, storeReady) {
        if (!storeReady) return@LaunchedEffect
        if (openPasteRequest.value) {
            pasteOpen = true
            pasteError = null
            openPasteRequest.value = false
        }
    }
    LaunchedEffect(openDefinitionsRequest.value, storeReady) {
        if (!storeReady) return@LaunchedEffect
        if (openDefinitionsRequest.value) {
            definitionsOpen = true
            openDefinitionsRequest.value = false
        }
    }
    // An external open-AI-authoring request (setup prompt primary action or
    // standalone AuthoringActivity redirect) switches to Settings; SettingsScreen
    // consumes the request into its AI authoring page state (#171). An open
    // dashboard is never force-closed: DashboardScreen routes the leave through
    // its normal Save / Discard / Stay guard first.
    val dashboardEntryOpen = openId != null && entries.any { it.id == openId }
    LaunchedEffect(
        openAiAuthoringRequest.value,
        staged?.stagedId,
        dashboardEntryOpen,
        closingId != null,
        pasteOpen,
    ) {
        if (!openAiAuthoringRequest.value) return@LaunchedEffect
        val plan = planAiAuthoringRedirect(
            dashboardRendered = dashboardEntryOpen && staged == null && !pasteOpen,
            dashboardClosing = closingId != null,
            stagedPreviewOpen = staged != null,
            requestPending = dashboardExternalLeaveActive || openAiAuthoringAfterDashboard,
        )
        when (plan) {
            AiAuthoringRedirectPlan.AlreadyPending -> Unit
            // Wait for the staged preview to resolve (Accept/Discard); the key
            // change re-evaluates this request once it closes.
            AiAuthoringRedirectPlan.DeferStagedPreview -> Unit
            AiAuthoringRedirectPlan.RequestDashboardLeave -> {
                definitionsOpen = false
                dashboardExternalLeaveActive = true
                dashboardExternalLeaveToken += 1
            }
            AiAuthoringRedirectPlan.AfterDashboardClose -> {
                openAiAuthoringAfterDashboard = true
            }
            AiAuthoringRedirectPlan.OpenSettingsNow -> {
                pasteOpen = false
                definitionsOpen = false
                if (!dashboardEntryOpen && staged == null) selectedTab = AppTab.Settings
            }
        }
    }
    LaunchedEffect(openId, closingId, openAiAuthoringAfterDashboard) {
        if (openAiAuthoringAfterDashboard && openId == null && closingId == null) {
            openAiAuthoringAfterDashboard = false
            dashboardExternalLeaveActive = false
            selectedTab = AppTab.Settings
        }
    }
    fun openAiTab() {
        // Compose AI in the same frame as the switch so its first visit enters
        // with the shared-axis motion.
        if (selectedTab != AppTab.AI) aiVisited = true
        selectedTab = AppTab.AI
    }
    fun applyAiEntryDecision(decision: AuthoringEntryDecision) {
        when (decision) {
            AuthoringEntryDecision.Open -> openAiTab()
            is AuthoringEntryDecision.SelectFirstUsable -> {
                authoringProfileActions.select(decision.profileId)
                openAiTab()
            }
            AuthoringEntryDecision.ShowSetupPrompt -> aiSetupPromptOpen = true
        }
    }
    LaunchedEffect(pendingAiOpen, authoringProfiles, authoringProfilesUnavailable) {
        if (!pendingAiOpen) return@LaunchedEffect
        val decision = AuthoringEntryDecision.whenLoaded(
            profiles = authoringProfiles,
            unavailable = authoringProfilesUnavailable,
        ) ?: return@LaunchedEffect
        pendingAiOpen = false
        applyAiEntryDecision(decision)
    }
    LaunchedEffect(openEntryRequest.value, storeReady) {
        if (!storeReady) return@LaunchedEffect
        val id = openEntryRequest.value ?: return@LaunchedEffect
        reloadEntries()
        if (entries.any { it.id == id }) {
            staged = null
            pasteOpen = false
            selectedTab = AppTab.Dashboards
            openId = id
            scope.launch(Dispatchers.IO) { store.markOpened(id) }
        } else {
            message = "That dashboard could not be opened."
        }
        openEntryRequest.value = null
    }
    // Transient feedback messages are snackbars; CrashLog is untouched.
    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(text)
        if (message == text) message = null
    }
    // Delete Undo: a newer delete cancels/replaces the previous snackbar and
    // owns its token; the older token stays safely in the durable trash and
    // is swept at next store init (phase 1A semantics).
    LaunchedEffect(pendingUndo) {
        val undo = pendingUndo ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = "Deleted \"${undo.name}\"",
            actionLabel = "Undo",
            withDismissAction = true,
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) {
            scope.launch {
                val restored = withContext(Dispatchers.IO) { store.restoreDeleted(undo.token) }
                reloadEntries()
                message = when (restored) {
                    is RestoreResult.Ok -> "Restored \"${restored.entry.name}\"."
                    is RestoreResult.Failed -> restored.message
                }
            }
        }
        if (pendingUndo == undo) pendingUndo = null
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (!storeReady) {
            // A recreated activity can deliver a picker result before launch
            // store maintenance finishes; refuse rather than interleave.
            message = "The library is still loading. Import the bundle again."
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) { store.import(uri, context.contentResolver) }
            reloadEntries()
            when (result) {
                is ImportResult.Ok ->
                    message = if (result.replaced) {
                        "Updated \"${result.entry.name}\"."
                    } else {
                        "Imported \"${result.entry.name}\"."
                    }
                is ImportResult.Failed -> message = result.message
                is ImportResult.NeedsDecision -> pendingImport = result.pending
            }
        }
    }

    // Issue #56: the Export action saves through the system's create-document
    // picker, so the user renames the file and picks somewhere the Files app
    // can show — Downloads, Drive, anywhere the picker offers. A dismissed
    // picker writes nothing and says nothing.
    val exportSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val pending = pendingExport
        pendingExport = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (pending == null) {
            // The process was recreated while the picker was open, so the text
            // is gone: writing now would leave an empty document behind.
            message = "The export was interrupted before it could be written. " +
                "Export the dashboard again."
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { store.exportTo(uri, context.contentResolver, pending.text) }
            }
            saved.onSuccess {
                Diag.event("export", "saved \"${pending.name}\" to $uri")
                // The unresolved-channel banner is unchanged and lands here, on
                // the file that actually exists; a cancelled picker never shows
                // it because no file was written.
                unresolvedMessage(pending.name, pending.unresolved)?.let { message = it }
            }.onFailure {
                Diag.event("export", "saving \"${pending.name}\" failed: ${it.message}")
                exportError = "The export could not be saved: ${it.message}"
            }
        }
    }

    // Spec #93: Save to device for a staged dashboard preview. The text is
    // produced by the staged-aware export API and streamed to the picker's Uri;
    // feedback lands on the preview overlay that asked for it.
    val stagedPreviewSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val pending = pendingPreviewSave
        pendingPreviewSave = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (pending == null) {
            previewMessage = "The export was interrupted before it could be written. " +
                "Save the preview again."
            previewMessageIsError = true
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val saved = writePreviewExportToUri(context.contentResolver, uri, pending)
            saved.onSuccess {
                previewMessage = previewSavedMessage(pending)
                previewMessageIsError = false
            }.onFailure {
                previewMessage = previewSaveFailedMessage("preview", it)
                previewMessageIsError = true
            }
        }
    }

    // The authoring skill's Save-to-Files text waits here while the system's
    // create-document picker names and places `gyatt-authoring-skill.md`. A
    // dismissed picker drops it and writes nothing (the dash export pattern).
    var pendingSkillText by remember { mutableStateOf<String?>(null) }
    val skillSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri ->
        val pending = pendingSkillText
        pendingSkillText = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (pending == null) {
            message = "The skill export was interrupted before it could be written. " +
                "Save the authoring skill again."
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: error("The chosen location could not be opened.")
                    stream.use { it.write(pending.toByteArray(Charsets.UTF_8)) }
                }
            }
            saved.onSuccess {
                Diag.event("export", "saved authoring skill to $uri")
                message = "Saved \"${AuthoringPack.SUGGESTED_NAME}\"."
            }.onFailure {
                Diag.event("export", "saving the authoring skill failed: ${it.message}")
                message = "The authoring skill could not be saved: ${it.message}"
            }
        }
    }

    val onSaveAuthoringSkill: () -> Unit = {
        val text = authoringState.skillPrompt
        if (text == null) {
            message = "The authoring skill could not be read."
        } else {
            pendingSkillText = text
            runCatching { skillSaver.launch(AuthoringPack.SUGGESTED_NAME) }
                .onFailure {
                    pendingSkillText = null
                    message = "There is no file picker to save the skill: ${it.message}"
                }
        }
    }
    val onShareAuthoringSkill: () -> Unit = {
        val text = authoringState.skillPrompt
        if (text == null) {
            message = "The authoring skill could not be read."
        } else {
            runCatching {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, AuthoringPack.SHARE_SUBJECT)
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                context.startActivity(Intent.createChooser(send, "Share authoring skill"))
            }.onFailure {
                message = "Could not open the share sheet: ${it.message}"
            }
        }
    }
    val onPasteDashboard: () -> Unit = {
        if (storeReady) {
            pasteOpen = true
            pasteError = null
        }
    }

    val resolveReimport: (PendingImport, ReimportChoice) -> Unit = { pending, choice ->
        if (storeReady) {
            pendingImport = null
            scope.launch {
                val result = withContext(Dispatchers.IO) { store.resolve(pending, choice) }
                reloadEntries()
                message = when (result) {
                    is ImportResult.Ok ->
                        if (choice == ReimportChoice.KeepBoth) {
                            "Imported \"${result.entry.name}\" as a separate dashboard."
                        } else {
                            "Updated \"${result.entry.name}\"."
                        }
                    is ImportResult.Failed -> result.message
                    is ImportResult.NeedsDecision -> "The import could not be completed."
                }
            }
        }
    }

    val duplicateEntry: (LibraryEntry) -> Unit = { entry ->
        if (storeReady) {
            scope.launch {
                val result = withContext(Dispatchers.IO) { store.duplicate(entry.id) }
                reloadEntries()
                message = when (result) {
                    is DuplicateResult.Ok -> "Duplicated as \"${result.entry.name}\"."
                    is DuplicateResult.Failed -> result.message
                }
            }
        }
    }
    val deleteEntry: (LibraryEntry) -> Unit = { entry ->
        if (storeReady) {
            scope.launch {
                val result = withContext(Dispatchers.IO) { store.deleteForUndo(entry.id) }
                reloadEntries()
                when (result) {
                    is DeleteResult.Ok -> pendingUndo = latestPendingUndo(
                        pendingUndo,
                        PendingUndo(token = result.token, entryId = entry.id, name = entry.name),
                    )
                    is DeleteResult.Failed -> message = result.message
                }
            }
        }
    }

    val open = openId?.let { id -> entries.firstOrNull { it.id == id } }
    // Which surface the opened DashboardScreen reports (viewer, edit mode or an
    // in-dashboard full-screen overlay); shell/overlay branches take precedence.
    var dashboardSurface by remember(open?.id) {
        mutableStateOf(OrientationSurface.DashboardViewer)
    }
    // The edit target's window lock (Spec #112): an explicit Portrait/Landscape
    // tap or Stay keeps the window in that orientation while the target is
    // selected; null follows the sensor. Leaving edit clears it.
    var editOrientationLock by remember(open?.id) { mutableStateOf<String?>(null) }

    // Fade the closing scrim over the still-live dashboard, then clear the
    // dashboard composition atomically and let the reveal effect fade the
    // scrim off the returning tab. The id guard keeps a stale close (or a
    // reopened dashboard) from clearing the wrong entry.
    LaunchedEffect(closingId, open?.id) {
        val closing = closingId ?: return@LaunchedEffect
        if (open?.id != closing) {
            closingId = null
            return@LaunchedEffect
        }
        closeScrim.snapTo(0f)
        closeScrim.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 140, easing = FastOutLinearInEasing),
        )
        if (closingId == closing) {
            closingId = null
            openId = null
            // The dashboard's link is gone with the surface: a signature it
            // reported is no longer a live connected ECU.
            reportConnectedSignature(null)
            selectedTab = AppTab.Dashboards
            closeReveal = true
            // Returning refreshes entries; invalidated thumbnails re-render
            // from the stored documents while the library is visible.
            reloadEntries()
        }
    }
    LaunchedEffect(closeReveal) {
        if (!closeReveal) return@LaunchedEffect
        closeScrim.animateTo(
            targetValue = 0f,
            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        )
        closeReveal = false
    }
    // A quick reopen supersedes the tab reveal; the dashboard's own reveal
    // takes over immediately instead of stacking two scrims.
    LaunchedEffect(openId) {
        if (openId != null && closeReveal) {
            closeReveal = false
            closeScrim.snapTo(0f)
        }
    }

    // One activity, two surfaces: opening and closing a dashboard swaps state
    // instead of stacking destinations, so repeated open/Back cycles cannot
    // leave duplicate libraries behind the user (issue #46).
    val activeStaged = staged
    val acceptStaged: () -> Unit = {
        val current = activeStaged
        if (storeReady && current != null && !previewBusy) {
            previewBusy = true
            previewMessage = null
            previewMessageIsError = true
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { store.acceptStaged(current) }.getOrElse {
                            AcceptResult.Failed(
                                it.message ?: "The dashboard could not be accepted.",
                            )
                        }
                    }
                    when (val decision = AcceptNavigation.afterAccept(result)) {
                        is AcceptNavigationDecision.StayOnPreview -> {
                            previewMessage = decision.message
                            previewMessageIsError = true
                        }
                        is AcceptNavigationDecision.OpenAccepted -> {
                            val accepted = (result as AcceptResult.Ok).entry
                            // Upsert the accepted row and navigate now; the
                            // background refresh reconciles without letting a
                            // user leave during a suspending reload reopen it.
                            entries = listAfterUpsert(entries, accepted)
                            if (decision.refreshEntries) scope.launch { reloadEntries() }
                            if (staged?.stagedId == current.stagedId) {
                                staged = null
                                previewMessage = null
                                previewMessageIsError = true
                                pendingPreviewSave = null
                                pasteOpen = false
                                pasteText = ""
                                pasteError = null
                                selectedTab = decision.selectTab
                                openId = decision.entryId
                                scope.launch(Dispatchers.IO) {
                                    store.markOpened(decision.entryId)
                                }
                            }
                        }
                    }
                } finally {
                    // Keep the busy guard until the whole transition is over
                    // so a second Accept cannot race the same staging id.
                    previewBusy = false
                }
            }
        }
    }
    val discardStaged: () -> Unit = {
        val current = activeStaged
        if (storeReady && current != null && !previewBusy) {
            previewBusy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { store.discardStaged(current) }
                    staged = null
                    previewMessage = null
                    previewMessageIsError = true
                    pendingPreviewSave = null
                } finally {
                    previewBusy = false
                }
            }
        }
    }
    val saveStagedPreview: () -> Unit = {
        val current = activeStaged
        if (storeReady && current != null && !previewBusy) {
            previewMessage = null
            previewMessageIsError = true
            scope.launch {
                val exported = withContext(Dispatchers.IO) {
                    store.exportStagedText(current.stagedId)
                }
                when (exported) {
                    is StagedExportResult.Failed -> {
                        previewMessage = exported.message
                        previewMessageIsError = true
                    }
                    is StagedExportResult.Ok -> {
                        val export = exported.export
                        pendingPreviewSave = PendingPreviewExport(
                            name = current.entry.name,
                            text = export.text,
                            unresolved = export.unresolved,
                        )
                        runCatching {
                            stagedPreviewSaver.launch(
                                PreviewActionModel.suggestedFileName(
                                    PreviewDocumentKind.DASHBOARD,
                                    current.entry.name,
                                ),
                            )
                        }.onFailure { error ->
                            pendingPreviewSave = null
                            previewMessage = "There is no file picker to save the preview: ${error.message}"
                            previewMessageIsError = true
                        }
                    }
                }
            }
        }
    }
    val shareStagedPreview: () -> Unit = {
        val current = activeStaged
        if (storeReady && current != null && !previewBusy) {
            previewMessage = null
            previewMessageIsError = true
            scope.launch {
                val shared = withContext(Dispatchers.IO) {
                    runCatching { store.export(current.stagedId) }
                }
                shared.onSuccess { outcome ->
                    runCatching {
                        shareExportedFile(
                            context,
                            outcome.file,
                            current.entry.name,
                            shareChooserTitle(PreviewDocumentKind.DASHBOARD),
                        )
                    }.onSuccess {
                        unresolvedMessage(current.entry.name, outcome.unresolved)?.let {
                            previewMessage = it
                            previewMessageIsError = false
                        }
                    }.onFailure { error ->
                        Diag.event(
                            "export",
                            "sharing \"${current.entry.name}\" failed: ${error.message}",
                        )
                        previewMessage = previewShareFailedMessage("preview", error)
                        previewMessageIsError = true
                    }
                }.onFailure { error ->
                    previewMessage = error.message ?: "The preview could not be exported."
                    previewMessageIsError = true
                }
            }
        }
    }

    // A restored definitions flag waits for launch maintenance before its
    // overlay mounts (definitionsOpen && storeReady below); until then keep
    // the shell visible with its loading state instead of a blank window.
    val definitionsVisible = definitionsOpen && storeReady
    val externalFullScreen = activeStaged != null || pasteOpen || open != null || definitionsVisible
    // isImeVisible is a snapshot-backed insets read (not a one-shot pixel
    // check), so the home FAB reacts as the keyboard animates in and out.
    val imeVisible = WindowInsets.isImeVisible
    val showHomeFab = homeFabVisible(
        selectedTab = selectedTab,
        storeReady = storeReady,
        fullScreen = externalFullScreen || authoringFullScreen,
        imeVisible = imeVisible,
    )
    // The speed dial belongs to the visible home FAB: leaving Dashboards home,
    // entering a full-screen surface or raising the keyboard closes it unused.
    LaunchedEffect(showHomeFab) {
        if (!showHomeFab) speedDialOpen = false
    }
    val openNewDashboardSheet: () -> Unit = {
        if (storeReady) newDashboardOpen = true
    }
    val launchImport: () -> Unit = {
        if (storeReady) {
            picker.launch(
                arrayOf(
                    "application/json",
                    "application/octet-stream",
                    "text/plain",
                    "*/*",
                ),
            )
        }
    }

    // System Back on the AI screen or Settings returns to Dashboards home
    // before leaving the app; a chat's own BackHandler (composed later) wins
    // while it is active. An open speed dial consumes Back first.
    BackHandler(enabled = selectedTab != AppTab.Dashboards && !externalFullScreen && !authoringFullScreen) {
        tabBackTarget(selectedTab)?.let { selectedTab = it }
    }
    BackHandler(enabled = speedDialOpen) {
        speedDialOpen = false
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            // Material 3's SnackbarHost already wraps snackbar content in
            // FadeInFadeOutWithScale (fade + scale enter/exit), so this default
            // host supplies the snackbar motion for Undo and message snackbars
            // without animating per-frame content. Without the retired bottom
            // bar the host itself supplies the navigation-bar and cutout insets,
            // and clears the home FAB while it is showing.
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(
                                WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                            ),
                        )
                        .padding(
                            bottom = if (showHomeFab) HOME_SNACKBAR_FAB_CLEARANCE_DP.dp else 0.dp,
                        ),
                )
            },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding),
            ) {
                TabSlot(
                    active = !externalFullScreen &&
                        !authoringFullScreen &&
                        selectedTab == AppTab.Dashboards,
                    direction = tabDirection,
                ) {
                    LibraryScreen(
                        entries = entries,
                        libraryLoaded = libraryLoaded,
                        definitionsById = definitionsById,
                        activeDefinition = activeDefinition,
                        crashBanner = crashBanner,
                        onDismissCrashBanner = {
                            crashBanner = null
                            scope.launch {
                                withContext(Dispatchers.IO) { CrashLog.clear(context) }
                                // Update state on clear completion and bump the
                                // epoch so a fast tab switch cannot re-read the
                                // stale report or overwrite this clear.
                                crashBanner = null
                                crashLogEpoch += 1
                            }
                        },
                        exportError = exportError,
                        pendingImport = pendingImport,
                        thumbnailFor = { id -> store.thumbnail(id) },
                        thumbnailRevisions = thumbnailRevisions,
                        newDashboardOpen = newDashboardOpen && storeReady,
                        onNewDashboardOpenChange = { newDashboardOpen = it },
                        onDismissExportError = { exportError = null },
                        onChooseReimport = { choice ->
                            pendingImport?.let { resolveReimport(it, choice) }
                        },
                        onDismissReimport = { pendingImport = null },
                        onImport = launchImport,
                        onCreateDashboard = { name ->
                            if (storeReady) {
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        store.create(name, settings.activeDefinitionId)
                                    }
                                    reloadEntries()
                                    message = when (result) {
                                        is CreateResult.Ok -> "Created \"${result.entry.name}\"."
                                        is CreateResult.Failed -> result.message
                                    }
                                }
                            }
                        },
                        onOpenDefinitions = { if (storeReady) definitionsOpen = true },
                        onOpenAi = {
                            // Gate every fresh AI entry on profile readiness
                            // (issue #171); defer while the profile read loads.
                            val decision = AuthoringEntryDecision.whenLoaded(
                                profiles = authoringProfiles,
                                unavailable = authoringProfilesUnavailable,
                            )
                            if (decision == null) {
                                pendingAiOpen = true
                            } else {
                                applyAiEntryDecision(decision)
                            }
                        },
                        onOpenSettings = { selectedTab = AppTab.Settings },
                        onOpen = { entry ->
                            openId = entry.id
                            selectedTab = AppTab.Dashboards
                            scope.launch(Dispatchers.IO) { store.markOpened(entry.id) }
                        },
                        onExport = { entry ->
                            if (storeReady) scope.launch {
                                // The re-bundle is the phone's documents against
                                // the Baseline (ADR 0004). The text is produced
                                // first, so a failure is reported here rather than
                                // after the picker has asked where to put a file
                                // that cannot exist.
                                val exported = withContext(Dispatchers.IO) {
                                    runCatching { store.exportText(entry.id) }
                                }
                                exported.onSuccess { outcome ->
                                    pendingExport = PendingPreviewExport(
                                        name = entry.name,
                                        text = outcome.text,
                                        unresolved = outcome.unresolved,
                                    )
                                    runCatching { exportSaver.launch("${entry.id}.gdash") }
                                        .onFailure {
                                            pendingExport = null
                                            exportError =
                                                "There is no file picker to save the export: ${it.message}"
                                        }
                                }.onFailure {
                                    exportError = it.message ?: "The export failed."
                                }
                            }
                        },
                        onShare = { entry ->
                            if (storeReady) scope.launch {
                                // Issue #57: Share reuses the store's own export
                                // file — `dashboards/exports/<id>.gdash`, which the
                                // FileProvider's root already exposes — so the save
                                // path is untouched and never writes a copy the user
                                // did not choose.
                                val shared = withContext(Dispatchers.IO) {
                                    runCatching { store.export(entry.id) }
                                }
                                shared.onSuccess { outcome ->
                                    runCatching {
                                        shareExportedFile(
                                            context,
                                            outcome.file,
                                            entry.name,
                                            "Share dashboard",
                                        )
                                    }.onFailure {
                                        Diag.event(
                                            "export",
                                            "sharing \"${entry.name}\" failed: ${it.message}",
                                        )
                                        exportError =
                                            "The export could not be shared: ${it.message}"
                                    }
                                    // #55's rule is about the export, not the route: the
                                    // file exists, so what it could not resolve is named.
                                    unresolvedMessage(entry.name, outcome.unresolved)?.let {
                                        message = it
                                    }
                                }.onFailure {
                                    exportError = it.message ?: "The export failed."
                                }
                            }
                        },
                        onRename = { entry, name ->
                            if (storeReady) {
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        store.rename(entry.id, name)
                                    }
                                    // The library sorts by name, so a rename is also a
                                    // re-order: re-read rather than patching the list.
                                    reloadEntries()
                                    message = when (result) {
                                        is RenameResult.Ok -> "Renamed to \"${result.entry.name}\"."
                                        is RenameResult.Failed -> result.message
                                    }
                                }
                            }
                        },
                        onDuplicate = duplicateEntry,
                        onDelete = deleteEntry,
                    )
                }
                if (aiVisited) {
                    TabSlot(
                        active = !externalFullScreen && selectedTab == AppTab.AI,
                        direction = tabDirection,
                        enterOnFirstMount = true,
                    ) {
                        AuthoringHost(
                            state = authoringState,
                            settings = settings,
                            onSettings = onSettings,
                            authoringConfig = authoringConfig,
                            onAuthoringConfig = onAuthoringConfig,
                            authoringProfiles = authoringProfiles,
                            authoringProfilesUnavailable = authoringProfilesUnavailable,
                            authoringProfileActions = authoringProfileActions,
                            active = selectedTab == AppTab.AI && !externalFullScreen,
                            libraryReady = storeReady,
                            onClose = { selectedTab = AppTab.Dashboards },
                            onSaveSkill = onSaveAuthoringSkill,
                            onShareSkill = onShareAuthoringSkill,
                            onPasteDashboard = onPasteDashboard,
                            onFullScreen = { authoringFullScreen = it },
                            onLibraryChanged = {
                                if (storeReady) scope.launch { reloadEntries() }
                            },
                            onOpenDashboard = { entryId ->
                                if (storeReady) {
                                    val snapshot = ShellNavigationSnapshot(
                                        tab = selectedTab,
                                        authoringRoute = authoringState.route,
                                        dashboardId = openId,
                                        pasteOpen = pasteOpen,
                                        stagedId = staged?.stagedId,
                                        definitionsOpen = definitionsOpen,
                                    )
                                    scope.launch {
                                        reloadEntries()
                                        if (snapshot.stillCurrent(
                                                tab = selectedTab,
                                                authoringRoute = authoringState.route,
                                                dashboardId = openId,
                                                pasteOpen = pasteOpen,
                                                stagedId = staged?.stagedId,
                                                definitionsOpen = definitionsOpen,
                                            )
                                        ) {
                                            staged = null
                                            previewMessage = null
                                            previewMessageIsError = true
                                            pendingPreviewSave = null
                                            selectedTab = AppTab.Dashboards
                                            openId = entryId
                                            scope.launch(Dispatchers.IO) {
                                                store.markOpened(entryId)
                                            }
                                        }
                                    }
                                }
                            },
                            onOpenDefinitions = { if (storeReady) definitionsOpen = true },
                        )
                    }
                }
                TabSlot(
                    active = !externalFullScreen &&
                        !authoringFullScreen &&
                        selectedTab == AppTab.Settings,
                    direction = tabDirection,
                ) {
                    SettingsScreen(
                        frameRateFps = settings.frameRateFps,
                        pollHz = settings.pollHz,
                        dynamicColor = settings.dynamicColor,
                        authoringConfig = authoringConfig,
                        authoringProfiles = authoringProfiles,
                        authoringProfilesUnavailable = authoringProfilesUnavailable,
                        authoringProfileActions = authoringProfileActions,
                        onFrameRate = { onSettings(settings.copy(frameRateFps = it)) },
                        onPollHz = { onSettings(settings.copy(pollHz = it)) },
                        onDynamicColor = { onSettings(settings.copy(dynamicColor = it)) },
                        onAuthoringConfig = onAuthoringConfig,
                        onBack = { selectedTab = AppTab.Dashboards },
                        onCrashLogCleared = { crashBanner = null },
                        refreshToken = crashLogEpoch,
                        visible = selectedTab == AppTab.Settings &&
                            !externalFullScreen &&
                            !authoringFullScreen,
                        definitionsEnabled = storeReady,
                        onOpenDefinitions = { if (storeReady) definitionsOpen = true },
                        // Consume the open request only once Settings is actually
                        // visible, so a Stay-cancelled dashboard request never
                        // opens the page behind the user's back (issue #171).
                        openAiAuthoringRequest = openAiAuthoringRequest.value &&
                            selectedTab == AppTab.Settings &&
                            openId == null &&
                            closingId == null &&
                            staged == null &&
                            !pasteOpen &&
                            !definitionsOpen,
                        onAiAuthoringRequestConsumed = { openAiAuthoringRequest.value = false },
                        activeDefinitionSignature = activeDefinition?.signature,
                        unmappedWarningsEnabled = settings.unmappedWarningsEnabled,
                        onUnmappedWarnings = {
                            onSettings(settings.copy(unmappedWarningsEnabled = it))
                        },
                        orientation = settings.orientation,
                        onOrientation = { onSettings(settings.copy(orientation = it)) },
                    )
                }
            }
        }

        // Speed-dial scrim: an outside tap dismisses the dial without acting.
        if (speedDialOpen && showHomeFab) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = "Close dashboard actions",
                    ) {
                        speedDialOpen = false
                    },
            )
        }
        AnimatedVisibility(
            visible = showHomeFab,
            modifier = Modifier.align(Alignment.BottomEnd),
            enter = fadeIn(tween(durationMillis = 180)) + scaleIn(
                initialScale = 0.85f,
                animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            ),
            exit = fadeOut(tween(durationMillis = 120)) + scaleOut(
                targetScale = 0.85f,
                animationSpec = tween(durationMillis = 160, easing = FastOutLinearInEasing),
            ),
        ) {
            Box(
                modifier = Modifier
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(
                            WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                        ),
                    )
                    .padding(16.dp),
            ) {
                HomeSpeedDial(
                    expanded = speedDialOpen,
                    onExpandedChange = { speedDialOpen = it },
                    onNewDashboard = {
                        speedDialOpen = false
                        openNewDashboardSheet()
                    },
                    onImport = {
                        speedDialOpen = false
                        launchImport()
                    },
                )
            }
        }

        if (activeStaged != null) {
            // The staged entry opens read-only on the dashboard screen, without
            // an index row; Accept indexes it and stays on the dashboard,
            // Discard deletes the staged files and returns to the paste screen.
            val opened = remember(activeStaged.stagedId) { store.open(activeStaged.stagedId) }
            FullScreenReveal(scrim = MaterialTheme.colorScheme.surfaceContainerLowest) {
                StagedDashboardPreviewHost(
                    previewKey = activeStaged.stagedId,
                    entry = activeStaged.entry,
                    bundle = (opened as? OpenResult.Ready)?.bundle,
                    bundleJson = (opened as? OpenResult.Ready)?.bundleJson,
                    openError = (opened as? OpenResult.Unreadable)?.message,
                    store = store,
                    settings = settings,
                    onSettings = onSettings,
                    authoringConfig = authoringConfig,
                    onAuthoringConfig = onAuthoringConfig,
                    authoringProfiles = authoringProfiles,
                    authoringProfilesUnavailable = authoringProfilesUnavailable,
                    authoringProfileActions = authoringProfileActions,
                    rawJson = pasteText,
                    headerName = activeStaged.entry.name,
                    readOnly = false,
                    busy = previewBusy,
                    message = previewMessage,
                    messageIsError = previewMessageIsError,
                    warnings = activeStaged.warnings,
                    onAccept = acceptStaged,
                    onDiscard = discardStaged,
                    onSaveToDevice = saveStagedPreview,
                    onShare = shareStagedPreview,
                    activeDefinition = activeDefinition,
                )
            }
        } else if (pasteOpen) {
            PasteDashboardScreen(
                text = pasteText,
                onTextChange = { pasteText = it },
                activeDefinition = activeDefinition,
                error = pasteError,
                busy = pasteBusy || !storeReady,
                onError = { pasteError = it },
                onStage = { text ->
                    if (storeReady) {
                        pasteBusy = true
                        pasteError = null
                        scope.launch {
                            try {
                                val result = withContext(Dispatchers.IO) {
                                    store.stagePasted(text, settings.activeDefinitionId)
                                }
                                when (result) {
                                    is StageResult.Ok -> {
                                        previewMessage = null
                                        previewMessageIsError = true
                                        pendingPreviewSave = null
                                        pasteError = null
                                        staged = result.staged
                                    }
                                    is StageResult.Refused -> pasteError = result.message
                                }
                            } finally {
                                pasteBusy = false
                            }
                        }
                    }
                },
                onOpenDefinitions = { if (storeReady) definitionsOpen = true },
                onBack = {
                    pasteOpen = false
                    pasteError = null
                },
            )
        } else if (open != null) {
            // Opening is a store decision, not a composition one: an unreadable
            // document comes back with its reason and the screen says so.
            val opened = remember(open.id) { store.open(open.id) }
            FullScreenReveal(scrim = MaterialTheme.colorScheme.surfaceContainerLowest) {
                DashboardScreen(
                    entry = open,
                    bundle = (opened as? OpenResult.Ready)?.bundle,
                    bundleJson = (opened as? OpenResult.Ready)?.bundleJson,
                    openError = (opened as? OpenResult.Unreadable)?.message,
                    store = store,
                    settings = settings,
                    onSettings = onSettings,
                    authoringConfig = authoringConfig,
                    onAuthoringConfig = onAuthoringConfig,
                    authoringProfiles = authoringProfiles,
                    authoringProfilesUnavailable = authoringProfilesUnavailable,
                    authoringProfileActions = authoringProfileActions,
                    onBack = {
                        // A repeated Back during the fade-through close is
                        // ignored; the closing effect clears openId and refreshes
                        // the cached library thumbnail once the scrim is opaque.
                        if (closingId == null) {
                            closingId = open.id
                            if (dashboardExternalLeaveActive || openAiAuthoringRequest.value) {
                                openAiAuthoringAfterDashboard = true
                            }
                        }
                    },
                    externalLeaveRequest = if (dashboardExternalLeaveActive && closingId == null) {
                        dashboardExternalLeaveToken
                    } else {
                        0
                    },
                    onExternalLeaveCancelled = {
                        dashboardExternalLeaveActive = false
                        openAiAuthoringAfterDashboard = false
                        openAiAuthoringRequest.value = false
                    },
                    onAspect = { aspect ->
                        // DashboardScreen has already written the durable
                        // orientation-layout override; mirror it in the list.
                        entries = entries.map {
                            if (it.id == open.id) it.copy(aspect = aspect) else it
                        }
                    },
                    onSurfaceChange = { dashboardSurface = it },
                    onEditOrientationLock = { editOrientationLock = it },
                    onEcuSignature = reportConnectedSignature,
                    onOpenDefinitions = { if (storeReady) definitionsOpen = true },
                    activeDefinition = activeDefinition,
                    storedDefinitions = definitionsById.values.toList(),
                    onOpenConverted = { converted, summary ->
                        if (storeReady) {
                            // Navigate in this event (not after a suspending
                            // reload) with the converted row merged so its open
                            // resolves immediately; the refresh reconciles.
                            entries = listAfterUpsert(entries, converted)
                            openId = converted.id
                            selectedTab = AppTab.Dashboards
                            conversionNotice = ConversionSummaryNotice(converted.name, summary)
                            scope.launch(Dispatchers.IO) { store.markOpened(converted.id) }
                            scope.launch { reloadEntries() }
                        }
                    },
                )
            }
        }
        if (closingId != null || closeReveal) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = closeScrim.value }
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                    .then(
                        if (closingId != null) {
                            // Block interaction only while the opaque close is
                            // forming over the still-live WebView; the reveal
                            // phase passes touches through so a quick reopen is
                            // never delayed by the fading scrim.
                            Modifier.pointerInput(closingId) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent().changes.forEach { it.consume() }
                                    }
                                }
                            }
                        } else {
                            Modifier
                        },
                    ),
            )
        }
        if (definitionsVisible) {
            Box(modifier = Modifier.fillMaxSize().zIndex(2f)) {
                DefinitionsFlow(
                    store = store,
                    updateStore = definitionUpdateStore,
                    settings = settings,
                    onSettings = onSettings,
                    fetcher = definitionFetcher,
                    connectedSignature = connectedSignature,
                    autoAddSignature = definitionsAutoAdd,
                    onAutoAddHandled = { definitionsAutoAdd = null },
                    onDefinitionsChanged = { definitionsRevision += 1 },
                    onBack = {
                        definitionsOpen = false
                        definitionsAutoAdd = null
                    },
                )
            }
        }
    }

    mismatchDecision?.let { decision ->
        if (!definitionsVisible) {
            ConnectedMismatchDialog(
                decision = decision,
                onSwitch = { target ->
                    onSettings(settings.copy(activeDefinitionId = target.id))
                    mismatchDecision = null
                    message = "Switched active definition."
                },
                onAdd = {
                    definitionsAutoAdd = decision.signature
                    definitionsOpen = true
                    mismatchDecision = null
                },
                onKeep = { mismatchDecision = null },
                onOpenDefinitions = {
                    definitionsOpen = true
                    mismatchDecision = null
                },
            )
        }
    }

    conversionNotice?.let { notice ->
        ConversionSummaryDialog(
            entryName = notice.entryName,
            summary = notice.summary,
            onDismiss = { conversionNotice = null },
        )
    }

    if (aiSetupPromptOpen) {
        AuthoringSetupPromptDialog(
            onOpenAiAuthoring = {
                aiSetupPromptOpen = false
                openAiAuthoringRequest.value = true
            },
            onDismiss = { aiSetupPromptOpen = false },
        )
    }

    // The Orientation setting locks only the opened library dashboard viewer;
    // shell tabs, edit mode, full-screen overlays, the paste editor and staged
    // previews follow the device sensor. PreviewActivity and AuthoringActivity
    // are separate windows that never request a lock.
    val orientationSurface = when {
        definitionsVisible -> OrientationSurface.DefinitionsOverlay
        activeStaged != null -> OrientationSurface.StagedPreview
        pasteOpen -> OrientationSurface.PasteEditor
        open != null -> dashboardSurface
        else -> OrientationSurface.Shell
    }
    LaunchedEffect(orientationSurface, settings.orientation, editOrientationLock) {
        activity.requestedOrientation = requestedOrientationFor(
            orientationSurface,
            settings.orientation,
            editTargetLock = if (orientationSurface == OrientationSurface.EditMode) {
                editOrientationLock
            } else {
                null
            },
        )
    }
}
