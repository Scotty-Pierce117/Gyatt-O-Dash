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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import dev.gyattodash.app.transport.lossBannerVisible
import dev.gyattodash.app.transport.lossDialogVisible
import dev.gyattodash.app.transport.normaliseBluetoothAddress
import dev.gyattodash.app.ui.GaugeSurface
import dev.gyattodash.app.ui.captureThumbnail
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.DocumentStore
import dev.gyattodash.decoder.EditSession
import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.Thresholds
import dev.gyattodash.decoder.deviceChannels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    authoringConfig: dev.gyattodash.decoder.LlmProviderConfig,
    onAuthoringConfig: (dev.gyattodash.decoder.LlmProviderConfig) -> Unit,
    onBack: () -> Unit,
    onOrientation: (String) -> Unit,
    onScale: (String) -> Unit,
    /** The entry's frame-aspect override; null is "match Baseline" (issue #58). */
    onAspect: (Double?) -> Unit,
) {
    var error by remember { mutableStateOf<String?>(null) }
    val webViewRef = remember { mutableStateOf<WebView?>(null) }
    var captured by remember(entry.id) { mutableStateOf(store.thumbnail(entry.id) != null) }
    var chromeVisible by remember { mutableStateOf(false) }
    // The top system inset in CSS pixels (issue #67): the region Android owns
    // for its transient bars; a swipe starting there never opens app chrome.
    var safeInsetTop by remember { mutableStateOf(0f) }
    val idleState = remember { MutableStateFlow<LinkState>(LinkState.Idle) }
    var serviceStarted by remember { mutableStateOf(false) }
    // A recreate is not a cold start: the toggle the user flipped comes back.
    // TEST_SIGNAL_DEFAULT still governs a fresh launch (see TestSignalMode.kt).
    var testSignalOn by rememberSaveable(entry.id) { mutableStateOf(TEST_SIGNAL_DEFAULT) }
    var surfaceReady by remember { mutableStateOf(false) }
    var sensorHint by remember { mutableStateOf<String?>(null) }
    // The dash document is the edit surface (ADR 0004): `pending` holds the
    // in-flight drag preview only, and a commit bakes it into dash.json. A
    // recreation drops it (the finger is gone) — only commits reach the
    // document, so what is dropped is a preview, never an edit.
    var pending by remember(entry.id) { mutableStateOf(Overrides.EMPTY) }
    var dashJson by remember(entry.id) { mutableStateOf(store.dashJson(entry.id).orEmpty()) }
    // What the user is inside: edit mode, the selection, the sheets and the
    // settings overlay. It is one saveable object because a recreation (a
    // headlight day/night switch, a font-scale change) must bring all of it
    // back coherently, not flag by flag; see DashboardSession.
    var session by rememberSaveable(entry.id, stateSaver = DashboardSession.Saver) {
        mutableStateOf(DashboardSession.EMPTY)
    }
    val editMode = session.editMode
    val settingsOpen = session.settingsOpen
    var currentPage by remember(entry.id) { mutableStateOf(0) }
    var placed by remember { mutableStateOf<List<PlacedInstance>>(emptyList()) }
    var frame by remember { mutableStateOf<LayoutRect?>(null) }
    // A remap confirmation is a question about one pick in one picker; it is
    // not plain state, so it is not saved. A recreation drops the question —
    // the pick that raised it was never applied — and the picker returns.
    var pendingRemap by remember { mutableStateOf<PendingRemap?>(null) }
    var dirty by remember { mutableStateOf(false) }
    var manipulating by remember { mutableStateOf(false) }
    // The buffered edit session's bar state (issue #62): Undo/Redo enable from
    // the buffer's history, Save from its dirty bit, and a restored draft says
    // so. The warning is transient, like the sheets it stands above.
    var canUndo by remember(entry.id) { mutableStateOf(false) }
    var canRedo by remember(entry.id) { mutableStateOf(false) }
    var sessionNote by remember(entry.id) { mutableStateOf<String?>(null) }
    // The whole buffer's gauge set, when a restore/undo/redo/reset moved it:
    // GaugeSurface re-pushes this after load, so a recreated edit session's
    // gauge facts reach the host even before the first tap (issue #62).
    var sessionGauges by remember(entry.id) { mutableStateOf<List<String>>(emptyList()) }
    var savedFlash by remember(entry.id) { mutableStateOf(false) }
    var unsavedWarning by remember(entry.id) { mutableStateOf(false) }
    // Whether anything in this edit session reached the host: the cached
    // library thumbnail is stale even if the edit was undone or discarded.
    var sessionTouched by remember(entry.id) { mutableStateOf(false) }
    // The in-flight drag rects, pushed to the host through its geometry-only
    // seam. Empty means "the document is the geometry" — a commit re-pushes
    // the document, and leaving edit mode restores it. A gesture cannot be
    // restored (the finger is gone): a recreation keeps the committed
    // document and drops only this preview.
    var layoutPreview by remember(entry.id) { mutableStateOf("") }
    // The persistent grid (issues #40, #61) is a display preference, not a
    // document fact: it survives a recreation and a new entry starts without
    // it. Nothing in the gesture path reads it — the grid is for the eyes.
    var gridOn by rememberSaveable(entry.id) { mutableStateOf(false) }
    // The Edit bubble (issue #63): where it rests is a session preference, so
    // it survives a recreation like the grid; whether its panel is open is
    // transient — leaving edit closes it, and Back collapses it.
    var bubbleSpot by rememberSaveable(entry.id, stateSaver = BubbleSpot.Saver) {
        mutableStateOf(BubbleSpot.DEFAULT)
    }
    var bubbleExpanded by rememberSaveable(entry.id) { mutableStateOf(false) }
    LaunchedEffect(editMode) {
        if (!editMode) bubbleExpanded = false
    }
    // The poll target is read by the link loop every cycle, so changing it in
    // settings never tears the connection down.
    val pollRate = remember { PollRate() }
    val context = LocalContext.current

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
    var btPickerOpen by remember { mutableStateOf(false) }
    var btRationaleOpen by remember { mutableStateOf(false) }
    var btWarningFor by remember { mutableStateOf<BondedDevice?>(null) }
    var btDevices by remember { mutableStateOf<List<BondedDevice>>(emptyList()) }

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

    // The gauge palette (issue #65): the sheet lists the store's saved gauges
    // and a starter per curated renderer. The list is a store read, so it is
    // refreshed whenever an action changed it rather than held as a copy.
    var paletteEntries by remember(entry.id) {
        mutableStateOf<List<GaugeLibrary.Entry>>(emptyList())
    }
    var paletteMessage by remember(entry.id) { mutableStateOf<String?>(null) }
    var paletteMessageIsError by remember(entry.id) { mutableStateOf(false) }
    // A saved gauge's editor asks whether exactly one palette entry carries
    // its document id; a save or delete changes that answer.
    var paletteVersion by remember(entry.id) { mutableStateOf(0) }
    var pendingPaletteExport by remember { mutableStateOf<PaletteExport?>(null) }
    // The preview window's completion contract (issue #68 re-scope): the doc
    // text and requested action wait here across the Activity round trip.
    var pendingPreviewJson by rememberSaveable(entry.id) { mutableStateOf<String?>(null) }
    var pendingPreviewAction by rememberSaveable(entry.id) { mutableStateOf<String?>(null) }
    val paletteScope = rememberCoroutineScope()

    // The same Save-to-Files contract the dashboards use (issue #56): the
    // picker names the file, so a dismissed picker writes nothing.
    val paletteExporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val pending = pendingPaletteExport
        pendingPaletteExport = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (pending == null) {
            // The process was recreated while the picker was open: writing now
            // would leave an empty document behind.
            paletteMessage = "The export was interrupted before it could be written. " +
                "Export the gauge again."
            paletteMessageIsError = true
            return@rememberLauncherForActivityResult
        }
        paletteScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { store.exportTo(uri, context.contentResolver, pending.text) }
            }
            paletteMessage = saved.fold(
                onSuccess = { "Exported \"${pending.name}\"." },
                onFailure = { "The gauge could not be exported: ${it.message}" },
            )
            paletteMessageIsError = saved.isFailure
        }
    }

    // `.ltgauge` import through the existing document picker; the store
    // validates and refuses a dashboard or any other JSON by name.
    val paletteImporter = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        paletteScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { store.importPaletteGauge(uri, context.contentResolver) }
                    .getOrElse { GaugeLibrary.Outcome.Refused("The file could not be read: ${it.message}") }
            }
            paletteMessage = when (outcome) {
                is GaugeLibrary.Outcome.Ok -> "Imported \"${outcome.entry.name}\"."
                is GaugeLibrary.Outcome.Refused -> outcome.message
            }
            paletteMessageIsError = outcome is GaugeLibrary.Outcome.Refused
            paletteEntries = store.paletteEntries()
            paletteVersion += 1
        }
    }

    val dashDoc = remember(dashJson) {
        runCatching { Json.parseToJsonElement(dashJson).jsonObject }.getOrNull()
    }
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
    val catalogue = bundle?.channels?.catalogue.orEmpty()
    // A from-scratch dashboard has no Baseline: nothing to reset to (ADR 0004).
    val hasBaseline = remember(entry.id) { store.hasBaseline(entry.id) }
    // The count is a bundle fact, recorded by the library at import.
    val pageCount = entry.pages
    // The entry's page-frame aspect (ADR 0005): the phone's override when it
    // has one, else the Baseline/manifest, else the orientation fallback. The
    // host maps the frame; the edit overlay reads the same rect back, so both
    // show the same picture.
    //
    // What "Match Baseline" would use is resolved once and kept: the setting
    // names it, and the chip can tell an override from the derived value.
    val baselineAspect = remember(entry.id, entry.orientation) {
        store.baselineAspect(entry)
    }
    val frameAspect = remember(entry.aspect, baselineAspect) {
        store.frameAspect(entry, baselineAspect)
    }
    // The frame-aspect dialog is transient, like the chrome it opens from.
    var aspectOpen by remember(entry.id) { mutableStateOf(false) }

    val selected = placed.firstOrNull { it.key == session.selectedKey }
    val selectedGauge = selected?.let { gauges[it.gaugeRef] }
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
    var gaugeVersion by remember(entry.id) { mutableStateOf(0) }
    var editorMessage by remember(entry.id) { mutableStateOf<String?>(null) }
    // Save to palette's own result, shown beside its button: the palette
    // section is at the bottom of the sheet and the general editor message at
    // the top would scroll out of sight (issue #65).
    var paletteSaveMessage by remember(entry.id) { mutableStateOf<String?>(null) }
    val editorFacts = remember(entry.id, session.selectedKey, editorOpen, gaugeVersion) {
        val ref = selected?.gaugeRef
        if (ref == null) {
            null
        } else {
            runCatching { store.gaugeFacts(entry.id, ref) }.getOrNull()
        }
    }
    // The placement's group facts come from the dash document (issue #60): the
    // group owns the thresholds, so a member's editor reads them here and links
    // to the group's own surface instead of carrying a second editable copy.
    var groupVersion by remember(entry.id) { mutableStateOf(0) }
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
        "Authored for `$authoredChannel`, which this catalogue does not carry " +
            "(a device channel). Binding a catalogue channel here changes what it listens for."
    } else {
        null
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

    // -- the gauge palette (issue #65) -----------------------------------------

    fun refreshPalette() {
        runCatching { store.paletteEntries() }
            .onSuccess { paletteEntries = it }
            .onFailure {
                paletteEntries = emptyList()
                paletteMessage = it.message ?: "The palette could not be read."
                paletteMessageIsError = true
            }
        paletteVersion += 1
    }

    fun openPalette() {
        paletteMessage = null
        paletteMessageIsError = false
        refreshPalette()
        bubbleExpanded = false
        session = session.copy(paletteOpen = true)
    }

    /**
     * Adds one palette document through the buffered session (issue #65): the
     * add is one undo step, lands at the frame's centre on the page the host
     * is showing, and becomes the selection so the finger can drag it at once.
     */
    fun addPaletteDocument(document: JsonObject) {
        val doc = dashDoc
        if (doc == null) {
            paletteMessage = "This dashboard's document could not be read."
            paletteMessageIsError = true
            return
        }
        fun add(index: Int) {
            val pageId = pageIdAt(doc, index) ?: pageIdAt(doc, 0)
            if (pageId == null) {
                paletteMessage = "This dashboard has no page to place a gauge on."
                paletteMessageIsError = true
                return
            }
            when (val outcome = store.addGaugeToSession(entry.id, pageId, document)) {
                is DocumentStore.AddGaugeOutcome.Refused -> {
                    paletteMessage = outcome.message
                    paletteMessageIsError = true
                }
                is DocumentStore.AddGaugeOutcome.Added -> {
                    // The gauge document reaches the host before the instance
                    // that names it, so its first build already carries it.
                    applySession(outcome.state, pushGauges = true)
                    paletteMessage = null
                    paletteMessageIsError = false
                    refreshPalette()
                    session = session.copy(
                        selectedKey = "$pageId::${outcome.gaugeId}",
                        paletteOpen = false,
                        editorOpen = false,
                        groupEditorOpen = false,
                        pickerOpen = false,
                    ).normalized()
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

    // The preview window (issue #68 re-scope): tapping a palette row opens
    // PreviewActivity on its own window; RESULT_OK with the Place action runs
    // the existing add-through-session path. Back returns RESULT_CANCELED and
    // leaves the palette sheet open.
    val previewLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val json = pendingPreviewJson
        val requested = pendingPreviewAction
        pendingPreviewJson = null
        pendingPreviewAction = null
        if (result.resultCode != Activity.RESULT_OK || json == null) return@rememberLauncherForActivityResult
        val returned = result.data?.getStringExtra(PreviewActivity.EXTRA_ACTION)
            ?: PreviewActivity.ACTION_PLACE
        val wanted = requested ?: PreviewActivity.ACTION_PLACE
        if (returned != wanted || returned != PreviewActivity.ACTION_PLACE) {
            return@rememberLauncherForActivityResult
        }
        val document = runCatching {
            Json.parseToJsonElement(json).jsonObject
        }.getOrNull()
        if (document == null) {
            paletteMessage = "That gauge document could not be read."
            paletteMessageIsError = true
        } else {
            addPaletteDocument(document)
        }
    }

    /**
     * Opens the preview window for one gauge document with the palette's
     * completion contract: confirm label "Place", action [PreviewActivity.ACTION_PLACE].
     * A later model-authored-gauge flow reuses the same Activity with its own
     * label/action and interprets the result itself.
     */
    fun previewGaugeDocument(document: JsonObject) {
        val json = document.toString()
        pendingPreviewJson = json
        pendingPreviewAction = PreviewActivity.ACTION_PLACE
        runCatching {
            previewLauncher.launch(
                PreviewActivity.intent(
                    context = context,
                    gaugeJson = json,
                    confirmLabel = "Place",
                    action = PreviewActivity.ACTION_PLACE,
                ),
            )
        }.onFailure {
            pendingPreviewJson = null
            pendingPreviewAction = null
            paletteMessage = "There is no preview window to open: ${it.message}"
            paletteMessageIsError = true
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
                refreshPalette()
            }
            is GaugeLibrary.Outcome.Refused -> paletteSaveMessage = outcome.message
        }
    }

    /** One palette row action's result, in the palette's message line. */
    fun paletteOutcome(outcome: GaugeLibrary.Outcome, verb: String) {
        paletteMessage = when (outcome) {
            is GaugeLibrary.Outcome.Ok -> "$verb \"${outcome.entry.name}\"."
            is GaugeLibrary.Outcome.Refused -> outcome.message
        }
        paletteMessageIsError = outcome is GaugeLibrary.Outcome.Refused
        refreshPalette()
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
                    selectedKey = "$pageId::${outcome.gaugeId}",
                ).normalized()
                refreshPalette()
                Toast.makeText(context, FACTORY_FORK_TOAST, Toast.LENGTH_SHORT).show()
                outcome.gaugeId
            }
        }
    }

    /** A row action that reads the palette: a torn entry is a message, not a crash. */
    fun paletteAction(verb: String, block: () -> GaugeLibrary.Outcome) {
        paletteOutcome(
            runCatching(block).getOrElse {
                GaugeLibrary.Outcome.Refused(it.message ?: "The palette could not be read.")
            },
            verb,
        )
    }

    fun exportPaletteGauge(entry: GaugeLibrary.Entry) {
        val text = runCatching { store.paletteExportText(entry.id) }.getOrNull()
        if (text == null) {
            paletteMessage = "That palette entry is no longer there."
            paletteMessageIsError = true
            refreshPalette()
            return
        }
        pendingPaletteExport = PaletteExport(entry.name, text)
        runCatching { paletteExporter.launch(GaugeFiles.exportFileName(entry.name)) }
            .onFailure {
                pendingPaletteExport = null
                paletteMessage = "There is no file picker to save the gauge: ${it.message}"
                paletteMessageIsError = true
            }
    }

    // A restored session can bring the palette back with it (a recreate while
    // it is open); the list is a store read, so it is re-read rather than
    // restored from a stale Bundle.
    LaunchedEffect(session.paletteOpen) {
        if (session.paletteOpen) refreshPalette()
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
        transform: (InstanceOverride) -> InstanceOverride,
    ) {
        val existing = pending.patch(pageId, gaugeRef) ?: InstanceOverride()
        pending = pending.with(pageId, gaugeRef, transform(existing))
        if (persist) {
            val written = store.patchDash(entry.id, pending.normalized(mode).toJson())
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
        // A bundle the migration had to skip renders from its legacy file but
        // has no document to write into, and a torn document cannot be edited
        // either: refuse the edit surface loudly, naming the repair, so an
        // edit can never land in nothing.
        val blocker = store.editBlocker(entry.id)
        if (blocker != null) {
            error = blocker
            return
        }
        // Open the buffer before the overlay is live: no gesture may reach the
        // document while edit mode thinks a session exists. A torn gauge
        // refuses the surface by name, exactly as the restore path does.
        val opened = try {
            store.openEditSession(entry.id)
        } catch (e: Exception) {
            error = e.message ?: "The edit session could not be opened."
            return
        }
        if (opened == null) {
            error = "This dashboard has no document to edit."
            return
        }
        chromeVisible = false
        dirty = false
        canUndo = false
        canRedo = false
        sessionNote = null
        savedFlash = false
        unsavedWarning = false
        sessionTouched = false
        applySession(opened, pushGauges = opened.restored)
        // One assignment: entering edit closes chrome, settings and any stale
        // sheet in the same breath, so there is no frame of mixed state.
        session = DashboardSession(editMode = true)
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
        savedFlash = false
        canUndo = false
        canRedo = false
        sessionNote = null
        sessionGauges = emptyList()
        session = DashboardSession.EMPTY
        pendingRemap = null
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
        if (sessionTouched) {
            // The library's existing first-load capture regenerates it.
            store.thumbFile(entry.id).delete()
            captured = false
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
            ?: runCatching { store.openEditSession(entry.id) }.getOrNull()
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
        store.thumbFile(entry.id).delete()
        captured = false
        if (thenExit) finishExit(discardBuffer = false)
    }

    fun undo() {
        applySession(store.undoEditSession(entry.id), pushGauges = true)
        editorMessage = null
    }

    fun redo() {
        applySession(store.redoEditSession(entry.id), pushGauges = true)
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

    fun leaveDashboard() {
        if (sessionTouched) {
            store.thumbFile(entry.id).delete()
            captured = false
            sessionTouched = false
        }
        onBack()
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
            val opened = store.openEditSession(entry.id)
            if (opened == null) {
                session = DashboardSession(settingsOpen = session.settingsOpen)
                error = "This dashboard has no document to edit."
                return@LaunchedEffect
            }
            applySession(opened, pushGauges = opened.restored)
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

    // In the car the link is already there when the dash opens: connect without
    // a tap. USB attaches as it always has (Android only asks for USB
    // permission once per device until it is unplugged); a saved SPP adapter is
    // opened only when Android's Nearby devices permission is held, and
    // otherwise the rationale asks for it instead of assuming it.
    LaunchedEffect(supervisor, btAddress, btPermissionHeld) {
        val current = supervisor ?: return@LaunchedEffect
        if (btAddress != null) {
            if (btPermissionHeld) current.onAttached() else btRationaleOpen = true
        } else {
            val attached = runCatching { UsbSerialLink(context).attached() }.getOrDefault(emptyList())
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

    DashboardWindowEffects(onSafeInsetTop = { safeInsetTop = it })

    // Back's route in one place: settings, then the unsaved-changes warning,
    // then an edit sheet, then an open Edit bubble, then the edit surface,
    // then the dashboard. Leaving the dashboard lands on the library (issue
    // #46) — only the library screen finishes the activity. A car user still
    // cannot lose the dash to a stray gesture while a gauge is selected, a
    // dirty buffer never leaves edit without answering Save / Discard / Stay
    // (issue #62), and an open bubble takes the first Back as its collapse
    // (issue #63).
    val back = dashboardBack(
        editMode = editMode,
        editSheetOpen = session.editSheetOpen(sheetSelected, backgroundOpen) ||
            pendingRemap != null,
        settingsOpen = settingsOpen,
        chromeVisible = chromeVisible,
        warningOpen = unsavedWarning,
        bubbleExpanded = bubbleExpanded,
    )
    BackHandler(enabled = back == DashboardBack.CloseSettings) {
        session = session.copy(settingsOpen = false)
    }
    BackHandler(enabled = back == DashboardBack.DismissWarning) {
        // Back answers Stay: the edit surface and its buffer stay exactly here.
        unsavedWarning = false
    }
    BackHandler(enabled = back == DashboardBack.CollapseBubble) {
        // The expanded bubble owns Back like a sheet (issue #63): the first
        // Back closes the panel, the next leaves edit.
        bubbleExpanded = false
    }
    BackHandler(enabled = back == DashboardBack.LeaveEdit) {
        requestExitEdit()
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
                gaugesJson = sessionGauges,
                layoutPreview = layoutPreview,
                editMode = editMode,
                safeInsetTop = safeInsetTop,
                onInstances = { json ->
                    if (editMode && !manipulating) {
                        placed = parseInstances(json)
                        // A restored selection the rebuilt surface does not
                        // report is gone: drop it and every sheet that hung
                        // off it, so Back keeps a route out of edit.
                        if (placed.none { it.key == session.selectedKey }) {
                            session = session.copy(selectedKey = null).normalized()
                        }
                    }
                },
                onFrame = { json -> parseFrame(json)?.let { frame = it } },
            )

            if (editMode) {
                EditOverlay(
                    modifier = Modifier.fillMaxSize(),
                    instances = placed,
                    selectedKey = session.selectedKey,
                    frame = frame,
                    grid = gridOn,
                    onSelect = { session = session.copy(selectedKey = it).normalized() },
                    onOpenEditor = {
                        // A body hold selects the gauge it opens (issue #60).
                        editorMessage = null
                        paletteSaveMessage = null
                        session = session.copy(
                            selectedKey = it.key,
                            editorOpen = true,
                            groupEditorOpen = false,
                        )
                    },
                    onManipulating = { manipulating = it },
                    onGaugeInteraction = { bubbleExpanded = false },
                    onLayout = { instance, rect, commit, mode ->
                        patch(instance.pageId, instance.gaugeRef, persist = commit, mode = mode) {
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
                EditBubble(
                    modifier = Modifier.fillMaxSize(),
                    spot = bubbleSpot,
                    onSpot = { bubbleSpot = it },
                    expanded = bubbleExpanded,
                    onExpandedChange = { bubbleExpanded = it },
                    gaugeName = selectedGauge?.name,
                    canReset = hasBaseline && store.dashDiffers(entry.id),
                    gridOn = gridOn,
                    canAlign = selected != null,
                    canUndo = canUndo,
                    canRedo = canRedo,
                    dirty = editSessionIsDirty(store, entry.id),
                    savedFlash = savedFlash,
                    note = sessionNote,
                    onDone = { requestExitEdit() },
                    onUndo = { undo() },
                    onRedo = { redo() },
                    onSave = { saveNow(thenExit = false) },
                    onToggleGrid = { gridOn = !gridOn },
                    onAlign = { alignSelected(it) },
                    onBackground = { openBackground() },
                    onAddGauge = { openPalette() },
                    onResetAll = {
                        // "Reset all" is now "Reset to Baseline": the whole
                        // document set restored **in the buffer**, so it is an
                        // ordinary undoable action until Save (issue #62).
                        if (store.resetToBaseline(entry.id)) {
                            pending = Overrides.EMPTY
                            applySession(
                                store.editSessionState(entry.id),
                                pushGauges = true,
                            )
                        }
                        session = session.copy(
                            selectedKey = null,
                            editorOpen = false,
                            pickerOpen = false,
                        ).normalized()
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
                aspect = entry.aspect,
                baselineAspect = baselineAspect,
                testSignalOn = testSignalOn,
                linkState = linkState,
                expectedSignature = bundle?.iniSignature,
                supervisorReady = supervisor != null,
                running = supervisor?.isRunning == true,
                bluetoothName = btName,
                pageCount = pageCount,
                currentPage = currentPage,
                onBack = { leaveDashboard() },
                onOrientation = { onOrientation(nextOrientation(entry.orientation)) },
                onScale = { onScale(it) },
                onAspect = { aspectOpen = true },
                onToggleTestSignal = { testSignalOn = !testSignalOn },
                onEdit = { enterEdit() },
                onSettings = { session = session.copy(settingsOpen = true) },
                onConnect = {
                    if (supervisor?.isRunning == true) {
                        supervisor.stop()
                    } else if (btAddress != null && !btPermissionHeld) {
                        btRationaleOpen = true
                    } else {
                        error = null
                        supervisor?.retry()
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
        }

        // The frame-aspect setting (issues #39, #58): an override re-maps the
        // page frame through the same pinned-aspect the host already obeys, so
        // letterbox, edit overlay and backgrounds follow; "match Baseline"
        // clears it. The dialog outlives the chrome's own hide timer.
        if (aspectOpen) {
            FrameAspectDialog(
                current = entry.aspect,
                baseline = baselineAspect,
                onPick = { picked ->
                    onAspect(picked)
                    aspectOpen = false
                },
                onDismiss = { aspectOpen = false },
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
                authoringConfig = authoringConfig,
                onFrameRate = { onSettings(settings.copy(frameRateFps = it)) },
                onPollHz = { onSettings(settings.copy(pollHz = it)) },
                onDynamicColor = { onSettings(settings.copy(dynamicColor = it)) },
                onAuthoringConfig = onAuthoringConfig,
                onShareDiagnostics = {
                    shareDiagnostics(context) { error = NO_DIAGNOSTICS_MESSAGE }
                },
                onBack = { session = session.copy(settingsOpen = false) },
            )
        }

        if (btRationaleOpen) {
            BluetoothRationaleDialog(
                onContinue = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    } else {
                        btRationaleOpen = false
                        openBluetoothPicker()
                    }
                },
                onDismiss = { btRationaleOpen = false },
            )
        }

        if (btPickerOpen) {
            BluetoothPickerDialog(
                devices = btDevices,
                currentAddress = btAddress,
                onRefresh = { btDevices = listBondedDevices() },
                onPick = { device ->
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
                onDismiss = { btPickerOpen = false },
            )
        }

        btWarningFor?.let { device ->
            BluetoothSlowerWarningDialog(
                device = device,
                onConnect = { connectBluetooth(device) },
                onDismiss = { btWarningFor = null },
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

        // The sheets are drawn only over an instance the rebuilt surface has
        // reported — the same gate the derived flags above apply, so Back and
        // the screen agree about whether a sheet is on screen.
        val sheetInstance = selected
        val sheetGauge = selectedGauge
        if (sheetInstance != null && sheetGauge != null) {
            if (editorOpen) {
                val memberGroup = groupSection?.group
                if (groupEditorOpen && memberGroup != null) {
                    GroupEditorSheet(
                        group = memberGroup,
                        message = editorMessage,
                        onDismiss = {
                            editorMessage = null
                            session = session.copy(groupEditorOpen = false)
                        },
                        onApply = { thresholds, jitter, fade ->
                            applyDashOutcome(
                                store.setGroupThresholds(
                                    entry.id,
                                    memberGroup.id,
                                    thresholds,
                                    jitter,
                                    fade,
                                ),
                            )
                        },
                    )
                } else {
                    // A factory-placed gauge (its document id resolves to a
                    // seeded factory entry) opens read-only with a note
                    // pointing at Duplicate (issue #68).
                    val sheetFactory = remember(
                        entry.id,
                        sheetGauge.id,
                        paletteVersion,
                        editorOpen,
                    ) {
                        runCatching { store.isFactoryGauge(sheetGauge.id) }.getOrDefault(false)
                    }
                    GaugeEditorSheet(
                        gauge = sheetGauge,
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
                            editorMessage = null
                            session = session.copy(editorOpen = false, groupEditorOpen = false)
                        },
                        onPickChannel = {
                            if (editableGaugeId(sheetGauge.id, sheetInstance.pageId) != null) {
                                session = session.copy(pickerOpen = true)
                            }
                        },
                        onPreset = { id ->
                            editableGaugeId(sheetGauge.id, sheetInstance.pageId)?.let { gaugeId ->
                                patch(sheetInstance.pageId, gaugeId, persist = true) {
                                    it.copy(motion = MotionOverride(id))
                                }
                            }
                        },
                        onApply = { min, max, units ->
                            editableGaugeId(sheetGauge.id, sheetInstance.pageId)?.let { gaugeId ->
                                applyGauge(gaugeId, min, max, units)
                            }
                        },
                        onApplyThresholds = { thresholds, jitter, fade ->
                            editableGaugeId(sheetGauge.id, sheetInstance.pageId)?.let { gaugeId ->
                                applyGaugeOutcome(
                                    store.setGaugeThresholds(
                                        entry.id,
                                        gaugeId,
                                        thresholds,
                                        jitter,
                                        fade,
                                    ),
                                )
                            }
                        },
                        onCreateGroup = { name, channel, thresholds, jitter, fade ->
                            editableGaugeId(sheetGauge.id, sheetInstance.pageId)?.let { gaugeId ->
                                applyDashOutcome(
                                    store.createGroup(
                                        entry.id,
                                        sheetInstance.pageId,
                                        gaugeId,
                                        name,
                                        channel,
                                        thresholds,
                                        jitter,
                                        fade,
                                    ),
                                )
                            }
                        },
                        onJoinGroup = { groupId ->
                            editableGaugeId(sheetGauge.id, sheetInstance.pageId)?.let { gaugeId ->
                                applyDashOutcome(
                                    store.joinGroup(
                                        entry.id,
                                        sheetInstance.pageId,
                                        gaugeId,
                                        groupId,
                                    ),
                                )
                            }
                        },
                        onLeaveGroup = {
                            editableGaugeId(sheetGauge.id, sheetInstance.pageId)?.let { gaugeId ->
                                val left = applyDashOutcome(
                                    store.leaveGroup(
                                        entry.id,
                                        sheetInstance.pageId,
                                        gaugeId,
                                    ),
                                )
                                if (left) session = session.copy(groupEditorOpen = false)
                            }
                        },
                        onEditGroup = {
                            editorMessage = null
                            session = session.copy(groupEditorOpen = true)
                        },
                        onStateColour = { token, colour ->
                            editableGaugeId(sheetGauge.id, sheetInstance.pageId)?.let { gaugeId ->
                                val member = groupSection?.group
                                if (member != null) {
                                    // A member owns its per-state look on the
                                    // placement; the group owns only the thresholds.
                                    applyDashOutcome(
                                        store.setMemberStateColour(
                                            entry.id,
                                            sheetInstance.pageId,
                                            gaugeId,
                                            token,
                                            colour,
                                        ),
                                    )
                                } else {
                                    // A standalone gauge's state colours are its
                                    // base palette, shared by every placement.
                                    applyGaugeOutcome(
                                        store.setGaugeStateColour(
                                            entry.id,
                                            gaugeId,
                                            token,
                                            colour,
                                        ),
                                    )
                                }
                            }
                        },
                        onApplyTypography = { typography ->
                            // The readout's type is a gauge-document fact: one
                            // atomic write, then the host rebuilds the gauge.
                            editableGaugeId(sheetGauge.id, sheetInstance.pageId)?.let { gaugeId ->
                                applyGaugeOutcome(
                                    store.setGaugeTypography(
                                        entry.id,
                                        gaugeId,
                                        typography,
                                    ),
                                )
                            }
                        },
                        onApplyLabelTypography = { label ->
                            // The label's authored text + type is a gauge-document
                            // fact (style.label): one atomic write, then rebuild.
                            editableGaugeId(sheetGauge.id, sheetInstance.pageId)?.let { gaugeId ->
                                applyGaugeOutcome(
                                    store.setGaugeLabelTypography(
                                        entry.id,
                                        gaugeId,
                                        label,
                                    ),
                                )
                            }
                        },
                        onSetPictogramImage = { state, image ->
                            // One state's artwork: upsert/prune the gauge's own
                            // asset and style.pictogram.images in one atomic write.
                            editableGaugeId(sheetGauge.id, sheetInstance.pageId)?.let { gaugeId ->
                                applyGaugeOutcome(
                                    store.setGaugePictogramImage(
                                        entry.id,
                                        gaugeId,
                                        state,
                                        image,
                                    ),
                                )
                            }
                        },
                        // The palette entry whose document id this gauge carries,
                        // when exactly one does (issue #65): the editor offers
                        // replace-or-new only then.
                        paletteOrigin = remember(entry.id, sheetGauge.id, paletteVersion) {
                            runCatching { store.paletteOriginFor(sheetGauge.id) }.getOrNull()
                        },
                        onSaveToPalette = { name, overwrite ->
                            saveGaugeToPalette(sheetGauge.id, name, overwrite)
                        },
                        onReset = {
                            // The Baseline's instance is restored into the
                            // buffer. The gauge document's own facts (its range
                            // and units) are not a placement and are left alone —
                            // "Reset all" in the edit bubble restores the whole set.
                            store.resetInstance(
                                entry.id,
                                sheetInstance.pageId,
                                sheetInstance.gaugeRef,
                            )
                            pending = pending.without(
                                sheetInstance.pageId,
                                sheetInstance.gaugeRef,
                            )
                            refreshSession()
                            editorMessage = null
                            session = session.copy(editorOpen = false, groupEditorOpen = false)
                        },
                    )
                }
            }

            if (pickerOpen) {
                ChannelPicker(
                    gaugeName = sheetGauge.name,
                    channels = catalogue,
                    current = selectedBinding,
                    deviceNote = deviceNote,
                    onDismiss = { session = session.copy(pickerOpen = false) },
                    onPick = { target ->
                        if (authoredInCatalogue && !sameUnits(authoredUnits, target.units)) {
                            pendingRemap = PendingRemap(
                                target = target,
                                message = "authored for ${authoredUnits ?: "no units"}, " +
                                    "`${target.name}` is ${target.units ?: "unitless"} — " +
                                    "switch anyway?",
                            )
                        } else {
                            patch(sheetInstance.pageId, sheetInstance.gaugeRef, persist = true) {
                                it.copy(channel = target.name)
                            }
                            session = session.copy(pickerOpen = false)
                        }
                    },
                )
            }
        }

        // The Add-gauge palette (issue #65): both halves are store reads, so an
        // import or a row action refreshes the list rather than patching it.
        if (session.paletteOpen) {
            val starters = remember { store.starterRenderers() }
            GaugePaletteSheet(
                entries = paletteEntries,
                starters = starters,
                message = paletteMessage,
                messageIsError = paletteMessageIsError,
                onDismiss = {
                    paletteMessage = null
                    paletteMessageIsError = false
                    session = session.copy(paletteOpen = false)
                },
                onImport = {
                    paletteImporter.launch(
                        arrayOf("application/json", "application/octet-stream", "text/plain", "*/*"),
                    )
                },
                onPaste = { text ->
                    // Issue #69: pasted text runs the store's own import path —
                    // same reader, sandbox gate and refusals as a .ltgauge file.
                    val outcome = runCatching { store.importPaletteGaugeText(text) }
                        .getOrElse {
                            GaugeLibrary.Outcome.Refused(
                                it.message ?: "The gauge could not be imported.",
                            )
                        }
                    paletteMessage = when (outcome) {
                        is GaugeLibrary.Outcome.Ok -> "Imported \"${outcome.entry.name}\"."
                        is GaugeLibrary.Outcome.Refused -> outcome.message
                    }
                    paletteMessageIsError = outcome is GaugeLibrary.Outcome.Refused
                    refreshPalette()
                    if (outcome is GaugeLibrary.Outcome.Refused) outcome.message else null
                },
                onPreview = { document -> previewGaugeDocument(document) },
                onPreviewStarter = { renderer ->
                    val document = store.starter(renderer)
                    if (document == null) {
                        paletteMessage =
                            "\"$renderer\" is not a renderer this build ships a starter for."
                        paletteMessageIsError = true
                    } else {
                        previewGaugeDocument(document)
                    }
                },
                onDuplicate = { id ->
                    paletteAction("Duplicated") { store.duplicatePaletteGauge(id) }
                },
                onRename = { id, name ->
                    paletteAction("Renamed to") { store.renamePaletteGauge(id, name) }
                },
                onDelete = { id ->
                    val name = paletteEntries.firstOrNull { it.id == id }?.name ?: id
                    val deleted = runCatching { store.deletePaletteGauge(id) }.getOrDefault(false)
                    paletteMessage = if (deleted) {
                        "Deleted \"$name\"."
                    } else {
                        "That palette entry is no longer there."
                    }
                    paletteMessageIsError = !deleted
                    refreshPalette()
                },
                onExport = { entry -> exportPaletteGauge(entry) },
            )
        }

        backgroundDraft?.let { draft ->
            PageBackgroundSheet(
                draft = draft,
                onDismiss = { session = session.copy(backgroundPageId = null) },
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
                    refreshSession()
                    session = session.copy(backgroundPageId = null)
                },
            )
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
                    session = session.copy(pickerOpen = false)
                    pendingRemap = null
                },
                onDismiss = { pendingRemap = null },
            )
        }

        // The never-silently-lose contract's deliberate-exit guard (issue #62):
        // Done and Back ask before a dirty buffer can be dropped.
        if (unsavedWarning) {
            UnsavedChangesDialog(
                onSave = { saveNow(thenExit = true) },
                onDiscard = { finishExit(discardBuffer = true) },
                onStay = { unsavedWarning = false },
            )
        }
    }
}

/**
 * A palette gauge waiting for the Save-to-Files picker (issue #65): the name
 * the row shows and the `.ltgauge` text. Deliberately not saveable — a
 * recreate while the picker is open writes nothing rather than an empty file,
 * the same rule the dashboard export follows.
 */
private data class PaletteExport(val name: String, val text: String)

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

/** Save's answer when there is no buffered edit session behind the button. */
internal const val NO_EDIT_SESSION_TO_SAVE = "No edit session is open to save."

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
private fun DashboardWindowEffects(onSafeInsetTop: (Float) -> Unit = {}) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val latestSafeInset = rememberUpdatedState(onSafeInsetTop)
    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val window = activity?.window
        if (window == null) {
            onDispose { }
        } else {
            val decor = window.decorView
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowInsetsControllerCompat(window, decor)
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            // The hidden bars' own insets still describe Android's swipe zone
            // (issue #67): status bars ignoring visibility plus any top cutout.
            ViewCompat.setOnApplyWindowInsetsListener(decor) { _, insets ->
                val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
                val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
                val topPx = maxOf(bars.top, cutout.top)
                val topCssPx = if (density > 0f) topPx / density else 0f
                latestSafeInset.value(topCssPx)
                insets
            }
            ViewCompat.requestApplyInsets(decor)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose {
                ViewCompat.setOnApplyWindowInsetsListener(decor, null)
                latestSafeInset.value(0f)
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
