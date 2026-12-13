package dev.gyattodash.app

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.view.WindowManager
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.gyattodash.app.sensors.DeviceSensors
import dev.gyattodash.app.transport.LinkState
import dev.gyattodash.app.transport.LinkSupervisor
import dev.gyattodash.app.transport.PollRate
import dev.gyattodash.app.transport.UsbSerialLink
import dev.gyattodash.app.transport.lossBannerVisible
import dev.gyattodash.app.transport.lossDialogVisible
import dev.gyattodash.app.ui.GaugeSurface
import dev.gyattodash.app.ui.captureThumbnail
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.DocumentStore
import dev.gyattodash.decoder.deviceChannels
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.json.JSONObject

/**
 * Reads the currently displayed page. The host owns page state and advances it
 * on a tap; the visible `.page` wrapper is the one not set to `display: none`.
 * Read-only: this is a probe, not a second page source.
 */
private const val PAGE_INDEX_PROBE = "(function(){var s=document.getElementById('stage');" +
    "if(!s)return -1;for(var i=0;i<s.children.length;i++){" +
    "if(s.children[i].style.display!=='none')return i;}return -1;})()"

@Composable
fun DashboardScreen(
    entry: LibraryEntry,
    bundle: Bundle?,
    bundleJson: String?,
    /** Why the entry could not be read; the screen shows it instead of rendering. */
    openError: String?,
    store: LibraryStore,
    settings: Settings,
    onSettings: (Settings) -> Unit,
    onBack: () -> Unit,
    onOrientation: (String) -> Unit,
    onScale: (String) -> Unit,
) {
    var error by remember { mutableStateOf<String?>(null) }
    val webViewRef = remember { mutableStateOf<WebView?>(null) }
    var captured by remember(entry.id) { mutableStateOf(store.thumbnail(entry.id) != null) }
    var chromeVisible by remember { mutableStateOf(false) }
    val idleState = remember { MutableStateFlow<LinkState>(LinkState.Idle) }
    var serviceStarted by remember { mutableStateOf(false) }
    var testSignalOn by remember { mutableStateOf(TEST_SIGNAL_DEFAULT) }
    var surfaceReady by remember { mutableStateOf(false) }
    var sensorHint by remember { mutableStateOf<String?>(null) }
    // The dash document is the edit surface (ADR 0004): `pending` holds the
    // in-flight drag preview only, and a commit bakes it into dash.json.
    var pending by remember(entry.id) { mutableStateOf(Overrides.EMPTY) }
    var dashJson by remember(entry.id) { mutableStateOf(store.dashJson(entry.id).orEmpty()) }
    var editMode by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var currentPage by remember(entry.id) { mutableStateOf(0) }
    var placed by remember { mutableStateOf<List<PlacedInstance>>(emptyList()) }
    var frame by remember { mutableStateOf<LayoutRect?>(null) }
    var selectedKey by remember { mutableStateOf<String?>(null) }
    var propertiesOpen by remember { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }
    var backgroundOpen by remember { mutableStateOf(false) }
    var backgroundDraft by remember { mutableStateOf<PageBackgroundDraft?>(null) }
    var pendingRemap by remember { mutableStateOf<PendingRemap?>(null) }
    var dirty by remember { mutableStateOf(false) }
    var manipulating by remember { mutableStateOf(false) }
    // The in-flight drag rects, pushed to the host through its geometry-only
    // seam. Empty means "the document is the geometry" — a commit re-pushes
    // the document, and leaving edit mode restores it.
    var layoutPreview by remember(entry.id) { mutableStateOf("") }
    // The poll target is read by the link loop every cycle, so changing it in
    // settings never tears the connection down.
    val pollRate = remember { PollRate() }
    val context = LocalContext.current

    val dashDoc = remember(dashJson) {
        runCatching { Json.parseToJsonElement(dashJson).jsonObject }.getOrNull()
    }
    val documentOverrides = remember(dashJson) {
        dashDoc?.let { DocumentStore.channelOverridesOf(it) }.orEmpty()
    }
    val pendingOverrides = remember(pending) { pending.channelOverrides() }
    // Pending previews replace the same instance's saved binding; every other
    // instance of the same gauge keeps its own. The key keeps the supervisor
    // from being rebuilt on every drag tick: only a binding change reroutes
    // the poll.
    val channelKey = remember(documentOverrides, pendingOverrides) {
        (documentOverrides + pendingOverrides)
            .joinToString("|") { "${it.page}/${it.gauge}=${it.channel}" }
    }
    val channelOverrides = remember(channelKey) {
        val pendingInstances = pendingOverrides.map { it.page to it.gauge }.toSet()
        (documentOverrides.filterNot { (it.page to it.gauge) in pendingInstances } +
            pendingOverrides)
            .distinct()
    }
    val gauges = remember(bundle) { bundle?.gaugeInfo().orEmpty() }
    val catalogue = bundle?.channels?.catalogue.orEmpty()
    // A from-scratch dashboard has no Baseline: nothing to reset to (ADR 0004).
    val hasBaseline = remember(entry.id) { store.hasBaseline(entry.id) }
    // The count is a bundle fact, recorded by the library at import.
    val pageCount = entry.pages
    // The entry's page-frame aspect (ADR 0005): Baseline/manifest, else the
    // orientation fallback. The host maps the frame; the edit overlay reads the
    // same rect back, so both show the same picture.
    val frameAspect = remember(entry.id, entry.orientation) { store.frameAspect(entry) }

    val selected = placed.firstOrNull { it.key == selectedKey }
    val selectedGauge = selected?.let { gauges[it.gaugeRef] }
    val documentInstance = selected?.let { instance ->
        dashDoc?.let { DocumentStore.instanceOf(it, instance.pageId, instance.gaugeRef) }
    }
    val selectedPatch = selected?.let { pending.patch(it.pageId, it.gaugeRef) }
    val selectedBinding = selectedPatch?.channel
        ?: documentInstance?.channelOverride()
        ?: selectedGauge?.channel
    val selectedPreset = selectedPatch?.motion?.preset
        ?: documentInstance?.motionPresetId()
        ?: selectedGauge?.motionPreset
    val authoredChannel = selectedGauge?.channel
    val authoredEntry = authoredChannel?.let { name ->
        catalogue.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
    val authoredUnits = selectedGauge?.units?.takeIf { it.isNotBlank() } ?: authoredEntry?.units
    val authoredInCatalogue = authoredEntry != null
    val deviceNote = if (selected != null && authoredChannel != null && !authoredInCatalogue) {
        "Authored for `$authoredChannel`, which this catalogue does not carry " +
            "(a device channel). Binding a catalogue channel here changes what it listens for."
    } else {
        null
    }

    /**
     * One instance edit, written on commit only.
     *
     * While a gesture runs, the pending patch holds the rect in memory and the
     * host repositions its existing boxes from it (`setLayouts`); the document
     * is neither read nor re-serialised per touch move. On commit the patch is
     * baked into `dash.json` — the document then carries the values directly
     * and the patch layer has nothing left to hold (ADR 0004).
     */
    fun patch(
        pageId: String,
        gaugeRef: String,
        persist: Boolean,
        transform: (InstanceOverride) -> InstanceOverride,
    ) {
        val existing = pending.patch(pageId, gaugeRef) ?: InstanceOverride()
        pending = pending.with(pageId, gaugeRef, transform(existing))
        if (persist) {
            store.patchDash(entry.id, pending.normalized().toJson())
            pending = Overrides.EMPTY
            dashJson = store.dashJson(entry.id).orEmpty()
            dirty = true
        }
    }

    fun enterEdit() {
        // A bundle the migration had to skip renders from its legacy file but
        // has no document to write into, and a torn document cannot be edited
        // either: refuse the edit surface loudly, naming the repair, so an
        // edit can never land in nothing.
        val blocker = store.editBlocker(entry.id)
        if (blocker != null) {
            error = blocker
            return
        }
        chromeVisible = false
        settingsOpen = false
        dirty = false
        editMode = true
    }

    fun exitEdit() {
        editMode = false
        selectedKey = null
        propertiesOpen = false
        pickerOpen = false
        backgroundOpen = false
        if (layoutPreview.isNotEmpty()) {
            // A drag that never committed: the host goes back to the document.
            layoutPreview = ""
            webViewRef.value?.evaluateJavascript(
                "window.GyattHost && GyattHost.setLayouts(null)",
                null,
            )
        }
        if (pending != Overrides.EMPTY) {
            // A gesture that never committed: show the document again.
            pending = Overrides.EMPTY
            dashJson = store.dashJson(entry.id).orEmpty()
        }
        if (dirty) {
            // The library's existing first-load capture regenerates it.
            store.thumbFile(entry.id).delete()
            captured = false
            dirty = false
        }
    }

    /**
     * Opens the Background sheet for the page the host is showing. The host
     * owns page state, so the current index is read back with the same DOM
     * probe the chrome uses; an unreported host falls back to page one.
     */
    fun openBackground() {
        val doc = dashDoc ?: return
        fun show(index: Int) {
            val pageId = pageIdAt(doc, index) ?: pageIdAt(doc, 0) ?: return
            val draft = pageBackgroundOf(doc, pageId) ?: return
            backgroundDraft = draft
            backgroundOpen = true
        }
        val view = webViewRef.value
        if (view == null) {
            show(0)
            return
        }
        view.evaluateJavascript(PAGE_INDEX_PROBE) { raw ->
            show(raw?.trim('"')?.toIntOrNull() ?: 0)
        }
    }

    fun leaveDashboard() {
        if (dirty) {
            store.thumbFile(entry.id).delete()
            captured = false
            dirty = false
        }
        onBack()
    }

    // The supervisor owns the background poll loop and its retries. It is
    // rebuilt only if the dashboard or its remaps change, and it reads the
    // WebView through a ref so a callback never holds a stale view.
    val supervisor = remember(entry.id, bundle, channelOverrides) {
        bundle?.let { loaded ->
            LinkSupervisor(
                context = context,
                bundle = loaded,
                overrides = channelOverrides,
                pollRate = pollRate,
                onValues = { values ->
                    val view = webViewRef.value ?: return@LinkSupervisor
                    val json = JSONObject(values as Map<*, *>).toString()
                    view.post {
                        view.evaluateJavascript(
                            "window.GyattHost && GyattHost.replaceValues($json)",
                            null,
                        )
                    }
                },
            )
        }
    }
    val linkState by (supervisor?.state ?: idleState).collectAsState()

    DisposableEffect(supervisor) {
        onDispose { supervisor?.close() }
    }

    // The stream survives backgrounding once it has been Live. Keep the service
    // through reconnecting and failed; stop it when the link goes idle or the
    // dashboard closes.
    val linkLive = linkState is LinkState.Live
    val linkIdle = linkState is LinkState.Idle
    LaunchedEffect(linkLive, linkIdle, supervisor) {
        if (supervisor == null) return@LaunchedEffect
        when {
            linkLive && !serviceStarted -> {
                LinkService.start(context)
                serviceStarted = true
            }
            linkIdle && serviceStarted -> {
                LinkService.stop(context)
                serviceStarted = false
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { LinkService.stop(context) }
    }

    // Live data wins; otherwise the toggle (pushed by GaugeSurface) chooses
    // between the sweep and the gauges parked at their range minimum. Keyed on
    // the derived mode, not the link state: Live republishes twice a second
    // for the chrome's readout, and every push crosses the bridge into the
    // surface — pushing on each refresh flickered the gauges while connected.
    val surfaceMode = testSignalMode(linkState, testSignalOn)
    LaunchedEffect(surfaceMode, surfaceReady, webViewRef.value) {
        val view = webViewRef.value ?: return@LaunchedEffect
        if (!surfaceReady) return@LaunchedEffect
        val mode = when (surfaceMode) {
            TestSignalMode.Live -> "channels"
            TestSignalMode.Sweep, TestSignalMode.Parked -> "test"
        }
        view.evaluateJavascript("window.GyattHost && GyattHost.setMode('$mode')", null)
    }

    // Settings are live: the poll target reaches the running link on its next
    // cycle, and the frame cap reaches the rAF loop, without a reconnect.
    LaunchedEffect(settings.pollHz) {
        pollRate.hz = settings.pollHz
    }

    LaunchedEffect(settings.frameRateFps, surfaceReady, webViewRef.value) {
        val view = webViewRef.value ?: return@LaunchedEffect
        if (!surfaceReady) return@LaunchedEffect
        val fps: String = settings.frameRateFps?.toString() ?: "null"
        view.evaluateJavascript("window.GyattHost && GyattHost.setFrameRate($fps)", null)
    }

    // The library's picture is taken once the first frames have settled. It is
    // a composition-scoped wait rather than a `postDelayed` on the view: a Back
    // inside the delay would otherwise draw a WebView the surface has already
    // destroyed (GaugeSurface disposes it on the way out).
    LaunchedEffect(surfaceReady) {
        if (!surfaceReady || captured) return@LaunchedEffect
        delay(1_500)
        val view = webViewRef.value ?: return@LaunchedEffect
        captured = captureThumbnail(view, store.thumbFile(entry.id))
    }

    // While the chrome is up, follow the page the host is showing so the
    // indicator can highlight it after a tap-advance. Nothing to do otherwise.
    LaunchedEffect(chromeVisible, editMode, settingsOpen, pageCount, webViewRef.value) {
        val view = webViewRef.value
        if (!chromeVisible || editMode || settingsOpen || pageCount <= 1 || view == null) {
            return@LaunchedEffect
        }
        while (true) {
            view.evaluateJavascript(PAGE_INDEX_PROBE) { raw ->
                val index = raw?.trim('"')?.toIntOrNull()
                if (index != null && index in 0 until pageCount) currentPage = index
            }
            delay(250)
        }
    }

    // The phone's own instruments: a compass bearing and a G-meter, for gauges
    // whose channels no ECU publishes. Started only when the bundle asks for
    // them, and only while the dash is on screen.
    val sensors = remember(entry.id, bundle) {
        val wanted = bundle?.deviceChannels().orEmpty()
        if (wanted.isEmpty()) {
            null
        } else {
            DeviceSensors(
                context = context,
                channels = wanted,
                displayRotation = { screenRotation(context) },
                onValues = { values ->
                    val view = webViewRef.value ?: return@DeviceSensors
                    val json = JSONObject(values as Map<*, *>).toString()
                    view.post {
                        view.evaluateJavascript(
                            "window.GyattHost && GyattHost.setDeviceValues($json)",
                            null,
                        )
                    }
                },
                onHint = { sensorHint = it },
            )
        }
    }

    LifecycleResumeEffect(sensors) {
        sensors?.start()
        onPauseOrDispose { sensors?.stop() }
    }

    // In the car the cable is already in when the dash opens: connect without a
    // tap. Android only asks for USB permission once per device until it is
    // unplugged, so this is a dialog on the first plug after a reconnect.
    LaunchedEffect(supervisor) {
        if (supervisor == null) return@LaunchedEffect
        val attached = runCatching { UsbSerialLink(context).attached() }.getOrDefault(emptyList())
        if (attached.isNotEmpty()) {
            supervisor.onAttached()
        }
    }

    // Plugging the cable in while the dash is open connects; pulling it stops.
    DisposableEffect(supervisor, context) {
        if (supervisor == null) {
            onDispose { }
        } else {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(receiverContext: Context, intent: Intent) {
                    when (intent.action) {
                        UsbManager.ACTION_USB_DEVICE_ATTACHED -> supervisor.onAttached()
                        UsbManager.ACTION_USB_DEVICE_DETACHED -> supervisor.onDetached()
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            onDispose { runCatching { context.unregisterReceiver(receiver) } }
        }
    }

    // The bar is not on screen while driving: a swipe down reveals it, and it
    // puts itself away again so a stray touch cannot leave chrome on the dash.
    LaunchedEffect(chromeVisible) {
        if (chromeVisible) {
            delay(4_000)
            chromeVisible = false
        }
    }

    DashboardWindowEffects()

    // Back's route in one place: a sheet owns Back itself, then settings, then
    // the edit surface, then the dashboard. Leaving the dashboard lands on the
    // library (issue #46) — only the library screen finishes the activity. A
    // car user still cannot lose the dash to a stray gesture while a gauge is
    // selected, and the edit surface still takes two Backs to get out of.
    val back = dashboardBack(
        editMode = editMode,
        editSheetOpen = propertiesOpen || pickerOpen || backgroundOpen || pendingRemap != null,
        settingsOpen = settingsOpen,
        chromeVisible = chromeVisible,
    )
    BackHandler(enabled = back == DashboardBack.CloseSettings) {
        settingsOpen = false
    }
    BackHandler(enabled = back == DashboardBack.LeaveEdit) {
        exitEdit()
    }
    BackHandler(enabled = back == DashboardBack.DismissChrome) {
        chromeVisible = false
    }
    BackHandler(enabled = back == DashboardBack.CloseDashboard) {
        leaveDashboard()
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (bundleJson == null || bundle == null) {
            Text(
                openError ?: "This bundle could not be read.",
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
            )
        } else {
            GaugeSurface(
                modifier = Modifier.fillMaxSize(),
                bundleJson = bundleJson,
                scaleMode = entry.scale,
                frameAspect = frameAspect,
                testSignalOn = testSignalOn,
                onLoaded = {
                    surfaceReady = true
                },
                onError = { error = it },
                onShowChrome = { chromeVisible = true },
                onViewReady = { webViewRef.value = it },
                dashJson = dashJson,
                layoutPreview = layoutPreview,
                editMode = editMode,
                onInstances = { json ->
                    if (editMode && !manipulating) {
                        placed = parseInstances(json)
                        if (placed.none { it.key == selectedKey }) selectedKey = null
                    }
                },
                onFrame = { json -> parseFrame(json)?.let { frame = it } },
            )

            if (editMode) {
                EditOverlay(
                    modifier = Modifier.fillMaxSize(),
                    instances = placed,
                    selectedKey = selectedKey,
                    frame = frame,
                    onSelect = { selectedKey = it },
                    onOpenProperties = {
                        selectedKey = it.key
                        propertiesOpen = true
                    },
                    onManipulating = { manipulating = it },
                    onLayout = { instance, rect, commit ->
                        patch(instance.pageId, instance.gaugeRef, persist = commit) {
                            it.copy(layout = rect)
                        }
                        placed = placed.map {
                            if (it.key == instance.key) it.withLayout(rect) else it
                        }
                        // The drag itself moves the host's boxes through the
                        // geometry-only seam; only a commit sends the document.
                        layoutPreview = if (commit) "" else layoutPreviewFor(instance, rect)
                    },
                )
                EditTopBar(
                    gaugeName = selectedGauge?.name,
                    canReset = hasBaseline &&
                        (pending.pages.isNotEmpty() || store.dashDiffers(entry.id)),
                    onDone = { exitEdit() },
                    onBackground = { openBackground() },
                    onResetAll = {
                        // "Reset all" is now "Reset to Baseline": the whole
                        // dash document (and its gauges) restored from the
                        // imported bundle.
                        store.resetToBaseline(entry.id)
                        pending = Overrides.EMPTY
                        dashJson = store.dashJson(entry.id).orEmpty()
                        dirty = true
                        selectedKey = null
                        propertiesOpen = false
                        pickerOpen = false
                    },
                )
            }
        }

        if (chromeVisible && !editMode) {
            ChromeBar(
                modifier = Modifier.align(Alignment.TopCenter),
                name = entry.name,
                orientation = entry.orientation,
                scale = entry.scale,
                testSignalOn = testSignalOn,
                linkState = linkState,
                expectedSignature = bundle?.iniSignature,
                supervisorReady = supervisor != null,
                running = supervisor?.isRunning == true,
                pageCount = pageCount,
                currentPage = currentPage,
                onBack = { leaveDashboard() },
                onOrientation = { onOrientation(nextOrientation(entry.orientation)) },
                onScale = { onScale(it) },
                onToggleTestSignal = { testSignalOn = !testSignalOn },
                onEdit = { enterEdit() },
                onSettings = { settingsOpen = true },
                onConnect = {
                    if (supervisor?.isRunning == true) {
                        supervisor.stop()
                    } else {
                        error = null
                        supervisor?.retry()
                    }
                },
                onPage = { index ->
                    currentPage = index
                    webViewRef.value?.evaluateJavascript(
                        "window.GyattHost && GyattHost.setPage($index)",
                        null,
                    )
                },
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = 8.dp),
        ) {
            sensorHint?.let { hint ->
                StatusStrip(
                    text = hint,
                    container = MaterialTheme.colorScheme.surfaceContainerHigh,
                    content = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (lossBannerVisible(linkState)) {
                val attempt = (linkState as LinkState.Reconnecting).attempt
                StatusStrip(
                    text = "Reconnecting… (try $attempt)",
                    container = MaterialTheme.colorScheme.tertiaryContainer,
                    content = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            error?.let { message ->
                StatusStrip(
                    text = message,
                    container = MaterialTheme.colorScheme.errorContainer,
                    content = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }

        if (settingsOpen) {
            SettingsScreen(
                frameRateFps = settings.frameRateFps,
                pollHz = settings.pollHz,
                dynamicColor = settings.dynamicColor,
                onFrameRate = { onSettings(settings.copy(frameRateFps = it)) },
                onPollHz = { onSettings(settings.copy(pollHz = it)) },
                onDynamicColor = { onSettings(settings.copy(dynamicColor = it)) },
                onShareDiagnostics = {
                    shareDiagnostics(context) { error = NO_DIAGNOSTICS_MESSAGE }
                },
                onBack = { settingsOpen = false },
            )
        }

        if (lossDialogVisible(linkState)) {
            val failure = linkState as LinkState.Failed
            LinkFailureDialog(
                message = failure.message,
                onRetry = { supervisor?.retry() },
                onShareDiagnostics = {
                    shareDiagnostics(context) { error = NO_DIAGNOSTICS_MESSAGE }
                },
            )
        }

        val sheetInstance = selected
        val sheetGauge = selectedGauge
        if (propertiesOpen && sheetInstance != null && sheetGauge != null) {
            InstancePropertiesSheet(
                gauge = sheetGauge,
                binding = selectedBinding,
                preset = selectedPreset,
                canReset = hasBaseline,
                onDismiss = { propertiesOpen = false },
                onPickChannel = { pickerOpen = true },
                onPreset = { id ->
                    patch(sheetInstance.pageId, sheetInstance.gaugeRef, persist = true) {
                        it.copy(motion = MotionOverride(id))
                    }
                },
                onReset = {
                    // "Reset to Baseline": the Baseline's instance is restored
                    // into the document, and any pending patch disappears.
                    store.resetInstance(entry.id, sheetInstance.pageId, sheetInstance.gaugeRef)
                    pending = pending.without(sheetInstance.pageId, sheetInstance.gaugeRef)
                    dashJson = store.dashJson(entry.id).orEmpty()
                    dirty = true
                    propertiesOpen = false
                },
            )
        }

        if (pickerOpen && sheetInstance != null && sheetGauge != null) {
            ChannelPicker(
                gaugeName = sheetGauge.name,
                channels = catalogue,
                current = selectedBinding,
                deviceNote = deviceNote,
                onDismiss = { pickerOpen = false },
                onPick = { target ->
                    if (authoredInCatalogue && !sameUnits(authoredUnits, target.units)) {
                        pendingRemap = PendingRemap(
                            target = target,
                            message = "authored for ${authoredUnits ?: "no units"}, " +
                                "`${target.name}` is ${target.units ?: "unitless"} — switch anyway?",
                        )
                    } else {
                        patch(sheetInstance.pageId, sheetInstance.gaugeRef, persist = true) {
                            it.copy(channel = target.name)
                        }
                        pickerOpen = false
                    }
                },
            )
        }

        backgroundDraft?.let { draft ->
            if (backgroundOpen) {
                PageBackgroundSheet(
                    draft = draft,
                    onDismiss = { backgroundOpen = false },
                    onApply = { color, image, removeImage ->
                        // One document write: the page background plus (when an
                        // image was imported) its dashboard-owned asset.
                        val imageId = when {
                            image != null -> image.id
                            removeImage -> null
                            else -> draft.imageId
                        }
                        store.setPageBackground(
                            entry.id,
                            draft.pageId,
                            color,
                            imageId,
                            image?.toJson(),
                        )
                        dashJson = store.dashJson(entry.id).orEmpty()
                        dirty = true
                        backgroundOpen = false
                    },
                )
            }
        }

        pendingRemap?.let { pending ->
            RemapWarningDialog(
                pending = pending,
                onConfirm = { target ->
                    if (sheetInstance != null) {
                        patch(sheetInstance.pageId, sheetInstance.gaugeRef, persist = true) {
                            it.copy(channel = target.name)
                        }
                    }
                    pickerOpen = false
                    pendingRemap = null
                },
                onDismiss = { pendingRemap = null },
            )
        }
    }
}

/**
 * One instance's in-flight rect as the host's geometry-only preview payload.
 * Deliberately tiny: it is sent on every touch move, and it never includes the
 * document or its assets.
 */
private fun layoutPreviewFor(instance: PlacedInstance, rect: LayoutRect): String =
    "[" + JSONObject()
        .put("page_id", instance.pageId)
        .put("gauge_ref", instance.gaugeRef)
        .put(
            "layout",
            JSONObject()
                .put("x", rect.x)
                .put("y", rect.y)
                .put("w", rect.w)
                .put("h", rect.h),
        )
        .toString() + "]"

/** Units are compared case-insensitively; absent means "no units" on both sides. */
private fun sameUnits(a: String?, b: String?): Boolean {
    val left = a?.trim()?.lowercase().orEmpty()
    val right = b?.trim()?.lowercase().orEmpty()
    return left == right
}

/**
 * The one wording for "nothing has been logged yet". Both routes surface it —
 * the library in its message strip, the dashboard in its error strip — so a
 * fresh install never meets a dead button.
 */
internal const val NO_DIAGNOSTICS_MESSAGE = "No diagnostics yet — connect once, then share."

/**
 * Shares the rolling diagnostics log through the same FileProvider contract the
 * library screen uses. Both settings surfaces offer it, so it lives here.
 *
 * [onEmpty] runs when there is nothing to share: the caller owns the feedback,
 * because each route has its own strip.
 */
internal fun shareDiagnostics(context: Context, onEmpty: () -> Unit = {}) {
    val file = Diag.file(context)
    if (!file.isFile || file.length() == 0L) {
        Diag.event("diag", "share requested with no log yet")
        onEmpty()
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.files",
            file,
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Gyatt-O-Dash diagnostics")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Send diagnostics"))
    }
}

/** Hides the system bars and keeps the screen on — only while a dash is open. */
@Composable
private fun DashboardWindowEffects() {
    val context = LocalContext.current
    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val window = activity?.window
        if (window == null) {
            onDispose { }
        } else {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                controller.show(WindowInsetsCompat.Type.systemBars())
                WindowCompat.setDecorFitsSystemWindows(window, true)
            }
        }
    }
}

/**
 * The display rotation right now (`Surface.ROTATION_*`).
 *
 * The compass and the G-meter both need the screen's axes, not the device's
 * natural ones, so a landscape dash measures across the screen.
 */
private fun screenRotation(context: Context): Int {
    val windowManager = context.getSystemService(WindowManager::class.java) ?: return 0
    @Suppress("DEPRECATION")
    val display = windowManager.defaultDisplay ?: return 0
    @Suppress("DEPRECATION")
    return display.rotation
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
