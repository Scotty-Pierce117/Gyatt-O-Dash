package dev.gyattodash.app

import android.app.Activity
import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.HttpTransport
import dev.gyattodash.decoder.UrlConnectionTransport
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Replies longer than this stream as a compact status + tail instead of re-parsing markdown. */
private const val STREAM_LONG_TEXT_LIMIT = 6_000

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AuthoringChatScreen(
    skillPrompt: String,
    transport: HttpTransport,
    store: LibraryStore,
    conversations: AuthoringConversations,
    configStore: AuthoringConfigStore,
    runManager: AuthoringRunManager,
    hostKey: String,
    conversationId: String?,
    newChatToken: Int,
    initialTarget: ConversationTarget,
    settings: Settings,
    onSettings: (Settings) -> Unit,
    authoringConfig: dev.gyattodash.decoder.LlmProviderConfig?,
    onAuthoringConfig: (dev.gyattodash.decoder.LlmProviderConfig) -> Unit,
    authoringProfiles: AuthoringProfilesState?,
    authoringProfilesUnavailable: Boolean,
    authoringProfileActions: AuthoringProfileActions,
    onBack: () -> Unit,
    /** False while the AI screen is hidden behind another shell destination. */
    active: Boolean = true,
    /** Reports a staged-preview DashboardScreen that owns the whole window. */
    onFullScreen: (Boolean) -> Unit = {},
    onSaveSkill: () -> Unit = {},
    onShareSkill: () -> Unit = {},
    onPasteDashboard: () -> Unit = {},
    /** A staged dashboard was accepted: refresh the shell's library entries. */
    onLibraryChanged: () -> Unit = {},
    /** A staged dashboard was accepted: open the new entry on Dashboards home. */
    onOpenDashboard: (String) -> Unit = {},
    /** Opens Settings → Definitions from a no-active-definition prompt. */
    onOpenDefinitions: () -> Unit = {},
    /** True when launched by the gauge editor's Edit with AI (issue #146). */
    returnToEditor: Boolean = false,
    /** Return-to-editor confirm: hands the validated document back to the editor. */
    onUseInEditor: (gaugeJson: String, chosenName: String?) -> Unit = { _, _ -> },
) {
    var chatMenuOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycle = lifecycleOwner.lifecycle

    val currentRun by runManager.run.collectAsStateWithLifecycle()
    val attachedRun = currentRun?.takeIf {
        authoringRunMatchesScreen(it, hostKey, conversationId, newChatToken)
    }
    val busy = attachedRun?.status == AuthoringRunStatus.Running
    val streamingText = if (busy) attachedRun?.streamingText.orEmpty() else ""
    val streamingThinking = if (busy) attachedRun?.streamingThinking.orEmpty() else ""
    val streamingUserText: String? = if (busy) attachedRun?.userText else null
    val streamingUserPhotos: List<PreparedPhoto> =
        if (busy) attachedRun?.userPhotos.orEmpty() else emptyList()
    val completedRun = attachedRun?.takeIf { it.status == AuthoringRunStatus.Completed }
    val completion = completedRun?.completion

    // Lifecycle-aware presentation policy (issue #92): completion in the
    // background never launches an Activity/dialog. Only a foreground chat
    // that observed the run live auto-opens the preview/source picker.
    var resumed by remember {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var liveRunId by remember { mutableStateOf<String?>(null) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    resumed = false
                    liveRunId = null
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    var loading by remember { mutableStateOf(conversationId != null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var activeId by remember { mutableStateOf(conversationId) }
    var conversation by remember { mutableStateOf<Conversation?>(null) }
    var target by remember { mutableStateOf(initialTarget) }

    LaunchedEffect(conversationId) {
        val id = conversationId ?: return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            conversations.load(id) ?: return@withContext null
        }
        if (loaded == null) {
            loadError = "This conversation could not be found."
        } else {
            val current = conversation
            if (current == null || current.id != loaded.id || loaded.updatedAt >= current.updatedAt) {
                conversation = loaded
            }
            target = loaded.target
            activeId = loaded.id
        }
        loading = false
    }

    var input by remember { mutableStateOf("") }
    var composerFocused by remember { mutableStateOf(false) }
    var pendingPhotos by remember { mutableStateOf<List<PreparedPhoto>>(emptyList()) }
    var attachMenuOpen by remember { mutableStateOf(false) }
    var ephemeralNotice by remember { mutableStateOf<String?>(null) }
    var thinkingSeconds by remember { mutableStateOf(0) }

    // The preview window's pending gauge survives an Activity recreation so its
    // result is still handled if the preview returns to the recreated host.
    var pendingGaugeJson by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingGaugeName by rememberSaveable { mutableStateOf<String?>(null) }
    var definitionPrompt by remember { mutableStateOf<String?>(null) }
    var activeDefinition by remember { mutableStateOf<EcuDefinition?>(null) }
    LaunchedEffect(settings.activeDefinitionId) {
        activeDefinition = withContext(Dispatchers.IO) {
            runCatching { store.activeDefinition(settings.activeDefinitionId) }.getOrNull()
        }
    }

    var staged by remember { mutableStateOf<StagedDashboard?>(null) }
    var stagedRawJson by remember { mutableStateOf("") }
    var stagedName by remember { mutableStateOf("") }
    var stagedBusy by remember { mutableStateOf(false) }
    var stagedMessage by remember { mutableStateOf<String?>(null) }
    var stagedMessageIsError by remember { mutableStateOf(true) }
    var pendingStagedSave by remember { mutableStateOf<PendingPreviewExport?>(null) }

    val stagedSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val pending = pendingStagedSave
        pendingStagedSave = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (pending == null) {
            stagedMessage = "The export was interrupted before it could be written. " +
                "Save the preview again."
            stagedMessageIsError = true
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val saved = writePreviewExportToUri(context.contentResolver, uri, pending)
            saved.onSuccess {
                stagedMessage = previewSavedMessage(pending)
                stagedMessageIsError = false
            }.onFailure {
                stagedMessage = previewSaveFailedMessage("preview", it)
                stagedMessageIsError = true
            }
        }
    }

    var cameraTempFile by remember { mutableStateOf<File?>(null) }

    fun showLocalNotice(text: String) {
        ephemeralNotice = text
    }

    val designCards = rememberDesignCardController(
        context = context,
        scope = scope,
        store = store,
        conversations = conversations,
        activeDefinitionId = { settings.activeDefinitionId },
        onOpenDefinitions = onOpenDefinitions,
        conversationId = { activeId },
        onConversationUpdated = { updated ->
            conversation = updated
            target = updated.target
        },
        onNotice = { showLocalNotice(it) },
        onLibraryChanged = onLibraryChanged,
        onOpenDashboard = onOpenDashboard,
    )

    fun addPreparedPhoto(result: PhotoPrepResult) {
        when (result) {
            is PhotoPrepResult.Ok -> {
                if (AuthoringImagePolicy.remainingSlots(pendingPhotos.size) <= 0) {
                    showLocalNotice(AuthoringImagePolicy.capNotice())
                } else {
                    pendingPhotos = pendingPhotos + result.photo
                    ephemeralNotice = null
                }
            }
            is PhotoPrepResult.Failed -> showLocalNotice(result.message)
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(AuthoringImagePolicy.MAX_PHOTOS),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val remaining = AuthoringImagePolicy.remainingSlots(pendingPhotos.size)
            if (remaining <= 0) {
                showLocalNotice(AuthoringImagePolicy.capNotice())
                return@launch
            }
            if (uris.size > remaining) {
                showLocalNotice(AuthoringImagePolicy.capNotice())
            }
            val failures = mutableListOf<String>()
            var collected = pendingPhotos
            for (uri in uris.take(remaining)) {
                val result = withContext(Dispatchers.IO) {
                    runCatching { AuthoringImages.prepareUri(context, uri) }.getOrElse {
                        PhotoPrepResult.Failed("The photo could not be read.")
                    }
                }
                when (result) {
                    is PhotoPrepResult.Ok -> collected = collected + result.photo
                    is PhotoPrepResult.Failed -> failures += result.message
                }
            }
            pendingPhotos = collected
            if (failures.isNotEmpty()) showLocalNotice(failures.joinToString("\n"))
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { success ->
        val file = cameraTempFile
        cameraTempFile = null
        if (!success || file == null || !file.isFile) {
            runCatching { file?.delete() }
            showLocalNotice("Photo capture cancelled.")
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { AuthoringImages.prepareFile(file, "photo.jpg") }.getOrElse {
                    PhotoPrepResult.Failed("The photo could not be read.")
                }
            }
            runCatching { file.delete() }
            addPreparedPhoto(result)
        }
    }

    fun launchCamera() {
        if (AuthoringImagePolicy.remainingSlots(pendingPhotos.size) <= 0) {
            showLocalNotice(AuthoringImagePolicy.capNotice())
            return
        }
        runCatching {
            val dir = File(context.filesDir, "authoring_capture").apply { mkdirs() }
            val file = File.createTempFile("capture-", ".jpg", dir)
            cameraTempFile = file
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            takePictureLauncher.launch(uri)
        }.onFailure {
            cameraTempFile = null
            showLocalNotice("There is no camera app to take a photo: ${it.message}")
        }
    }

    fun appendNotice(text: String) {
        val id = activeId
        if (id == null) {
            showLocalNotice(text)
            return
        }
        scope.launch {
            val updated = withContext(Dispatchers.IO) {
                runCatching { conversations.appendMessage(id, ConversationRole.NOTICE, text) }.getOrNull()
            }
            if (updated != null) {
                conversation = updated
            } else {
                showLocalNotice(text)
            }
        }
    }

    /**
     * Persists a **refusal notice** (uniform text + structured refusal data) so
     * **Ask AI to fix** appears on the latest unresolved refusal and survives
     * reopening. Falls back to an ephemeral notice when no conversation exists.
     */
    fun appendRefusalNotice(refusal: ConversationRefusal) {
        val text = AuthoringRefusal.noticeText(refusal.error)
        val id = activeId
        if (id == null) {
            showLocalNotice(text)
            return
        }
        scope.launch {
            val updated = withContext(Dispatchers.IO) {
                runCatching {
                    conversations.appendMessage(
                        id,
                        ConversationRole.NOTICE,
                        text,
                        refusal = refusal,
                    )
                }.getOrNull()
            }
            if (updated != null) {
                conversation = updated
            } else {
                showLocalNotice(text)
            }
        }
    }

    val previewLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val pendingJson = pendingGaugeJson
        val pendingName = pendingGaugeName
        pendingGaugeJson = null
        pendingGaugeName = null
        if (pendingJson == null) return@rememberLauncherForActivityResult
        val pending = PendingGauge(pendingJson, pendingName.orEmpty())
        val returned = result.data?.getStringExtra(PreviewActivity.EXTRA_ACTION)
        val outcome = AuthoringReturn.outcomeFor(
            resultOk = result.resultCode == Activity.RESULT_OK,
            returnedAction = returned,
            returnToEditor = returnToEditor,
        )
        if (outcome == AuthoringPreviewOutcome.Cancelled) {
            appendNotice(AuthoringReturn.cancelledNotice(returnToEditor))
            return@rememberLauncherForActivityResult
        }
        val chosenRaw = result.data?.getStringExtra(PreviewActivity.EXTRA_CHOSEN_NAME)
        val chosen = AuthoringAccept.effectiveName(chosenRaw, pending.prefillName, "Gauge")
        val finalJson = AuthoringAccept.renameGaugeJson(pending.gaugeJson, chosen)
        val conversationAtAccept = activeId
        when (outcome) {
            AuthoringPreviewOutcome.UseInEditor -> {
                // Return-to-editor mode (issue #146): validate through the same
                // paste gate, record the revised current design without adding
                // a palette entry, and hand the document to the gauge editor.
                scope.launch {
                    val checked = withContext(Dispatchers.IO) {
                        GaugeLibrary.validateText(finalJson)
                    }
                    when (checked) {
                        is GaugeLibrary.TextCheck.Refused ->
                            appendRefusalNotice(ConversationRefusal(checked.message, ConversationTargetKind.GAUGE))
                        is GaugeLibrary.TextCheck.Ok -> {
                            val updated = withContext(Dispatchers.IO) {
                                val id = conversationAtAccept ?: return@withContext null
                                var conv = conversations.load(id) ?: return@withContext null
                                conv = conv.copy(
                                    target = AuthoringLineage.reviseInEditor(
                                        existing = conv.target,
                                        kind = ConversationTargetKind.GAUGE,
                                        designJson = finalJson,
                                        name = chosen,
                                    ),
                                )
                                conversations.save(conv)
                                conv = conversations.appendMessage(
                                    id,
                                    ConversationRole.NOTICE,
                                    AuthoringReturn.acceptedNotice(chosen, returnToEditor = true),
                                ) ?: conv
                                conv
                            }
                            if (updated != null) {
                                conversation = updated
                                target = updated.target
                            } else {
                                showLocalNotice(AuthoringReturn.acceptedNotice(chosen, returnToEditor = true))
                            }
                            onUseInEditor(finalJson, chosen)
                        }
                    }
                }
            }
            AuthoringPreviewOutcome.AddToLibrary -> {
                scope.launch {
                    val checked = withContext(Dispatchers.IO) {
                        GaugeLibrary.validateText(finalJson)
                    }
                    when (checked) {
                        is GaugeLibrary.TextCheck.Refused -> {
                            // Preview re-validation refusal: same persisted refusal
                            // notice and Ask AI to fix action as the initial reply.
                            appendRefusalNotice(
                                ConversationRefusal(checked.message, ConversationTargetKind.GAUGE),
                            )
                        }
                        is GaugeLibrary.TextCheck.Ok -> {
                            // Validation succeeded: import/storage failures are
                            // ordinary notices with no refusal action.
                            val outcome = withContext(Dispatchers.IO) {
                                runCatching {
                                    store.importPaletteGaugeText(finalJson)
                                }.getOrElse {
                                    GaugeLibrary.Outcome.Refused(
                                        it.message ?: "The gauge could not be added.",
                                    )
                                }
                            }
                            when (outcome) {
                                is GaugeLibrary.Outcome.Ok -> {
                                    val entry = outcome.entry
                                    val updated = withContext(Dispatchers.IO) {
                                        val id = conversationAtAccept ?: return@withContext null
                                        var conv = conversations.load(id) ?: return@withContext null
                                        conv = conv.copy(
                                            target = AuthoringLineage.bindAccepted(
                                                existing = conv.target,
                                                kind = ConversationTargetKind.GAUGE,
                                                entryId = entry.id,
                                                entryName = entry.name,
                                                designJson = entry.document.toString(),
                                            ),
                                        )
                                        conversations.save(conv)
                                        conv = conversations.appendMessage(
                                            id,
                                            ConversationRole.NOTICE,
                                            AuthoringReturn.acceptedNotice(entry.name, returnToEditor = false),
                                        ) ?: conv
                                        conv
                                    }
                                    if (updated != null) {
                                        conversation = updated
                                        target = updated.target
                                    } else {
                                        showLocalNotice(
                                            AuthoringReturn.acceptedNotice(entry.name, returnToEditor = false),
                                        )
                                    }
                                    onLibraryChanged()
                                }
                                is GaugeLibrary.Outcome.Refused -> {
                                    appendNotice(outcome.message)
                                }
                            }
                        }
                    }
                }
            }
            AuthoringPreviewOutcome.Cancelled -> Unit
        }
    }

    fun launchGaugePreview(pending: PendingGauge) {
        pendingGaugeJson = pending.gaugeJson
        pendingGaugeName = pending.prefillName
        val contract = AuthoringReturn.previewContract(returnToEditor)
        runCatching {
            previewLauncher.launch(
                PreviewActivity.intent(
                    context = context,
                    gaugeJson = pending.gaugeJson,
                    confirmLabel = contract.confirmLabel,
                    action = contract.action,
                    editableName = pending.prefillName,
                ),
            )
        }.onFailure { error ->
            pendingGaugeJson = null
            pendingGaugeName = null
            appendNotice("There is no preview window to open: ${error.message}")
        }
    }

    fun openDashboardCandidate(candidate: PendingDashboard) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                store.stagePasted(candidate.dashboardJson, settings.activeDefinitionId)
            }
            when (result) {
                is StageResult.Ok -> {
                    staged = result.staged
                    stagedRawJson = candidate.dashboardJson
                    stagedName = candidate.suggestedName
                        .ifBlank { result.staged.entry.name }
                    stagedMessage = null
                    stagedMessageIsError = true
                    pendingStagedSave = null
                }
                is StageResult.Refused -> when (
                    val surface = AuthoringRefusalFlow.classifyStageRefusal(result)
                ) {
                    is StageRefusalSurface.DefinitionPrompt -> definitionPrompt = surface.message
                    is StageRefusalSurface.Refusal -> appendRefusalNotice(surface.refusal)
                    is StageRefusalSurface.PlainNotice -> appendNotice(surface.message)
                }
            }
        }
    }

    fun discardStagedPreview() {
        val current = staged ?: return
        if (stagedBusy) return
        stagedBusy = true
        val conversationAtStaged = activeId
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { store.discardStaged(current) }
            }
            stagedBusy = false
            staged = null
            stagedRawJson = ""
            stagedName = ""
            stagedMessage = null
            stagedMessageIsError = true
            pendingStagedSave = null
            val updated = withContext(Dispatchers.IO) {
                val id = conversationAtStaged ?: return@withContext null
                runCatching {
                    conversations.appendMessage(
                        id,
                        ConversationRole.NOTICE,
                        "Preview discarded — nothing was added.",
                    )
                }.getOrNull()
            }
            if (updated != null) {
                conversation = updated
            } else {
                showLocalNotice("Preview discarded — nothing was added.")
            }
        }
    }

    fun saveStagedPreview() {
        val current = staged ?: return
        if (stagedBusy) return
        val override = stagedName.trim().ifEmpty { null }
        val effectiveName = stagedName.trim().ifEmpty { current.entry.name }
        stagedMessage = null
        stagedMessageIsError = true
        scope.launch {
            val exported = withContext(Dispatchers.IO) {
                store.exportStagedText(current.stagedId, override)
            }
            when (exported) {
                is StagedExportResult.Failed -> {
                    stagedMessage = exported.message
                    stagedMessageIsError = true
                }
                is StagedExportResult.Ok -> {
                    val export = exported.export
                    pendingStagedSave = PendingPreviewExport(
                        name = effectiveName,
                        text = export.text,
                        unresolved = export.unresolved,
                    )
                    runCatching {
                        stagedSaver.launch(
                            PreviewActionModel.suggestedFileName(
                                PreviewDocumentKind.DASHBOARD,
                                effectiveName,
                            ),
                        )
                    }.onFailure { error ->
                        pendingStagedSave = null
                        stagedMessage = "There is no file picker to save the preview: ${error.message}"
                        stagedMessageIsError = true
                    }
                }
            }
        }
    }

    fun shareStagedPreview() {
        val current = staged ?: return
        if (stagedBusy) return
        val override = stagedName.trim().ifEmpty { null }
        val effectiveName = stagedName.trim().ifEmpty { current.entry.name }
        stagedMessage = null
        stagedMessageIsError = true
        scope.launch {
            val shared = withContext(Dispatchers.IO) {
                runCatching { store.export(current.stagedId, override) }
            }
            shared.onSuccess { outcome ->
                runCatching {
                    shareExportedFile(
                        context,
                        outcome.file,
                        effectiveName,
                        shareChooserTitle(PreviewDocumentKind.DASHBOARD),
                    )
                }.onSuccess {
                    unresolvedMessage(effectiveName, outcome.unresolved)?.let { message ->
                        stagedMessage = message
                        stagedMessageIsError = false
                    }
                }.onFailure { error ->
                    Diag.event("export", "sharing \"$effectiveName\" failed: ${error.message}")
                    stagedMessage = previewShareFailedMessage("preview", error)
                    stagedMessageIsError = true
                }
            }.onFailure { error ->
                stagedMessage = error.message ?: "The preview could not be exported."
                stagedMessageIsError = true
            }
        }
    }

    fun acceptStagedPreview() {
        val current = staged ?: return
        if (stagedBusy) return
        stagedBusy = true
        stagedMessage = null
        stagedMessageIsError = true
        val override = stagedName.trim().ifEmpty { null }
        val conversationAtStaged = activeId
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                store.acceptStaged(current, override)
            }
            when (val decision = AcceptNavigation.afterAccept(result)) {
                is AcceptNavigationDecision.StayOnPreview -> {
                    stagedBusy = false
                    stagedMessage = decision.message
                    stagedMessageIsError = true
                }
                is AcceptNavigationDecision.OpenAccepted -> {
                    val entry = (result as AcceptResult.Ok).entry
                    val updated = withContext(Dispatchers.IO) {
                        val id = conversationAtStaged ?: return@withContext null
                        val bundleJson = (store.open(entry.id) as? OpenResult.Ready)?.bundleJson
                        var conv = conversations.load(id) ?: return@withContext null
                        conv = conv.copy(
                            target = AuthoringLineage.bindAccepted(
                                existing = conv.target,
                                kind = ConversationTargetKind.DASHBOARD,
                                entryId = entry.id,
                                entryName = entry.name,
                                designJson = bundleJson,
                            ),
                        )
                        conversations.save(conv)
                        conv = conversations.appendMessage(
                            id,
                            ConversationRole.NOTICE,
                            "Added \"${entry.name}\" to your dashboards.",
                        ) ?: conv
                        conv
                    }
                    stagedBusy = false
                    staged = null
                    stagedRawJson = ""
                    stagedName = ""
                    stagedMessage = null
                    stagedMessageIsError = true
                    pendingStagedSave = null
                    if (updated != null) {
                        conversation = updated
                        target = updated.target
                    } else {
                        showLocalNotice("Added \"${entry.name}\" to your dashboards.")
                    }
                    if (decision.refreshEntries) onLibraryChanged()
                    onOpenDashboard(decision.entryId)
                }
            }
        }
    }

    fun removeStoredPhoto(message: ConversationMessage, attachment: ConversationAttachment) {
        val id = activeId ?: return
        scope.launch {
            val updated = withContext(Dispatchers.IO) {
                val current = conversations.load(id) ?: return@withContext null
                runCatching { conversations.imageFile(id, attachment)?.delete() }
                val cleaned = current.copy(
                    messages = current.messages.map { item ->
                        if (item.id == message.id) {
                            item.copy(
                                attachments = item.attachments.filterNot {
                                    it.fileName == attachment.fileName
                                },
                            )
                        } else {
                            item
                        }
                    },
                )
                conversations.save(cleaned)
                conversations.load(id) ?: cleaned
            }
            if (updated != null) {
                conversation = updated
                showLocalNotice("Removed photo \"${attachment.originalName}\" from the conversation.")
            }
        }
    }

    fun stopStreaming() {
        val run = attachedRun ?: return
        if (run.status == AuthoringRunStatus.Running) runManager.cancel(run.id)
    }

    LaunchedEffect(attachedRun?.id, attachedRun?.conversationId) {
        val createdId = attachedRun?.conversationId
        if (createdId != null && activeId == null) activeId = createdId
    }

    var appliedCompletionId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(completedRun?.id, completedRun?.status) {
        val run = completedRun ?: return@LaunchedEffect
        if (appliedCompletionId == run.id) return@LaunchedEffect
        appliedCompletionId = run.id
        val done = run.completion ?: return@LaunchedEffect
        val committed = done.conversation
        if (committed != null) {
            val current = conversation
            if (current == null || current.id != committed.id || committed.updatedAt >= current.updatedAt) {
                conversation = committed
            }
            activeId = committed.id
        }
        if (done.ephemeralNotice != null) ephemeralNotice = done.ephemeralNotice
        if (done.restoreDraft) {
            val restored = AuthoringRepair.restoredDraft(
                input = input,
                photos = pendingPhotos,
                sentText = run.userText,
                sentPhotos = run.userPhotos,
            )
            input = restored.input
            pendingPhotos = restored.photos
        }
    }

    LaunchedEffect(attachedRun?.id, attachedRun?.status, active, resumed) {
        val run = attachedRun ?: return@LaunchedEffect
        if (run.status == AuthoringRunStatus.Running) {
            liveRunId = if (active && resumed) run.id else null
        }
    }

    LaunchedEffect(completedRun?.id, appliedCompletionId, active, resumed) {
        val run = completedRun ?: return@LaunchedEffect
        if (appliedCompletionId != run.id) return@LaunchedEffect
        val done = run.completion ?: return@LaunchedEffect
        val live = liveRunId == run.id
        val hasCandidate = done.candidateGauge != null || done.candidateDashboard != null
        // Spec #93: let the committed chat turn settle for a couple of drawn
        // frames before auto-launching the preview window/source picker, so
        // the end-of-stream row swap has finished and there is no dip.
        var frames = 0
        while (true) {
            when (
                AuthoringAutoOpen.decide(
                    active = active,
                    resumed = resumed,
                    observedLiveRun = live,
                    framesSinceCommitted = frames,
                    hasCandidate = hasCandidate,
                )
            ) {
                ChatAutoOpenDecision.StayInChat -> return@LaunchedEffect
                ChatAutoOpenDecision.WaitForSettle -> {
                    withFrameNanos { }
                    frames += 1
                }
                ChatAutoOpenDecision.OpenNow -> {
                    liveRunId = null
                    if (done.candidateGauge != null) {
                        val candidate = runManager.takeGaugeCandidate(run.id)
                        if (candidate != null) launchGaugePreview(candidate)
                    }
                    if (done.candidateDashboard != null) {
                        val candidate = runManager.takeDashboardCandidate(run.id)
                        if (candidate != null) openDashboardCandidate(candidate)
                    }
                    return@LaunchedEffect
                }
            }
        }
    }

    val listState = rememberLazyListState()
    var promptSendRevision by remember { mutableStateOf(0) }

    /**
     * The single send path for a composer send and an **Ask AI to fix** retry.
     * Normal send clears the composer; retry preserves unsent draft and photos
     * and sends no attachments. Both reuse the conversation/target/reasoning
     * snapshot and bump auto-scroll only when the run starts.
     */
    fun sendTurn(text: String, photos: List<PreparedPhoto>, clearsComposer: Boolean) {
        if (runManager.isRunning()) {
            showLocalNotice(AuthoringRepair.BUSY_NOTICE)
            return
        }
        val targetSnapshot = target
        val existingTitle = conversation?.title?.takeUnless {
            it == AuthoringConversations.DEFAULT_TITLE
        }
        val activeIdAtSend = activeId
        // The displayed normalized effort is captured at send time so a chip
        // change immediately before Send is honored even before config saves.
        // A still-loading config displays disabled Auto; send explicit Auto so
        // the request never falls back to the raw stored effort.
        val reasoningEffort = AuthoringSettingsLogic
            .reasoningChipState(authoringConfig)
            .effectiveEffort
        val before = AuthoringRepair.Draft(input = input, photos = pendingPhotos)
        val turn = AuthoringRepair.Turn(text = text, photos = photos)
        if (clearsComposer) {
            input = ""
            pendingPhotos = emptyList()
        }
        ephemeralNotice = null
        thinkingSeconds = 0
        val started = runManager.start(
            AuthoringRunRequest(
                host = hostKey,
                conversationId = activeIdAtSend,
                newChatToken = newChatToken,
                target = targetSnapshot,
                existingTitle = existingTitle,
                userText = text,
                photos = photos,
                returnToEditor = returnToEditor,
                reasoningEffort = reasoningEffort,
            ),
            AuthoringChatTurnSender(
                configStore = configStore,
                skillPrompt = skillPrompt,
                transport = transport,
                // Capture the active profile at send so a later switch (or in-
                // flight menu tap) cannot redirect this run (#171).
                configSnapshot = authoringConfig,
            ),
        )
        val next = AuthoringRepair.composerAfterStart(
            before = before,
            turn = turn,
            clearsComposer = clearsComposer,
            started = started !is AuthoringRunStart.Busy,
        )
        input = next.input
        pendingPhotos = next.photos
        if (started is AuthoringRunStart.Busy) {
            showLocalNotice(AuthoringRepair.BUSY_NOTICE)
        } else {
            promptSendRevision += 1
        }
    }

    fun send() {
        if (busy) return
        val turn = AuthoringRepair.normalTurn(input, pendingPhotos) ?: return
        sendTurn(turn.text, turn.photos, clearsComposer = true)
    }

    /** **Ask AI to fix**: sends the kind-specific **repair prompt** as a user turn. */
    fun askAiToFix(refusal: ConversationRefusal) {
        if (busy) return
        val turn = AuthoringRepair.retryTurn(refusal)
        sendTurn(turn.text, turn.photos, clearsComposer = false)
    }

    LaunchedEffect(busy, streamingThinking.isNotBlank(), streamingText.isNotBlank()) {
        thinkingSeconds = 0
        if (!busy) return@LaunchedEffect
        if (streamingThinking.isNotBlank() || streamingText.isNotBlank()) return@LaunchedEffect
        while (true) {
            delay(1_000)
            if (!busy || streamingThinking.isNotBlank() || streamingText.isNotBlank()) break
            thinkingSeconds += 1
        }
    }

    val messages = conversation?.messages.orEmpty()
    val showWelcome = messages.isEmpty() && !busy && streamingUserText == null
    AuthoringChatAutoScroll(listState = listState, sendRevision = promptSendRevision)

    val activeStaged = staged
    val activeReadOnly = designCards.readOnlyStaged
    val fullScreen = active && (activeStaged != null || activeReadOnly != null)
    val latestFullScreen by rememberUpdatedState(onFullScreen)
    LaunchedEffect(fullScreen) { latestFullScreen(fullScreen) }
    DisposableEffect(Unit) {
        onDispose {
            latestFullScreen(false)
            designCards.dispose()
        }
    }
    if (loading) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        return
    }
    if (loadError != null) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    Icons.Filled.Info,
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    loadError ?: "This conversation could not be found.",
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = onBack) { Text("Back to authoring") }
            }
        }
        return
    }
    if (activeStaged != null) {
        val opened = remember(activeStaged.stagedId) { store.open(activeStaged.stagedId) }
        val previewName = stagedName.trim().ifEmpty { activeStaged.entry.name }
        StagedDashboardPreviewHost(
            previewKey = activeStaged.stagedId,
            entry = activeStaged.entry.copy(name = previewName),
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
            rawJson = stagedRawJson,
            headerName = previewName,
            readOnly = false,
            busy = stagedBusy,
            message = stagedMessage,
            messageIsError = stagedMessageIsError,
            warnings = activeStaged.warnings,
            editableName = stagedName,
            onEditableNameChange = { stagedName = it },
            onAccept = { acceptStagedPreview() },
            onDiscard = { discardStagedPreview() },
            onSaveToDevice = { saveStagedPreview() },
            onShare = { shareStagedPreview() },
            activeDefinition = activeDefinition,
        )
        return
    }
    if (activeReadOnly != null) {
        ReadOnlyStagedDashboardPreview(
            state = activeReadOnly,
            store = store,
            settings = settings,
            onSettings = onSettings,
            authoringConfig = authoringConfig,
            onAuthoringConfig = onAuthoringConfig,
            authoringProfiles = authoringProfiles,
            authoringProfilesUnavailable = authoringProfilesUnavailable,
            authoringProfileActions = authoringProfileActions,
            message = designCards.readOnlyMessage,
            messageIsError = designCards.readOnlyMessageIsError,
            busy = designCards.readOnlyBusy,
            onSaveToDevice = { designCards.saveReadOnlyStagedToDevice() },
            onShare = { designCards.shareReadOnlyStaged() },
            onBack = { designCards.discardReadOnlyStaged() },
            activeDefinition = activeDefinition,
        )
        return
    }

    BackHandler(enabled = active) {
        if (busy) stopStreaming()
        onBack()
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val chatLayout = authoringChatLayoutFor(
            widthDp = maxWidth.value,
            heightDp = maxHeight.value,
            imeVisible = rememberImeVisible(),
        )
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                if (chatLayout.showTopBar) {
                    TopAppBar(
                        title = {
                            Column {
                                Text(
                                    conversation?.title ?: "New chat",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    targetSubtitle(target),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(
                                onClick = {
                                    if (busy) stopStreaming()
                                    onBack()
                                },
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back to authoring",
                                )
                            }
                        },
                        actions = {
                            IconButton(onClick = { chatMenuOpen = true }) {
                                Icon(
                                    Icons.Filled.MoreVert,
                                    contentDescription = "Authoring actions",
                                )
                            }
                            AuthoringActionsMenu(
                                expanded = chatMenuOpen,
                                onDismissRequest = { chatMenuOpen = false },
                                authoringProfiles = authoringProfiles,
                                onSelectProfile = { id -> authoringProfileActions.select(id) },
                                onSaveSkill = onSaveSkill,
                                onShareSkill = onShareSkill,
                                onPasteDashboard = onPasteDashboard,
                            )
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                        ),
                    )
                }
            },
            // The outer shell Scaffold already supplies the bottom-bar inset (and
            // consumes it), and the standalone AuthoringActivity has no outer bar.
            // Zeroing the inner bottom inset and padding by the union of IME and
            // navigation bars keeps the composer directly on the keyboard without
            // stacking a nav-bar gap above the IME, while still clearing the
            // gesture/navigation bar when the keyboard is closed.
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                    .then(
                        if (chatLayout.showTopBar) {
                            Modifier
                        } else {
                            Modifier.windowInsetsPadding(WindowInsets.statusBars)
                        },
                    ),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = if (chatLayout.compact) {
                        PaddingValues(horizontal = 16.dp, vertical = 6.dp)
                    } else {
                        PaddingValues(16.dp)
                    },
                    verticalArrangement = Arrangement.spacedBy(if (chatLayout.compact) 4.dp else 8.dp),
                ) {
                if (showWelcome) {
                    item(key = "welcome") {
                        Box(
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(durationMillis = 200),
                                placementSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                                fadeOutSpec = tween(durationMillis = 140),
                            ),
                        ) {
                            NoticeBubble(
                                "Describe a gauge or dashboard. Replies are previewed before " +
                                    "anything enters your library.",
                            )
                        }
                    }
                }
                items(messages, key = { it.id }) { message ->
                    Box(
                        modifier = Modifier.animateItem(
                            // Committed user/assistant rows swap opaque instead
                            // of fading in from alpha 0 over the dark background
                            // (Spec #93 end-of-stream dip fix).
                            fadeInSpec = null,
                            placementSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                            fadeOutSpec = tween(durationMillis = 150),
                        ),
                    ) {
                        ConversationMessageRow(
                            message = message,
                            conversations = conversations,
                            conversationId = activeId ?: "",
                            busy = busy,
                            actionableRefusal = AuthoringRefusal.isActionableRefusal(messages, message.id),
                            onRemovePhoto = { attachment ->
                                removeStoredPhoto(message, attachment)
                            },
                            onDesignCardTap = { designCards.tap(message) },
                            onDesignCardLongPress = { designCards.longPress(message) },
                            onAskAiToFix = { refusal -> askAiToFix(refusal) },
                        )
                    }
                }
                if (streamingUserText != null) {
                    item(key = "streaming-user") {
                        Box(
                            modifier = Modifier.animateItem(
                                // Streaming rows recompose on every token and must
                                // stay opaque: animateItem's fade would restart
                                // and dim them over the dark background (Spec #93).
                                fadeInSpec = null,
                                placementSpec = null,
                                fadeOutSpec = null,
                            ),
                        ) {
                            UserBubble(
                                text = streamingUserText ?: "",
                                photos = streamingUserPhotos,
                                conversations = null,
                                conversationId = null,
                                onRemovePhoto = null,
                            )
                        }
                    }
                }
                if (busy) {
                    item(key = "streaming-assistant") {
                        Box(
                            modifier = Modifier.animateItem(
                                // Streaming grows the bubble every token: swap it
                                // opaque and never animate fade or placement against
                                // the token stream (Spec #93).
                                fadeInSpec = null,
                                placementSpec = null,
                                fadeOutSpec = null,
                            ),
                        ) {
                            StreamingAssistantBubble(
                                text = streamingText,
                                thinking = streamingThinking,
                                elapsedSeconds = thinkingSeconds,
                            )
                        }
                    }
                }
                ephemeralNotice?.let { notice ->
                    item(key = "ephemeral-notice") {
                        Box(
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(durationMillis = 200),
                                placementSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                                fadeOutSpec = tween(durationMillis = 120),
                            ),
                        ) {
                            RevealOnMount {
                                NoticeBubble(notice)
                            }
                        }
                    }
                }
            }

            PendingPhotoStrip(
                photos = pendingPhotos,
                enabled = !busy,
                compact = chatLayout.compact,
                chipSizeDp = chatLayout.photoChipSizeDp,
                onRemove = { photo -> pendingPhotos = pendingPhotos - photo },
            )
            val reasoningState = AuthoringSettingsLogic.reasoningChipState(authoringConfig)
            ReasoningEffortChipRow(
                state = reasoningState,
                compact = chatLayout.compact,
                onSelect = { value ->
                    authoringConfig?.let { config ->
                        onAuthoringConfig(config.copy(reasoningEffort = value))
                    }
                },
            )
            val composerContainer by animateColorAsState(
                targetValue = if (composerFocused) {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                animationSpec = tween(durationMillis = 180),
                label = "composerContainer",
            )
            val attachTint by animateColorAsState(
                targetValue = if (busy) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                animationSpec = tween(durationMillis = 180),
                label = "attachTint",
            )
            val composerInteractionSource = remember { MutableInteractionSource() }
            val composerFieldColors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent,
                errorContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                errorIndicatorColor = Color.Transparent,
            )
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = if (chatLayout.compact) 8.dp else 12.dp,
                        vertical = chatLayout.composerSurfaceVerticalPaddingDp.dp,
                    ),
                shape = MaterialTheme.shapes.extraLarge,
                color = composerContainer,
                tonalElevation = 2.dp,
            ) {
                Row(
                    modifier = Modifier.padding(
                        start = 4.dp,
                        end = 6.dp,
                        top = chatLayout.composerRowVerticalPaddingDp.dp,
                        bottom = chatLayout.composerRowVerticalPaddingDp.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = { attachMenuOpen = true },
                        enabled = !busy,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_attach_file),
                            contentDescription = "Attach photo",
                            tint = attachTint,
                        )
                    }
                    BasicTextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = chatLayout.composerFieldMinHeightDp.dp)
                            .onFocusChanged { composerFocused = it.isFocused },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        maxLines = chatLayout.composerMaxLines,
                        interactionSource = composerInteractionSource,
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        decorationBox = { innerTextField ->
                            TextFieldDefaults.DecorationBox(
                                value = input,
                                innerTextField = innerTextField,
                                enabled = true,
                                singleLine = false,
                                visualTransformation = VisualTransformation.None,
                                interactionSource = composerInteractionSource,
                                placeholder = {
                                    Text("Message")
                                },
                                shape = MaterialTheme.shapes.extraLarge,
                                colors = composerFieldColors,
                                contentPadding = PaddingValues(
                                    start = 12.dp,
                                    top = chatLayout.composerFieldVerticalPaddingDp.dp,
                                    end = 12.dp,
                                    bottom = chatLayout.composerFieldVerticalPaddingDp.dp,
                                ),
                            )
                        },
                    )
                    AnimatedContent(
                        targetState = busy,
                        transitionSpec = {
                            (fadeIn(tween(durationMillis = 180)) + scaleIn(
                                initialScale = 0.9f,
                                animationSpec = tween(
                                    durationMillis = 200,
                                    easing = FastOutSlowInEasing,
                                ),
                            )) togetherWith (fadeOut(tween(durationMillis = 120)) + scaleOut(
                                targetScale = 0.9f,
                                animationSpec = tween(
                                    durationMillis = 140,
                                    easing = FastOutLinearInEasing,
                                ),
                            ))
                        },
                        label = "composerAction",
                    ) { streaming ->
                        if (streaming) {
                            FilledTonalButton(
                                onClick = { stopStreaming() },
                                modifier = Modifier.heightIn(min = 48.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_stop),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Stop")
                            }
                        } else {
                            Button(
                                onClick = { send() },
                                modifier = Modifier.heightIn(min = 48.dp),
                                enabled = input.isNotBlank(),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Send,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Send")
                            }
                        }
                    }
                }
            }
        }
        }
    }

    if (attachMenuOpen) {
        AppBottomSheet(
            onDismissRequest = { attachMenuOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 28.dp),
            ) {
                AttachPhotoHeader()
                Spacer(Modifier.height(6.dp))
                AttachmentAction(
                    title = "Take photo",
                    icon = {
                        Icon(
                            painterResource(R.drawable.ic_photo_camera),
                            contentDescription = null,
                        )
                    },
                ) {
                    attachMenuOpen = false
                    launchCamera()
                }
                AttachmentAction(
                    title = "Choose from gallery",
                    icon = {
                        Icon(
                            painterResource(R.drawable.ic_upload),
                            contentDescription = null,
                        )
                    },
                ) {
                    attachMenuOpen = false
                    galleryLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Up to ${AuthoringImagePolicy.MAX_PHOTOS} photos per message.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    definitionPrompt?.let { message ->
        ActiveDefinitionPromptDialog(
            message = message,
            onOpenDefinitions = {
                definitionPrompt = null
                onOpenDefinitions()
            },
            onDismiss = { definitionPrompt = null },
        )
    }

    DesignCardOverlays(
        controller = designCards,
        onAskAiToFix = { refusal -> askAiToFix(refusal) },
        askAiToFixEnabled = !busy,
    )
}

private fun targetSubtitle(target: ConversationTarget): String {
    val label = when (target.kind) {
        ConversationTargetKind.GAUGE -> "Revising gauge"
        ConversationTargetKind.DASHBOARD -> "Revising dashboard"
        ConversationTargetKind.UNSET -> "Gauge or dashboard design"
    }
    val name = target.linkedName?.trim()?.takeIf { it.isNotEmpty() }
    return if (name != null) "$label · $name" else label
}

@Composable
private fun AttachPhotoHeader() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Attach photo", style = MaterialTheme.typography.titleLarge)
        InfoHint(
            title = "Attach photo",
            detail = "Photos are downscaled, stored with this conversation, and sent to your " +
                "provider when it accepts images.",
        )
    }
}

@Composable
private fun AttachmentAction(
    title: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(16.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge)
    }
}

/**
 * The composer's slim reasoning-effort chip row: provider-aware choices, a
 * checkmark on the current normalized value, and an Info hint explaining why
 * the chip is disabled when Show thinking is off or the provider has no
 * configurable effort. It stays available while a reply streams; changes
 * apply to the next send.
 */
@Composable
private fun ReasoningEffortChipRow(
    state: AuthoringSettingsLogic.ReasoningChipState,
    compact: Boolean,
    onSelect: (String) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state.enabled) {
        if (!state.enabled) menuOpen = false
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = if (compact) 12.dp else 16.dp,
                end = if (compact) 12.dp else 16.dp,
                top = if (compact) 0.dp else 2.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        Box {
            AssistChip(
                onClick = { menuOpen = true },
                enabled = state.enabled,
                label = {
                    Text(
                        text = state.label,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        painterResource(R.drawable.ic_auto_awesome),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
            )
            DropdownMenu(
                expanded = menuOpen && state.enabled,
                onDismissRequest = { menuOpen = false },
            ) {
                for (option in state.availableOptions) {
                    val selected = option.value == state.effectiveEffort
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        leadingIcon = if (selected) {
                            {
                                Icon(
                                    Icons.Filled.Check,
                                    contentDescription = "Selected",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            menuOpen = false
                            onSelect(option.value)
                        },
                    )
                }
            }
        }
        state.disabledReason?.let { reason ->
            InfoHint(title = "Reasoning effort", detail = reason)
        }
    }
}

private data class PendingPhotoSlot(val id: Int, val photo: PreparedPhoto)

/**
 * The pending-attachment strip: chips expand in as they arrive, shrink/fade
 * out on removal, and the strip follows the composer without shifting the
 * editor. Removed chips stay in the display list only for the exit duration;
 * pendingPhotos remains the single source of truth for sending.
 */
@Composable
private fun PendingPhotoStrip(
    photos: List<PreparedPhoto>,
    enabled: Boolean,
    compact: Boolean,
    chipSizeDp: Int,
    onRemove: (PreparedPhoto) -> Unit,
) {
    val identity = remember {
        object {
            val ids = java.util.IdentityHashMap<PreparedPhoto, Int>()
            var next = 0
        }
    }
    fun idOf(photo: PreparedPhoto): Int =
        identity.ids.getOrPut(photo) { identity.next++ }
    val slots = photos.map { PendingPhotoSlot(idOf(it), it) }
    val currentIds = slots.map { it.id }.toSet()
    var displayed by remember { mutableStateOf(slots) }
    LaunchedEffect(currentIds) {
        val displayedIds = displayed.map { it.id }.toSet()
        val added = slots.filter { it.id !in displayedIds }
        if (added.isNotEmpty()) displayed = displayed + added
        val removed = displayed.filter { it.id !in currentIds }
        if (removed.isNotEmpty()) {
            delay(220)
            displayed = displayed.filter { it.id in currentIds }
        }
    }
    AnimatedVisibility(
        visible = displayed.isNotEmpty(),
        enter = fadeIn(tween(durationMillis = 180)) + expandVertically(
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        ),
        exit = fadeOut(tween(durationMillis = 120)) + shrinkVertically(
            animationSpec = tween(durationMillis = 180, easing = FastOutLinearInEasing),
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = if (compact) 2.dp else 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (slot in displayed) {
                key(slot.id) {
                    AnimatedPendingPhotoChip(
                        slot = slot,
                        active = slot.id in currentIds,
                        enabled = enabled,
                        compact = compact,
                        chipSizeDp = chipSizeDp,
                        onRemove = onRemove,
                    )
                }
            }
        }
    }
}

@Composable
private fun AnimatedPendingPhotoChip(
    slot: PendingPhotoSlot,
    active: Boolean,
    enabled: Boolean,
    compact: Boolean,
    chipSizeDp: Int,
    onRemove: (PreparedPhoto) -> Unit,
) {
    val visibleState = remember { MutableTransitionState(false) }
    LaunchedEffect(active) { visibleState.targetState = active }
    AnimatedVisibility(
        visibleState = visibleState,
        enter = fadeIn(tween(durationMillis = 160)) + expandHorizontally(
            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        ) + expandVertically(
            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        ) + scaleIn(
            initialScale = 0.9f,
            animationSpec = tween(durationMillis = 200),
        ),
        exit = fadeOut(tween(durationMillis = 100)) + shrinkHorizontally(
            animationSpec = tween(durationMillis = 160, easing = FastOutLinearInEasing),
        ) + shrinkVertically(
            animationSpec = tween(durationMillis = 160, easing = FastOutLinearInEasing),
        ) + scaleOut(
            targetScale = 0.9f,
            animationSpec = tween(durationMillis = 140),
        ),
    ) {
        PendingPhotoChip(
            photo = slot.photo,
            enabled = enabled && active,
            compact = compact,
            chipSizeDp = chipSizeDp,
            onRemove = { onRemove(slot.photo) },
        )
    }
}

@Composable
private fun PendingPhotoChip(
    photo: PreparedPhoto,
    enabled: Boolean,
    compact: Boolean,
    chipSizeDp: Int,
    onRemove: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        if (compact) {
            Row(
                modifier = Modifier.padding(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PreparedPhotoThumb(photo, Modifier.size(chipSizeDp.dp))
                Box(
                    modifier = Modifier
                        .size(chipSizeDp.dp)
                        .clickable(enabled = enabled, onClick = onRemove)
                        .semantics { contentDescription = "Remove ${photo.name}" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PreparedPhotoThumb(photo, Modifier.size(chipSizeDp.dp))
                Column(
                    modifier = Modifier.padding(horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        photo.name,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(72.dp),
                    )
                    TextButton(
                        onClick = onRemove,
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                    ) {
                        Text("Remove", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationMessageRow(
    message: ConversationMessage,
    conversations: AuthoringConversations,
    conversationId: String,
    busy: Boolean,
    actionableRefusal: Boolean,
    onRemovePhoto: (ConversationAttachment) -> Unit,
    onDesignCardTap: () -> Unit,
    onDesignCardLongPress: () -> Unit,
    onAskAiToFix: (ConversationRefusal) -> Unit,
) {
    val designCard = remember(message.id, message.content, message.candidate) {
        DesignCardMapper.forMessage(message)
    }
    val assistantProse = remember(message.id, message.content, message.candidate, designCard) {
        if (designCard != null) {
            DesignCardDocuments.transcriptProse(message.content, message.candidate)
        } else {
            message.content
        }
    }
    when (message.role) {
        ConversationRole.USER -> UserBubble(
            text = message.content,
            photos = emptyList(),
            conversations = conversations,
            conversationId = conversationId,
            storedAttachments = message.attachments,
            onRemovePhoto = onRemovePhoto,
        )
        ConversationRole.ASSISTANT -> AssistantBubble(
            messageId = message.id,
            content = assistantProse,
            thinking = message.thinking,
            designCard = designCard,
            onDesignCardTap = onDesignCardTap,
            onDesignCardLongPress = onDesignCardLongPress,
        )
        ConversationRole.NOTICE -> {
            val refusal = message.refusal
            val action = if (refusal != null && actionableRefusal) {
                NoticeAction(
                    enabled = !busy,
                    onClick = { onAskAiToFix(refusal) },
                )
            } else {
                null
            }
            NoticeBubble(message.content, action)
        }
    }
}

@Composable
private fun UserBubble(
    text: String,
    photos: List<PreparedPhoto>,
    conversations: AuthoringConversations?,
    conversationId: String?,
    storedAttachments: List<ConversationAttachment> = emptyList(),
    onRemovePhoto: ((ConversationAttachment) -> Unit)?,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = 20.dp,
                bottomEnd = 4.dp,
            ),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.fillMaxWidth(0.86f),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                if (photos.isNotEmpty() || storedAttachments.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (photo in photos) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                PreparedPhotoThumb(photo)
                                Text(
                                    photo.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.width(64.dp),
                                )
                            }
                        }
                        if (conversations != null && conversationId != null) {
                            for (attachment in storedAttachments) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box {
                                        StoredPhotoThumb(conversations, conversationId, attachment)
                                        if (onRemovePhoto != null) {
                                            Surface(
                                                onClick = { onRemovePhoto(attachment) },
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .size(24.dp),
                                                shape = RoundedCornerShape(50),
                                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                                contentColor = MaterialTheme.colorScheme.onSurface,
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Icon(
                                                        Icons.Filled.Close,
                                                        contentDescription = "Remove ${attachment.originalName}",
                                                        modifier = Modifier.size(14.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (onRemovePhoto == null) {
                                        Text(
                                            attachment.originalName,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.width(64.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (text.isNotBlank()) {
                    Text(text, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun AssistantBubble(
    messageId: String,
    content: String,
    thinking: String?,
    designCard: DesignCard? = null,
    onDesignCardTap: () -> Unit = {},
    onDesignCardLongPress: () -> Unit = {},
) {
    var expanded by rememberSaveable(messageId) { mutableStateOf(false) }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 4.dp,
                topEnd = 20.dp,
                bottomStart = 20.dp,
                bottomEnd = 20.dp,
            ),
            color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth(0.96f),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                if (!thinking.isNullOrBlank()) {
                    ThinkingSection(
                        thinking = thinking,
                        expanded = expanded,
                        onToggle = { expanded = !expanded },
                    )
                    if (content.isNotBlank() || designCard != null) Spacer(Modifier.height(8.dp))
                }
                if (content.isNotBlank()) {
                    MarkdownContent(content)
                }
                if (designCard != null) {
                    if (content.isNotBlank()) Spacer(Modifier.height(8.dp))
                    AssistantDesignCard(
                        card = designCard,
                        onTap = onDesignCardTap,
                        onLongPress = onDesignCardLongPress,
                    )
                }
            }
        }
    }
}

@Composable
private fun StreamingAssistantBubble(
    text: String,
    thinking: String,
    elapsedSeconds: Int,
) {
    var expanded by remember { mutableStateOf(true) }
    LaunchedEffect(text.isNotEmpty()) {
        if (text.isNotEmpty()) expanded = false
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 4.dp,
                topEnd = 20.dp,
                bottomStart = 20.dp,
                bottomEnd = 20.dp,
            ),
            color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth(0.96f),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                if (thinking.isNotBlank()) {
                    ThinkingSection(
                        thinking = thinking,
                        expanded = expanded,
                        onToggle = { expanded = !expanded },
                    )
                    if (text.isNotBlank()) Spacer(Modifier.height(8.dp))
                } else {
                    AnimatedVisibility(
                        visible = text.isBlank(),
                        enter = fadeIn(tween(durationMillis = 180)) + expandVertically(
                            animationSpec = tween(durationMillis = 180),
                        ),
                        exit = fadeOut(tween(durationMillis = 100)) + shrinkVertically(
                            animationSpec = tween(durationMillis = 140),
                        ),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                            AnimatedContent(
                                targetState = elapsedSeconds,
                                transitionSpec = {
                                    fadeIn(tween(durationMillis = 160)) togetherWith
                                        fadeOut(tween(durationMillis = 100))
                                },
                                label = "thinkingElapsed",
                            ) { seconds ->
                                Text(
                                    if (seconds > 0) {
                                        "Thinking… ${seconds}s"
                                    } else {
                                        "Thinking…"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                AnimatedVisibility(
                    visible = text.isNotBlank(),
                    enter = fadeIn(tween(durationMillis = 180)),
                    exit = fadeOut(tween(durationMillis = 120)),
                ) {
                    if (text.length > STREAM_LONG_TEXT_LIMIT) {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    "Writing a long reply… ${text.length} characters",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text.takeLast(700),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 8,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    } else {
                        MarkdownContent(text)
                    }
                }
            }
        }
    }
}

@Composable
private fun ThinkingSection(
    thinking: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "thinkingChevron",
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 1.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painterResource(R.drawable.ic_auto_awesome),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "Thinking",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = if (expanded) "Hide thinking" else "Show thinking",
                    modifier = Modifier
                        .size(20.dp)
                        .graphicsLayer { rotationZ = chevronRotation },
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(durationMillis = 160)) + expandVertically(
                    animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                    expandFrom = Alignment.Top,
                ),
                exit = fadeOut(tween(durationMillis = 100)) + shrinkVertically(
                    animationSpec = tween(durationMillis = 160, easing = FastOutLinearInEasing),
                    shrinkTowards = Alignment.Top,
                ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                ) {
                    Text(
                        thinking,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private data class NoticeAction(
    val enabled: Boolean,
    val onClick: () -> Unit,
)

@Composable
private fun NoticeBubble(
    text: String,
    action: NoticeAction? = null,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Info,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            action?.let { noticeAction ->
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = noticeAction.onClick,
                    enabled = noticeAction.enabled,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_auto_awesome),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(AuthoringRepair.ASK_AI_TO_FIX_LABEL)
                }
            }
        }
    }
}
