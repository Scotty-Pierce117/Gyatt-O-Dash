package dev.gyattodash.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.gyattodash.decoder.CatalogueDownloadState
import dev.gyattodash.decoder.ConnectedAcquisition
import dev.gyattodash.decoder.DefinitionAcquisition
import dev.gyattodash.decoder.DefinitionDownloads
import dev.gyattodash.decoder.DefinitionFetcher
import dev.gyattodash.decoder.DefinitionImport
import dev.gyattodash.decoder.DefinitionUpdate
import dev.gyattodash.decoder.DefinitionUpdateStatus
import dev.gyattodash.decoder.DefinitionUpdateStore
import dev.gyattodash.decoder.DefinitionUpdates
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.EcuDefinitionsStore
import dev.gyattodash.decoder.EcuFamily
import dev.gyattodash.decoder.UpdateRefreshResult
import dev.gyattodash.decoder.UpstreamIni
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_INI_BYTES = 4 * 1024 * 1024

private fun iniFileName(context: Context, uri: Uri): String {
    val fromProvider = runCatching {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()
    val candidate = fromProvider
        ?: uri.lastPathSegment?.substringAfterLast(':')
    return candidate
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.takeIf { it.isNotBlank() }
        ?: "definition.ini"
}

/**
 * The Settings → Definitions flow (Spec #98, Ticket B): the grouped list with
 * update badge and connected-ECU card, the detail sheet, the Add definitions
 * catalogue and the `.ini` import confirm sheet. All rules live in the
 * decoder's pure seams; this host owns state, file picking and coroutines.
 */
@Composable
internal fun DefinitionsFlow(
    store: LibraryStore,
    updateStore: DefinitionUpdateStore,
    settings: Settings,
    onSettings: (Settings) -> Unit,
    fetcher: DefinitionFetcher,
    connectedSignature: String?,
    autoAddSignature: String?,
    onAutoAddHandled: () -> Unit,
    onDefinitionsChanged: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val definitions = store.definitions
    val snackbarHostState = remember { SnackbarHostState() }

    var showAdd by rememberSaveable { mutableStateOf(false) }
    var allDefs by remember { mutableStateOf<List<EcuDefinition>>(emptyList()) }
    var defsLoaded by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableStateOf(0) }
    var updateStatus by remember { mutableStateOf(DefinitionUpdateStatus()) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshError by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var detailId by remember { mutableStateOf<String?>(null) }
    var linkedDashboards by remember { mutableStateOf<List<LibraryEntry>>(emptyList()) }
    var detailUpdateState by remember { mutableStateOf<CatalogueDownloadState?>(null) }
    var detailCancel by remember { mutableStateOf<AtomicBoolean?>(null) }
    var connectedDownload by remember { mutableStateOf<CatalogueDownloadState?>(null) }
    var connectedCancel by remember { mutableStateOf<AtomicBoolean?>(null) }
    var pendingIni by remember { mutableStateOf<PendingIni?>(null) }
    var importBusy by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    var importExpected by remember { mutableStateOf<String?>(null) }
    var handledAuto by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(refreshTick) {
        val loaded = withContext(Dispatchers.IO) {
            val all = runCatching { definitions.definitions(includeHidden = true) }
            val snapshot = updateStore.load()
            Triple(all.getOrNull(), all.exceptionOrNull(), snapshot)
        }
        val definitionsList = loaded.first.orEmpty()
        allDefs = definitionsList
        defsLoaded = true
        loaded.second?.let { failure ->
            message = failure.message ?: "The ECU definition index could not be read."
        }
        updateStatus = DefinitionUpdates.status(
            manifest = loaded.third?.manifest,
            lastCheckedAt = loaded.third?.lastCheckedAt,
            stored = definitionsList,
        )
    }

    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(text)
        if (message == text) message = null
    }

    LaunchedEffect(detailId) {
        val id = detailId ?: return@LaunchedEffect
        detailUpdateState = null
        detailCancel = null
        linkedDashboards = withContext(Dispatchers.IO) {
            runCatching { store.linkedDashboards(id) }.getOrDefault(emptyList())
        }
    }

    val openUrl: (String) -> Unit = { url ->
        val opened = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
        if (opened.isFailure) {
            message = "Could not open the link: ${opened.exceptionOrNull()?.message}"
        }
    }

    val iniPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val expected = importExpected
        importExpected = null
        if (uri != null) {
            scope.launch {
                val outcome = withContext(Dispatchers.IO) {
                    runCatching {
                        val stream = context.contentResolver.openInputStream(uri)
                            ?: error("The file could not be opened.")
                        val bytes = stream.use { input ->
                            val out = ByteArrayOutputStream()
                            val buffer = ByteArray(16 * 1024)
                            var total = 0
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                total += read
                                if (total > MAX_INI_BYTES) error("The .ini file is larger than 4 MB.")
                                out.write(buffer, 0, read)
                            }
                            out.toByteArray()
                        }
                        val name = iniFileName(context, uri)
                        val text = bytes.decodeToString()
                        val all = definitions.definitions(includeHidden = true)
                        PendingIni(name, text, DefinitionImport.review(text, all, expected), expected)
                    }
                }
                outcome.onSuccess { pending ->
                    importError = null
                    pendingIni = pending
                }.onFailure { message = it.message ?: "The .ini file could not be read." }
            }
        }
    }

    val launchImport: (String?) -> Unit = { expected ->
        importExpected = expected
        runCatching { iniPicker.launch(arrayOf("*/*")) }
            .onFailure {
                importExpected = null
                message = "There is no file picker to import .ini: ${it.message}"
            }
    }

    val setActive: (String) -> Unit = { id ->
        onSettings(settings.copy(activeDefinitionId = id))
        message = "Active definition set."
    }

    val startRefresh: () -> Unit = {
        if (!refreshing) {
            refreshing = true
            refreshError = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    val all = runCatching { definitions.definitions(includeHidden = true) }
                        .getOrDefault(emptyList())
                    DefinitionUpdates.refresh(
                        fetcher = fetcher,
                        store = updateStore,
                        stored = all,
                    )
                }
                refreshing = false
                when (result) {
                    is UpdateRefreshResult.Ok -> {
                        updateStatus = result.status
                        refreshError = null
                        message = result.status.label
                    }
                    is UpdateRefreshResult.Failed -> {
                        updateStatus = result.status
                        refreshError = result.message
                    }
                }
            }
        }
    }

    val hideDefinition: (EcuDefinition) -> Unit = { definition ->
        scope.launch {
            val hidden = withContext(Dispatchers.IO) {
                runCatching { definitions.hide(definition.id) }.getOrDefault(false)
            }
            if (hidden) {
                if (settings.activeDefinitionId == definition.id) onSettings(settings.copy(activeDefinitionId = null))
                detailId = null
                refreshTick++
                onDefinitionsChanged()
                message = "Hidden ${definition.signature}."
            } else {
                message = "The definition could not be hidden."
            }
        }
    }

    val deleteDefinition: (EcuDefinition) -> Unit = { definition ->
        scope.launch {
            val deleted = withContext(Dispatchers.IO) {
                runCatching { definitions.delete(definition.id) }.getOrDefault(false)
            }
            if (deleted) {
                if (settings.activeDefinitionId == definition.id) onSettings(settings.copy(activeDefinitionId = null))
                detailId = null
                refreshTick++
                onDefinitionsChanged()
                message = "Deleted ${definition.signature}."
            } else {
                message = "The definition could not be deleted."
            }
        }
    }

    val startDetailUpdate: (DefinitionUpdate) -> Unit = { update ->
        val token = AtomicBoolean(false)
        detailCancel = token
        detailUpdateState = CatalogueDownloadState.Downloading(0, null)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                DefinitionDownloads.install(
                    sourceUrl = update.url,
                    family = update.family,
                    licence = update.licence,
                    revision = update.revision,
                    expectedSignature = update.signature,
                    sha256 = update.sha256,
                    fetcher = fetcher,
                    store = definitions,
                    onState = { next ->
                        scope.launch {
                            val current = detailUpdateState
                            if (current == null ||
                                current is CatalogueDownloadState.Downloading ||
                                current is CatalogueDownloadState.Verifying
                            ) {
                                detailUpdateState = next
                            }
                        }
                    },
                    isCancelled = { token.get() },
                )
            }
            detailUpdateState = result
            detailCancel = null
            when (result) {
                is CatalogueDownloadState.Installed -> {
                    refreshTick++
                    onDefinitionsChanged()
                    message = if (result.alreadyInstalled) {
                        "Already installed: ${result.signature}"
                    } else {
                        "Installed ${result.signature} (revision ${result.revision})."
                    }
                }
                is CatalogueDownloadState.Failed -> message = result.message
                CatalogueDownloadState.Cancelled -> message = "Update cancelled."
                else -> Unit
            }
        }
    }

    val startConnectedFetch: (String, UpstreamIni) -> Unit = { signature, source ->
        val token = AtomicBoolean(false)
        connectedCancel = token
        connectedDownload = CatalogueDownloadState.Downloading(0, null)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                DefinitionDownloads.install(
                    sourceUrl = source.url,
                    family = source.family,
                    licence = source.licence,
                    revision = 1,
                    expectedSignature = signature,
                    sha256 = null,
                    fetcher = fetcher,
                    store = definitions,
                    onState = { next ->
                        scope.launch {
                            val current = connectedDownload
                            if (current == null ||
                                current is CatalogueDownloadState.Downloading ||
                                current is CatalogueDownloadState.Verifying
                            ) {
                                connectedDownload = next
                            }
                        }
                    },
                    isCancelled = { token.get() },
                )
            }
            connectedDownload = result
            connectedCancel = null
            when (result) {
                is CatalogueDownloadState.Installed -> {
                    refreshTick++
                    onDefinitionsChanged()
                    message = if (result.alreadyInstalled) {
                        "Already installed: ${result.signature}"
                    } else {
                        "Added ${result.signature} (revision ${result.revision})."
                    }
                }
                is CatalogueDownloadState.Failed -> message = result.message
                CatalogueDownloadState.Cancelled -> message = "Download cancelled."
                else -> Unit
            }
        }
    }

    val useConnected: () -> Unit = {
        val sig = connectedSignature?.trim()?.takeIf { it.isNotEmpty() }
        if (sig == null) {
            message = "No connected ECU has reported a signature yet. Open a dashboard and connect first."
        } else {
            scope.launch {
                val all = withContext(Dispatchers.IO) {
                    runCatching { definitions.definitions(includeHidden = true) }.getOrDefault(emptyList())
                }
                allDefs = all
                val decision = DefinitionAcquisition.decide(sig, all, settings.activeDefinitionId)
                message = when {
                    decision.matchesActive -> "Connected ECU matches the active definition."
                    decision.switchTarget != null ->
                        "A matching definition is installed; use Switch to matching definition."
                    decision.ambiguousCandidates.isNotEmpty() ->
                        "Several stored definitions share this signature; choose one."
                    decision.canAdd -> "No stored definition matches; add it from the connected ECU card."
                    else -> "Connected ECU signature recorded."
                }
            }
        }
    }

    LaunchedEffect(autoAddSignature, defsLoaded) {
        val sig = autoAddSignature?.trim()?.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
        if (!defsLoaded || handledAuto == sig) return@LaunchedEffect
        handledAuto = sig
        val decision = DefinitionAcquisition.decide(sig, allDefs, settings.activeDefinitionId)
        when (val acquisition = decision.acquisition) {
            is ConnectedAcquisition.Upstream ->
                if (!decision.matchesActive) startConnectedFetch(sig, acquisition.source)
            is ConnectedAcquisition.FirmwarePage -> {
                openUrl(acquisition.url)
                message = "Download the ${acquisition.family.label} firmware package, then import " +
                    "its .ini with Add this definition."
            }
            is ConnectedAcquisition.ManualImport -> launchImport(sig)
            is ConnectedAcquisition.Stored -> {
                decision.switchTarget?.let { setActive(it.id) }
            }
        }
        onAutoAddHandled()
    }

    val performImport: (EcuFamily, Int) -> Unit = { family, revision ->
        val pending = pendingIni
        if (pending != null && !importBusy) {
            importBusy = true
            importError = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    DefinitionImport.import(
                        store = definitions,
                        text = pending.text,
                        fileName = pending.fileName,
                        familyOverride = family,
                        revision = revision,
                        expectedSignature = pending.expectedSignature,
                    )
                }
                importBusy = false
                when (result) {
                    is EcuDefinitionsStore.InstallResult.Ok -> {
                        pendingIni = null
                        refreshTick++
                        onDefinitionsChanged()
                        message = "Imported ${result.definition.signature} " +
                            "(revision ${result.definition.revision})."
                    }
                    is EcuDefinitionsStore.InstallResult.Refused -> importError = result.message
                }
            }
        }
    }

    BackHandler(enabled = pendingIni == null && detailId == null) {
        if (showAdd) showAdd = false else onBack()
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Scaffold(
            topBar = {
                if (showAdd) {
                    DefinitionsTopBar(title = "Add definitions", onBack = { showAdd = false })
                } else {
                    DefinitionsTopBar(
                        title = "Definitions",
                        onBack = onBack,
                        onAdd = { showAdd = true },
                    )
                }
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding),
            ) {
                if (showAdd) {
                    AddDefinitionsScreen(
                        store = store,
                        fetcher = fetcher,
                        onDefinitionsChanged = {
                            refreshTick++
                            onDefinitionsChanged()
                        },
                        onImportIni = { launchImport(null) },
                        onOpenUrl = openUrl,
                        onMessage = { message = it },
                    )
                } else {
                    val visible = remember(allDefs) { allDefs.filterNot { it.hidden } }
                    val groups = remember(visible) { EcuDefinitionsStore.group(visible) }
                    val decision = remember(connectedSignature, allDefs, settings.activeDefinitionId) {
                        connectedSignature?.trim()?.takeIf { it.isNotEmpty() }?.let { sig ->
                            DefinitionAcquisition.decide(sig, allDefs, settings.activeDefinitionId)
                        }
                    }
                    DefinitionsListScreen(
                        groups = groups,
                        activeDefinitionId = settings.activeDefinitionId,
                        updateStatus = updateStatus,
                        refreshing = refreshing,
                        refreshError = refreshError,
                        connectedSignature = connectedSignature,
                        connectedDecision = if (defsLoaded) decision else null,
                        connectedDownload = connectedDownload,
                        actions = DefinitionsActions(
                            onBack = onBack,
                            onAdd = { showAdd = true },
                            onShowDetail = { detailId = it.id },
                            onSetActive = { setActive(it.id) },
                            onRefresh = startRefresh,
                            onUseConnected = useConnected,
                            onSwitchConnected = { setActive(it.id) },
                            onAddConnected = { source ->
                                val sig = connectedSignature?.trim().orEmpty()
                                if (sig.isNotEmpty()) startConnectedFetch(sig, source)
                            },
                            onOpenUrl = openUrl,
                            onImportIni = launchImport,
                            onCancelConnected = { connectedCancel?.set(true) },
                        ),
                    )
                }
            }
        }
    }

    val detail = detailId?.let { id -> allDefs.firstOrNull { it.id == id } }
    if (pendingIni == null && detail != null) {
        DefinitionDetailSheet(
            definition = detail,
            active = detail.id == settings.activeDefinitionId,
            update = DefinitionUpdates.rowUpdate(detail, updateStatus),
            updateState = detailUpdateState,
            linkedDashboards = linkedDashboards,
            onDismiss = { detailId = null },
            onSetActive = {
                setActive(detail.id)
                detailId = null
            },
            onHide = { hideDefinition(detail) },
            onDelete = { deleteDefinition(detail) },
            onUpdate = startDetailUpdate,
            onCancelUpdate = { detailCancel?.set(true) },
            onRename = { name ->
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        definitions.renameDerived(detail.id, name)
                    }
                    when (result) {
                        is EcuDefinitionsStore.InstallResult.Ok -> {
                            refreshTick++
                            onDefinitionsChanged()
                            message = "Renamed definition to \"${result.definition.name}\"."
                        }
                        is EcuDefinitionsStore.InstallResult.Refused -> {
                            message = result.message
                        }
                    }
                }
            },
        )
    }
    pendingIni?.let { pending ->
        ImportConfirmSheet(
            pending = pending,
            busy = importBusy,
            error = importError,
            onDismiss = {
                if (!importBusy) {
                    pendingIni = null
                    importError = null
                }
            },
            onImport = performImport,
        )
    }
}
