package dev.gyattodash.app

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
import dev.gyattodash.app.transport.TransportSignatureReader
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
import dev.gyattodash.decoder.FirmwarePackage
import dev.gyattodash.decoder.IniDefinitionParser
import dev.gyattodash.decoder.PackageIniCandidate
import dev.gyattodash.decoder.PackageReadResult
import dev.gyattodash.decoder.UpdateRefreshResult
import dev.gyattodash.decoder.UpstreamIni
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One in-flight definition install (detail update or connected fetch). */
private class DefinitionInstallSlot {
    var state by mutableStateOf<CatalogueDownloadState?>(null)
    var cancel by mutableStateOf<AtomicBoolean?>(null)
}

private data class LoadedDefinitions(
    val definitions: List<EcuDefinition>,
    val error: Throwable?,
    val status: DefinitionUpdateStatus,
)

/** A scanned `.zip` waiting for the user to choose one of its `.ini` entries. */
private data class PendingPackage(
    val fileName: String,
    val bytes: ByteArray,
    val candidates: List<PackageIniCandidate>,
    val expectedSignature: String?,
)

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
    val detailInstall = remember { DefinitionInstallSlot() }
    val connectedInstall = remember { DefinitionInstallSlot() }
    var connectedReadBusy by remember { mutableStateOf(false) }
    var connectedReadError by remember { mutableStateOf<String?>(null) }
    var manualSignature by remember { mutableStateOf<String?>(null) }
    var pendingIni by remember { mutableStateOf<PendingIni?>(null) }
    var pendingPackage by remember { mutableStateOf<PendingPackage?>(null) }
    var packageBusy by remember { mutableStateOf(false) }
    var packageError by remember { mutableStateOf<String?>(null) }
    var importBusy by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    var importExpected by remember { mutableStateOf<String?>(null) }
    var handledAuto by remember { mutableStateOf<String?>(null) }
    var showWizard by rememberSaveable { mutableStateOf(false) }
    var wizardState by rememberSaveable(stateSaver = DefinitionWizardState.Saver) {
        mutableStateOf(DefinitionWizardState.EMPTY)
    }

    LaunchedEffect(refreshTick) {
        val loaded = withContext(Dispatchers.IO) {
            val allResult = runCatching { definitions.definitions(includeHidden = true) }
            val snapshot = updateStore.load()
            var list = allResult.getOrNull().orEmpty()
            var status = DefinitionUpdates.status(
                manifest = snapshot?.manifest,
                lastCheckedAt = snapshot?.lastCheckedAt,
                stored = list,
            )
            // Spec #98: a bundled definition hidden earlier is restored by an
            // available hosted update so its badge has a visible, actionable row.
            val restored = DefinitionUpdates.restoreHidden(status, definitions)
            if (restored.isNotEmpty()) {
                list = allResult.getOrNull().orEmpty().map { definition ->
                    if (definition.id in restored) definition.copy(hidden = false) else definition
                }
                status = DefinitionUpdates.status(
                    manifest = snapshot?.manifest,
                    lastCheckedAt = snapshot?.lastCheckedAt,
                    stored = list,
                )
            }
            LoadedDefinitions(list, allResult.exceptionOrNull(), status)
        }
        allDefs = loaded.definitions
        defsLoaded = true
        loaded.error?.let { failure ->
            message = failure.message ?: "The ECU definition index could not be read."
        }
        updateStatus = loaded.status
    }

    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(text)
        if (message == text) message = null
    }

    LaunchedEffect(detailId) {
        val id = detailId ?: return@LaunchedEffect
        detailInstall.state = null
        detailInstall.cancel = null
        linkedDashboards = withContext(Dispatchers.IO) {
            runCatching { store.linkedDashboards(id) }.getOrDefault(emptyList())
        }
    }

    val openWizard: (String?) -> Unit = { signature ->
        wizardState = DefinitionWizardLogic.initialFor(signature)
        showWizard = true
    }

    val closeWizard: () -> Unit = {
        showWizard = false
        wizardState = DefinitionWizardState.EMPTY
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val expected = importExpected
        importExpected = null
        if (uri != null) {
            takePersistableReadPermission(context, uri)
            scope.launch {
                val outcome = withContext(Dispatchers.IO) {
                    runCatching {
                        when (val picked = readPickedDefinitionFile(context, uri)) {
                            is PickedDefinitionFile.Ini -> {
                                val text = IniDefinitionParser.decodeBytes(picked.bytes)
                                val all = definitions.definitions(includeHidden = true)
                                PendingIni(
                                    picked.fileName,
                                    text,
                                    DefinitionImport.review(text, all, expected),
                                    expected,
                                )
                            }
                            is PickedDefinitionFile.Zip -> PendingPackage(
                                fileName = picked.fileName,
                                bytes = picked.bytes,
                                candidates = picked.candidates,
                                expectedSignature = expected,
                            )
                        }
                    }
                }
                outcome.onSuccess { picked ->
                    if (picked is PendingIni) {
                        pendingPackage = null
                        packageError = null
                        importError = null
                        pendingIni = picked
                    } else if (picked is PendingPackage) {
                        pendingIni = null
                        importError = null
                        packageError = null
                        pendingPackage = picked
                    }
                }.onFailure {
                    message = it.message ?: "The file could not be read."
                }
            }
        }
    }

    val launchImport: (String?) -> Unit = { expected ->
        importExpected = expected
        runCatching { filePicker.launch(arrayOf("*/*")) }
            .onFailure {
                importExpected = null
                message = "There is no file picker to import .ini or .zip: ${it.message}"
            }
    }

    val pickPackageCandidate: (PackageIniCandidate) -> Unit = { candidate ->
        val pkg = pendingPackage
        if (pkg != null && !packageBusy) {
            packageBusy = true
            packageError = null
            scope.launch {
                val outcome = withContext(Dispatchers.IO) {
                    runCatching {
                        when (val read = FirmwarePackage.readIni(pkg.bytes, candidate.entryPath)) {
                            is PackageReadResult.Failed -> error(read.message)
                            is PackageReadResult.Ok -> {
                                val all = definitions.definitions(includeHidden = true)
                                PendingIni(
                                    fileName = candidate.fileName,
                                    text = read.text,
                                    result = DefinitionImport.review(
                                        read.text,
                                        all,
                                        pkg.expectedSignature,
                                    ),
                                    expectedSignature = pkg.expectedSignature,
                                )
                            }
                        }
                    }
                }
                packageBusy = false
                outcome.onSuccess { pending ->
                    pendingPackage = null
                    packageError = null
                    importError = null
                    pendingIni = pending
                }.onFailure { failure ->
                    packageError = failure.message ?: "The .ini could not be read from the package."
                }
            }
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
                        // A refresh may make a hidden bundled definition
                        // updatable: restore it and reload the visible list.
                        val reloaded = withContext(Dispatchers.IO) {
                            val restored = DefinitionUpdates.restoreHidden(result.status, definitions)
                            if (restored.isEmpty()) {
                                null
                            } else {
                                val all = runCatching { definitions.definitions(includeHidden = true) }
                                    .getOrDefault(emptyList())
                                all to updateStore.load()?.manifest
                            }
                        }
                        if (reloaded != null) {
                            allDefs = reloaded.first
                            updateStatus = DefinitionUpdates.status(
                                manifest = reloaded.second,
                                lastCheckedAt = result.status.lastCheckedAt,
                                stored = reloaded.first,
                            )
                        } else {
                            updateStatus = result.status
                        }
                        refreshError = null
                        message = updateStatus.label
                    }
                    is UpdateRefreshResult.Failed -> {
                        updateStatus = result.status
                        refreshError = result.message
                    }
                }
            }
        }
    }

    fun mutateDefinition(
        definition: EcuDefinition,
        action: (String) -> Boolean,
        successMessage: String,
        failureMessage: String,
    ) {
        scope.launch {
            val changed = withContext(Dispatchers.IO) {
                runCatching { action(definition.id) }.getOrDefault(false)
            }
            if (changed) {
                if (settings.activeDefinitionId == definition.id) {
                    onSettings(settings.copy(activeDefinitionId = null))
                }
                detailId = null
                refreshTick++
                onDefinitionsChanged()
                message = successMessage
            } else {
                message = failureMessage
            }
        }
    }

    val hideDefinition: (EcuDefinition) -> Unit = { definition ->
        mutateDefinition(
            definition = definition,
            action = definitions::hide,
            successMessage = "Hidden ${definition.signature}.",
            failureMessage = "The definition could not be hidden.",
        )
    }

    val deleteDefinition: (EcuDefinition) -> Unit = { definition ->
        mutateDefinition(
            definition = definition,
            action = definitions::delete,
            successMessage = "Deleted ${definition.signature}.",
            failureMessage = "The definition could not be deleted.",
        )
    }

    fun startInstall(
        slot: DefinitionInstallSlot,
        sourceUrl: String,
        family: EcuFamily,
        licence: String,
        revision: Int,
        expectedSignature: String?,
        sha256: String?,
        installedMessage: (CatalogueDownloadState.Installed) -> String,
        cancelledMessage: String,
    ) {
        val token = AtomicBoolean(false)
        slot.cancel = token
        slot.state = CatalogueDownloadState.Downloading(0, null)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                DefinitionDownloads.install(
                    sourceUrl = sourceUrl,
                    family = family,
                    licence = licence,
                    revision = revision,
                    expectedSignature = expectedSignature,
                    sha256 = sha256,
                    fetcher = fetcher,
                    store = definitions,
                    onState = { next ->
                        scope.launch {
                            val current = slot.state
                            if (current == null ||
                                current is CatalogueDownloadState.Downloading ||
                                current is CatalogueDownloadState.Verifying
                            ) {
                                slot.state = next
                            }
                        }
                    },
                    isCancelled = { token.get() },
                )
            }
            slot.state = result
            slot.cancel = null
            when (result) {
                is CatalogueDownloadState.Installed -> {
                    refreshTick++
                    onDefinitionsChanged()
                    message = installedMessage(result)
                }
                is CatalogueDownloadState.Failed -> message = result.message
                CatalogueDownloadState.Cancelled -> message = cancelledMessage
                else -> Unit
            }
        }
    }

    val startDetailUpdate: (DefinitionUpdate) -> Unit = { update ->
        startInstall(
            slot = detailInstall,
            sourceUrl = update.url,
            family = update.family,
            licence = update.licence,
            revision = update.revision,
            expectedSignature = update.signature,
            sha256 = update.sha256,
            installedMessage = { result ->
                if (result.alreadyInstalled) {
                    "Already installed: ${result.signature}"
                } else {
                    "Installed ${result.signature} (revision ${result.revision})."
                }
            },
            cancelledMessage = "Update cancelled.",
        )
    }

    val startConnectedFetch: (String, UpstreamIni) -> Unit = { signature, source ->
        startInstall(
            slot = connectedInstall,
            sourceUrl = source.url,
            family = source.family,
            licence = source.licence,
            revision = 1,
            expectedSignature = signature,
            sha256 = null,
            installedMessage = { result ->
                if (result.alreadyInstalled) {
                    "Already installed: ${result.signature}"
                } else {
                    "Added ${result.signature} (revision ${result.revision})."
                }
            },
            cancelledMessage = "Download cancelled.",
        )
    }

    val useConnected: () -> Unit = {
        if (!connectedReadBusy) {
            connectedReadBusy = true
            connectedReadError = null
            scope.launch {
                val allResult = withContext(Dispatchers.IO) {
                    runCatching { definitions.definitions(includeHidden = true) }
                }
                val all = allResult.getOrNull()
                if (all == null) {
                    val text = allResult.exceptionOrNull()?.message
                        ?: "The ECU definitions could not be read."
                    connectedReadBusy = false
                    connectedReadError = text
                    message = text
                    return@launch
                }
                val reader = TransportSignatureReader(
                    context = context,
                    bluetoothAddress = settings.bluetoothAddress,
                    bluetoothName = settings.bluetoothName,
                )
                val outcome = withContext(Dispatchers.IO) {
                    ConnectedEcuAction.use(
                        linkedSignature = connectedSignature,
                        definitions = all,
                        activeDefinitionId = settings.activeDefinitionId,
                        read = { reader.read() },
                    )
                }
                connectedReadBusy = false
                allDefs = all
                when (outcome) {
                    is ConnectedUseOutcome.Resolved -> {
                        connectedReadError = null
                        manualSignature = outcome.signature
                        message = ConnectedEcuAction.message(outcome.decision)
                    }
                    is ConnectedUseOutcome.Failed -> {
                        connectedReadError = outcome.message
                        manualSignature = null
                        message = outcome.message
                    }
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
                openWizard(sig)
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

    BackHandler(
        enabled = pendingIni == null &&
            pendingPackage == null &&
            detailId == null &&
            !showWizard,
    ) {
        if (showAdd) showAdd = false else onBack()
    }

    Box(modifier = Modifier.fillMaxSize()) {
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
                            onImportFile = { launchImport(null) },
                            onOpenDefinitionWizard = { openWizard(null) },
                            onMessage = { message = it },
                        )
                    } else {
                        val visible = remember(allDefs) { allDefs.filterNot { it.hidden } }
                        val groups = remember(visible) { EcuDefinitionsStore.group(visible) }
                        val shownSignature = connectedSignature
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                            ?: manualSignature
                        val decision = remember(shownSignature, allDefs, settings.activeDefinitionId) {
                            shownSignature?.let { sig ->
                                DefinitionAcquisition.decide(sig, allDefs, settings.activeDefinitionId)
                            }
                        }
                        DefinitionsListScreen(
                            groups = groups,
                            activeDefinitionId = settings.activeDefinitionId,
                            updateStatus = updateStatus,
                            refreshing = refreshing,
                            refreshError = refreshError,
                            connectedSignature = shownSignature,
                            connectedDecision = if (defsLoaded) decision else null,
                            connectedDownload = connectedInstall.state,
                            connectedReadBusy = connectedReadBusy,
                            connectedReadError = connectedReadError,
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
                                onOpenDefinitionWizard = { sig -> openWizard(sig) },
                                onImportIni = launchImport,
                                onCancelConnected = { connectedInstall.cancel?.set(true) },
                            ),
                        )
                    }
                }
            }
        }
        if (showWizard) {
            DefinitionWizard(
                state = wizardState,
                onState = { wizardState = it },
                liveConnectedSignature = connectedSignature,
                settings = settings,
                definitionStore = definitions,
                onImported = { imported ->
                    onSettings(settings.copy(activeDefinitionId = imported.id))
                    showAdd = false
                    showWizard = false
                    wizardState = DefinitionWizardState.EMPTY
                    refreshTick++
                    onDefinitionsChanged()
                    message = "Imported ${imported.signature} (revision ${imported.revision}) " +
                        "and set it active."
                },
                onClose = closeWizard,
            )
        }
    }

    val detail = detailId?.let { id -> allDefs.firstOrNull { it.id == id } }
    if (pendingIni == null && detail != null) {
        DefinitionDetailSheet(
            definition = detail,
            active = detail.id == settings.activeDefinitionId,
            update = DefinitionUpdates.rowUpdate(detail, updateStatus),
            updateState = detailInstall.state,
            linkedDashboards = linkedDashboards,
            onDismiss = { detailId = null },
            onSetActive = {
                setActive(detail.id)
                detailId = null
            },
            onHide = { hideDefinition(detail) },
            onDelete = { deleteDefinition(detail) },
            onUpdate = startDetailUpdate,
            onCancelUpdate = { detailInstall.cancel?.set(true) },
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
    pendingPackage?.let { pkg ->
        if (pendingIni == null) {
            DirectPackageCandidatesSheet(
                packageFile = pkg.fileName,
                candidates = pkg.candidates,
                busy = packageBusy,
                error = packageError,
                onPick = pickPackageCandidate,
                onDismiss = {
                    if (!packageBusy) {
                        pendingPackage = null
                        packageError = null
                    }
                },
            )
        }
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
