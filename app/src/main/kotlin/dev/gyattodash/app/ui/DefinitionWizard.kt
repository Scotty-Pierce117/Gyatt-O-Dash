package dev.gyattodash.app

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.transport.SignatureReadResult
import dev.gyattodash.app.transport.TransportSignatureReader
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.CatalogueDownloadState
import dev.gyattodash.decoder.DefinitionFetcher
import dev.gyattodash.decoder.DefinitionImport
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.EcuDefinitionsStore
import dev.gyattodash.decoder.EcuFamily
import dev.gyattodash.decoder.FirmwarePackage
import dev.gyattodash.decoder.ImportReview
import dev.gyattodash.decoder.ImportReviewResult
import dev.gyattodash.decoder.IniDefinitionParser
import dev.gyattodash.decoder.MegaSquirtPackages
import dev.gyattodash.decoder.PackageIniCandidate
import dev.gyattodash.decoder.PackageReadResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class WizardReviewKey(
    val pickedUri: String?,
    val pickedKind: WizardPickKind?,
    val selectedEntryPath: String?,
    val connectedSignature: String?,
)

private data class WizardReview(
    val key: WizardReviewKey,
    val fileName: String,
    val text: String? = null,
    val result: ImportReviewResult? = null,
    val loadError: String? = null,
)

/**
 * The full-screen definition wizard (#110, #111): MegaSquirt keeps its four
 * steps (Controller & firmware, Firmware package, Definition, Review & finish);
 * open families use two steps (ECU & source, Review & activate), fetching or
 * using Speeduino's bundled copy at Next and writing only on Finish.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DefinitionWizard(
    state: DefinitionWizardState,
    onState: (DefinitionWizardState) -> Unit,
    liveConnectedSignature: String?,
    settings: Settings,
    definitionStore: EcuDefinitionsStore,
    fetcher: DefinitionFetcher,
    onFinished: (definition: EcuDefinition, imported: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val openHost = remember(scope, fetcher, definitionStore) {
        OpenDefinitionFlowHost(scope, fetcher, definitionStore)
    }

    var candidateSheetOpen by rememberSaveable { mutableStateOf(false) }
    var mismatchDialog by rememberSaveable { mutableStateOf(false) }
    var connectedBusy by remember { mutableStateOf(false) }
    var connectedError by remember { mutableStateOf<String?>(null) }
    var pickBusy by remember { mutableStateOf(false) }
    var pickError by remember { mutableStateOf<String?>(null) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var importBusy by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    var reviewState by remember { mutableStateOf<WizardReview?>(null) }
    var reloadTick by remember { mutableStateOf(0) }

    val applyState: (DefinitionWizardState) -> Unit = { next ->
        val openInputsChanged = next.source != state.source ||
            next.openFamily != state.openFamily ||
            next.speeduinoSource != state.speeduinoSource ||
            next.connectedSignature != state.connectedSignature ||
            next.storageShortcut != state.storageShortcut
        if (openInputsChanged) openHost.invalidate()
        onState(next)
    }

    val reviewKey = WizardReviewKey(
        pickedUri = state.pickedUri,
        pickedKind = state.pickedKind,
        selectedEntryPath = state.selectedEntryPath,
        connectedSignature = state.connectedSignature,
    )
    val activeReview = reviewState?.takeIf { it.key == reviewKey }
    val isOpenReview = state.step == DefinitionWizardStep.REVIEW &&
        state.openFamily != null &&
        DefinitionWizardLogic.isOpenReviewMode(state)
    val activeOpenReview = openHost.review?.takeIf {
        it.source == state.source && DefinitionWizardLogic.isOpenReviewMode(state)
    }
    val activeOpenBytes = if (activeOpenReview != null) openHost.bytes else null

    LaunchedEffect(
        state.pickedUri,
        state.pickedKind,
        state.selectedEntryPath,
        state.connectedSignature,
        reloadTick,
    ) {
        val uriString = state.pickedUri
        val kind = state.pickedKind
        if (uriString == null || kind == null) {
            reviewState = null
            return@LaunchedEffect
        }
        if (kind == WizardPickKind.ZIP && state.selectedEntryPath == null) {
            reviewState = null
            return@LaunchedEffect
        }
        val selectedPath = state.selectedEntryPath
        val expectedFileName = state.pickedFileName
        val selectedCandidateName = DefinitionWizardLogic.selectedCandidate(state)?.fileName
        val connected = state.connectedSignature
        val key = WizardReviewKey(uriString, kind, selectedPath, connected)
        reviewState = null
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val file = reloadPickedDefinition(context, Uri.parse(uriString))
                val loadedPair: Pair<String, String> = when (file) {
                    is PickedDefinitionFile.Ini -> {
                        (expectedFileName ?: file.fileName) to
                            IniDefinitionParser.decodeBytes(file.bytes)
                    }
                    is PickedDefinitionFile.Zip -> {
                        val path = selectedPath ?: error("Choose a .ini file from the firmware package.")
                        val candidate = state.candidates.firstOrNull { it.entryPath == path }
                            ?: file.candidates.firstOrNull { it.entryPath == path }
                            ?: error("The selected .ini is no longer in the firmware package.")
                        when (val read = FirmwarePackage.readIni(file.bytes, path)) {
                            is PackageReadResult.Failed -> error(read.message)
                            is PackageReadResult.Ok -> {
                                (selectedCandidateName ?: candidate.fileName) to read.text
                            }
                        }
                    }
                }
                val all = definitionStore.definitions(includeHidden = true)
                val result = DefinitionImport.review(loadedPair.second, all, connected)
                WizardReview(key, loadedPair.first, loadedPair.second, result, null)
            }
        }
        reviewState = loaded.getOrElse { failure ->
            WizardReview(
                key = key,
                fileName = expectedFileName ?: selectedCandidateName ?: "definition.ini",
                loadError = "Could not read the picked file: " +
                    "${failure.message ?: "the file is no longer available"}. " +
                    "Go back and choose it again.",
            )
        }
    }

    // A restored open-family Review keeps only its source descriptor; refetch
    // (or re-resolve the bundled Speeduino definition) when no bytes are in memory.
    LaunchedEffect(
        state.step,
        state.reviewMode,
        state.openFamily,
        state.source,
        state.connectedSignature,
    ) {
        val openStep = state.step == DefinitionWizardStep.REVIEW &&
            DefinitionWizardLogic.isOpenReviewMode(state)
        if (!openStep) return@LaunchedEffect
        val source = state.source
        val loaded = openHost.review
        val ready = source != null &&
            loaded?.source == source &&
            (source.isBundled || openHost.bytes != null)
        val needsRestoreFetch = DefinitionWizardLogic.restoreNeedsRefetch(
            state = state,
            hasBytes = openHost.bytes != null,
        )
        if (!ready || needsRestoreFetch) {
            openHost.loadOpenReview(state, advanceToReview = false) {}
        }
    }

    var pickShortcut by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val shortcut = pickShortcut
        pickShortcut = false
        if (uri == null) return@rememberLauncherForActivityResult
        takePersistableReadPermission(context, uri)
        val current = state
        scope.launch {
            pickBusy = true
            pickError = null
            val outcome = withContext(Dispatchers.IO) {
                runCatching { readPickedDefinitionFile(context, uri) }
            }
            pickBusy = false
            outcome.onSuccess { picked ->
                when (picked) {
                    is PickedDefinitionFile.Ini -> applyState(
                        DefinitionWizardLogic.applySingleIni(
                            state = current,
                            fileName = picked.fileName,
                            uri = uri.toString(),
                        ),
                    )
                    is PickedDefinitionFile.Zip -> applyState(
                        DefinitionWizardLogic.applyPickedZip(
                            state = current,
                            fileName = picked.fileName,
                            uri = uri.toString(),
                            candidates = picked.candidates,
                            storageShortcut = shortcut,
                        ),
                    )
                }
            }.onFailure { failure ->
                pickError = failure.message ?: "The file could not be read."
            }
        }
    }

    val launchPicker: (Boolean) -> Unit = { shortcut ->
        if (!pickBusy) {
            pickShortcut = shortcut
            pickError = null
            runCatching { picker.launch(arrayOf("*/*")) }.onFailure { failure ->
                pickShortcut = false
                pickError = "There is no file picker: ${failure.message}"
            }
        }
    }

    val readConnected: () -> Unit = {
        if (!connectedBusy) {
            connectedBusy = true
            connectedError = null
            scope.launch {
                val result = if (!liveConnectedSignature.isNullOrBlank()) {
                    SignatureReadResult.Ok(liveConnectedSignature.trim())
                } else {
                    val reader = TransportSignatureReader(
                        context = context,
                        bluetoothAddress = settings.bluetoothAddress,
                        bluetoothName = settings.bluetoothName,
                    )
                    withContext(Dispatchers.IO) { reader.read() }
                }
                connectedBusy = false
                when (result) {
                    is SignatureReadResult.Ok -> applyState(
                        DefinitionWizardLogic.applyConnectedSignature(state, result.signature),
                    )
                    is SignatureReadResult.Failed -> {
                        connectedError = "Could not read the connected ECU: ${result.message}"
                    }
                }
            }
        }
    }

    val closeWizard: () -> Unit = {
        openHost.cancel()
        onClose()
    }

    val goBack: () -> Unit = {
        if (!importBusy && !openHost.finishBusy) {
            if (openHost.busy) openHost.cancel()
            when (val result = DefinitionWizardLogic.back(state)) {
                is DefinitionWizardBack.Moved -> applyState(result.state)
                DefinitionWizardBack.Exit -> closeWizard()
            }
        }
    }

    val startOpenNext: () -> Unit = {
        openHost.loadOpenReview(state, advanceToReview = true) { next -> applyState(next) }
    }
    val retryOpenReview: () -> Unit = {
        openHost.loadOpenReview(state, advanceToReview = false) {}
    }
    val finishOpenNow: (DefinitionWizardFinish) -> Unit = { decision ->
        if (decision is DefinitionWizardFinish.ImportDownloaded ||
            decision is DefinitionWizardFinish.ActivateExisting
        ) {
            openHost.finishOpen(decision, activeOpenBytes) { definition, imported ->
                onFinished(definition, imported)
            }
        }
    }

    fun startImport(
        review: WizardReview,
        resultReview: ImportReview,
        family: EcuFamily,
        allowMismatch: Boolean,
    ) {
        val text = review.text ?: return
        if (importBusy) return
        importBusy = true
        importError = null
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                DefinitionImport.import(
                    store = definitionStore,
                    text = text,
                    fileName = review.fileName,
                    familyOverride = family,
                    revision = resultReview.suggestedRevision,
                    expectedSignature = state.connectedSignature,
                    allowSignatureMismatch = allowMismatch,
                )
            }
            importBusy = false
            when (outcome) {
                is EcuDefinitionsStore.InstallResult.Ok -> onFinished(outcome.definition, true)
                is EcuDefinitionsStore.InstallResult.Refused -> importError = outcome.message
            }
        }
    }

    val wizardBusy = importBusy || openHost.finishBusy

    BackHandler(enabled = true) {
        if (wizardBusy) return@BackHandler
        if (mismatchDialog) {
            mismatchDialog = false
            return@BackHandler
        }
        if (candidateSheetOpen) {
            candidateSheetOpen = false
            return@BackHandler
        }
        goBack()
    }

    DefinitionWizardSurface {
        WizardFrame(
            title = "Definition wizard",
            onBack = goBack,
            backEnabled = !wizardBusy,
            onClose = closeWizard,
            closeEnabled = !wizardBusy,
            bottom = {
                when (state.step) {
                    DefinitionWizardStep.CONTROLLER -> WizardBottomBar(
                        actionLabel = "Next",
                        busy = state.openFamily != null && openHost.busy,
                        busyLabel = if (state.source?.isBundled == true) "Reading…" else "Fetching…",
                        enabled = DefinitionWizardLogic.canGoNext(state) &&
                            !pickBusy &&
                            !openHost.busy,
                        onClick = {
                            if (state.openFamily != null) startOpenNext()
                            else applyState(DefinitionWizardLogic.next(state))
                        },
                    )
                    DefinitionWizardStep.PACKAGE -> WizardBottomBar(
                        actionLabel = "Select downloaded firmware package",
                        busy = pickBusy,
                        busyLabel = "Reading file…",
                        enabled = MegaSquirtPackages.release(state.releaseKey) != null,
                        onClick = { launchPicker(false) },
                    )
                    DefinitionWizardStep.DEFINITION -> WizardBottomBar(
                        actionLabel = "Review",
                        enabled = DefinitionWizardLogic.canGoNext(state),
                        onClick = { applyState(DefinitionWizardLogic.next(state)) },
                    )
                    DefinitionWizardStep.REVIEW -> if (isOpenReview) {
                        val finish = DefinitionWizardLogic.openFinishDecision(state, activeOpenReview)
                        val canAttempt = finish is DefinitionWizardFinish.ImportDownloaded ||
                            finish is DefinitionWizardFinish.ConfirmMismatch ||
                            finish is DefinitionWizardFinish.ActivateExisting
                        WizardBottomBar(
                            actionLabel = DefinitionWizardLogic.openPrimaryLabel(activeOpenReview),
                            busy = openHost.finishBusy,
                            busyLabel = if (activeOpenReview?.status == OpenReviewStatus.NEW) {
                                "Importing…"
                            } else {
                                "Activating…"
                            },
                            enabled = canAttempt && !openHost.busy,
                            onClick = {
                                when (
                                    val decision = DefinitionWizardLogic.openFinishDecision(
                                        state,
                                        activeOpenReview,
                                    )
                                ) {
                                    is DefinitionWizardFinish.ImportDownloaded,
                                    is DefinitionWizardFinish.ActivateExisting -> finishOpenNow(decision)
                                    DefinitionWizardFinish.ConfirmMismatch -> mismatchDialog = true
                                    DefinitionWizardFinish.Blocked,
                                    is DefinitionWizardFinish.Import -> Unit
                                }
                            },
                        )
                    } else {
                        val result = activeReview?.result
                        val finish = DefinitionWizardLogic.finishDecision(state, result)
                        val canAttempt = finish is DefinitionWizardFinish.Import ||
                            finish is DefinitionWizardFinish.ConfirmMismatch
                        WizardBottomBar(
                            actionLabel = "Import & activate",
                            busy = importBusy,
                            busyLabel = "Importing…",
                            enabled = canAttempt,
                            onClick = {
                                when (val decision = DefinitionWizardLogic.finishDecision(state, result)) {
                                    is DefinitionWizardFinish.Import -> {
                                        val currentReview = activeReview
                                        val ok = result as? ImportReviewResult.Ok
                                        if (currentReview != null && ok != null) {
                                            startImport(
                                                currentReview,
                                                ok.review,
                                                decision.family,
                                                decision.allowMismatch,
                                            )
                                        }
                                    }
                                    DefinitionWizardFinish.ConfirmMismatch -> mismatchDialog = true
                                    DefinitionWizardFinish.Blocked,
                                    is DefinitionWizardFinish.ImportDownloaded,
                                    is DefinitionWizardFinish.ActivateExisting -> Unit
                                }
                            },
                        )
                    }
                }
            },
        ) {
            when (state.step) {
                DefinitionWizardStep.CONTROLLER -> WizardControllerStep(
                    state = state,
                    onState = applyState,
                    connectedBusy = connectedBusy,
                    connectedError = connectedError,
                    onReadConnected = readConnected,
                    pickBusy = pickBusy,
                    pickError = pickError,
                    onPickFromStorage = { launchPicker(true) },
                    openBusy = openHost.busy,
                    openProgress = openHost.progress,
                    openError = openHost.error,
                    onCancelOpen = { openHost.cancel() },
                    onRetryOpen = startOpenNext,
                )
                DefinitionWizardStep.PACKAGE -> WizardPackageStep(
                    state = state,
                    pickBusy = pickBusy,
                    pickError = pickError,
                    pageError = pageError,
                    onPickFromStorage = { launchPicker(true) },
                    onOpenFirmwarePage = { url ->
                        pageError = null
                        val opened = runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                        if (opened.isFailure) {
                            pageError = "Could not open the firmware page: " +
                                "${opened.exceptionOrNull()?.message}"
                        }
                    },
                )
                DefinitionWizardStep.DEFINITION -> WizardDefinitionStep(
                    state = state,
                    onState = applyState,
                    onOpenCandidateSheet = { candidateSheetOpen = true },
                )
                DefinitionWizardStep.REVIEW -> if (isOpenReview) {
                    WizardOpenReviewStep(
                        state = state,
                        review = activeOpenReview,
                        error = openHost.error,
                        busy = openHost.busy,
                        progress = openHost.progress,
                        finishError = openHost.finishError,
                        onRetry = retryOpenReview,
                        onBack = goBack,
                    )
                } else {
                    WizardReviewStep(
                        state = state,
                        review = activeReview,
                        importError = importError,
                        onState = applyState,
                        onRetry = { reloadTick++ },
                    )
                }
            }
        }
    }

    if (candidateSheetOpen) {
        WizardCandidateSheet(
            candidates = state.candidates,
            selectedPath = state.selectedEntryPath,
            onDismiss = { candidateSheetOpen = false },
            onPick = { path ->
                candidateSheetOpen = false
                val selected = DefinitionWizardLogic.selectCandidate(state, path)
                applyState(DefinitionWizardLogic.next(selected))
            },
        )
    }

    if (mismatchDialog) {
        val open = activeOpenReview
        val fullReview = (activeReview?.result as? ImportReviewResult.Ok)?.review
        val signature = if (isOpenReview) open?.signature else fullReview?.signature
        if (signature != null) {
            val mismatchBusy = if (isOpenReview) openHost.finishBusy else importBusy
            val activateOpen = isOpenReview && open?.status != OpenReviewStatus.NEW
            val body = if (isOpenReview) {
                "This definition reports $signature; the connected ECU reports " +
                    "${state.connectedSignature}. " +
                    if (activateOpen) "Activate it anyway?" else "Import anyway?"
            } else {
                "This .ini reports $signature; the connected ECU reports " +
                    "${state.connectedSignature}. Import anyway?"
            }
            WizardMismatchConfirmDialog(
                title = if (activateOpen) "Activate mismatched definition?" else "Import mismatched definition?",
                body = body,
                confirmLabel = if (activateOpen) "Activate anyway" else "Import anyway",
                busy = mismatchBusy,
                onDismiss = { if (!mismatchBusy) mismatchDialog = false },
                onConfirm = {
                    val confirmedState = DefinitionWizardLogic.confirmMismatch(state)
                    applyState(confirmedState)
                    mismatchDialog = false
                    if (isOpenReview) {
                        val decision = DefinitionWizardLogic.openFinishDecision(confirmedState, open)
                        finishOpenNow(decision)
                    } else {
                        val decision = DefinitionWizardLogic.finishDecision(
                            confirmedState,
                            activeReview?.result,
                        )
                        if (decision is DefinitionWizardFinish.Import) {
                            val currentReview = activeReview
                            val fullOk = currentReview?.result as? ImportReviewResult.Ok
                            if (currentReview != null && fullOk != null) {
                                startImport(
                                    currentReview,
                                    fullOk.review,
                                    decision.family,
                                    decision.allowMismatch,
                                )
                            }
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun WizardMismatchConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            DialogTextColumn {
                Text(body)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = onConfirm,
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(
                enabled = !busy,
                onClick = onDismiss,
            ) { Text("Cancel") }
        },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

@Composable
private fun DefinitionWizardSurface(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding(),
        ) {
            content()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WizardFrame(
    title: String,
    onBack: () -> Unit,
    backEnabled: Boolean,
    onClose: () -> Unit,
    closeEnabled: Boolean,
    bottom: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = backEnabled) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onClose, enabled = closeEnabled) {
                        Icon(Icons.Filled.Close, contentDescription = "Close")
                    }
                },
                windowInsets = WindowInsets(0, 0, 0, 0),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                    navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                ),
            )
        },
        bottomBar = bottom,
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding),
        ) {
            content()
        }
    }
}

@Composable
private fun WizardBottomBar(
    actionLabel: String,
    busy: Boolean = false,
    busyLabel: String = actionLabel,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            Button(onClick = onClick, enabled = enabled && !busy) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(busyLabel)
                } else {
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
internal fun WizardProgressHeader(state: DefinitionWizardState, detail: String? = null) {
    val config = LocalConfiguration.current
    val compact = wizardCompactHeaderFor(
        config.screenWidthDp.toFloat(),
        config.screenHeightDp.toFloat(),
        rememberImeVisible(),
    )
    if (compact) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    DefinitionWizardLogic.stepTitle(state),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    DefinitionWizardLogic.progressLabel(state),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { DefinitionWizardLogic.progressFraction(state) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        return
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                DefinitionWizardLogic.progressLabel(state),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            DefinitionWizardLogic.stepTitle(state),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { DefinitionWizardLogic.progressFraction(state) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun WizardSectionTitle(
    title: String,
    hintTitle: String,
    hintDetail: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        InfoHint(title = hintTitle, detail = hintDetail)
    }
}

@Composable
internal fun WizardRadioRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    supporting: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (supporting != null) {
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun WizardScrollBody(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
private fun WizardControllerStep(
    state: DefinitionWizardState,
    onState: (DefinitionWizardState) -> Unit,
    connectedBusy: Boolean,
    connectedError: String?,
    onReadConnected: () -> Unit,
    pickBusy: Boolean,
    pickError: String?,
    onPickFromStorage: () -> Unit,
    openBusy: Boolean,
    openProgress: CatalogueDownloadState?,
    openError: String?,
    onCancelOpen: () -> Unit,
    onRetryOpen: () -> Unit,
) {
    WizardScrollBody {
        WizardProgressHeader(state)
        WizardSectionTitle(
            title = "ECU & source",
            hintTitle = "ECU family and source",
            hintDetail = "Open families (rusEFI, FOME, Speeduino) fetch their upstream " +
                "definition or use Speeduino's bundled copy, then review and activate in two " +
                "steps. MegaSquirt models keep the four-step firmware-package guidance. A " +
                "connected ECU can prefill the family/source or release; choices stay " +
                "overridable.",
        )
        WizardOpenFamiliesGroup(state, onState)
        WizardModelGroups(state, onState)
        WizardConnectedCard(
            state = state,
            busy = connectedBusy,
            error = connectedError,
            onReadConnected = onReadConnected,
        )
        if (state.openFamily != null) {
            WizardOpenFamilySource(state, onState)
            WizardOpenFetchStatus(
                busy = openBusy,
                progress = openProgress,
                error = openError,
                bundled = state.source?.isBundled == true,
                onCancel = onCancelOpen,
                onRetry = onRetryOpen,
            )
        } else {
            WizardReleaseList(state, onState)
        }
        OutlinedButton(
            onClick = onPickFromStorage,
            enabled = !pickBusy,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
        ) {
            if (pickBusy) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("Reading file…")
            } else {
                Icon(
                    painterResource(R.drawable.ic_attach_file),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("Select file from storage")
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "A single .ini skips to Review; a .zip lists its .ini files.",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            InfoHint(
                title = "Select file from storage",
                detail = "Skips the guided firmware-package steps. Files picked from " +
                    "storage keep the existing import rules: the family is auto-detected " +
                    "with an override on Review and any supported family is accepted.",
            )
        }
        if (pickError != null) ErrorSurface(pickError)
    }
}

@Composable
private fun WizardModelGroups(
    state: DefinitionWizardState,
    onState: (DefinitionWizardState) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (family in listOf(EcuFamily.MS3, EcuFamily.MS2)) {
            val models = MegaSquirtPackages.modelsFor(family)
            if (models.isEmpty()) continue
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text(
                        family.label,
                        modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 2.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    for (model in models) {
                        WizardRadioRow(
                            label = model.label,
                            selected = state.model == model,
                            onClick = {
                                onState(DefinitionWizardLogic.selectModel(state, model))
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WizardConnectedCard(
    state: DefinitionWizardState,
    busy: Boolean,
    error: String?,
    onReadConnected: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Connected ECU (optional)",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                InfoHint(
                    title = "Connected ECU prefill",
                    detail = "Reads the live link's signature when available, otherwise " +
                        "opens the transport briefly. Recognized open-family signatures select " +
                        "the family and its upstream or curated source; MegaSquirt signatures " +
                        "prefill the matching release. Choices stay overridable.",
                )
            }
            val signature = state.connectedSignature
            if (signature == null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Read the ECU to prefill the family/source or release where recognized.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Spacer(Modifier.height(4.dp))
                Text(
                    signature,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
                val status = DefinitionWizardLogic.connectedStatus(state).orEmpty()
                if (status.isNotBlank()) {
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onReadConnected, enabled = !busy) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("Reading ECU…")
                } else {
                    Icon(
                        painterResource(R.drawable.ic_usb),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Read connected ECU")
                }
            }
            if (error != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun WizardReleaseList(
    state: DefinitionWizardState,
    onState: (DefinitionWizardState) -> Unit,
) {
    val model = state.model
    if (model == null) {
        Text(
            "Choose a controller to see compatible releases.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    val releases = MegaSquirtPackages.releasesFor(model)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Firmware release",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            InfoHint(
                title = "Firmware release",
                detail = "Only stable releases whose curated metadata supports the " +
                    "selected controller are listed. Development, alpha and pre-release " +
                    "builds are excluded.",
            )
        }
        if (releases.isEmpty()) {
            Text(
                "No compatible releases are listed for this controller.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    for (release in releases) {
                        WizardRadioRow(
                            label = release.label,
                            selected = state.releaseKey == release.key,
                            onClick = {
                                onState(DefinitionWizardLogic.selectRelease(state, release.key))
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WizardPackageStep(
    state: DefinitionWizardState,
    pickBusy: Boolean,
    pickError: String?,
    pageError: String?,
    onPickFromStorage: () -> Unit,
    onOpenFirmwarePage: (String) -> Unit,
) {
    val release = MegaSquirtPackages.release(state.releaseKey)
    WizardScrollBody {
        WizardProgressHeader(state, detail = release?.label)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Firmware package",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    InfoHint(
                        title = "Firmware package",
                        detail = "Open the official release page in your browser, download " +
                            "the release archive, then pick your copy here. The app never " +
                            "downloads, hosts or redistributes MegaSquirt definitions.",
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    release?.label ?: "Selected release",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                val hint = DefinitionWizardLogic.packageHint(release)
                Text(
                    hint.ifBlank { "Select a firmware release." },
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { release?.pageUrl?.let(onOpenFirmwarePage) },
                    enabled = release != null,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_open_in_new),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Open firmware page")
                }
            }
        }
        if (pageError != null) ErrorSurface(pageError)
        Text(
            "Select the downloaded .zip, or a single .ini. Read on device; never uploaded.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onPickFromStorage, enabled = !pickBusy) {
                Text("Select file from storage")
            }
            InfoHint(
                title = "Select file from storage",
                detail = "Skips the guided firmware package steps for a file you already " +
                    "have: a single .ini goes to Review, a .zip lists its .ini files.",
            )
        }
        if (pickBusy) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("Reading file…", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (pickError != null) ErrorSurface(pickError)
    }
}

@Composable
private fun WizardDefinitionStep(
    state: DefinitionWizardState,
    onState: (DefinitionWizardState) -> Unit,
    onOpenCandidateSheet: () -> Unit,
) {
    val selected = DefinitionWizardLogic.selectedCandidate(state)
    val expected = DefinitionWizardLogic.expectedIniNames(state)
    WizardScrollBody {
        WizardProgressHeader(state, detail = state.pickedFileName)
        val contextLine = buildString {
            append(state.pickedFileName ?: "Firmware package")
            MegaSquirtPackages.release(state.releaseKey)?.let { append(" · ${it.label}") }
        }
        Text(
            contextLine,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (selected != null) {
            PackageCandidateRow(candidate = selected, selected = true, onClick = onOpenCandidateSheet)
            OutlinedButton(
                onClick = onOpenCandidateSheet,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
            ) {
                Text("Choose another .ini")
            }
        } else {
            val expectedCandidates = state.candidates.filter { candidate ->
                expected.any { it.equals(candidate.fileName, ignoreCase = true) }
            }
            val expectedMatches = expectedCandidates.count { it.error == null }
            val notice = when {
                expected.isNotEmpty() && expectedMatches > 1 ->
                    "Several .ini files match ${expected.joinToString(" or ")}. " +
                        "Choose the .ini to import."
                expected.isNotEmpty() && expectedCandidates.any { it.error != null } ->
                    "Expected ${expected.joinToString(" or ")} could not be read. " +
                        "Choose the .ini to import."
                expected.isNotEmpty() ->
                    "Expected ${expected.joinToString(" or ")} was not found in this " +
                        "firmware package. Choose the .ini to import."
                state.storageShortcut && state.connectedSignature != null ->
                    "No single .ini matches the connected ECU signature. Choose the .ini to import."
                else -> "The .ini could not be chosen automatically. Choose the .ini to import."
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            ) {
                Text(
                    notice,
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            val candidates = state.candidates
            if (candidates.isEmpty()) {
                ErrorSurface("The firmware package has no .ini files to choose from.")
            } else {
                for (candidate in candidates) {
                    PackageCandidateRow(
                        candidate = candidate,
                        selected = state.selectedEntryPath == candidate.entryPath,
                        onClick = {
                            onState(
                                DefinitionWizardLogic.selectCandidate(state, candidate.entryPath),
                            )
                        },
                    )
                }
            }
        }
        if (state.storageShortcut) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Storage file selected; existing import rules apply.",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                InfoHint(
                    title = "Storage import",
                    detail = "Every .ini in the firmware package is listed. Entries missing a " +
                        "signature or unparseable stay selectable and show their refusal " +
                        "reason on Review; a connected-ECU mismatch needs explicit confirmation.",
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WizardCandidateSheet(
    candidates: List<PackageIniCandidate>,
    selectedPath: String?,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    AppBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Choose .ini file", style = MaterialTheme.typography.titleLarge)
            Text(
                "${candidates.size} .ini files in the firmware package",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for (candidate in candidates) {
                PackageCandidateRow(
                    candidate = candidate,
                    selected = candidate.entryPath == selectedPath,
                    onClick = { onPick(candidate.entryPath) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WizardReviewStep(
    state: DefinitionWizardState,
    review: WizardReview?,
    importError: String?,
    onState: (DefinitionWizardState) -> Unit,
    onRetry: () -> Unit,
) {
    WizardScrollBody {
        WizardProgressHeader(state, detail = review?.fileName)
        if (review == null) {
            if (state.pickedUri == null) {
                ErrorSurface("No file is selected. Go back and choose a .ini or .zip.")
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Reading definition…", style = MaterialTheme.typography.bodyMedium)
                }
            }
            return@WizardScrollBody
        }
        if (review.loadError != null) {
            ErrorSurface(review.loadError)
            OutlinedButton(onClick = onRetry, shape = RoundedCornerShape(20.dp)) {
                Text("Try again")
            }
            return@WizardScrollBody
        }
        when (val result = review.result) {
            is ImportReviewResult.Refused -> {
                Text(
                    review.fileName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ErrorSurface(result.message)
            }
            is ImportReviewResult.Ok -> {
                WizardReviewFacts(
                    state = state,
                    fileName = review.fileName,
                    review = result.review,
                    importError = importError,
                    onState = onState,
                )
            }
            null -> ErrorSurface("The definition could not be reviewed.")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WizardReviewFacts(
    state: DefinitionWizardState,
    fileName: String,
    review: ImportReview,
    importError: String?,
    onState: (DefinitionWizardState) -> Unit,
) {
    Text(
        fileName,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        review.signature,
        style = MaterialTheme.typography.titleMedium,
        fontFamily = FontFamily.Monospace,
    )
    Spacer(Modifier.height(2.dp))
    InfoLine("Channels", "${review.channelCount} channels")
    InfoLine("Block size", "${review.blockSize} bytes")
    InfoLine(
        "Detected family",
        review.detectedFamily?.label ?: "Not detected — choose one",
    )
    val selectedFamily = state.familyOverride ?: review.detectedFamily
    Text(
        if (review.needsFamilyOverride) "Choose family (override)" else "Family (override)",
        style = MaterialTheme.typography.titleSmall,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (family in IMPORT_FAMILIES) {
            FilterChip(
                selected = selectedFamily == family,
                onClick = { onState(DefinitionWizardLogic.selectFamily(state, family)) },
                label = { Text(family.label) },
            )
        }
    }
    if (review.duplicateSignature) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Installed at revision(s) " +
                        "${review.existingRevisions.joinToString(", ")}; importing " +
                        "adds revision ${review.suggestedRevision} alongside.",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                )
                InfoHint(
                    title = "Duplicate signature",
                    detail = "The existing definition and dashboards linked to it are " +
                        "left untouched.",
                )
            }
        }
    } else {
        InfoLine("Revision", "${review.suggestedRevision}")
    }
    val connected = state.connectedSignature
    if (connected != null) {
        Text(
            "Connected ECU signature",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            connected,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
    }
    WizardMismatchWarning(
        state = state,
        signature = review.signature,
        allowFamilyOverride = true,
        actionVerb = "Importing",
    )
    if (importError != null) ErrorSurface(importError)
    Spacer(Modifier.height(8.dp))
}
