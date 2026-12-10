package dev.gyattodash.app

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.hardware.usb.UsbManager
import android.view.WindowManager
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.gyattodash.app.sensors.DeviceSensors
import dev.gyattodash.app.ui.GaugeSurface
import dev.gyattodash.app.ui.captureThumbnail
import dev.gyattodash.app.transport.LinkState
import dev.gyattodash.app.transport.LinkSupervisor
import dev.gyattodash.app.transport.UsbSerialLink
import dev.gyattodash.app.transport.lossBannerVisible
import dev.gyattodash.app.transport.lossDialogVisible
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.Bundles
import dev.gyattodash.decoder.deviceChannels
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    entries: List<LibraryEntry>,
    message: String?,
    thumbnailFor: (String) -> File?,
    onDismissMessage: () -> Unit,
    onImport: () -> Unit,
    onOpen: (LibraryEntry) -> Unit,
    onShareLog: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Dashboards") },
                actions = {
                    TextButton(onClick = onShareLog) { Text("Log") }
                    Button(onClick = onImport, modifier = Modifier.padding(end = 12.dp)) { Text("Import") }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (message != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = onDismissMessage) { Text("OK") }
                }
            }

            if (entries.isEmpty()) {
                EmptyState(onImport = onImport)
            } else {
                LazyColumn(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(entries, key = { it.id }) { entry ->
                        EntryCard(
                            entry = entry,
                            thumbnailFor = thumbnailFor,
                            onOpen = { onOpen(entry) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(onImport: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("No dashboards yet", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(
            "Design the dash in LibreTune, export it as a .gdash bundle, then bring the file here. " +
                "The viewer only displays — it never writes to the ECU.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onImport) { Text("Import a bundle") }
        Spacer(Modifier.height(12.dp))
        Text(
            "A dashboard runs a test signal until an ECU is connected.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EntryCard(entry: LibraryEntry, thumbnailFor: (String) -> File?, onOpen: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumbnail(entry.id, entry.name, thumbnailFor)
            Column(modifier = Modifier.padding(start = 14.dp)) {
                Text(entry.name, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "${entry.pages} page${if (entry.pages == 1) "" else "s"} · " +
                        "${entry.gauges} gauge${if (entry.gauges == 1) "" else "s"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * A rendered first page once the surface has cached one, otherwise a
 * deterministic placeholder. The PNG is written by [DashboardScreen] after the
 * first successful render.
 */
@Composable
private fun Thumbnail(id: String, name: String, thumbnailFor: (String) -> File?) {
    val file = remember(id) { thumbnailFor(id) }
    val bitmap = remember(file, file?.lastModified()) {
        file?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }
    }
    val shape = RoundedCornerShape(8.dp)

    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.size(96.dp, 54.dp).clip(shape),
        )
        return
    }

    val hue = remember(name) { (name.hashCode() and 0x7fffffff) % 360 }
    val start = Color.hsv(hue.toFloat(), 0.35f, 0.22f)
    val end = Color.hsv(hue.toFloat(), 0.55f, 0.10f)
    Box(
        modifier = Modifier
            .size(96.dp, 54.dp)
            .clip(shape)
            .background(Brush.linearGradient(listOf(start, end))),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.take(2).uppercase(),
            style = MaterialTheme.typography.titleLarge,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = Color(0xFFB8FFD0),
        )
    }
}

@Composable
fun DashboardScreen(
    entry: LibraryEntry,
    bundle: Bundle?,
    bundleJson: String?,
    store: LibraryStore,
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
    var testSignalOn by remember { mutableStateOf(true) }
    var surfaceReady by remember { mutableStateOf(false) }
    var sensorHint by remember { mutableStateOf<String?>(null) }
    var overrides by remember(entry.id) { mutableStateOf(store.overrides(entry.id)) }
    var editMode by remember { mutableStateOf(false) }
    var placed by remember { mutableStateOf<List<PlacedInstance>>(emptyList()) }
    var selectedKey by remember { mutableStateOf<String?>(null) }
    var propertiesOpen by remember { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }
    var pendingRemap by remember { mutableStateOf<PendingRemap?>(null) }
    var dirty by remember { mutableStateOf(false) }
    var manipulating by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val overridesJson = remember(overrides) { overrides.toJson() }
    val channelOverrides = remember(overrides) { overrides.channelOverrides() }
    val gauges = remember(bundle) { bundle?.gaugeInfo().orEmpty() }
    val catalogue = bundle?.channels?.catalogue.orEmpty()

    val selected = placed.firstOrNull { it.key == selectedKey }
    val selectedGauge = selected?.let { gauges[it.gaugeRef] }
    val selectedPatch = selected?.let { overrides.patch(it.pageId, it.gaugeRef) }
    val selectedBinding = selectedPatch?.channel ?: selectedGauge?.channel
    val selectedPreset = selectedPatch?.motion?.preset ?: selectedGauge?.motionPreset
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
     * One instance patch, written on commit only. Previews during a drag stay
     * in memory and are pushed to the surface live.
     */
    fun patch(
        pageId: String,
        gaugeRef: String,
        persist: Boolean,
        transform: (InstanceOverride) -> InstanceOverride,
    ) {
        val existing = overrides.patch(pageId, gaugeRef) ?: InstanceOverride()
        val next = overrides.with(pageId, gaugeRef, transform(existing))
        overrides = next
        if (persist) {
            store.writeOverrides(entry.id, next)
            dirty = true
        }
    }

    fun enterEdit() {
        chromeVisible = false
        dirty = false
        editMode = true
    }

    fun exitEdit() {
        editMode = false
        selectedKey = null
        propertiesOpen = false
        pickerOpen = false
        if (dirty) {
            // The library's existing first-load capture regenerates it.
            store.thumbFile(entry.id).delete()
            captured = false
            dirty = false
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
    // between the sweep and the gauges parked at their range minimum.
    LaunchedEffect(linkState, surfaceReady, webViewRef.value) {
        val view = webViewRef.value ?: return@LaunchedEffect
        if (!surfaceReady) return@LaunchedEffect
        val mode = when (testSignalMode(linkState, testSignalOn)) {
            TestSignalMode.Live -> "channels"
            TestSignalMode.Sweep, TestSignalMode.Parked -> "test"
        }
        view.evaluateJavascript("window.GyattHost && GyattHost.setMode('$mode')", null)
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

    // Back leaves editing, not the dashboard; a car user should never lose the
    // dash to a stray system gesture while a gauge is selected.
    BackHandler(enabled = editMode && !propertiesOpen && !pickerOpen && pendingRemap == null) {
        exitEdit()
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (bundleJson == null || bundle == null) {
            Text(
                "This bundle could not be read.",
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.align(Alignment.Center),
            )
        } else {
            GaugeSurface(
                modifier = Modifier.fillMaxSize(),
                bundleJson = bundleJson,
                scaleMode = entry.scale,
                testSignalOn = testSignalOn,
                onLoaded = {
                    surfaceReady = true
                    val view = webViewRef.value
                    if (view != null && !captured) {
                        // Let the first frames settle before keeping a picture.
                        view.postDelayed({
                            if (!captured) {
                                captured = captureThumbnail(view, store.thumbFile(entry.id))
                            }
                        }, 1_500)
                    }
                },
                onError = { error = it },
                onShowChrome = { chromeVisible = true },
                onViewReady = { webViewRef.value = it },
                overridesJson = overridesJson,
                editMode = editMode,
                onInstances = { json ->
                    if (editMode && !manipulating) {
                        placed = parseInstances(json)
                        if (placed.none { it.key == selectedKey }) selectedKey = null
                    }
                },
            )

            if (editMode) {
                EditOverlay(
                    modifier = Modifier.fillMaxSize(),
                    instances = placed,
                    selectedKey = selectedKey,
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
                    },
                )
                EditTopBar(
                    gaugeName = selectedGauge?.name,
                    canReset = overrides.pages.isNotEmpty(),
                    onDone = { exitEdit() },
                    onResetAll = {
                        overrides = Overrides.EMPTY
                        store.clearOverrides(entry.id)
                        dirty = true
                        selectedKey = null
                        propertiesOpen = false
                        pickerOpen = false
                    },
                )
            }
        }

        if (chromeVisible && !editMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Color(0xCC000000))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { leaveDashboard() }) { Text("Back") }
                Text(
                    entry.name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                TextButton(onClick = { onOrientation(nextOrientation(entry.orientation)) }) {
                    Text(orientationLabel(entry.orientation))
                }
                TextButton(onClick = { onScale(if (entry.scale == "fill") "fit" else "fill") }) {
                    Text(if (entry.scale == "fill") "Fill" else "Fit")
                }
                OutlinedButton(
                    onClick = { enterEdit() },
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) {
                    Text("Edit layout")
                }
                TextButton(
                    enabled = linkState !is LinkState.Live,
                    onClick = { testSignalOn = !testSignalOn },
                ) {
                    Text(if (testSignalOn) "Test signal on" else "Test signal off")
                }
                Text(
                    linkLabel(linkState, bundle?.iniSignature),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (linkState is LinkState.Failed) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                TextButton(
                    enabled = supervisor != null,
                    onClick = {
                        if (supervisor?.isRunning == true) {
                            supervisor.stop()
                        } else {
                            error = null
                            supervisor?.retry()
                        }
                    },
                ) {
                    Text(if (supervisor?.isRunning == true) "Disconnect" else "Connect")
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        ) {
            sensorHint?.let { hint ->
                Text(
                    hint,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xCC0A1400))
                        .padding(10.dp),
                    color = Color(0xFFB8FFD0),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (lossBannerVisible(linkState)) {
                val attempt = (linkState as LinkState.Reconnecting).attempt
                Text(
                    "Reconnecting… (try $attempt)",
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xCC1A1200))
                        .padding(10.dp),
                    color = Color(0xFFFFD180),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            error?.let { message ->
                Text(
                    message,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xCC140000))
                        .padding(10.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        if (lossDialogVisible(linkState)) {
            val failure = linkState as LinkState.Failed
            AlertDialog(
                onDismissRequest = { },
                title = { Text("Link failed") },
                text = { Text(failure.message) },
                confirmButton = {
                    TextButton(onClick = { supervisor?.retry() }) { Text("Retry") }
                },
                dismissButton = {
                    TextButton(onClick = { shareDiagnostics(context) }) {
                        Text("Share diagnostics")
                    }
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
                onDismiss = { propertiesOpen = false },
                onPickChannel = { pickerOpen = true },
                onPreset = { id ->
                    patch(sheetInstance.pageId, sheetInstance.gaugeRef, persist = true) {
                        it.copy(motion = MotionOverride(id))
                    }
                },
                onReset = {
                    overrides = overrides.without(sheetInstance.pageId, sheetInstance.gaugeRef)
                    store.writeOverrides(entry.id, overrides)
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

/** Units are compared case-insensitively; absent means "no units" on both sides. */
private fun sameUnits(a: String?, b: String?): Boolean {
    val left = a?.trim()?.lowercase().orEmpty()
    val right = b?.trim()?.lowercase().orEmpty()
    return left == right
}

/**
 * Shares the rolling diagnostics log through the same FileProvider contract the
 * library screen uses.
 */
private fun shareDiagnostics(context: Context) {
    val file = Diag.file(context)
    if (!file.isFile || file.length() == 0L) {
        Diag.event("diag", "share requested with no log yet")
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

private fun nextOrientation(current: String): String = when (current) {
    "landscape" -> "portrait"
    "portrait" -> "sensor"
    else -> "landscape"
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

private fun linkLabel(state: LinkState, expectedSignature: String?): String = when (state) {
    LinkState.Idle -> "test signal"
    LinkState.Connecting -> "connecting…"
    is LinkState.Reconnecting -> "reconnecting… (try ${state.attempt})"
    is LinkState.Live -> {
        val base = "${state.hz.toInt()} Hz · ${state.mode} · ${state.frames} frames"
        val gap = if (state.maxGapMs > 250) " · gap ${state.maxGapMs} ms" else ""
        val mismatch = if (signatureMismatch(state.signature, expectedSignature)) " · different INI" else ""
        base + gap + mismatch
    }
    is LinkState.Failed -> "link failed"
}

/**
 * The bundle records the definition it was exported against. A mismatch is a
 * warning, never a refusal — the offsets are usually identical across firmware
 * revisions of the same family, and a dark dash at the roadside is worse.
 */
private fun signatureMismatch(actual: String?, expected: String?): Boolean {
    if (actual.isNullOrBlank() || expected.isNullOrBlank()) return false
    val a = actual.trim().lowercase()
    val b = expected.trim().lowercase()
    return !a.contains(b) && !b.contains(a)
}

private fun orientationLabel(current: String): String = when (current) {
    "landscape" -> "Landscape"
    "portrait" -> "Portrait"
    else -> "Sensor"
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
