package dev.gyattodash.app

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Build
import android.view.WindowManager
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.gyattodash.app.sensors.DeviceSensors
import dev.gyattodash.app.transport.BondedDevice
import dev.gyattodash.app.transport.LinkState
import dev.gyattodash.app.transport.LinkSupervisor
import dev.gyattodash.app.transport.PollRate
import dev.gyattodash.app.transport.SppSerialLink
import dev.gyattodash.app.transport.UsbSerialLink
import dev.gyattodash.app.transport.bluetoothPermissionSatisfied
import dev.gyattodash.app.transport.isBluetoothAddress
import dev.gyattodash.app.transport.lossDialogVisible
import dev.gyattodash.app.transport.normaliseBluetoothAddress
import dev.gyattodash.app.ui.GaugeSurface
import dev.gyattodash.app.ui.setOrientationLayout
import dev.gyattodash.decoder.AttributeSubset
import dev.gyattodash.decoder.Backgrounds
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.ClipboardEntry
import dev.gyattodash.decoder.DefinitionConversion
import dev.gyattodash.decoder.DocumentStore
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.EditSession
import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.OrientationLayouts
import dev.gyattodash.decoder.PlacementLocks
import dev.gyattodash.decoder.Thresholds
import dev.gyattodash.decoder.UnresolvedBinding
import dev.gyattodash.decoder.ZOrderCommand
import dev.gyattodash.decoder.deviceChannels
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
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

/**
 * The Accept / Discard overlay for a staged whole-dashboard preview (issue
 * #73): the dashboard renders read-only in the normal view mode (no chrome, no
 * edit bubble) with the non-blocking channel-binding warnings and the two
 * decisions that resolve the staging session.
 */
data class StagedPreviewUi(
    val warnings: List<UnresolvedBinding>,
    val busy: Boolean = false,
    val message: String? = null,
    val onAccept: () -> Unit,
    val onDiscard: () -> Unit,
    /** When non-null together with [onEditableNameChange], the Accept overlay shows a name field. */
    val editableName: String? = null,
    val onEditableNameChange: ((String) -> Unit)? = null,
    /** Whether [message] is a failure (error colour) or plain feedback (Spec #93). */
    val messageIsError: Boolean = true,
    /** Compact overlay test-signal toggle; filled from DashboardScreen's live state. */
    val testSignalOn: Boolean = false,
    val onToggleTestSignal: (() -> Unit)? = null,
    /**
     * A historical design card's read-only preview (Ticket C): Back is
     * discard, no Accept/Discard buttons or editable name, while Save to
     * device, Share and the test-signal toggle stay available.
     */
    val readOnly: Boolean = false,
)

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
    authoringConfig: dev.gyattodash.decoder.LlmProviderConfig?,
    onAuthoringConfig: (dev.gyattodash.decoder.LlmProviderConfig) -> Unit,
    onBack: () -> Unit,
    /** Frame-aspect changes; unreachable in a staged preview. */
    onAspect: (Double?) -> Unit = {},
    /** Reports which viewer surface is visible so the shell can apply the Orientation policy. */
    onSurfaceChange: (OrientationSurface) -> Unit = {},
    /** Reports the edit target's window lock (portrait/landscape) or null to follow the sensor. */
    onEditOrientationLock: (String?) -> Unit = {},
    /** The connected ECU's reported signature, or null when the link stops. */
    onEcuSignature: (String?) -> Unit = {},
    /** Opens Settings → Definitions over the live dashboard (connected ECU stays linked). */
    onOpenDefinitions: () -> Unit = {},
    /** The one active ECU definition: remap list and live signature mismatch. */
    activeDefinition: EcuDefinition? = null,
    /** Stored definitions, for the warning's derived-on-demand offer. */
    storedDefinitions: List<EcuDefinition> = emptyList(),
    /** Opens a newly converted entry and reports its conversion summary. */
    onOpenConverted: (LibraryEntry, DefinitionConversion.ConversionSummary) -> Unit = { _, _ -> },
    /** Non-null while a pasted dashboard is staged for a read-only preview. */
    preview: StagedPreviewUi? = null,
    /** True while the staged preview shows its Code tab; compact windows dock the card below it. */
    stagedPreviewShowsCode: Boolean = false,
    /** The staged-preview host's header/Code layer, drawn above the dashboard and card. */
    overlayContent: @Composable BoxScope.() -> Unit = {},
) {
    val previewMode = preview != null
    val state = rememberDashboardState(
        entry = entry,
        bundle = bundle,
        store = store,
        settings = settings,
        onSettings = onSettings,
        onBack = onBack,
        previewMode = previewMode,
    )
    with(state) {
        val configuration = LocalConfiguration.current
        val windowOrientation = windowOrientationOf(
            configuration.screenWidthDp,
            configuration.screenHeightDp,
        )
        state.windowOrientation = windowOrientation
        val editMode = session.editMode
        val settingsOpen = session.settingsOpen
        var conversionOpen by remember(entry.id) { mutableStateOf(false) }
        val viewerSurface = when {
            editMode -> OrientationSurface.EditMode
            settingsOpen -> OrientationSurface.SettingsOverlay
            conversionOpen -> OrientationSurface.ConversionWizard
            preview != null -> OrientationSurface.StagedPreview
            else -> OrientationSurface.DashboardViewer
        }
        val latestOnSurfaceChange = rememberUpdatedState(onSurfaceChange)
        LaunchedEffect(viewerSurface) {
            latestOnSurfaceChange.value(viewerSurface)
        }
        val latestOnEditLock = rememberUpdatedState(onEditOrientationLock)
        LaunchedEffect(editMode, session.editOrientationLock) {
            latestOnEditLock.value(if (editMode) session.editOrientationLock else null)
        }
        // Sensor rotation while editing switches the target to the new window
        // orientation (prompting if dirty); rotating back to the current target
        // cancels a sensor-driven prompt; an explicit target lock suppresses
        // the sensor until the user picks a target or the lock clears.
        LaunchedEffect(
            editMode,
            windowOrientation,
            session.editTarget,
            session.editOrientationLock,
            pendingSwitch,
        ) {
            if (!editMode) return@LaunchedEffect
            val target = session.editTarget ?: return@LaunchedEffect
            if (session.editOrientationLock != null) return@LaunchedEffect
            when (sensorTargetSwitchAction(windowOrientation, target, pendingSwitch)) {
                SensorSwitchAction.CancelPrompt -> pendingSwitch = null
                SensorSwitchAction.RequestSwitch -> requestTargetSwitch(windowOrientation, explicit = false)
                SensorSwitchAction.None -> Unit
            }
        }
        LaunchedEffect(editMode) {
            if (!editMode) {
                bubbleExpanded = false
                snapEnabled = true
            }
        }
        LaunchedEffect(session.selectedKeys.firstOrNull(), session.selectedKeys.size) {
            syncAspect()
        }

    // The Bluetooth link (issue #14). The saved adapter address IS the
    // transport choice: null means the USB cable, non-null opens an SPP
    // socket. The runtime permission is never assumed — it is asked for, with
    // a rationale, the first time a Bluetooth connection is wanted.
    val btAddress = settings.bluetoothAddress?.takeIf { isBluetoothAddress(it) }
    val btName = settings.bluetoothName?.trim()?.takeIf { it.isNotBlank() }
    val btPermissionHeld = bluetoothPermissionSatisfied(Build.VERSION.SDK_INT) { permission ->
        ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
    }
    /** Granted opens the picker; refused says why and leaves the link alone. */
    val btPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        btRationaleOpen = false
        if (!granted) {
            error = "Bluetooth access was refused — allow Nearby devices, then tap " +
                "Bluetooth again."
        } else if (btAddress == null) {
            openBluetoothPicker()
        }
        // With a saved adapter the grant is enough: the link effect attaches it.
    }

    // A saved gauge's editor asks whether exactly one palette entry carries
    // its document id; a save or delete changes that answer. The palette
    // window is its own Activity (issue #71), so only the dashboard's editor
    // still reads this version.
    val dashDoc = remember(dashJson) {
        runCatching { Json.parseToJsonElement(dashJson).jsonObject }.getOrNull()
    }
    state.dashDoc = dashDoc
    // The Background sheet's draft is a view of one page's stored background,
    // not state held beside it: a restored sheet re-reads its page from the
    // rebuilt document, and an Apply cannot leave a stale draft behind.
    val backgroundDraft = remember(dashDoc, session.backgroundPageId) {
        session.backgroundPageId?.let { pageId -> pageBackgroundOf(dashDoc, pageId) }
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
    // The authored facts of every gauge the edit surface can see: the bundle's
    // committed documents plus the session buffer's, which is the only place a
    // gauge the palette just added exists (issue #65).
    val gauges = remember(bundle, sessionGauges) {
        val byId = LinkedHashMap<String, GaugeInfo>()
        (bundle?.gaugesJson ?: emptyList()).gaugeInfo().forEach { (id, info) -> byId[id] = info }
        sessionGauges.gaugeInfo().forEach { (id, info) -> byId[id] = info }
        byId
    }
    val catalogue = remember(activeDefinition) { ActiveDefinition.channelList(activeDefinition) }
    // A from-scratch dashboard has no Baseline: nothing to reset to (ADR 0004).
    val hasBaseline = remember(entry.id) { store.hasBaseline(entry.id) }
    // The count is a bundle fact, recorded by the library at import.
    val pageCount = entry.pages
    // The entry's document-layout baseline frame aspect (ADR 0005) and its
    // recorded orientation (Spec #112): the document layout belongs to the
    // recorded orientation; the other orientation is the phone-side alternate
    // layout. The resolved layout below pairs the shown orientation layout's
    // rects with its frame aspect; the host maps the frame and the edit
    // overlay reads the same rect back, so both show the same picture.
    val baselineAspect = remember(entry.id) {
        store.baselineAspect(entry)
    }
    val storedLayoutsResult = remember(entry.id, entry.aspect, layoutRevision) {
        runCatching { store.storedLayouts(entry) }
    }
    val layoutError = storedLayoutsResult.exceptionOrNull()?.message
    val storedLayouts = storedLayoutsResult.getOrElse { OrientationLayouts.StoredLayouts() }
    val documentOrientation = remember(entry.id, baselineAspect) {
        store.documentOrientation(entry)
    }
    state.documentOrientation = documentOrientation
    val viewerLayout = remember(
        editMode,
        dashJson,
        storedLayouts,
        documentOrientation,
        baselineAspect,
        windowOrientation,
    ) {
        if (editMode) {
            null
        } else {
            runCatching { Json.parseToJsonElement(dashJson).jsonObject }.getOrNull()?.let { dash ->
                OrientationLayouts.resolve(
                    dash = dash,
                    stored = storedLayouts,
                    documentOrientation = documentOrientation,
                    documentBaselineAspect = baselineAspect,
                    orientation = windowOrientation,
                )
            }
        }
    }
    // The dash document the host renders: the session buffer while editing,
    // the resolved orientation layout while viewing.
    val shownDashJson = if (editMode) {
        dashJson
    } else {
        viewerLayout?.dash?.toString() ?: dashJson
    }
    val frameAspect = if (editMode) {
        editFrameAspect ?: baselineAspect
    } else {
        viewerLayout?.frameAspect ?: baselineAspect
    }

    val selectedInstances = session.selectedKeys.mapNotNull { key ->
        placed.firstOrNull { it.key == key }
    }
    val selected = selectedInstances.firstOrNull()
    state.selected = selected
    val selectedGauge = selected?.let { gauges[it.gaugeRef] }
    val selectionMode = bubbleExpanded && session.bubblePage.isSelectionPage
    val selectionPageId = session.selectedKeys.firstOrNull()?.let(PlacementLocks::pageId)
    val selectionRefs = session.selectedKeys.mapNotNull(PlacementLocks::gaugeRef)
    val anchorInstanceDoc = dashDoc?.let { doc ->
        selected?.let { DocumentStore.instanceOf(doc, it.pageId, it.gaugeRef) }
    }
    val canResetOverrides = session.selectedKeys.size == 1 &&
        anchorInstanceDoc != null &&
        anchorInstanceDoc.keys.any { it in RESET_OVERRIDE_KEYS }
    val selectionGroupState = remember(
        entry.id,
        dashJson,
        session.selectedKeys,
        gaugeVersion,
        selectionPageId,
    ) {
        if (session.selectedKeys.size >= 2 && selectionPageId != null) {
            runCatching {
                store.selectionGroupState(entry.id, selectionPageId, selectionRefs)
            }.getOrNull()
        } else {
            null
        }
    }
    val zOrderEnablement = remember(
        entry.id,
        dashJson,
        selectionPageId,
        selectionRefs,
    ) {
        if (selectionPageId == null || selectionRefs.isEmpty()) {
            ZOrderEnablement()
        } else {
            fun can(command: ZOrderCommand): Boolean = runCatching {
                store.canMoveInstances(entry.id, selectionPageId, selectionRefs, command)
            }.getOrDefault(false)
            ZOrderEnablement(
                bringForward = can(ZOrderCommand.BringForward),
                sendBackward = can(ZOrderCommand.SendBackward),
                bringToFront = can(ZOrderCommand.BringToFront),
                sendToBack = can(ZOrderCommand.SendToBack),
            )
        }
    }
    // A sheet is open for rendering *and* for Back only once the instance it
    // describes is on the rebuilt surface: a restored key the host has not
    // reported yet must not leave Back swallowed behind an invisible sheet.
    val sheetSelected = selected != null && selectedGauge != null
    val editorOpen = session.editorOpen && sheetSelected
    val pickerOpen = session.pickerOpen && sheetSelected
    // The gauge editor's facts come from the gauge document itself (issue #60):
    // the range and units belong to the gauge, not to one placement. They are
    // re-read after every write — and on every open — so a refused edit cannot
    // leave the sheet showing a value the document does not carry.
    val editorFacts = remember(entry.id, session.selectedKey, editorOpen, gaugeVersion) {
        val ref = selected?.gaugeRef
        if (ref == null) {
            null
        } else {
            runCatching { store.gaugeFacts(entry.id, ref) }.getOrNull()
        }
    }
    state.editorFacts = editorFacts
    // The placement's group facts come from the dash document (issue #60): the
    // group owns the thresholds, so a member's editor reads them here and links
    // to the group's own surface instead of carrying a second editable copy.
    val groupSection = remember(
        entry.id,
        session.selectedKey,
        editorOpen,
        dashJson,
        groupVersion,
    ) {
        val instance = selected
        if (instance == null) {
            null
        } else {
            runCatching { store.groupSection(entry.id, instance.pageId, instance.gaugeRef) }
                .getOrNull()
        }
    }
    val groupEditorOpen = session.groupEditorOpen && sheetSelected &&
        groupSection?.group != null
    val backgroundOpen = backgroundDraft != null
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
        "Authored for `$authoredChannel` (device channel)."
    } else {
        null
    }

    // The palette window sits on top of this dashboard's edit session. Its
    // Place calls back into this screen's exact add-through-session path; the
    // registration lives while edit mode is on, so reopening the window in the
    // session finds it again.
    val latestPlaceDocument = rememberUpdatedState<(JsonObject, (String?) -> Unit) -> Unit>(
        { document, onResult -> addPaletteDocument(document, onResult) },
    )
    val palettePlacer = remember(entry.id) {
        PalettePlacement.Placer { document, onResult ->
            latestPlaceDocument.value(document, onResult)
        }
    }
    DisposableEffect(entry.id, editMode) {
        if (editMode) PalettePlacement.register(palettePlacer)
        onDispose { PalettePlacement.unregister(palettePlacer) }
    }

    // A restored edit session must be one a tap on Edit could have produced,
    // and it must re-open the buffered session — restoring the recovery draft
    // a process death left behind (issue #62). The surface re-reads the
    // document on the way back, so if that document no longer permits editing,
    // say why instead of drawing an overlay over nothing; a bundle this run
    // cannot read has no edit surface at all.
    LaunchedEffect(entry.id, editMode, bundle, openError) {
        if (!editMode) return@LaunchedEffect
        if (bundle == null) {
            // Settings still draws over the error, so that part survives.
            session = DashboardSession(settingsOpen = session.settingsOpen)
            return@LaunchedEffect
        }
        val blocker = store.editBlocker(entry.id)
        if (blocker != null) {
            session = DashboardSession(settingsOpen = session.settingsOpen)
            error = blocker
            return@LaunchedEffect
        }
        try {
            val requested = session.editTarget ?: windowOrientation
            val opened = store.openEditSession(entry.id, requested)
            if (opened == null) {
                session = DashboardSession(settingsOpen = session.settingsOpen)
                error = "This dashboard has no document to edit."
                return@LaunchedEffect
            }
            applySession(opened, pushGauges = opened.restored)
            pushOrientationLayout(opened.frameAspect, opened.dashJson)
            // A restored draft names the orientation layout it edits; make the
            // target follow it and turn the window there when they differ.
            val target = opened.layoutOrientation
            val lock = when {
                session.editOrientationLock != null -> session.editOrientationLock
                target != windowOrientation -> target
                else -> null
            }
            session = session.copy(editTarget = target, editOrientationLock = lock)
            layoutRevision += 1
        } catch (e: Exception) {
            session = DashboardSession(settingsOpen = session.settingsOpen)
            error = e.message ?: "The edit session could not be opened."
        }
    }

    // The "Saved" confirmation is brief, then Save goes quiet until the next
    // action dirties the buffer.
    LaunchedEffect(savedFlash) {
        if (!savedFlash) return@LaunchedEffect
        delay(1_200)
        savedFlash = false
    }

    // The supervisor owns the background poll loop and its retries. It is
    // rebuilt if the dashboard, its remaps or the chosen transport change, and
    // it reads the WebView through a ref so a callback never holds a stale
    // view. A retry builds a fresh link: a dead USB port or Bluetooth socket
    // cannot be reopened.
    val supervisor = remember(entry.id, bundle, channelOverrides, btAddress, btName) {
        bundle?.let { loaded ->
            LinkSupervisor(
                linkFactory = {
                    btAddress?.let { SppSerialLink(context, it, btName) }
                        ?: UsbSerialLink(context)
                },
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
    LaunchedEffect(linkState) {
        if (linkState !is LinkState.Failed) dismissedFailure = null
    }
    // Spec #98 Ticket B: read the reported signature as soon as the link is
    // live and hand it to the shell (never the .ini — the ECU only reports it).
    LaunchedEffect(linkState) {
        when (val state = linkState) {
            is LinkState.Live -> {
                state.signature?.trim()?.takeIf { it.isNotEmpty() }?.let(onEcuSignature)
            }
            LinkState.Idle, is LinkState.Failed -> onEcuSignature(null)
            LinkState.Connecting, is LinkState.Reconnecting -> Unit
        }
    }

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

    // Issue #104: the library thumbnail is rendered by the dedicated offscreen
    // renderer from stored documents when the library shows, never captured
    // from this live surface's current page, values or theme background.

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

    // In the car the link is already there when the dash opens: connect without
    // a tap. USB attaches as it always has (Android only asks for USB
    // permission once per device until it is unplugged); a saved SPP adapter is
    // opened only when Android's Nearby devices permission is held, and
    // otherwise the rationale asks for it instead of assuming it.
    LaunchedEffect(supervisor, btAddress, btPermissionHeld) {
        val current = supervisor ?: return@LaunchedEffect
        if (btAddress != null) {
            usbAttached = false
            if (btPermissionHeld) current.onAttached() else btRationaleOpen = true
        } else {
            val attached = runCatching { UsbSerialLink(context).attached() }.getOrDefault(emptyList())
            usbAttached = attached.isNotEmpty()
            if (attached.isNotEmpty()) {
                current.onAttached()
            }
        }
    }

    // Plugging the cable in while the dash is open connects; pulling it stops.
    // In Bluetooth mode the cable's broadcasts are not the link's business.
    DisposableEffect(supervisor, context, btAddress) {
        if (supervisor == null || btAddress != null) {
            onDispose { }
        } else {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(receiverContext: Context, intent: Intent) {
                    when (intent.action) {
                        UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                            usbAttached = true
                            supervisor.onAttached()
                        }
                        UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                            supervisor.onDetached()
                            usbAttached = runCatching {
                                UsbSerialLink(context).attached().isNotEmpty()
                            }.getOrDefault(false)
                        }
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
    // The More sheet is a deliberate open surface (issue #87): the auto-hide
    // timer pauses while it is up and restarts when the sheet closes, so the
    // sheet is never yanked out from under the driver by the chrome timer.
    LaunchedEffect(chromeVisible, moreOpen) {
        if (chromeVisible && !moreOpen) {
            delay(4_000)
            chromeVisible = false
        }
    }

    DashboardWindowEffects { insets ->
        safeInsetTop = insets.topCssPx
        safeInsetLeft = insets.leftCssPx
        safeInsetRight = insets.rightCssPx
    }

    // Back's route in one place: settings, then the unsaved-changes warning,
    // then an edit sheet, then an open Edit bubble, then the edit surface,
    // then the dashboard. Leaving the dashboard lands on the library (issue
    // #46) — only the library screen finishes the activity. A car user still
    // cannot lose the dash to a stray gesture while a gauge is selected, a
    // dirty buffer never leaves edit without answering Save / Discard / Stay
    // (issue #62), and an open bubble takes the first Back as its collapse
    // (issue #63).
    if (preview != null) {
        // A staged preview's Back is Discard: the staged files go and the
        // screen returns to the paste editor with the pasted text intact.
        BackHandler(enabled = !preview.busy) { preview.onDiscard() }
    } else {
        val back = dashboardBack(
            editMode = editMode,
            editSheetOpen = session.editSheetOpen(sheetSelected, backgroundOpen) ||
                pendingRemap != null,
            settingsOpen = settingsOpen,
            chromeVisible = chromeVisible,
            warningOpen = unsavedWarning || pendingSwitch != null,
            bubbleExpanded = bubbleExpanded,
            moreOpen = moreOpen,
            bubblePage = session.bubblePage,
        )
        BackHandler(enabled = back == DashboardBack.CloseSettings) {
            session = session.copy(settingsOpen = false)
        }
        BackHandler(enabled = back == DashboardBack.DismissWarning) {
            // Back answers Stay: the edit surface and its buffer stay exactly here.
            if (pendingSwitch != null) {
                resolveSwitchPrompt(TargetSwitchChoice.Stay)
            } else {
                unsavedWarning = false
            }
        }
        BackHandler(enabled = back == DashboardBack.PopBubblePage) {
            bubbleBack()
        }
        BackHandler(enabled = back == DashboardBack.CollapseBubble) {
            // The expanded Root bubble owns Back like a sheet (issue #63): the
            // first Back closes the panel, the next leaves edit.
            collapseBubble()
        }
        BackHandler(enabled = back == DashboardBack.LeaveEdit) {
            requestExitEdit()
        }
        BackHandler(enabled = back == DashboardBack.DismissMore) {
            // Back closes the More sheet first; the revealed chrome stays up
            // for its own Back or its auto-hide timer (issue #87).
            moreOpen = false
        }
        BackHandler(enabled = back == DashboardBack.DismissChrome) {
            chromeVisible = false
        }
        BackHandler(enabled = back == DashboardBack.CloseDashboard) {
            leaveDashboard()
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val previewLayout = stagedPreviewLayoutFor(
            widthDp = maxWidth.value,
            heightDp = maxHeight.value,
            imeVisible = rememberImeVisible(),
            readOnly = preview?.readOnly == true,
        )
        val dockPreviewCard = stagedPreviewDocksCard(
            compact = previewLayout.compact,
            showsCode = stagedPreviewShowsCode,
        ) && preview != null
        val stagedPreviewUi = preview?.copy(
            testSignalOn = testSignalOn,
            onToggleTestSignal = {
                testSignalOn = PreviewTestSignal.toggled(testSignalOn)
            },
        )
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
        DashboardStageSurface(
            // An unreadable layout file shows the existing failure surface
            // instead of silently rendering the unedited fit view.
            bundleJson = if (layoutError == null) bundleJson else null,
            bundle = bundle,
            openError = openError ?: layoutError,
            frameAspect = frameAspect,
            testSignalOn = testSignalOn,
            previewMode = previewMode,
            dashJson = shownDashJson,
            sessionGauges = sessionGauges,
            layoutPreview = layoutPreview,
            editMode = editMode,
            safeInsetTop = safeInsetTop,
            onLoaded = { surfaceReady = true },
            onFirstPaint = {
                firstPaint = FirstPaintGate.onBridgeMessage(
                    firstPaint,
                    FirstPaintGate.FIRST_PAINT_REPORT,
                )
            },
            onError = { message ->
                error = message
                firstPaint = FirstPaintGate.onBridgeMessage(firstPaint, message)
            },
            onShowChrome = {
                if (!previewMode) {
                    moreOpen = false
                    chromeVisible = true
                }
            },
            onViewReady = { webViewRef.value = it },
            onInstances = { json ->
                if (editMode && !manipulating) {
                    placed = parseInstances(json)
                    // Revalidate the ordered selection against the surface's
                    // report, keeping every valid key in selection order. A
                    // stale/restored key is dropped and the session normalized
                    // so sheets and pages never hang off nothing.
                    val valid = EditSelection.retainValid(session.selectedKeys, placed.map { it.key })
                    if (valid != session.selectedKeys) {
                        session = session.copy(selectedKeys = valid).normalized()
                        syncAspect()
                    }
                }
            },
            onFrame = { json -> parseFrame(json)?.let { frame = it } },
        )

        if (
            bundleJson != null &&
            bundle != null &&
            firstPaint.showLoading
        ) {
            PreviewLoadingPlaceholder(
                modifier = Modifier.fillMaxSize(),
                label = "Loading dashboard…",
            )
        }

        if (editMode) {
            val anchorKey = session.selectedKeys.firstOrNull()
            val aspectModeNow = aspect.select(anchorKey).mode
            DashboardEditOverlayLayer(
                placed = placed,
                selectedKeys = session.selectedKeys,
                lockedKeys = lockedKeys,
                aspectMode = aspectModeNow,
                onCycleAspect = { cycleAspect() },
                snap = snapEnabled,
                frame = frame,
                gridOn = gridOn,
                safeInsetTop = safeInsetTop.dp,
                safeInsetLeft = safeInsetLeft.dp,
                safeInsetRight = safeInsetRight.dp,
                onTapGauge = { instance -> tapGauge(instance, selectionMode) },
                onHoldGauge = { holdGauge(it) },
                onDragStart = { dragStartGauge(it) },
                onEmptyTap = { onEmptyTap() },
                onManipulating = { manipulating = it },
                onGaugeInteraction = { gaugeInteraction() },
                onLayout = { instance, rect, commit, mode ->
                    patch(
                        instance.pageId,
                        instance.gaugeRef,
                        persist = commit,
                        mode = mode,
                        snap = snapEnabled,
                    ) {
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
            val anchorName = selected?.let { gauges[it.gaugeRef]?.name ?: it.gaugeRef }
            val bubbleUi = EditBubbleUi(
                page = session.bubblePage,
                selectionCount = session.selectedKeys.size,
                anchorKey = anchorKey,
                anchorName = anchorName,
                note = sessionNote,
                canReset = canResetLayout,
                gridOn = gridOn,
                canAlign = selected != null,
                canUndo = canUndo,
                canRedo = canRedo,
                dirty = editSessionIsDirty(store, entry.id),
                savedFlash = savedFlash,
                layoutTarget = session.editTarget ?: windowOrientation,
                snapOn = snapEnabled,
                locked = EditSelection.allLocked(session.selectedKeys, lockedKeys),
                anchorLocked = anchorKey != null && anchorKey in lockedKeys,
                canPastePlacement = placementClipboard.isNotEmpty(),
                canPasteAttributes = attributeClipboard != null,
                canResetOverrides = canResetOverrides,
                zOrder = zOrderEnablement,
                groupState = selectionGroupState,
                transformRect = if (session.selectedKeys.size == 1) selected?.layout else null,
                aspectMode = aspectModeNow,
            )
            DashboardEditBubbleLayer(
                spot = bubbleSpot,
                onSpot = { bubbleSpot = it },
                expanded = bubbleExpanded,
                onExpandedChange = { changeBubbleExpanded(it) },
                ui = bubbleUi,
                actions = bubbleActions(),
                safeInsetLeft = safeInsetLeft.dp,
                safeInsetRight = safeInsetRight.dp,
            )
        }

        DashboardChromeHost(
            visible = chromeVisible && !editMode && preview == null,
            entry = entry,
            orientation = settings.orientation,
            layoutOrientation = windowOrientation,
            isDocumentLayout = windowOrientation == documentOrientation,
            aspect = viewerLayout?.frameAspectOverride,
            baselineAspect = viewerLayout?.frameAspectDefault ?: baselineAspect,
            testSignalOn = testSignalOn,
            linkState = linkState,
            activeDefinition = activeDefinition,
            supervisor = supervisor,
            btAddress = btAddress,
            usbAttached = usbAttached,
            pageCount = pageCount,
            currentPage = currentPage,
            moreOpen = moreOpen,
            topInset = safeInsetTop.dp,
            leftInset = safeInsetLeft.dp,
            rightInset = safeInsetRight.dp,
            onMoreOpenChange = { moreOpen = it },
            onBack = { leaveDashboard() },
            onOrientation = {
                onSettings(settings.copy(orientation = nextOrientation(settings.orientation)))
            },
            onAspect = { aspectOpen = true },
            onToggleTestSignal = { testSignalOn = !testSignalOn },
            onEdit = { enterEdit() },
            onSettings = { session = session.copy(settingsOpen = true) },
            onConnect = {
                if (supervisor?.isRunning == true) {
                    supervisor.stop()
                } else if (btAddress != null && !btPermissionHeld) {
                    btRationaleOpen = true
                } else if (supervisor?.isAttached == true) {
                    error = null
                    supervisor.retry()
                } else {
                    // A disabled button should make this unreachable, but a
                    // state lag must still say why nothing happened.
                    error = if (btAddress != null) {
                        "Bluetooth is not ready yet — check Nearby devices access."
                    } else {
                        "Plug in the USB-OTG cable, or choose a Bluetooth adapter."
                    }
                }
            },
            onBluetooth = {
                if (btAddress != null) {
                    // On SPP the button is the way back to the cable.
                    useCable()
                } else if (btPermissionHeld) {
                    openBluetoothPicker()
                } else {
                    btRationaleOpen = true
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

        // The frame-aspect setting (issues #39, #58; Spec #112): edits the
        // frame aspect of the orientation layout currently shown. The override
        // lands in the entry's durable layout file (and the index for the
        // document layout); its default clears the override. The dialog
        // outlives the chrome's own hide timer.
        if (aspectOpen) {
            val layoutOrientation = windowOrientation
            FrameAspectDialog(
                layoutOrientation = layoutOrientation,
                isDocumentLayout = layoutOrientation == documentOrientation,
                current = viewerLayout?.frameAspectOverride,
                baseline = viewerLayout?.frameAspectDefault
                    ?: store.orientationAspectDefault(entry, layoutOrientation),
                onPick = { picked ->
                    runCatching {
                        store.setOrientationAspect(entry.id, layoutOrientation, picked)
                    }.onFailure {
                        error = it.message ?: "The frame aspect could not be saved."
                    }
                    if (layoutOrientation == documentOrientation) onAspect(picked)
                    layoutRevision += 1
                    aspectOpen = false
                },
                onDismiss = { aspectOpen = false },
            )
        }

        DashboardStatusStrips(
            sensorHint = sensorHint,
            error = error,
            leftInset = safeInsetLeft.dp,
            rightInset = safeInsetRight.dp,
        )

        if (!dockPreviewCard) {
            DashboardStagedPreview(
                preview = stagedPreviewUi,
                compact = previewLayout.compact,
                showStatusRow = previewLayout.showCardStatusRow,
                safeInsetLeft = safeInsetLeft.dp,
                safeInsetRight = safeInsetRight.dp,
            )
        }

        DashboardSettingsHost(
            settingsOpen = settingsOpen,
            settings = settings,
            authoringConfig = authoringConfig,
            onSettings = onSettings,
            onAuthoringConfig = onAuthoringConfig,
            onOpenDefinitions = onOpenDefinitions,
            activeDefinitionSignature = activeDefinition?.signature,
            onClose = { session = session.copy(settingsOpen = false) },
        )

        DashboardBluetoothDialogs(
            rationaleOpen = btRationaleOpen,
            pickerOpen = btPickerOpen,
            warningFor = btWarningFor,
            devices = btDevices,
            btAddress = btAddress,
            onContinueRationale = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                } else {
                    btRationaleOpen = false
                    openBluetoothPicker()
                }
            },
            onDismissRationale = { btRationaleOpen = false },
            onRefreshDevices = { btDevices = listBondedDevices() },
            onPickDevice = { device ->
                val address = normaliseBluetoothAddress(device.address)
                if (address != null && address in settings.bluetoothWarned) {
                    connectBluetooth(device)
                } else {
                    // The ticket's warning, before the first connect to this
                    // adapter: slower reads, and why that is still usable.
                    btPickerOpen = false
                    btWarningFor = device
                }
            },
            onUseUsb = { useCable() },
            onDismissPicker = { btPickerOpen = false },
            onConnectWarning = { device -> connectBluetooth(device) },
            onDismissWarning = { btWarningFor = null },
        )

        DashboardFailureHost(
            linkState = linkState,
            dismissedFailure = dismissedFailure,
            onRetry = {
                dismissedFailure = null
                supervisor?.retry()
            },
            onShare = {
                shareDiagnostics(context) { error = NO_DIAGNOSTICS_MESSAGE }
            },
            onDismiss = { dismissedFailure = it },
        )

        // The sheets are drawn only over an instance the rebuilt surface has
        // reported — the same gate the derived flags above apply, so Back and
        // the screen agree about whether a sheet is on screen.
        DashboardEditorHost(
            sheetInstance = selected,
            sheetGauge = selectedGauge,
            editorOpen = editorOpen,
            groupEditorOpen = groupEditorOpen,
            pickerOpen = pickerOpen,
            groupSection = groupSection,
            editorMessage = editorMessage,
            paletteSaveMessage = paletteSaveMessage,
            selectedBinding = selectedBinding,
            selectedPreset = selectedPreset,
            editorFacts = editorFacts,
            catalogue = catalogue,
            hasBaseline = hasBaseline,
            entryId = entry.id,
            paletteVersion = paletteVersion,
            store = store,
            deviceNote = deviceNote,
            authoredInCatalogue = authoredInCatalogue,
            authoredUnits = authoredUnits,
            session = session,
            onSessionChange = { session = it },
            onEditorMessageChange = { editorMessage = it },
            onEditableGaugeId = { gaugeId, pageId -> editableGaugeId(gaugeId, pageId) },
            onPatchMotion = { pageId, gaugeId, presetId ->
                patch(pageId, gaugeId, persist = true) {
                    it.copy(motion = MotionOverride(presetId))
                }
            },
            onPatchChannel = { pageId, gaugeId, channelName ->
                patch(pageId, gaugeId, persist = true) {
                    it.copy(channel = channelName)
                }
            },
            onApplyGauge = { gaugeId, min, max, units ->
                applyGauge(gaugeId, min, max, units)
            },
            onApplyThresholds = { gaugeId, thresholds, jitter, fadeMs ->
                applyGaugeOutcome(
                    store.setGaugeThresholds(
                        entry.id,
                        gaugeId,
                        thresholds,
                        jitter,
                        fadeMs,
                    ),
                )
            },
            onCreateGroup = { pageId, gaugeId, name, channel, thresholds, jitter, fade ->
                applyDashOutcome(
                    store.createGroup(
                        entry.id,
                        pageId,
                        gaugeId,
                        name,
                        channel,
                        thresholds,
                        jitter,
                        fade,
                    ),
                )
            },
            onJoinGroup = { pageId, gaugeId, groupId ->
                applyDashOutcome(
                    store.joinGroup(entry.id, pageId, gaugeId, groupId),
                )
            },
            onLeaveGroup = { pageId, gaugeId ->
                applyDashOutcome(
                    store.leaveGroup(entry.id, pageId, gaugeId),
                )
            },
            onSetMemberStateColour = { pageId, gaugeId, token, colour ->
                applyDashOutcome(
                    store.setMemberStateColour(
                        entry.id,
                        pageId,
                        gaugeId,
                        token,
                        colour,
                    ),
                )
            },
            onSetGaugeStateColour = { gaugeId, token, colour ->
                applyGaugeOutcome(
                    store.setGaugeStateColour(entry.id, gaugeId, token, colour),
                )
            },
            onApplyTypography = { gaugeId, typography ->
                applyGaugeOutcome(
                    store.setGaugeTypography(entry.id, gaugeId, typography),
                )
            },
            onApplyLabelTypography = { gaugeId, label ->
                applyGaugeOutcome(
                    store.setGaugeLabelTypography(entry.id, gaugeId, label),
                )
            },
            onSetPictogramImage = { gaugeId, state, image ->
                applyGaugeOutcome(
                    store.setGaugePictogramImage(entry.id, gaugeId, state, image),
                )
            },
            onSaveToPalette = { gaugeId, name, overwrite ->
                saveGaugeToPalette(gaugeId, name, overwrite)
            },
            onResetGauge = { pageId, gaugeRef ->
                store.resetInstance(entry.id, pageId, gaugeRef)
                pending = pending.without(pageId, gaugeRef)
                refreshSession()
                editorMessage = null
            },
            onApplyGroup = { groupId, thresholds, jitter, fade ->
                applyDashOutcome(
                    store.setGroupThresholds(
                        entry.id,
                        groupId,
                        thresholds,
                        jitter,
                        fade,
                    ),
                )
            },
            onPendingRemap = { pendingRemap = it },
        )

        backgroundDraft?.let { draft ->
            DashboardBackgroundSheetHost(
                draft = draft,
                entryId = entry.id,
                store = store,
                onDismiss = { session = session.copy(backgroundPageId = null) },
                onApplied = { dash ->
                    dashJson = dash
                    refreshSession()
                    session = session.copy(backgroundPageId = null)
                },
            )
        }

        DashboardRemapHost(
            pending = pendingRemap,
            sheetInstance = selected,
            sheetGauge = selectedGauge,
            onEditableGaugeId = { gaugeId, pageId -> editableGaugeId(gaugeId, pageId) },
            onPatchChannel = { pageId, gaugeId, channelName ->
                patch(pageId, gaugeId, persist = true) {
                    it.copy(channel = channelName)
                }
            },
            onConfirmed = {
                session = session.copy(pickerOpen = false)
                pendingRemap = null
            },
            onDismiss = { pendingRemap = null },
        )

        DefinitionConversionHost(
            modifier = Modifier.fillMaxSize(),
            entry = entry,
            bundle = bundle,
            dash = dashDoc,
            activeDefinition = activeDefinition,
            storedDefinitions = storedDefinitions,
            settings = settings,
            store = store,
            previewMode = previewMode,
            onOpenConverted = onOpenConverted,
            onWizardVisibleChange = { conversionOpen = it },
        )

        // The never-silently-lose contract's deliberate-exit guard (issue #62):
        // Done and Back ask before a dirty buffer can be dropped. Switching
        // the orientation layout target asks the same Save / Discard / Stay.
        if (unsavedWarning) {
            UnsavedChangesDialog(
                onSave = { saveNow(thenExit = true) },
                onDiscard = { finishExit(discardBuffer = true) },
                onStay = { unsavedWarning = false },
            )
        }
        if (pendingSwitch != null) {
            UnsavedChangesDialog(
                title = "Unsaved layout edits",
                message = "This ${layoutTargetLabel(session.editTarget ?: windowOrientation)} " +
                    "layout has edits that have not been saved. Save them, discard them, " +
                    "or stay on this layout?",
                onSave = { resolveSwitchPrompt(TargetSwitchChoice.Save) },
                onDiscard = { resolveSwitchPrompt(TargetSwitchChoice.Discard) },
                onStay = { resolveSwitchPrompt(TargetSwitchChoice.Stay) },
            )
        }
        overlayContent()
            }
            if (dockPreviewCard) {
                DashboardStagedPreviewCard(
                    preview = stagedPreviewUi,
                    compact = previewLayout.compact,
                    showStatusRow = previewLayout.showCardStatusRow,
                    safeInsetLeft = safeInsetLeft.dp,
                    safeInsetRight = safeInsetRight.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .imePadding()
                        .padding(
                            start = safeInsetLeft.dp + 12.dp,
                            end = safeInsetRight.dp + 12.dp,
                            bottom = 12.dp,
                        ),
                )
            }
        }
    }
    }
}

/**
 * Holds the dashboard screen's state and actions outside the composable's own
 * generated method. The screen is large enough that keeping every remembered
 * value and local action inside one `@Composable` produced a DEX verifier
 * failure on Android (issue #86); a state holder keeps each generated method
 * small while the state still lives in Compose snapshot state.
 */
@Stable
private class DashboardState(
    entry: LibraryEntry,
    bundle: Bundle?,
    store: LibraryStore,
    settings: Settings,
    onSettings: (Settings) -> Unit,
    onBack: () -> Unit,
    context: Context,
    previewMode: Boolean,
    testSignalOnState: MutableState<Boolean>,
    sessionState: MutableState<DashboardSession>,
    gridOnState: MutableState<Boolean>,
    bubbleSpotState: MutableState<BubbleSpot>,
    bubbleExpandedState: MutableState<Boolean>,
    snapEnabledState: MutableState<Boolean>,
) {
    var entry: LibraryEntry = entry
    var bundle: Bundle? = bundle
    var store: LibraryStore = store
    var settings: Settings = settings
    var onSettings: (Settings) -> Unit = onSettings
    var onBack: () -> Unit = onBack
    var context: Context = context
    var previewMode: Boolean = previewMode
    // Derived composition facts the action paths read, refreshed every composition.
    var selected: PlacedInstance? = null
    var dashDoc: JsonObject? = null
    var editorFacts: GaugeEdits.Facts? = null
    var windowOrientation: String = OrientationLayouts.LANDSCAPE
    var documentOrientation: String = OrientationLayouts.LANDSCAPE
    /** The active edit session's effective frame aspect and reset eligibility. */
    var editFrameAspect: Double? by mutableStateOf(null)
    var canResetLayout: Boolean by mutableStateOf(false)
    /** Bumped when the durable layout file changes outside a session. */
    var layoutRevision: Int by mutableStateOf(0)
    /** A dirty target switch waiting on Save / Discard / Stay. */
    var pendingSwitch: TargetSwitchRequest? by mutableStateOf(null)

    // The saved state: a recreate returns it coherently (see DashboardSession).
    var testSignalOn by testSignalOnState
    /** First-paint gate for the themed loading placeholder over the surface. */
    var firstPaint by mutableStateOf(FirstPaintGate.initial())
    var session by sessionState
    var gridOn by gridOnState
    var bubbleSpot by bubbleSpotState
    var bubbleExpanded by bubbleExpandedState
    /** Session-only Snap toggle: default on, reset on leaving/re-entering edit. */
    var snapEnabled by snapEnabledState
    /** Phone-side placement locks in the buffered session (`pageId::gaugeRef`). */
    var lockedKeys by mutableStateOf<Set<String>>(emptySet())
    /** The anchor's hoisted Aspect mode (corner hold cycles it; Transform chips edit it). */
    var aspect by mutableStateOf(AspectModeState())
    /** Edit-session clipboard snapshots; never persisted. */
    var placementClipboard by mutableStateOf<List<ClipboardEntry>>(emptyList())
    var attributeClipboard by mutableStateOf<JsonObject?>(null)

    var error by mutableStateOf<String?>(null)
    val webViewRef = mutableStateOf<WebView?>(null)
    var chromeVisible by mutableStateOf(false)
    // The chrome's More sheet (issue #87); transient like the revealed chrome.
    var moreOpen by mutableStateOf(false)
    // The top system inset in CSS pixels (issue #67): the region Android owns
    // for its transient bars; a swipe starting there never opens app chrome.
    var safeInsetTop by mutableStateOf(0f)
    // Landscape display-cutout / hidden-bar insets in CSS pixels (issue #115):
    // chrome overlays inset from the sides while the page frame stays the full
    // window so the host's fit and the edit mapping are unchanged.
    var safeInsetLeft by mutableStateOf(0f)
    var safeInsetRight by mutableStateOf(0f)
    val idleState = MutableStateFlow<LinkState>(LinkState.Idle)
    var serviceStarted by mutableStateOf(false)
    // Whether a USB serial adapter is plugged in right now; the Connect button
    // is only meaningful with a transport attached (USB or a saved adapter).
    var usbAttached by mutableStateOf(false)
    // A failure dialog the user closed stays closed until the link moves or a
    // retry asks again; the failure itself is still named in the chrome line.
    var dismissedFailure by mutableStateOf<LinkState.Failed?>(null)
    var surfaceReady by mutableStateOf(false)
    var sensorHint by mutableStateOf<String?>(null)
    // The dash document is the edit surface (ADR 0004): `pending` holds the
    // in-flight drag preview only, and a commit bakes it into dash.json. A
    // recreation drops it (the finger is gone) — only commits reach the
    // document, so what is dropped is a preview, never an edit.
    var pending by mutableStateOf(Overrides.EMPTY)
    var dashJson by mutableStateOf(store.dashJson(entry.id).orEmpty())
    var currentPage by mutableStateOf(0)
    var placed by mutableStateOf<List<PlacedInstance>>(emptyList())
    var frame by mutableStateOf<LayoutRect?>(null)
    // A remap confirmation is a question about one pick in one picker; it is
    // not plain state, so it is not saved. A recreation drops the question —
    // the pick that raised it was never applied — and the picker returns.
    var pendingRemap by mutableStateOf<PendingRemap?>(null)
    var dirty by mutableStateOf(false)
    var manipulating by mutableStateOf(false)
    // The buffered edit session's bar state (issue #62): Undo/Redo enable from
    // the buffer's history, Save from its dirty bit, and a restored draft says
    // so. The warning is transient, like the sheets it stands above.
    var canUndo by mutableStateOf(false)
    var canRedo by mutableStateOf(false)
    var sessionNote by mutableStateOf<String?>(null)
    // The whole buffer's gauge set, when a restore/undo/redo/reset moved it:
    // GaugeSurface re-pushes this after load, so a recreated edit session's
    // gauge facts reach the host even before the first tap (issue #62).
    var sessionGauges by mutableStateOf<List<String>>(emptyList())
    var savedFlash by mutableStateOf(false)
    var unsavedWarning by mutableStateOf(false)
    // Whether anything in this edit session reached the host: the cached
    // library thumbnail is stale even if the edit was undone or discarded.
    var sessionTouched by mutableStateOf(false)
    // The in-flight drag rects, pushed to the host through its geometry-only
    // seam. Empty means "the document is the geometry" — a commit re-pushes
    // the document, and leaving edit mode restores it.
    var layoutPreview by mutableStateOf("")
    // The poll target is read by the link loop every cycle, so changing it in
    // settings never tears the connection down.
    val pollRate = PollRate()
    var btPickerOpen by mutableStateOf(false)
    var btRationaleOpen by mutableStateOf(false)
    var btWarningFor by mutableStateOf<BondedDevice?>(null)
    var btDevices by mutableStateOf<List<BondedDevice>>(emptyList())
    // A saved gauge's editor asks whether exactly one palette entry carries
    // its document id; a save or delete changes that answer.
    var paletteVersion by mutableStateOf(0)
    // The frame-aspect dialog is transient, like the chrome it opens from.
    var aspectOpen by mutableStateOf(false)
    var gaugeVersion by mutableStateOf(0)
    var editorMessage by mutableStateOf<String?>(null)
    // Save to palette's own result, shown beside its button (issue #65).
    var paletteSaveMessage by mutableStateOf<String?>(null)
    var groupVersion by mutableStateOf(0)

    fun listBondedDevices(): List<BondedDevice> =
        runCatching { SppSerialLink.bondedDevices(context) }.getOrDefault(emptyList())

    fun openBluetoothPicker() {
        btDevices = listBondedDevices()
        btPickerOpen = true
    }

    fun useCable() {
        btPickerOpen = false
        btWarningFor = null
        error = null
        onSettings(settings.copy(bluetoothAddress = null, bluetoothName = null))
    }

    fun connectBluetooth(device: BondedDevice) {
        val address = normaliseBluetoothAddress(device.address) ?: return
        btPickerOpen = false
        btWarningFor = null
        error = null
        onSettings(
            settings.copy(
                bluetoothAddress = address,
                bluetoothName = device.name.trim().ifBlank { null },
                // The slower-than-cable warning is once per adapter, not once
                // per tap; pairing a different puck warns again.
                bluetoothWarned = (settings.bluetoothWarned + address).distinct(),
            ),
        )
    }

    /**
     * The gauge documents' seam: their facts are binding facts (host.js's
     * signature), so the static layer is drawn against them and the host
     * rebuilds. Passed as a quoted JSON array, the way `setDash` carries one.
     */
    fun pushGaugeDocuments(texts: List<String>) {
        if (texts.isEmpty()) return
        val array = "[" + texts.joinToString(",") + "]"
        webViewRef.value?.evaluateJavascript(
            "window.GyattHost && GyattHost.setGauges(${JSONObject.quote(array)})",
            null,
        )
    }

    fun pushGaugeDocument(text: String) = pushGaugeDocuments(listOf(text))

    /**
     * Pushes the active orientation layout (its pinned frame aspect and its
     * rendered dash) in one host call, so a session open, restore or target
     * switch never leaves a half-updated frame behind even when one of the two
     * values happens to match what the host already had.
     */
    fun pushOrientationLayout(aspect: Double, dash: String) {
        webViewRef.value?.setOrientationLayout(aspect, dash)
    }

    /**
     * The session state, applied to the bar and the surface in one place
     * (issue #62). [pushGauges] is for the paths that can change a gauge
     * document behind the current push — a restore, undo/redo, a reset-all or
     * a discard — where the host must rebuild from the whole buffer.
     */
    fun applySession(state: EditSession.State?, pushGauges: Boolean = false) {
        if (state == null) return
        dirty = state.dirty
        canUndo = state.canUndo
        canRedo = state.canRedo
        sessionNote = state.note
        editFrameAspect = state.frameAspect
        canResetLayout = state.canReset
        lockedKeys = state.lockedKeys
        // A new edit after a Save ends the "Saved" confirmation immediately.
        if (state.dirty) savedFlash = false
        if (state.canUndo || state.canRedo || state.dirty || state.restored) {
            sessionTouched = true
        }
        if (state.dashJson != dashJson) dashJson = state.dashJson
        // Keep the whole-buffer gauge set current even when this action did
        // not push it: a later undo pushes the set, and it must include a gauge
        // edit that happened since the set was last refreshed.
        if (state.gaugesJson != sessionGauges) sessionGauges = state.gaugesJson
        if (pushGauges) {
            gaugeVersion += 1
            pushGaugeDocuments(state.gaugesJson)
        }
    }

    fun refreshSession(pushGauges: Boolean = false) {
        applySession(store.editSessionState(entry.id), pushGauges)
    }

    // -- the palette window (issues #65, #71) ----------------------------------

    /**
     * Opens the palette window (issue #71, ADR 0006): the add-gauge interface
     * is its own Activity, so it is not a sheet the edit surface's gestures
     * can dismiss. Back from it returns to this edit surface.
     */
    fun openPaletteWindow() {
        collapseBubble()
        runCatching { context.startActivity(PaletteWindowActivity.intent(context)) }
            .onFailure {
                error = "There is no palette window to open: ${it.message}"
            }
    }

    /**
     * Adds one palette document through the buffered session (issue #65): the
     * add is one undo step, lands at the frame's centre on the page the host
     * is showing, and becomes the selection so the finger can drag it at once.
     *
     * The palette window (issue #71) calls this exact path for every Place and
     * gets [onResult] on the main thread: null when the gauge landed in the
     * buffer, or the refusal message to show in the window. Because the window
     * stays open across placements, each call adds one more buffered action.
     */
    fun addPaletteDocument(document: JsonObject, onResult: (String?) -> Unit) {
        val doc = dashDoc
        if (doc == null) {
            onResult("This dashboard's document could not be read.")
            return
        }
        fun add(index: Int) {
            val pageId = pageIdAt(doc, index) ?: pageIdAt(doc, 0)
            if (pageId == null) {
                onResult("This dashboard has no page to place a gauge on.")
                return
            }
            when (val outcome = store.addGaugeToSession(entry.id, pageId, document)) {
                is DocumentStore.AddGaugeOutcome.Refused -> onResult(outcome.message)
                is DocumentStore.AddGaugeOutcome.Added -> {
                    // The gauge document reaches the host before the instance
                    // that names it, so its first build already carries it.
                    applySession(outcome.state, pushGauges = true)
                    paletteVersion += 1
                    session = session.copy(
                        selectedKeys = EditSelection.single("$pageId::${outcome.gaugeId}"),
                        editorOpen = false,
                        groupEditorOpen = false,
                        pickerOpen = false,
                    ).normalized()
                    syncAspect()
                    onResult(null)
                }
            }
        }
        val view = webViewRef.value
        if (view == null) {
            add(0)
        } else {
            view.evaluateJavascript(PAGE_INDEX_PROBE) { raw ->
                add(raw?.trim('"')?.toIntOrNull() ?: 0)
            }
        }
    }

    /**
     * The gauge editor's Save to palette: the buffer's tuned document — with
     * uncommitted edits — becomes a library entry, or replaces the one it came
     * from. Works on the document, not a copy, so a gauge tuned before Save in
     * the dash still saves its full state.
     */
    fun saveGaugeToPalette(gaugeId: String, name: String, overwrite: String?) {
        val document = try {
            store.gaugeDocument(entry.id, gaugeId)
        } catch (e: Exception) {
            null
        }
        if (document == null) {
            paletteSaveMessage = "This gauge's document could not be read, so it was not saved."
            return
        }
        when (
            val outcome = runCatching {
                store.saveGaugeToPalette(document, name, overwrite)
            }.getOrElse {
                GaugeLibrary.Outcome.Refused(it.message ?: "The gauge could not be saved.")
            }
        ) {
            is GaugeLibrary.Outcome.Ok -> {
                paletteSaveMessage = if (overwrite != null) {
                    "Replaced \"${outcome.entry.name}\" in the palette."
                } else {
                    "Saved to the palette as \"${outcome.entry.name}\"."
                }
                paletteVersion += 1
            }
            is GaugeLibrary.Outcome.Refused -> paletteSaveMessage = outcome.message
        }
    }

    /**
     * Fork-on-first-edit (issue #68 re-scope): the gauge id an editor write
     * should target. A user gauge is returned as-is; a factory gauge is first
     * duplicated into Your gauges and the placed document/placement switch to
     * the copy in the buffered session (one undoable action), the editor's
     * selection moves to the copy, and a toast announces the fork. Null means
     * the fork was refused and [editorMessage] says why.
     */
    fun editableGaugeId(gaugeId: String, pageId: String): String? {
        val factory = runCatching { store.isFactoryGauge(gaugeId) }.getOrDefault(false)
        if (!factory) return gaugeId
        val outcome = runCatching { store.forkFactoryGauge(entry.id, gaugeId) }.getOrElse {
            FactoryForkOutcome.Refused(it.message ?: "The gauge could not be copied.")
        }
        return when (outcome) {
            is FactoryForkOutcome.Refused -> {
                editorMessage = outcome.message
                null
            }
            is FactoryForkOutcome.Forked -> {
                editorMessage = null
                applySession(outcome.state, pushGauges = true)
                session = session.copy(
                    selectedKeys = EditSelection.replaceRef(
                        session.selectedKeys,
                        gaugeId,
                        outcome.gaugeId,
                    ),
                ).normalized()
                syncAspect()
                paletteVersion += 1
                Toast.makeText(context, FACTORY_FORK_TOAST, Toast.LENGTH_SHORT).show()
                outcome.gaugeId
            }
        }
    }

    /**
     * One instance edit, written on commit only.
     *
     * While a gesture runs, the pending patch holds the rect in memory and the
     * host repositions its existing boxes from it (`setLayouts`); the document
     * is neither read nor re-serialised per touch move. On commit the patch is
     * baked into the **session buffer** (issue #62) — the host renders it, and
     * only Save writes it to `dash.json` (ADR 0004).
     */
    fun patch(
        pageId: String,
        gaugeRef: String,
        persist: Boolean,
        mode: AspectMode = AspectMode.Free,
        snap: Boolean = true,
        transform: (InstanceOverride) -> InstanceOverride,
    ) {
        val existing = pending.patch(pageId, gaugeRef) ?: InstanceOverride()
        pending = pending.with(pageId, gaugeRef, transform(existing))
        if (persist) {
            val written = store.patchDash(entry.id, pending.normalized(mode, snap).toJson())
            pending = Overrides.EMPTY
            if (written != null) dashJson = written
            refreshSession()
        }
    }

    /**
     * One 9-point align command on the selection (issues #40, #61).
     *
     * The rect is placed by [EditGeometry.align], which snaps the offset to the
     * 1% grid and clamps it inside the frame exactly as a drag does — a rect
     * wider than the frame (ADR 0005) included, so no command can throw. The
     * sides are not re-snapped and no aspect mode is involved: an alignment
     * never resizes a gauge.
     *
     * The write is one session action carrying exactly that rect, and the push
     * is geometry only: the preview seam repositions the box the host has
     * already built (no rebuild — the harness pins "geometry without a
     * rebuild"), while `dashJson` takes the buffer's text so the overlay and
     * the next rebuild read what the buffer says.
     */
    fun alignSelected(command: AlignCommand) {
        val instance = selected ?: return
        val rect = EditGeometry.align(instance.layout, command)
        if (rect == instance.layout) return
        val patch = Overrides.EMPTY.with(
            instance.pageId,
            instance.gaugeRef,
            InstanceOverride(layout = rect),
        )
        val written = store.patchDash(entry.id, patch.toJson()) ?: return
        dashJson = written
        refreshSession()
        placed = placed.map { if (it.key == instance.key) it.withLayout(rect) else it }
        layoutPreview = layoutPreviewFor(instance, rect)
    }

    fun enterEdit() {
        if (previewMode) return
        // A bundle the migration had to skip renders from its legacy file but
        // has no document to write into, and a torn document cannot be edited
        // either: refuse the edit surface loudly, naming the repair, so an
        // edit can never land in nothing.
        val blocker = store.editBlocker(entry.id)
        if (blocker != null) {
            error = blocker
            return
        }
        // Open the buffer for the orientation layout of the window's current
        // orientation before the overlay is live: no gesture may reach the
        // document while edit mode thinks a session exists. A torn gauge
        // refuses the surface by name, exactly as the restore path does.
        val requested = windowOrientation
        val opened = try {
            store.openEditSession(entry.id, requested)
        } catch (e: Exception) {
            error = e.message ?: "The edit session could not be opened."
            return
        }
        if (opened == null) {
            error = "This dashboard has no document to edit."
            return
        }
        chromeVisible = false
        moreOpen = false
        dirty = false
        canUndo = false
        canRedo = false
        sessionNote = null
        savedFlash = false
        unsavedWarning = false
        pendingSwitch = null
        sessionTouched = false
        clearClipboards()
        snapEnabled = true
        bubbleExpanded = false
        aspect = AspectModeState()
        applySession(opened, pushGauges = opened.restored)
        pushOrientationLayout(opened.frameAspect, opened.dashJson)
        // A restored draft may name the other orientation layout; turn the
        // window there and make that layout the target. Otherwise the window
        // orientation picks the target and the sensor stays unlocked.
        val target = opened.layoutOrientation
        val lock = if (target != windowOrientation) target else null
        // One assignment: entering edit closes chrome, settings and any stale
        // sheet in the same breath, so there is no frame of mixed state.
        session = DashboardSession(
            editMode = true,
            editTarget = target,
            editOrientationLock = lock,
        )
        layoutRevision += 1
    }

    /**
     * Leaves the edit surface, dropping the buffer. The buffer was either just
     * saved or deliberately discarded, so no uncommitted edit is lost here.
     * A Discard re-renders the host from the committed documents.
     */
    fun finishExit(discardBuffer: Boolean) {
        if (discardBuffer) {
            store.discardEditSession(entry.id)
            dashJson = store.dashJson(entry.id).orEmpty()
            // Gauge documents the buffer pushed may differ from the committed
            // set: put the documents' own values back into the host. A torn
            // committed gauge cannot be read; fall back to the bundle the
            // surface loaded with so the host never keeps rendering the
            // discarded buffer, and surface the read failure.
            val (texts, problem) = discardGaugeTexts(
                store,
                entry.id,
                bundle?.gaugesJson.orEmpty(),
            )
            problem?.let { error = it }
            pushGaugeDocuments(texts)
            gaugeVersion += 1
        } else {
            store.discardEditSession(entry.id)
        }
        unsavedWarning = false
        pendingSwitch = null
        savedFlash = false
        canUndo = false
        canRedo = false
        sessionNote = null
        sessionGauges = emptyList()
        session = DashboardSession.EMPTY
        pendingRemap = null
        editFrameAspect = null
        canResetLayout = false
        clearClipboards()
        snapEnabled = true
        bubbleExpanded = false
        aspect = AspectModeState()
        lockedKeys = emptySet()
        layoutRevision += 1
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
        }
        // The viewer resolves the orientation layout from the committed shared
        // dash document, never from a session's rendered alternate overlay.
        dashJson = store.dashJson(entry.id).orEmpty()
        if (sessionTouched) {
            // The library's offscreen renderer regenerates it on return.
            store.invalidateThumbnail(entry.id)
        }
        sessionTouched = false
        dirty = false
    }

    /**
     * Done / Back out of edit mode. A dirty buffer raises the Save / Discard /
     * Stay warning; a clean one leaves directly, because there is nothing to
     * lose.
     */
    fun requestExitEdit() {
        // Read the store, not the composition mirror: a Back delivered in the
        // recreate window (before LaunchedEffect's applySession) used to see
        // dirty=false and discard a dirty buffer's draft. If this store has not
        // opened the session yet, open it now so its restored draft answers.
        val state = store.editSessionState(entry.id)
            ?: runCatching {
                store.openEditSession(entry.id, session.editTarget ?: windowOrientation)
            }.getOrNull()
        if (state?.dirty == true) {
            applySession(state)
            unsavedWarning = true
        } else {
            finishExit(discardBuffer = false)
        }
    }

    /** Save, then either stay in edit or leave it (the warning's Save). */
    fun saveNow(thenExit: Boolean) {
        val saved = try {
            store.saveEditSession(entry.id)
        } catch (e: Exception) {
            error = "The edits could not be saved: ${e.message ?: "storage failed"}"
            false
        }
        if (!saved) {
            error = NO_EDIT_SESSION_TO_SAVE
            return
        }
        store.editSessionState(entry.id)?.let { applySession(it) }
        dirty = false
        savedFlash = true
        sessionTouched = true
        clearClipboards()
        store.invalidateThumbnail(entry.id)
        layoutRevision += 1
        if (thenExit) finishExit(discardBuffer = false)
    }

    // -- orientation layout target switching (Spec #112) ----------------------

    /**
     * Requests moving the edit target to [requested]. A dirty buffer prompts
     * Save / Discard / Stay first; a clean buffer — or a sensor rotation —
     * switches session immediately. [explicit] is true for a tap on the
     * Portrait | Landscape target control, which locks the window to that
     * orientation; false for a sensor rotation, which keeps following it.
     */
    fun requestTargetSwitch(requested: String, explicit: Boolean) {
        if (!session.editMode) return
        if (pendingSwitch != null) return
        val target = OrientationLayouts.normalizeOrientation(requested) ?: return
        val current = session.editTarget ?: return
        if (target == current) return
        val state = store.editSessionState(entry.id)
        val dirtyNow = state?.dirty == true
        if (targetSwitchNeedsPrompt(current, target, dirtyNow)) {
            state?.let { applySession(it) }
            pendingSwitch = TargetSwitchRequest(target = target, explicit = explicit)
        } else {
            performTargetSwitch(cleanTargetSwitch(target, explicit))
        }
    }

    /**
     * Answers the dirty target switch:
     * Save commits this orientation layout's buffer then switches; Discard
     * drops this session's edits then switches; Stay cancels — the target
     * stays and the window is locked back to the current target's orientation.
     */
    fun resolveSwitchPrompt(choice: TargetSwitchChoice) {
        val pending = pendingSwitch ?: return
        val current = session.editTarget ?: return
        val resolution = resolveTargetSwitch(
            choice = choice,
            currentTarget = current,
            pendingTarget = pending.target,
            explicit = pending.explicit,
        )
        when (choice) {
            TargetSwitchChoice.Save -> {
                val saved = try {
                    store.saveEditSession(entry.id)
                } catch (e: Exception) {
                    error = "The edits could not be saved: ${e.message ?: "storage failed"}"
                    false
                }
                if (!saved) {
                    error = NO_EDIT_SESSION_TO_SAVE
                    return
                }
                store.invalidateThumbnail(entry.id)
                layoutRevision += 1
                pendingSwitch = null
                performTargetSwitch(resolution)
            }
            TargetSwitchChoice.Discard -> {
                pendingSwitch = null
                performTargetSwitch(resolution)
            }
            TargetSwitchChoice.Stay -> {
                pendingSwitch = null
                // The dirty buffer stays exactly here; lock the window back to
                // the current target's orientation if it had rotated.
                session = session.copy(editOrientationLock = resolution.orientationLock)
            }
        }
    }

    /** Closes the resolved session and opens the target layout's fresh one. */
    private fun performTargetSwitch(resolution: TargetSwitchResolution) {
        // The current session is clean, just saved, or just discarded: closing
        // it drops its (now empty) history and starts the other layout fresh.
        store.discardEditSession(entry.id)
        val opened = try {
            store.openEditSession(entry.id, resolution.target)
        } catch (e: Exception) {
            error = e.message ?: "That layout could not be opened."
            return
        }
        if (opened == null) {
            error = "This dashboard has no document to edit."
            return
        }
        pending = Overrides.EMPTY
        if (layoutPreview.isNotEmpty()) {
            layoutPreview = ""
            webViewRef.value?.evaluateJavascript(
                "window.GyattHost && GyattHost.setLayouts(null)",
                null,
            )
        }
        applySession(opened, pushGauges = true)
        pushOrientationLayout(opened.frameAspect, opened.dashJson)
        clearClipboards()
        aspect = aspect.select(null)
        session = session.copy(
            editTarget = opened.layoutOrientation,
            editOrientationLock = resolution.orientationLock,
            selectedKeys = emptyList(),
            editorOpen = false,
            groupEditorOpen = false,
            pickerOpen = false,
            backgroundPageId = null,
            bubblePage = EditBubblePage.Root,
        ).normalized()
        layoutRevision += 1
    }

    fun undo() {
        applySession(store.undoEditSession(entry.id), pushGauges = true)
        reconcileSelectionWithDash()
        editorMessage = null
    }

    fun redo() {
        applySession(store.redoEditSession(entry.id), pushGauges = true)
        reconcileSelectionWithDash()
        editorMessage = null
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
            // The draft is derived from the document (see `backgroundDraft`);
            // the session only records which page the sheet is about.
            if (pageBackgroundOf(doc, pageId) == null) return
            session = session.copy(backgroundPageId = pageId)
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

    /**
     * One gauge-document write from the editor (issue #60): the display range
     * and the units, each written into the session buffer, and one push of the
     * document the host rebuilds from.
     *
     * The whole Apply is **one undo step** (issue #62), however many fields it
     * touches. A range the store refuses — a reversed pair, say — writes
     * nothing at all: the units in the same Apply are left alone too, and the
     * sheet says why.
     */
    fun applyGauge(gaugeId: String, min: Double, max: Double, units: String?) {
        var written: String? = null
        var refused: String? = null
        store.batchEditSession(entry.id) {
            if (editorFacts?.min != min || editorFacts?.max != max) {
                when (val outcome = store.setGaugeRange(entry.id, gaugeId, min, max)) {
                    is GaugeEdits.Outcome.Refused -> refused = outcome.message
                    is GaugeEdits.Outcome.Written -> written = outcome.text
                }
            }
            if (refused == null && units != editorFacts?.units) {
                when (val outcome = store.setGaugeUnits(entry.id, gaugeId, units)) {
                    is GaugeEdits.Outcome.Refused -> refused = outcome.message
                    is GaugeEdits.Outcome.Written -> written = outcome.text
                }
            }
        }
        editorMessage = refused
        refreshSession()
        if (refused != null) return
        val text = written ?: return
        gaugeVersion += 1
        pushGaugeDocument(text)
    }

    /** One gauge-document write's result, in the editor's words. */
    fun applyGaugeOutcome(outcome: GaugeEdits.Outcome): Boolean = when (outcome) {
        is GaugeEdits.Outcome.Refused -> {
            editorMessage = outcome.message
            false
        }
        is GaugeEdits.Outcome.Written -> {
            editorMessage = null
            refreshSession()
            gaugeVersion += 1
            pushGaugeDocument(outcome.text)
            true
        }
    }

    /**
     * One dash-document write's result: groups, membership and state colours
     * are binding facts too, so the `dashJson` assignment rebuilds the hosts.
     */
    fun applyDashOutcome(outcome: GroupEdits.Outcome): Boolean = when (outcome) {
        is GroupEdits.Outcome.Refused -> {
            editorMessage = outcome.message
            false
        }
        is GroupEdits.Outcome.Written -> {
            editorMessage = null
            dashJson = outcome.text
            refreshSession()
            groupVersion += 1
            true
        }
    }

    // -- gauge-editing overhaul UI actions -------------------------------------

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun clearClipboards() {
        placementClipboard = emptyList()
        attributeClipboard = null
    }

    fun selectedInstancesNow(): List<PlacedInstance> = session.selectedKeys.mapNotNull { key ->
        placed.firstOrNull { it.key == key }
    }

    fun syncAspect() {
        aspect = if (session.selectedKeys.size == 1) {
            aspect.select(session.selectedKeys.firstOrNull())
        } else {
            aspect.select(null)
        }
    }

    fun replaceSelection(keys: List<String>) {
        session = session.copy(selectedKeys = keys).normalized()
        syncAspect()
    }

    fun tapGauge(instance: PlacedInstance, selectionMode: Boolean) {
        val old = session.selectedKeys
        val next = if (selectionMode) {
            EditSelection.toggle(old, instance.key)
        } else {
            EditSelection.single(instance.key)
        }
        if (next == old) return
        replaceSelection(next)
    }

    fun holdGauge(instance: PlacedInstance) {
        editorMessage = null
        paletteSaveMessage = null
        session = session.copy(
            selectedKeys = EditSelection.single(instance.key),
            editorOpen = false,
            groupEditorOpen = false,
            pickerOpen = false,
            bubblePage = EditBubblePage.GaugeActions,
        ).normalized()
        syncAspect()
        bubbleExpanded = true
    }

    fun dragStartGauge(instance: PlacedInstance) {
        val next = EditSelection.single(instance.key)
        if (next != session.selectedKeys) {
            replaceSelection(next)
        }
    }

    fun onEmptyTap() {
        session = session.copy(
            selectedKeys = emptyList(),
            bubblePage = EditBubblePage.Root,
        ).normalized()
        aspect = aspect.select(null)
    }

    fun gaugeInteraction() {
        // Pressing a gauge collapses only the Root panel; selection pages stay
        // open so taps and gestures keep working on them.
        if (bubbleExpanded && session.bubblePage == EditBubblePage.Root) {
            bubbleExpanded = false
        }
    }

    fun cycleAspect() {
        val key = session.selectedKeys.firstOrNull() ?: return
        aspect = aspect.select(key).cycle()
    }

    fun setAspectMode(mode: AspectMode) {
        val key = session.selectedKeys.firstOrNull() ?: return
        aspect = aspect.select(key).copy(mode = mode)
    }

    /** Handle tap/drag: expanding opens Root; collapsing resets the page to Root. */
    fun changeBubbleExpanded(expanded: Boolean) {
        session = session.copy(bubblePage = EditBubblePage.Root).normalized()
        bubbleExpanded = expanded
    }

    fun collapseBubble() {
        session = session.copy(bubblePage = EditBubblePage.Root).normalized()
        bubbleExpanded = false
    }

    fun bubbleBack() {
        val next = EditSelection.parentOf(session.bubblePage, session.selectedKeys.size)
        session = session.copy(bubblePage = next).normalized()
    }

    fun setBubblePage(page: EditBubblePage) {
        session = session.copy(bubblePage = page).normalized()
    }

    fun reconcileSelectionWithDash() {
        val valid = EditSelection.retainValid(session.selectedKeys, keysInDash(dashJson))
        if (valid != session.selectedKeys) {
            session = session.copy(selectedKeys = valid).normalized()
        } else {
            session = session.normalized()
        }
        syncAspect()
    }

    fun copySelected() {
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) {
            toast("Select a gauge to copy.")
            return
        }
        val pageId = instances.first().pageId
        val refs = instances.map { it.gaugeRef }
        val entries = runCatching { store.copySelection(entry.id, pageId, refs) }
            .getOrNull()
            .orEmpty()
        if (entries.isEmpty()) {
            toast("Nothing to copy.")
            return
        }
        placementClipboard = entries
        toast(if (entries.size == 1) "Copied gauge" else "Copied ${entries.size} gauges")
    }

    fun pasteSelected() {
        val clipboard = placementClipboard
        if (clipboard.isEmpty()) {
            toast("Copy a gauge first.")
            return
        }
        val targetPageId = selectedInstancesNow().firstOrNull()?.pageId
            ?: session.selectedKeys.firstOrNull()?.let(PlacementLocks::pageId)
        if (targetPageId == null) {
            toast("Select a gauge on the page to paste onto.")
            return
        }
        when (val outcome = store.pasteInstances(entry.id, targetPageId, clipboard)) {
            is DocumentStore.CopyInstancesOutcome.Refused -> toast(outcome.message)
            is DocumentStore.CopyInstancesOutcome.Copied -> {
                applySession(outcome.state, pushGauges = true)
                paletteVersion += 1
                outcome.paletteProblem?.let { toast(it) }
                val keys = outcome.refs.map { "$targetPageId::$it" }
                replaceSelection(keys)
                toast(if (keys.size == 1) "Pasted gauge" else "Pasted ${keys.size} gauges")
            }
        }
    }

    fun duplicateSelected() {
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) {
            toast("Select a gauge to duplicate.")
            return
        }
        val pageId = instances.first().pageId
        val refs = instances.map { it.gaugeRef }
        when (val outcome = store.duplicateInstances(entry.id, pageId, refs)) {
            is DocumentStore.CopyInstancesOutcome.Refused -> toast(outcome.message)
            is DocumentStore.CopyInstancesOutcome.Copied -> {
                applySession(outcome.state, pushGauges = true)
                paletteVersion += 1
                outcome.paletteProblem?.let { toast(it) }
                val keys = outcome.refs.map { "$pageId::$it" }
                replaceSelection(keys)
                toast(if (keys.size == 1) "Duplicated gauge" else "Duplicated ${keys.size} gauges")
            }
        }
    }

    fun deleteSelected() {
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) return
        val pageId = instances.first().pageId
        val refs = instances.map { it.gaugeRef }
        when (val outcome = store.deleteInstances(entry.id, pageId, refs)) {
            is DocumentStore.DeleteInstancesOutcome.Refused -> toast(outcome.message)
            is DocumentStore.DeleteInstancesOutcome.Deleted -> {
                applySession(outcome.state, pushGauges = true)
                session = session.copy(
                    selectedKeys = emptyList(),
                    editorOpen = false,
                    groupEditorOpen = false,
                    pickerOpen = false,
                    bubblePage = EditBubblePage.Root,
                ).normalized()
                aspect = aspect.select(null)
                toast(if (outcome.refs.size == 1) "Deleted gauge" else "Deleted ${outcome.refs.size} gauges")
            }
        }
    }

    fun openAttributes() {
        editorMessage = null
        paletteSaveMessage = null
        session = session.copy(
            editorOpen = true,
            groupEditorOpen = false,
            pickerOpen = false,
        ).normalized()
    }

    fun copyAttributes() {
        val anchor = selectedInstancesNow().firstOrNull()
        if (anchor == null) {
            toast("Select a gauge to copy attributes from.")
            return
        }
        val document = runCatching { store.gaugeDocument(entry.id, anchor.gaugeRef) }.getOrNull()
        if (document == null) {
            toast("This gauge's document could not be read.")
            return
        }
        attributeClipboard = document
        toast("Copied attributes")
    }

    /**
     * Apply the attribute clipboard to every selected gauge as one action.
     * Factory targets are forked first through the existing fork path, so the
     * paste never writes a factory document and selection keys follow the
     * copies. True when the action ran (even if nothing changed).
     */
    fun pasteAttributes(subset: AttributeSubset): Boolean {
        val source = attributeClipboard
        if (source == null) {
            toast("Copy attributes first.")
            return false
        }
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) {
            toast("Select a gauge first.")
            return false
        }
        val byOld = LinkedHashMap<String, String>()
        var forked = false
        var refusal: String? = null
        var changed = 0
        var pasted = false
        // One batched session action covers any factory forks plus the paste,
        // so Undo reverses the whole attribute paste.
        store.batchEditSession(entry.id) {
            for (instance in instances) {
                val old = instance.gaugeRef
                if (old in byOld) continue
                val factory = runCatching { store.isFactoryGauge(old) }.getOrDefault(false)
                if (!factory) {
                    byOld[old] = old
                    continue
                }
                val outcome = runCatching { store.forkFactoryGauge(entry.id, old) }.getOrElse {
                    FactoryForkOutcome.Refused(it.message ?: "The gauge could not be copied.")
                }
                when (outcome) {
                    is FactoryForkOutcome.Refused -> {
                        refusal = outcome.message
                        break
                    }
                    is FactoryForkOutcome.Forked -> {
                        byOld[old] = outcome.gaugeId
                        forked = true
                    }
                }
            }
            if (refusal == null) {
                val targetIds = instances.map { byOld[it.gaugeRef] ?: it.gaugeRef }.distinct()
                val paste = store.pasteGaugeAttributes(entry.id, targetIds, source, subset)
                if (paste != null) {
                    changed = paste.changed
                    pasted = true
                }
            }
        }
        if (forked) {
            var keys = session.selectedKeys
            for (instance in instances) {
                val next = byOld[instance.gaugeRef]
                if (next != null && next != instance.gaugeRef) {
                    keys = EditSelection.replaceRef(keys, instance.gaugeRef, next)
                }
            }
            session = session.copy(selectedKeys = keys).normalized()
            syncAspect()
            paletteVersion += 1
        }
        if (forked || pasted) {
            applySession(store.editSessionState(entry.id), pushGauges = true)
        }
        if (refusal != null) {
            editorMessage = refusal
            toast(refusal!!)
            return false
        }
        if (!pasted) {
            toast("Open this dashboard's edit surface before pasting attributes.")
            return false
        }
        val word = when (subset) {
            AttributeSubset.All -> "attributes"
            AttributeSubset.Look -> "look"
            AttributeSubset.Motion -> "motion"
            AttributeSubset.Data -> "data"
        }
        if (changed > 0) {
            val targetWord = if (changed == 1) "gauge" else "gauges"
            toast("Pasted $word into $changed $targetWord")
        } else {
            toast("Those attributes already match")
        }
        return true
    }

    fun pasteSubset(subset: AttributeSubset) {
        if (pasteAttributes(subset)) {
            val parent = EditSelection.parentOf(session.bubblePage, session.selectedKeys.size)
            session = session.copy(bubblePage = parent).normalized()
        }
    }

    fun resetOverridesSelected() {
        val anchor = selectedInstancesNow().firstOrNull() ?: return
        val state = store.clearInstanceOverrides(entry.id, anchor.pageId, anchor.gaugeRef)
        if (state == null) {
            toast("No instance overrides to reset.")
            return
        }
        pending = pending.without(anchor.pageId, anchor.gaugeRef)
        applySession(state)
        toast("Instance overrides reset")
    }

    fun applyMultiLayouts(rects: Map<String, LayoutRect>, message: String) {
        if (rects.isEmpty()) return
        val instances = selectedInstancesNow()
        val pageId = instances.firstOrNull()?.pageId ?: return
        val changed = rects.any { (ref, rect) ->
            instances.firstOrNull { it.gaugeRef == ref }?.layout != rect
        }
        if (!changed) {
            toast("No change")
            return
        }
        val state = store.applyLayouts(
            entry.id,
            pageId,
            rects.mapValues { (_, rect) -> rect.toLayoutJson() },
        )
        if (state == null) {
            toast("The layout could not be updated.")
            return
        }
        applySession(state)
        placed = placed.map { instance ->
            val next = rects[instance.gaugeRef]
            if (instance.pageId == pageId && next != null) instance.withLayout(next) else instance
        }
        layoutPreview = layoutPreviewsFor(pageId, rects)
        toast(message)
    }

    fun alignToAnchorSelected(command: AnchorAlignCommand) {
        val instances = selectedInstancesNow()
        if (instances.size < 2) return
        val anchor = instances.first()
        val rects = LinkedHashMap<String, LayoutRect>()
        for (index in 1 until instances.size) {
            val instance = instances[index]
            val next = EditGeometry.alignToAnchor(anchor.layout, instance.layout, command)
            if (next != instance.layout) rects[instance.gaugeRef] = next
        }
        if (rects.isEmpty()) {
            toast("Already aligned.")
            return
        }
        applyMultiLayouts(rects, "Aligned ${instances.size} gauges")
    }

    fun distributeSelected(horizontal: Boolean) {
        val instances = selectedInstancesNow()
        if (instances.size < 3) {
            toast("Select at least three gauges to distribute.")
            return
        }
        val next = EditGeometry.distribute(instances.map { it.layout }, horizontal)
        val rects = LinkedHashMap<String, LayoutRect>()
        instances.forEachIndexed { index, instance ->
            if (next[index] != instance.layout) rects[instance.gaugeRef] = next[index]
        }
        if (rects.isEmpty()) {
            toast("Already evenly spaced.")
            return
        }
        applyMultiLayouts(
            rects,
            if (horizontal) "Distributed horizontally" else "Distributed vertically",
        )
    }

    fun matchSizeSelected(match: MatchSize) {
        val instances = selectedInstancesNow()
        if (instances.size < 2) return
        val anchor = instances.first()
        val rects = LinkedHashMap<String, LayoutRect>()
        for (index in 1 until instances.size) {
            val instance = instances[index]
            val next = EditGeometry.matchSize(anchor.layout, instance.layout, match)
            if (next != instance.layout) rects[instance.gaugeRef] = next
        }
        if (rects.isEmpty()) {
            toast("Already matched.")
            return
        }
        applyMultiLayouts(rects, "Matched ${instances.size} gauges")
    }

    fun groupSelectedNow() {
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) return
        val pageId = instances.first().pageId
        val refs = instances.map { it.gaugeRef }
        val anchorRef = instances.first().gaugeRef
        when (val outcome = store.groupSelected(entry.id, pageId, refs, anchorRef)) {
            is DocumentStore.GroupSelectedOutcome.Refused -> toast(outcome.message)
            is DocumentStore.GroupSelectedOutcome.Grouped -> {
                applySession(outcome.state)
                groupVersion += 1
                toast("Grouped in “${outcome.groupId}”")
            }
        }
    }

    fun ungroupSelectedNow() {
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) return
        val pageId = instances.first().pageId
        val refs = instances.map { it.gaugeRef }
        val state = store.ungroupSelected(entry.id, pageId, refs)
        if (state == null) {
            toast("Nothing to ungroup.")
            return
        }
        applySession(state)
        groupVersion += 1
        toast("Ungrouped")
    }

    fun reorderSelected(command: ZOrderCommand) {
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) return
        val pageId = instances.first().pageId
        val refs = instances.map { it.gaugeRef }
        val state = store.reorderInstances(entry.id, pageId, refs, command)
        if (state == null) {
            toast("Already at the edge.")
            return
        }
        applySession(state)
        placed = placedWithZFromDash(placed, state.dashJson, pageId)
        val message = when (command) {
            ZOrderCommand.BringForward -> "Brought forward"
            ZOrderCommand.SendBackward -> "Sent backward"
            ZOrderCommand.BringToFront -> "Brought to front"
            ZOrderCommand.SendToBack -> "Sent to back"
        }
        toast(message)
    }

    fun toggleLockSelected() {
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) return
        val pageId = instances.first().pageId
        val refs = instances.map { it.gaugeRef }
        val allLocked = EditSelection.allLocked(session.selectedKeys, lockedKeys)
        val nextLocked = !allLocked
        val state = store.setLocked(entry.id, pageId, refs, nextLocked)
        if (state == null) {
            toast(if (nextLocked) "Already locked" else "Already unlocked")
            return
        }
        applySession(state)
        toast(
            if (nextLocked) {
                if (refs.size == 1) "Gauge locked" else "${refs.size} gauges locked"
            } else {
                if (refs.size == 1) "Gauge unlocked" else "${refs.size} gauges unlocked"
            },
        )
    }

    fun toggleSnap() {
        snapEnabled = !snapEnabled
        toast(if (snapEnabled) "Snap on" else "Snap off")
    }

    fun applyTransformSelected(rect: LayoutRect): String? {
        val instance = selectedInstancesNow().singleOrNull()
            ?: return "Select one gauge to transform."
        if (rect == instance.layout) {
            toast("No change")
            return null
        }
        val state = store.applyLayouts(
            entry.id,
            instance.pageId,
            mapOf(instance.gaugeRef to rect.toLayoutJson()),
        ) ?: return "This layout could not be updated."
        applySession(state)
        placed = placed.map { if (it.key == instance.key) it.withLayout(rect) else it }
        layoutPreview = layoutPreviewFor(instance, rect)
        toast("Transform applied")
        return null
    }

    fun resetLayoutSelected() {
        val instance = selectedInstancesNow().singleOrNull()
            ?: return
        val state = store.resetInstanceLayout(entry.id, instance.pageId, instance.gaugeRef)
        if (state == null) {
            toast("Nothing to reset.")
            return
        }
        applySession(state)
        instanceLayoutFromDash(state.dashJson, instance.pageId, instance.gaugeRef)?.let { rect ->
            placed = placed.map { if (it.key == instance.key) it.withLayout(rect) else it }
            layoutPreview = layoutPreviewFor(instance, rect)
        }
        toast("Position reset to baseline")
    }

    fun resetAll() {
        if (store.resetToBaseline(entry.id)) {
            pending = Overrides.EMPTY
            applySession(store.editSessionState(entry.id), pushGauges = true)
        }
        session = session.copy(
            selectedKeys = emptyList(),
            editorOpen = false,
            groupEditorOpen = false,
            pickerOpen = false,
            bubblePage = EditBubblePage.Root,
        ).normalized()
        aspect = aspect.select(null)
    }

    fun bubbleActions(): EditBubbleActions = EditBubbleActions(
        onLayoutTarget = { target -> requestTargetSwitch(target, explicit = true) },
        onDone = { requestExitEdit() },
        onUndo = { undo() },
        onRedo = { redo() },
        onSave = { saveNow(thenExit = false) },
        onToggleGrid = { gridOn = !gridOn },
        onAlign = { alignSelected(it) },
        onBackground = { openBackground() },
        onResetAll = { resetAll() },
        onAddGauge = { openPaletteWindow() },
        onBack = { bubbleBack() },
        onToggleSnap = { toggleSnap() },
        onCopy = { copySelected() },
        onPaste = { pasteSelected() },
        onDuplicate = { duplicateSelected() },
        onDelete = { deleteSelected() },
        onAttributes = { openAttributes() },
        onTransform = { setBubblePage(EditBubblePage.Transform) },
        onCopyAttributes = { copyAttributes() },
        onPasteAttributes = { pasteAttributes(AttributeSubset.All) },
        onPasteSpecial = { setBubblePage(EditBubblePage.PasteSpecial) },
        onBringForward = { reorderSelected(ZOrderCommand.BringForward) },
        onSendBackward = { reorderSelected(ZOrderCommand.SendBackward) },
        onBringToFront = { reorderSelected(ZOrderCommand.BringToFront) },
        onSendToBack = { reorderSelected(ZOrderCommand.SendToBack) },
        onToggleLock = { toggleLockSelected() },
        onResetOverrides = { resetOverridesSelected() },
        onAlignToAnchor = { alignToAnchorSelected(it) },
        onDistribute = { distributeSelected(it) },
        onMatchSize = { matchSizeSelected(it) },
        onGroup = { groupSelectedNow() },
        onUngroup = { ungroupSelectedNow() },
        onApplyTransform = { rect -> applyTransformSelected(rect) },
        onResetLayout = { resetLayoutSelected() },
        onAspectMode = { setAspectMode(it) },
        onPasteSubset = { subset -> pasteSubset(subset) },
    )

    fun leaveDashboard() {
        if (sessionTouched) {
            store.invalidateThumbnail(entry.id)
            sessionTouched = false
        }
        onBack()
    }

}

@Composable
private fun rememberDashboardState(
    entry: LibraryEntry,
    bundle: Bundle?,
    store: LibraryStore,
    settings: Settings,
    onSettings: (Settings) -> Unit,
    onBack: () -> Unit,
    previewMode: Boolean,
): DashboardState {
    // A recreate is not a cold start: the toggle the user flipped comes back.
    // TEST_SIGNAL_DEFAULT still governs a fresh normal dashboard; a staged
    // whole-dashboard preview starts sweeping (Spec #93, PreviewTestSignal).
    val testSignalOnState = rememberSaveable(entry.id) {
        mutableStateOf(PreviewTestSignal.initialOn(isStagedPreview = previewMode))
    }
    // What the user is inside: edit mode, the selection, the sheets and the
    // settings overlay. It is one saveable object because a recreation (a
    // headlight day/night switch, a font-scale change) must bring all of it
    // back coherently, not flag by flag; see DashboardSession.
    val sessionState = rememberSaveable(entry.id, stateSaver = DashboardSession.Saver) {
        mutableStateOf(DashboardSession.EMPTY)
    }
    // The persistent grid (issues #40, #61) is a display preference, not a
    // document fact: it survives a recreation and a new entry starts without
    // it. Nothing in the gesture path reads it — the grid is for the eyes.
    val gridOnState = rememberSaveable(entry.id) { mutableStateOf(false) }
    // The Edit bubble (issue #63): where it rests is a session preference, so
    // it survives a recreation like the grid; whether its panel is open is
    // transient — leaving edit closes it, and Back collapses it.
    val bubbleSpotState = rememberSaveable(entry.id, stateSaver = BubbleSpot.Saver) {
        mutableStateOf(BubbleSpot.DEFAULT)
    }
    val bubbleExpandedState = rememberSaveable(entry.id) { mutableStateOf(false) }
    val snapEnabledState = rememberSaveable(entry.id) { mutableStateOf(true) }
    val context = LocalContext.current
    val state = remember(entry.id) {
        DashboardState(
            entry = entry,
            bundle = bundle,
            store = store,
            settings = settings,
            onSettings = onSettings,
            onBack = onBack,
            context = context,
            previewMode = previewMode,
            testSignalOnState = testSignalOnState,
            sessionState = sessionState,
            gridOnState = gridOnState,
            bubbleSpotState = bubbleSpotState,
            bubbleExpandedState = bubbleExpandedState,
            snapEnabledState = snapEnabledState,
        )
    }
    state.entry = entry
    state.bundle = bundle
    state.store = store
    state.settings = settings
    state.onSettings = onSettings
    state.onBack = onBack
    state.context = context
    state.previewMode = previewMode
    return state
}

@Composable
private fun BoxScope.DashboardStageSurface(
    bundleJson: String?,
    bundle: Bundle?,
    openError: String?,
    frameAspect: Double,
    testSignalOn: Boolean,
    previewMode: Boolean,
    dashJson: String,
    sessionGauges: List<String>,
    layoutPreview: String,
    editMode: Boolean,
    safeInsetTop: Float,
    onLoaded: () -> Unit,
    onFirstPaint: () -> Unit,
    onError: (String) -> Unit,
    onShowChrome: () -> Unit,
    onViewReady: (WebView) -> Unit,
    onInstances: (String) -> Unit,
    onFrame: (String) -> Unit,
) {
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
            frameAspect = frameAspect,
            testSignalOn = testSignalOn,
            onLoaded = onLoaded,
            onFirstPaint = onFirstPaint,
            onError = onError,
            onShowChrome = onShowChrome,
            onViewReady = onViewReady,
            dashJson = dashJson,
            gaugesJson = sessionGauges,
            layoutPreview = layoutPreview,
            editMode = editMode,
            safeInsetTop = safeInsetTop,
            onInstances = onInstances,
            onFrame = onFrame,
        )
    }
}

@Composable
private fun DashboardEditOverlayLayer(
    placed: List<PlacedInstance>,
    selectedKeys: List<String>,
    lockedKeys: Set<String>,
    aspectMode: AspectMode,
    onCycleAspect: () -> Unit,
    snap: Boolean,
    frame: LayoutRect?,
    gridOn: Boolean,
    safeInsetTop: Dp,
    safeInsetLeft: Dp,
    safeInsetRight: Dp,
    onTapGauge: (PlacedInstance) -> Unit,
    onHoldGauge: (PlacedInstance) -> Unit,
    onDragStart: (PlacedInstance) -> Unit,
    onEmptyTap: () -> Unit,
    onManipulating: (Boolean) -> Unit,
    onGaugeInteraction: () -> Unit,
    onLayout: (PlacedInstance, LayoutRect, Boolean, AspectMode) -> Unit,
) {
    EditOverlay(
        modifier = Modifier.fillMaxSize(),
        instances = placed,
        selectedKeys = selectedKeys,
        lockedKeys = lockedKeys,
        aspectMode = aspectMode,
        onCycleAspect = onCycleAspect,
        snap = snap,
        frame = frame,
        grid = gridOn,
        safeInsetTop = safeInsetTop,
        safeInsetLeft = safeInsetLeft,
        safeInsetRight = safeInsetRight,
        onTapGauge = onTapGauge,
        onHoldGauge = onHoldGauge,
        onDragStart = onDragStart,
        onEmptyTap = onEmptyTap,
        onManipulating = onManipulating,
        onGaugeInteraction = onGaugeInteraction,
        onLayout = onLayout,
    )
}

@Composable
private fun DashboardEditBubbleLayer(
    spot: BubbleSpot,
    onSpot: (BubbleSpot) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    ui: EditBubbleUi,
    actions: EditBubbleActions,
    safeInsetLeft: Dp,
    safeInsetRight: Dp,
) {
    EditBubble(
        modifier = Modifier.fillMaxSize(),
        spot = spot,
        onSpot = onSpot,
        expanded = expanded,
        onExpandedChange = onExpandedChange,
        ui = ui,
        actions = actions,
        safeInsetLeft = safeInsetLeft,
        safeInsetRight = safeInsetRight,
    )
}

@Composable
private fun BoxScope.DashboardChromeHost(
    visible: Boolean,
    entry: LibraryEntry,
    orientation: String,
    layoutOrientation: String,
    isDocumentLayout: Boolean,
    aspect: Double?,
    baselineAspect: Double,
    testSignalOn: Boolean,
    linkState: LinkState,
    activeDefinition: EcuDefinition?,
    supervisor: LinkSupervisor?,
    btAddress: String?,
    usbAttached: Boolean,
    pageCount: Int,
    currentPage: Int,
    moreOpen: Boolean,
    topInset: androidx.compose.ui.unit.Dp,
    leftInset: androidx.compose.ui.unit.Dp,
    rightInset: androidx.compose.ui.unit.Dp,
    onMoreOpenChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    onOrientation: () -> Unit,
    onAspect: () -> Unit,
    onToggleTestSignal: () -> Unit,
    onEdit: () -> Unit,
    onSettings: () -> Unit,
    onConnect: () -> Unit,
    onBluetooth: () -> Unit,
    onPage: (Int) -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth(),
        enter = slideInVertically(
            initialOffsetY = { -it },
            animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
        ) + fadeIn(tween(durationMillis = 180)),
        exit = slideOutVertically(
            targetOffsetY = { -it },
            animationSpec = tween(durationMillis = 200, easing = FastOutLinearInEasing),
        ) + fadeOut(tween(durationMillis = 140)),
    ) {
        ChromeBar(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = leftInset, end = rightInset),
            name = entry.name,
            orientation = orientation,
            layoutOrientation = layoutOrientation,
            isDocumentLayout = isDocumentLayout,
            aspect = aspect,
            baselineAspect = baselineAspect,
            testSignalOn = testSignalOn,
            linkState = linkState,
            expectedSignature = activeDefinition?.signature,
            supervisorReady = supervisor != null,
            running = supervisor?.isRunning == true,
            bluetoothActive = btAddress != null,
            connectReady = supervisor?.isRunning == true ||
                btAddress != null ||
                usbAttached,
            pageCount = pageCount,
            currentPage = currentPage,
            moreOpen = moreOpen,
            topInset = topInset,
            onMoreOpenChange = onMoreOpenChange,
            onBack = onBack,
            onOrientation = onOrientation,
            onAspect = onAspect,
            onToggleTestSignal = onToggleTestSignal,
            onEdit = onEdit,
            onSettings = onSettings,
            onConnect = onConnect,
            onBluetooth = onBluetooth,
            onPage = onPage,
        )
    }
}

@Composable
private fun BoxScope.DashboardStatusStrips(
    sensorHint: String?,
    error: String?,
    leftInset: Dp,
    rightInset: Dp,
) {
    Column(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .padding(start = leftInset, end = rightInset)
            .padding(bottom = 8.dp),
    ) {
        AnimatedStatusStrip(
            text = sensorHint,
            container = MaterialTheme.colorScheme.surfaceContainerHigh,
            content = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        AnimatedStatusStrip(
            text = error,
            container = MaterialTheme.colorScheme.errorContainer,
            content = MaterialTheme.colorScheme.onErrorContainer,
        )
    }
}

/**
 * A notice strip that fades and expands into the bottom stack, keeping the
 * last text while it fades out. The error pair (sensor hint / error) is drawn
 * in one place; transient messages never jump the layout.
 */
@Composable
private fun AnimatedStatusStrip(text: String?, container: Color, content: Color) {
    var lastText by remember { mutableStateOf<String?>(null) }
    if (text != null) lastText = text
    AnimatedVisibility(
        visible = text != null,
        enter = fadeIn(tween(durationMillis = 180)) + expandVertically(
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        ),
        exit = fadeOut(tween(durationMillis = 140)) + shrinkVertically(
            animationSpec = tween(durationMillis = 180, easing = FastOutLinearInEasing),
        ),
    ) {
        lastText?.let { message ->
            StatusStrip(
                text = message,
                container = container,
                content = content,
            )
        }
    }
}

@Composable
private fun BoxScope.DashboardStagedPreview(
    preview: StagedPreviewUi?,
    compact: Boolean,
    showStatusRow: Boolean,
    safeInsetLeft: Dp,
    safeInsetRight: Dp,
) {
    DashboardStagedPreviewCard(
        preview = preview,
        compact = compact,
        showStatusRow = showStatusRow,
        safeInsetLeft = safeInsetLeft,
        safeInsetRight = safeInsetRight,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .imePadding()
            .padding(
                start = safeInsetLeft + 12.dp,
                end = safeInsetRight + 12.dp,
                bottom = 12.dp,
            ),
    )
}

/**
 * The Accept / Discard card itself. In normal windows it is the bottom overlay
 * above the dashboard WebView; in a compact Code tab the host docks this same
 * card below the code pane in the Column flow instead (issue #116 F1).
 */
@Composable
private fun DashboardStagedPreviewCard(
    preview: StagedPreviewUi?,
    compact: Boolean,
    showStatusRow: Boolean,
    safeInsetLeft: Dp,
    safeInsetRight: Dp,
    modifier: Modifier = Modifier,
) {
    preview?.let { stagedPreview ->
        androidx.compose.material3.Surface(
            modifier = modifier,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 4.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        horizontal = if (compact) 12.dp else 14.dp,
                        vertical = if (compact) 8.dp else 10.dp,
                    ),
            ) {
                if (showStatusRow) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (stagedPreview.readOnly) {
                                "Preview — read-only, not in the library"
                            } else {
                                "Preview — not in the library yet"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                        )
                        if (stagedPreview.onToggleTestSignal != null) {
                            FilterChip(
                                selected = stagedPreview.testSignalOn,
                                onClick = {
                                    stagedPreview.onToggleTestSignal?.invoke()
                                },
                                enabled = !stagedPreview.busy,
                                label = { Text("Test signal") },
                            )
                        }
                    }
                }
                val warnings = dev.gyattodash.app.DashboardPasteUi.warningSummary(
                    stagedPreview.warnings,
                )
                Text(
                    warnings ?: "All channel bindings resolve against the active ECU definition.",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (warnings == null) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.tertiary
                    },
                    maxLines = if (compact) 1 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                )
                stagedPreview.message?.let { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (stagedPreview.messageIsError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                if (
                    !stagedPreview.readOnly &&
                    stagedPreview.editableName != null &&
                    stagedPreview.onEditableNameChange != null
                ) {
                    OutlinedTextField(
                        value = stagedPreview.editableName,
                        onValueChange = stagedPreview.onEditableNameChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = if (compact) 4.dp else 6.dp),
                        singleLine = true,
                        enabled = !stagedPreview.busy,
                        label = { Text("Name") },
                    )
                }
                if (!stagedPreview.readOnly) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = if (compact) 6.dp else 8.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            enabled = !stagedPreview.busy,
                            onClick = stagedPreview.onDiscard,
                        ) {
                            Text("Discard")
                        }
                        Spacer(Modifier.width(10.dp))
                        Button(
                            enabled = !stagedPreview.busy,
                            onClick = stagedPreview.onAccept,
                        ) {
                            Text("Accept")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DashboardSettingsHost(
    settingsOpen: Boolean,
    settings: Settings,
    authoringConfig: dev.gyattodash.decoder.LlmProviderConfig?,
    onSettings: (Settings) -> Unit,
    onAuthoringConfig: (dev.gyattodash.decoder.LlmProviderConfig) -> Unit,
    onOpenDefinitions: () -> Unit,
    activeDefinitionSignature: String?,
    onClose: () -> Unit,
) {
    if (settingsOpen) {
        SettingsScreen(
            frameRateFps = settings.frameRateFps,
            pollHz = settings.pollHz,
            dynamicColor = settings.dynamicColor,
            authoringConfig = authoringConfig,
            onFrameRate = { onSettings(settings.copy(frameRateFps = it)) },
            onPollHz = { onSettings(settings.copy(pollHz = it)) },
            onDynamicColor = { onSettings(settings.copy(dynamicColor = it)) },
            onAuthoringConfig = onAuthoringConfig,
            onBack = onClose,
            onOpenDefinitions = {
                onClose()
                onOpenDefinitions()
            },
            activeDefinitionSignature = activeDefinitionSignature,
            unmappedWarningsEnabled = settings.unmappedWarningsEnabled,
            onUnmappedWarnings = { onSettings(settings.copy(unmappedWarningsEnabled = it)) },
            orientation = settings.orientation,
            onOrientation = { onSettings(settings.copy(orientation = it)) },
        )
    }
}

@Composable
private fun DashboardBluetoothDialogs(
    rationaleOpen: Boolean,
    pickerOpen: Boolean,
    warningFor: BondedDevice?,
    devices: List<BondedDevice>,
    btAddress: String?,
    onContinueRationale: () -> Unit,
    onDismissRationale: () -> Unit,
    onRefreshDevices: () -> Unit,
    onPickDevice: (BondedDevice) -> Unit,
    onUseUsb: () -> Unit,
    onDismissPicker: () -> Unit,
    onConnectWarning: (BondedDevice) -> Unit,
    onDismissWarning: () -> Unit,
) {
    if (rationaleOpen) {
        BluetoothRationaleDialog(
            onContinue = onContinueRationale,
            onDismiss = onDismissRationale,
        )
    }
    if (pickerOpen) {
        BluetoothPickerDialog(
            devices = devices,
            currentAddress = btAddress,
            onRefresh = onRefreshDevices,
            onPick = onPickDevice,
            onUseUsb = onUseUsb,
            onDismiss = onDismissPicker,
        )
    }
    warningFor?.let { device ->
        BluetoothSlowerWarningDialog(
            device = device,
            onConnect = { onConnectWarning(device) },
            onDismiss = onDismissWarning,
        )
    }
}

@Composable
private fun DashboardFailureHost(
    linkState: LinkState,
    dismissedFailure: LinkState.Failed?,
    onRetry: () -> Unit,
    onShare: () -> Unit,
    onDismiss: (LinkState.Failed) -> Unit,
) {
    if (lossDialogVisible(linkState)) {
        val failure = linkState as LinkState.Failed
        if (failure != dismissedFailure) {
            LinkFailureDialog(
                message = failure.message,
                onRetry = onRetry,
                onShareDiagnostics = onShare,
                onDismiss = { onDismiss(failure) },
            )
        }
    }
}

@Composable
private fun DashboardEditorHost(
    sheetInstance: PlacedInstance?,
    sheetGauge: GaugeInfo?,
    editorOpen: Boolean,
    groupEditorOpen: Boolean,
    pickerOpen: Boolean,
    groupSection: GroupEdits.Section?,
    editorMessage: String?,
    paletteSaveMessage: String?,
    selectedBinding: String?,
    selectedPreset: String?,
    editorFacts: GaugeEdits.Facts?,
    catalogue: List<ChannelEntry>,
    hasBaseline: Boolean,
    entryId: String,
    paletteVersion: Int,
    store: LibraryStore,
    deviceNote: String?,
    authoredInCatalogue: Boolean,
    authoredUnits: String?,
    session: DashboardSession,
    onSessionChange: (DashboardSession) -> Unit,
    onEditorMessageChange: (String?) -> Unit,
    onEditableGaugeId: (gaugeId: String, pageId: String) -> String?,
    onPatchMotion: (pageId: String, gaugeId: String, presetId: String) -> Unit,
    onPatchChannel: (pageId: String, gaugeId: String, channelName: String) -> Unit,
    onApplyGauge: (gaugeId: String, min: Double, max: Double, units: String?) -> Unit,
    onApplyThresholds: (
        gaugeId: String,
        thresholds: Thresholds.Values,
        jitter: Double?,
        fadeMs: Double?,
    ) -> Unit,
    onCreateGroup: (
        pageId: String,
        gaugeId: String,
        name: String,
        channel: String,
        thresholds: Thresholds.Values,
        jitter: Map<String, Double?>,
        fadeMs: Double?,
    ) -> Unit,
    onJoinGroup: (pageId: String, gaugeId: String, groupId: String) -> Unit,
    onLeaveGroup: (pageId: String, gaugeId: String) -> Boolean,
    onSetMemberStateColour: (
        pageId: String,
        gaugeId: String,
        token: String,
        colour: String?,
    ) -> Unit,
    onSetGaugeStateColour: (gaugeId: String, token: String, colour: String?) -> Unit,
    onApplyTypography: (gaugeId: String, typography: GaugeEdits.Typography) -> Unit,
    onApplyLabelTypography: (gaugeId: String, label: GaugeEdits.LabelTypography) -> Unit,
    onSetPictogramImage: (
        gaugeId: String,
        state: String,
        image: Backgrounds.PreparedImage?,
    ) -> Unit,
    onSaveToPalette: (gaugeId: String, name: String, overwrite: String?) -> Unit,
    onResetGauge: (pageId: String, gaugeRef: String) -> Unit,
    onApplyGroup: (
        groupId: String,
        thresholds: Thresholds.Values,
        jitter: Map<String, Double?>,
        fadeMs: Double?,
    ) -> Unit,
    onPendingRemap: (PendingRemap) -> Unit,
) {
    val sheetInstanceValue = sheetInstance
    val sheetGaugeValue = sheetGauge
    if (sheetInstanceValue == null || sheetGaugeValue == null) return
    if (editorOpen) {
        val memberGroup = groupSection?.group
        if (groupEditorOpen && memberGroup != null) {
            GroupEditorSheet(
                group = memberGroup,
                message = editorMessage,
                onDismiss = {
                    onEditorMessageChange(null)
                    onSessionChange(session.copy(groupEditorOpen = false))
                },
                onApply = { thresholds, jitter, fade ->
                    onApplyGroup(memberGroup.id, thresholds, jitter, fade)
                },
            )
        } else {
            // A factory-placed gauge (its document id resolves to a
            // seeded factory entry) opens read-only with a note
            // pointing at Duplicate (issue #68).
            val sheetFactory = remember(
                entryId,
                sheetGaugeValue.id,
                paletteVersion,
                editorOpen,
            ) {
                runCatching { store.isFactoryGauge(sheetGaugeValue.id) }.getOrDefault(false)
            }
            GaugeEditorSheet(
                gauge = sheetGaugeValue,
                readOnly = sheetFactory,
                binding = selectedBinding,
                preset = selectedPreset,
                facts = editorFacts,
                group = groupSection,
                channels = catalogue,
                canReset = hasBaseline,
                message = editorMessage,
                paletteMessage = paletteSaveMessage,
                onDismiss = {
                    onEditorMessageChange(null)
                    onSessionChange(
                        session.copy(editorOpen = false, groupEditorOpen = false),
                    )
                },
                onPickChannel = {
                    // Opening the picker is not an edit: fork a factory
                    // gauge only when a channel is actually chosen.
                    onSessionChange(session.copy(pickerOpen = true))
                },
                onPreset = { id ->
                    onEditableGaugeId(sheetGaugeValue.id, sheetInstanceValue.pageId)?.let { gaugeId ->
                        onPatchMotion(sheetInstanceValue.pageId, gaugeId, id)
                    }
                },
                onApply = { min, max, units ->
                    onEditableGaugeId(sheetGaugeValue.id, sheetInstanceValue.pageId)?.let { gaugeId ->
                        onApplyGauge(gaugeId, min, max, units)
                    }
                },
                onApplyThresholds = { thresholds, jitter, fade ->
                    onEditableGaugeId(sheetGaugeValue.id, sheetInstanceValue.pageId)?.let { gaugeId ->
                        onApplyThresholds(gaugeId, thresholds, jitter, fade)
                    }
                },
                onCreateGroup = { name, channel, thresholds, jitter, fade ->
                    onEditableGaugeId(sheetGaugeValue.id, sheetInstanceValue.pageId)?.let { gaugeId ->
                        onCreateGroup(
                            sheetInstanceValue.pageId,
                            gaugeId,
                            name,
                            channel,
                            thresholds,
                            jitter,
                            fade,
                        )
                    }
                },
                onJoinGroup = { groupId ->
                    onEditableGaugeId(sheetGaugeValue.id, sheetInstanceValue.pageId)?.let { gaugeId ->
                        onJoinGroup(sheetInstanceValue.pageId, gaugeId, groupId)
                    }
                },
                onLeaveGroup = {
                    onEditableGaugeId(sheetGaugeValue.id, sheetInstanceValue.pageId)?.let { gaugeId ->
                        if (onLeaveGroup(sheetInstanceValue.pageId, gaugeId)) {
                            onSessionChange(session.copy(groupEditorOpen = false))
                        }
                    }
                },
                onEditGroup = {
                    onEditorMessageChange(null)
                    onSessionChange(session.copy(groupEditorOpen = true))
                },
                onStateColour = { token, colour ->
                    onEditableGaugeId(sheetGaugeValue.id, sheetInstanceValue.pageId)?.let { gaugeId ->
                        val member = groupSection?.group
                        if (member != null) {
                            // A member owns its per-state look on the
                            // placement; the group owns only the thresholds.
                            onSetMemberStateColour(
                                sheetInstanceValue.pageId,
                                gaugeId,
                                token,
                                colour,
                            )
                        } else {
                            // A standalone gauge's state colours are its
                            // base palette, shared by every placement.
                            onSetGaugeStateColour(gaugeId, token, colour)
                        }
                    }
                },
                onApplyTypography = { typography ->
                    onEditableGaugeId(sheetGaugeValue.id, sheetInstanceValue.pageId)?.let { gaugeId ->
                        onApplyTypography(gaugeId, typography)
                    }
                },
                onApplyLabelTypography = { label ->
                    onEditableGaugeId(sheetGaugeValue.id, sheetInstanceValue.pageId)?.let { gaugeId ->
                        onApplyLabelTypography(gaugeId, label)
                    }
                },
                onSetPictogramImage = { state, image ->
                    onEditableGaugeId(sheetGaugeValue.id, sheetInstanceValue.pageId)?.let { gaugeId ->
                        onSetPictogramImage(gaugeId, state, image)
                    }
                },
                // The palette entry whose document id this gauge carries,
                // when exactly one does (issue #65): the editor offers
                // replace-or-new only then.
                paletteOrigin = remember(entryId, sheetGaugeValue.id, paletteVersion) {
                    runCatching { store.paletteOriginFor(sheetGaugeValue.id) }.getOrNull()
                },
                onSaveToPalette = { name, overwrite ->
                    onSaveToPalette(sheetGaugeValue.id, name, overwrite)
                },
                onReset = {
                    onResetGauge(sheetInstanceValue.pageId, sheetInstanceValue.gaugeRef)
                    onSessionChange(
                        session.copy(editorOpen = false, groupEditorOpen = false),
                    )
                },
            )
        }
    }

    if (pickerOpen) {
        ChannelPicker(
            gaugeName = sheetGaugeValue.name,
            channels = catalogue,
            current = selectedBinding,
            deviceNote = deviceNote,
            deviceNoteDetail = if (deviceNote != null) CHANNEL_REBIND_DETAIL else null,
            onDismiss = {
                onSessionChange(session.copy(pickerOpen = false))
            },
            onPick = { target ->
                if (authoredInCatalogue && !sameUnits(authoredUnits, target.units)) {
                    onPendingRemap(
                        PendingRemap(
                            target = target,
                            message = "authored for ${authoredUnits ?: "no units"}, " +
                                "`${target.name}` is ${target.units ?: "unitless"} — " +
                                "switch anyway?",
                        ),
                    )
                } else {
                    val gaugeId = onEditableGaugeId(sheetGaugeValue.id, sheetInstanceValue.pageId)
                    if (gaugeId != null) {
                        onPatchChannel(sheetInstanceValue.pageId, gaugeId, target.name)
                        onSessionChange(session.copy(pickerOpen = false))
                    }
                }
            },
        )
    }
}

@Composable
private fun DashboardBackgroundSheetHost(
    draft: PageBackgroundDraft,
    entryId: String,
    store: LibraryStore,
    onDismiss: () -> Unit,
    onApplied: (String) -> Unit,
) {
    PageBackgroundSheet(
        draft = draft,
        onDismiss = onDismiss,
        onApply = { color, image, removeImage ->
            // One document write: the page background plus (when an
            // image was imported) its dashboard-owned asset.
            val imageId = when {
                image != null -> image.id
                removeImage -> null
                else -> draft.imageId
            }
            store.setPageBackground(
                entryId,
                draft.pageId,
                color,
                imageId,
                image?.toJson(),
            )
            onApplied(store.dashJson(entryId).orEmpty())
        },
    )
}

@Composable
private fun DashboardRemapHost(
    pending: PendingRemap?,
    sheetInstance: PlacedInstance?,
    sheetGauge: GaugeInfo?,
    onEditableGaugeId: (gaugeId: String, pageId: String) -> String?,
    onPatchChannel: (pageId: String, gaugeId: String, channelName: String) -> Unit,
    onConfirmed: () -> Unit,
    onDismiss: () -> Unit,
) {
    pending?.let { remap ->
        RemapWarningDialog(
            pending = remap,
            onConfirm = { target ->
                if (sheetInstance != null && sheetGauge != null) {
                    onEditableGaugeId(sheetGauge.id, sheetInstance.pageId)?.let { gaugeId ->
                        onPatchChannel(sheetInstance.pageId, gaugeId, target.name)
                    }
                }
                onConfirmed()
            },
            onDismiss = onDismiss,
        )
    }
}

/**
 * One instance's in-flight rect as the host's geometry-only preview payload.
 * Deliberately tiny: it is sent on every touch move, and it never includes the
 * document or its assets.
 */
private fun layoutPreviewFor(instance: PlacedInstance, rect: LayoutRect): String =
    layoutPreviewsFor(instance.pageId, mapOf(instance.gaugeRef to rect))

/** Several placements' rects as one geometry-only host preview payload. */
private fun layoutPreviewsFor(pageId: String, rects: Map<String, LayoutRect>): String =
    "[" + rects.entries.joinToString(",") { (gaugeRef, rect) ->
        JSONObject()
            .put("page_id", pageId)
            .put("gauge_ref", gaugeRef)
            .put(
                "layout",
                JSONObject()
                    .put("x", rect.x)
                    .put("y", rect.y)
                    .put("w", rect.w)
                    .put("h", rect.h),
            )
            .toString()
    } + "]"

/** Instance fields Reset overrides clears through the store. */
private val RESET_OVERRIDE_KEYS = setOf(
    "channel_override",
    "motion_overrides",
    "style_overrides",
    "state_style",
    "enabled_condition",
)

/** Every `pageId::gaugeRef` placement key the rendered dash document carries. */
private fun keysInDash(dashJson: String): Set<String> {
    val root = runCatching { Json.parseToJsonElement(dashJson).jsonObject }.getOrNull() ?: return emptySet()
    val pages = root["pages"] as? JsonArray ?: return emptySet()
    val keys = HashSet<String>()
    for (pageElement in pages) {
        val page = pageElement as? JsonObject ?: continue
        val pageId = (page["id"] as? JsonPrimitive)?.contentOrNull ?: continue
        val items = page["items"] as? JsonArray ?: continue
        for (itemElement in items) {
            val item = itemElement as? JsonObject ?: continue
            val ref = (item["gauge_ref"] as? JsonPrimitive)?.contentOrNull ?: continue
            keys.add("$pageId::$ref")
        }
    }
    return keys
}

/** Updates the local placed list's z values after a z-order session action. */
private fun placedWithZFromDash(
    current: List<PlacedInstance>,
    dashJson: String,
    pageId: String,
): List<PlacedInstance> {
    val root = runCatching { Json.parseToJsonElement(dashJson).jsonObject }.getOrNull() ?: return current
    val page = (root["pages"] as? JsonArray)
        ?.mapNotNull { it as? JsonObject }
        ?.firstOrNull { (it["id"] as? JsonPrimitive)?.contentOrNull == pageId }
        ?: return current
    val zByRef = LinkedHashMap<String, Int>()
    for (element in page["items"] as? JsonArray ?: JsonArray(emptyList())) {
        val item = element as? JsonObject ?: continue
        val ref = (item["gauge_ref"] as? JsonPrimitive)?.contentOrNull ?: continue
        val z = (item["z"] as? JsonPrimitive)?.let { it.intOrNull ?: it.doubleOrNull?.toInt() } ?: 0
        zByRef[ref] = z
    }
    return current.map { instance ->
        val z = zByRef[instance.gaugeRef]
        if (instance.pageId == pageId && z != null) instance.copy(z = z) else instance
    }
}

/** One placement's active-layout rect read back from a rendered session dash. */
private fun instanceLayoutFromDash(
    dashJson: String,
    pageId: String,
    gaugeRef: String,
): LayoutRect? {
    val root = runCatching { Json.parseToJsonElement(dashJson).jsonObject }.getOrNull() ?: return null
    val item = DocumentStore.instanceOf(root, pageId, gaugeRef) ?: return null
    val layout = item["layout"] as? JsonObject ?: return null
    fun number(key: String): Double? = (layout[key] as? JsonPrimitive)?.doubleOrNull
    return LayoutRect(
        number("x") ?: return null,
        number("y") ?: return null,
        number("w") ?: return null,
        number("h") ?: return null,
    )
}

/** Units are compared case-insensitively; absent means "no units" on both sides. */
private fun sameUnits(a: String?, b: String?): Boolean {
    val left = a?.trim()?.lowercase().orEmpty()
    val right = b?.trim()?.lowercase().orEmpty()
    return left == right
}

/** Save's answer when there is no buffered edit session behind the button. */
internal const val NO_EDIT_SESSION_TO_SAVE = "No edit session is open to save."

/** Fuller context for a device-channel binding note in the channel picker. */
private const val CHANNEL_REBIND_DETAIL =
    "Binding a catalogue channel changes what this placement listens for."

/** The toast that announces a factory gauge's first edit forked it (issue #68 re-scope). */
internal const val FACTORY_FORK_TOAST =
    "Saved a copy to your gauges — editing your copy"

/**
 * The dirty bit as the store knows it, not as the screen's last mirror saw it
 * (issue #66): Back can arrive in the recreate window before applySession has
 * run, and the bubble's Save enablement must agree with the same source.
 */
internal fun editSessionIsDirty(store: LibraryStore, entryId: String): Boolean =
    store.editSessionState(entryId)?.dirty == true

/**
 * The committed gauge texts for a Discard, falling back to the surface's
 * loaded bundle when a committed gauge document is torn. The host is always
 * given a set to render — never the empty list that used to leave the
 * discarded buffer's gauges on screen.
 */
internal fun discardGaugeTexts(
    store: LibraryStore,
    entryId: String,
    fallback: List<String>,
): Pair<List<String>, String?> = runCatching { store.gaugeJsonTexts(entryId) }.fold(
    onSuccess = { it to null },
    onFailure = { error ->
        fallback to (
            error.message ?: "This dashboard's gauge documents could not be read."
            )
    },
)

/** Hides the system bars and keeps the screen on — only while a dash is open. */
@Composable
private fun DashboardWindowEffects(
    onSafeInsets: (DashboardSafeInsets) -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val latestSafeInsets = rememberUpdatedState(onSafeInsets)
    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val window = activity?.window
        if (window == null) {
            onDispose { }
        } else {
            val decor = window.decorView
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowInsetsControllerCompat(window, decor)
            // Kept from the pre-edge-to-edge dashboard effect: the bars stay
            // hidden with transient swipe-in while a dash is open. Returning
            // leaves them visible through controller.show below.
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            // The hidden bars' own insets still describe Android's swipe zone
            // (issue #67): status bars ignoring visibility plus any top cutout.
            // Side bars/cutouts (issue #115) inset chrome overlays in landscape
            // without changing the host's page frame.
            ViewCompat.setOnApplyWindowInsetsListener(decor) { _, insets ->
                val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
                val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
                latestSafeInsets.value(
                    dashboardSafeInsetsFor(
                        barsTopPx = bars.top,
                        barsLeftPx = bars.left,
                        barsRightPx = bars.right,
                        cutoutTopPx = cutout.top,
                        cutoutLeftPx = cutout.left,
                        cutoutRightPx = cutout.right,
                        density = density,
                    ),
                )
                insets
            }
            ViewCompat.requestApplyInsets(decor)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose {
                ViewCompat.setOnApplyWindowInsetsListener(decor, null)
                latestSafeInsets.value(DashboardSafeInsets(0f, 0f, 0f))
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                controller.show(WindowInsetsCompat.Type.systemBars())
                // Edge-to-edge is app-wide (enableGyattEdgeToEdge in every
                // Activity): never restore decor-fits=true here, or returning
                // from a dashboard undoes the shell's inset handling.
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
