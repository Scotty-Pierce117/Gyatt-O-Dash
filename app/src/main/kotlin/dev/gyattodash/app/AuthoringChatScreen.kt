package dev.gyattodash.app

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.HttpTransport
import dev.gyattodash.decoder.LlmAttachment
import dev.gyattodash.decoder.LlmStreamEvent
import dev.gyattodash.decoder.PastedDashboards
import dev.gyattodash.decoder.StreamCancellation
import dev.gyattodash.decoder.UrlConnectionTransport
import java.io.File
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

private data class PendingGauge(val gaugeJson: String, val prefillName: String)

private data class PendingDashboard(val dashboardJson: String, val suggestedName: String)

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
    conversationId: String?,
    initialTarget: ConversationTarget,
    settings: Settings,
    onSettings: (Settings) -> Unit,
    authoringConfig: dev.gyattodash.decoder.LlmProviderConfig,
    onAuthoringConfig: (dev.gyattodash.decoder.LlmProviderConfig) -> Unit,
    onBack: () -> Unit,
    /** False while the AI tab is hidden behind another tab. */
    active: Boolean = true,
    /** Reports a staged-preview DashboardScreen that owns the whole window. */
    onFullScreen: (Boolean) -> Unit = {},
    onSaveSkill: () -> Unit = {},
    onShareSkill: () -> Unit = {},
    onPasteDashboard: () -> Unit = {},
) {
    var chatMenuOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val chat = remember(skillPrompt) {
        AuthoringChat(
            configStore = configStore,
            skillPrompt = skillPrompt,
            transport = transport,
        )
    }
    // Production chat streams every turn through AuthoringChat.sendStreaming;
    // the legacy synchronous send() exists only for the engine tests.
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var loading by remember { mutableStateOf(conversationId != null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var activeId by remember { mutableStateOf(conversationId) }
    var conversation by remember { mutableStateOf<Conversation?>(null) }
    var target by remember { mutableStateOf(initialTarget) }

    LaunchedEffect(conversationId) {
        val id = conversationId ?: return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            val conv = conversations.load(id) ?: return@withContext null
            val history = conversations.llmHistory(id, conv)
            conv to history
        }
        if (loaded == null) {
            loadError = "This conversation could not be found."
        } else {
            chat.setHistory(loaded.second)
            conversation = loaded.first
            target = loaded.first.target
            activeId = loaded.first.id
        }
        loading = false
    }

    var input by remember { mutableStateOf("") }
    var composerFocused by remember { mutableStateOf(false) }
    var pendingPhotos by remember { mutableStateOf<List<PreparedPhoto>>(emptyList()) }
    var attachMenuOpen by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var streamingText by remember { mutableStateOf("") }
    var streamingThinking by remember { mutableStateOf("") }
    var streamingUserText by remember { mutableStateOf<String?>(null) }
    var streamingUserPhotos by remember { mutableStateOf<List<PreparedPhoto>>(emptyList()) }
    var activeCancellation by remember { mutableStateOf<StreamCancellation?>(null) }
    var sendJob by remember { mutableStateOf<Job?>(null) }
    var ephemeralNotice by remember { mutableStateOf<String?>(null) }
    var thinkingSeconds by remember { mutableStateOf(0) }

    var pendingGauge by remember { mutableStateOf<PendingGauge?>(null) }
    var pendingDashboard by remember { mutableStateOf<PendingDashboard?>(null) }
    var sourcePickerOpen by remember { mutableStateOf(false) }
    var sourceBusy by remember { mutableStateOf(false) }
    var sourceMessage by remember { mutableStateOf<String?>(null) }
    var donors by remember { mutableStateOf<List<LibraryEntry>>(emptyList()) }

    var staged by remember { mutableStateOf<StagedDashboard?>(null) }
    var stagedName by remember { mutableStateOf("") }
    var stagedBusy by remember { mutableStateOf(false) }
    var stagedMessage by remember { mutableStateOf<String?>(null) }

    var cameraTempFile by remember { mutableStateOf<File?>(null) }

    fun showLocalNotice(text: String) {
        ephemeralNotice = text
    }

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

    val dashImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        sourceBusy = true
        sourceMessage = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                store.import(uri, context.contentResolver)
            }
            donors = withContext(Dispatchers.IO) {
                runCatching { store.channelSources() }.getOrDefault(emptyList())
            }
            sourceBusy = false
            when (result) {
                is ImportResult.Ok -> sourceMessage = null
                is ImportResult.Failed -> sourceMessage = result.message
                is ImportResult.NeedsDecision ->
                    sourceMessage = "That dashboard is already installed and can be used as a channels source."
            }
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

    val previewLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val pending = pendingGauge
        pendingGauge = null
        if (pending == null) return@rememberLauncherForActivityResult
        val returned = result.data?.getStringExtra(PreviewActivity.EXTRA_ACTION)
        if (
            result.resultCode != Activity.RESULT_OK ||
            returned != AuthoringChat.PREVIEW_ACTION_ADD_TO_LIBRARY
        ) {
            appendNotice("Preview cancelled — nothing was added.")
            return@rememberLauncherForActivityResult
        }
        val chosenRaw = result.data?.getStringExtra(PreviewActivity.EXTRA_CHOSEN_NAME)
        val chosen = AuthoringAccept.effectiveName(chosenRaw, pending.prefillName, "Gauge")
        val finalJson = AuthoringAccept.renameGaugeJson(pending.gaugeJson, chosen)
        val conversationAtAccept = activeId
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                when (val checked = GaugeLibrary.validateText(finalJson)) {
                    is GaugeLibrary.TextCheck.Refused -> GaugeLibrary.Outcome.Refused(checked.message)
                    is GaugeLibrary.TextCheck.Ok -> runCatching {
                        store.importPaletteGaugeText(finalJson)
                    }.getOrElse {
                        GaugeLibrary.Outcome.Refused(it.message ?: "The gauge could not be added.")
                    }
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
                            "Added \"${entry.name}\" to Your gauges.",
                        ) ?: conv
                        conv
                    }
                    if (updated != null) {
                        conversation = updated
                        target = updated.target
                    } else {
                        showLocalNotice("Added \"${entry.name}\" to Your gauges.")
                    }
                }
                is GaugeLibrary.Outcome.Refused -> {
                    appendNotice("The gauge was refused: ${outcome.message}")
                }
            }
        }
    }

    fun launchGaugePreview(pending: PendingGauge) {
        pendingGauge = pending
        runCatching {
            previewLauncher.launch(
                PreviewActivity.intent(
                    context = context,
                    gaugeJson = pending.gaugeJson,
                    confirmLabel = AuthoringChat.PREVIEW_CONFIRM_LABEL,
                    action = AuthoringChat.PREVIEW_ACTION_ADD_TO_LIBRARY,
                    editableName = pending.prefillName,
                ),
            )
        }.onFailure { error ->
            pendingGauge = null
            appendNotice("There is no preview window to open: ${error.message}")
        }
    }

    fun openSourcePicker(candidate: PendingDashboard) {
        pendingDashboard = candidate
        sourcePickerOpen = true
        sourceMessage = null
        donors = emptyList()
        scope.launch {
            donors = withContext(Dispatchers.IO) {
                runCatching { store.channelSources() }.getOrDefault(emptyList())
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
            stagedMessage = null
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

    fun acceptStagedPreview() {
        val current = staged ?: return
        if (stagedBusy) return
        stagedBusy = true
        stagedMessage = null
        val override = stagedName.trim().ifEmpty { null }
        val conversationAtStaged = activeId
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                store.acceptStaged(current, override)
            }
            when (result) {
                is AcceptResult.Failed -> {
                    stagedBusy = false
                    stagedMessage = result.message
                }
                is AcceptResult.Ok -> {
                    val entry = result.entry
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
                    stagedMessage = null
                    pendingDashboard = null
                    if (updated != null) {
                        conversation = updated
                        target = updated.target
                    } else {
                        showLocalNotice("Added \"${entry.name}\" to your dashboards.")
                    }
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
                chat.setHistory(
                    withContext(Dispatchers.IO) {
                        conversations.llmHistory(id, updated)
                    },
                )
                showLocalNotice("Removed photo \"${attachment.originalName}\" from the conversation.")
            }
        }
    }

    fun stopStreaming() {
        activeCancellation?.cancel()
        sendJob?.cancel()
    }

    fun send() {
        val text = input.trim()
        if (text.isEmpty() || busy) return
        val sentPhotos = pendingPhotos
        input = ""
        pendingPhotos = emptyList()
        ephemeralNotice = null
        busy = true
        streamingText = ""
        streamingThinking = ""
        streamingUserText = text
        streamingUserPhotos = sentPhotos
        thinkingSeconds = 0
        val cancellation = StreamCancellation()
        activeCancellation = cancellation
        val targetSnapshot = target
        val existingTitle = conversation?.title?.takeUnless {
            it == AuthoringConversations.DEFAULT_TITLE
        }
        val activeIdAtSend = activeId
        val job = scope.launch {
            val thinkingAcc = StringBuilder()
            val textAcc = StringBuilder()
            var lastPost = 0L
            fun publish(force: Boolean) {
                val now = SystemClock.uptimeMillis()
                if (!force && now - lastPost < 80L) return
                lastPost = now
                val thinkingSnapshot = thinkingAcc.toString()
                val textSnapshot = textAcc.toString()
                mainHandler.post {
                    if (activeCancellation === cancellation) {
                        streamingThinking = thinkingSnapshot
                        streamingText = textSnapshot
                    }
                }
            }
            var result: AuthoringChat.SendResult? = null
            try {
                val options = AuthoringChat.StreamOptions(
                    attachments = sentPhotos.map {
                        LlmAttachment(
                            mimeType = it.mimeType,
                            base64 = Base64.getEncoder().encodeToString(it.bytes),
                        )
                    },
                    currentDesignJson = targetSnapshot.currentDesignJson,
                    currentDesignKind = if (targetSnapshot.kind == ConversationTargetKind.UNSET) {
                        ""
                    } else {
                        targetSnapshot.kind.wire
                    },
                    fallbackName = targetSnapshot.linkedName ?: existingTitle,
                    cancellation = cancellation,
                )
                result = withContext(Dispatchers.IO) {
                    chat.sendStreaming(text, options) { event ->
                        when (event) {
                            is LlmStreamEvent.ThinkingDelta -> {
                                thinkingAcc.append(event.text)
                                publish(false)
                            }
                            is LlmStreamEvent.TextDelta -> {
                                textAcc.append(event.text)
                                publish(false)
                            }
                        }
                    }
                }
                publish(true)
            } catch (e: CancellationException) {
                result = AuthoringChat.SendResult.Cancelled()
            } catch (e: Exception) {
                result = AuthoringChat.SendResult.Failed(
                    "The provider request failed: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            val streamThinking = thinkingAcc.toString().ifBlank { null }
            val finalResult = result ?: AuthoringChat.SendResult.Cancelled()
            val replyText = replyTextOf(finalResult)
            val resultThinking = thinkingOf(finalResult) ?: streamThinking
            val reasoningMeta = reasoningMetaOf(finalResult)
            val notices = mutableListOf<String>()
            var candidateGauge: PendingGauge? = null
            var candidateDashboard: PendingDashboard? = null
            var restoreDraft = false
            when (finalResult) {
                is AuthoringChat.SendResult.NotConfigured -> {
                    notices += finalResult.message
                    restoreDraft = true
                }
                is AuthoringChat.SendResult.Failed -> {
                    notices += finalResult.message
                    restoreDraft = true
                }
                is AuthoringChat.SendResult.Cancelled -> {
                    notices += finalResult.message
                    restoreDraft = true
                }
                is AuthoringChat.SendResult.NoJson -> notices += finalResult.message
                is AuthoringChat.SendResult.Refused -> notices +=
                    "The design was refused: ${finalResult.message}\n" +
                    "The conversation is still open — ask the model to fix it and send again."
                is AuthoringChat.SendResult.Candidate -> {
                    val fallbackName = targetSnapshot.linkedName ?: existingTitle
                    val suggested = AuthoringConversations.suggestedName(
                        candidateName = finalResult.gaugeName,
                        fallback = fallbackName,
                        default = "Gauge",
                    )
                    notices += "Validated \"${finalResult.gaugeName}\". Opening the preview — " +
                        "confirm \"${AuthoringChat.PREVIEW_CONFIRM_LABEL}\" to add it, or Back to cancel."
                    candidateGauge = PendingGauge(finalResult.gaugeJson, suggested)
                }
                is AuthoringChat.SendResult.CandidateDashboard -> {
                    notices += "Validated dashboard \"${finalResult.suggestedName}\". " +
                        "Choose a channels source to preview it."
                    candidateDashboard = PendingDashboard(
                        dashboardJson = finalResult.dashboardJson,
                        suggestedName = finalResult.suggestedName,
                    )
                }
                else -> notices += "The provider returned an unexpected result."
            }
            var persisted: Conversation? = null
            var ephemeral: String? = null
            withContext(NonCancellable + Dispatchers.IO) {
                if (replyText != null) {
                    val conv0 = activeIdAtSend?.let { conversations.load(it) }
                        ?: conversations.create(target = targetSnapshot)
                    val attachments = sentPhotos.mapNotNull { photo ->
                        conversations.storeImage(
                            conv0.id,
                            photo.bytes,
                            photo.mimeType,
                            photo.name,
                        )
                    }
                    var conv = conversations.appendMessage(
                        conv0.id,
                        ConversationRole.USER,
                        text,
                        attachments = attachments,
                    ) ?: conv0
                    conv = conversations.appendMessage(
                        conv.id,
                        ConversationRole.ASSISTANT,
                        replyText,
                        thinking = resultThinking,
                        reasoningMeta = reasoningMeta,
                    ) ?: conv
                    for (notice in notices) {
                        conv = conversations.appendMessage(
                            conv.id,
                            ConversationRole.NOTICE,
                            notice,
                        ) ?: conv
                    }
                    persisted = conv
                } else {
                    val id = activeIdAtSend
                    val notice = notices.firstOrNull()
                    if (id != null && notice != null) {
                        persisted = conversations.appendMessage(
                            id,
                            ConversationRole.NOTICE,
                            notice,
                        )
                    } else if (notice != null) {
                        ephemeral = notice
                    }
                }
            }
            val committed = persisted
            if (committed != null) {
                conversation = committed
                activeId = committed.id
            }
            if (ephemeral != null) ephemeralNotice = ephemeral
            if (restoreDraft) {
                if (input.isBlank()) input = text
                if (pendingPhotos.isEmpty()) pendingPhotos = sentPhotos
            }
            streamingText = ""
            streamingThinking = ""
            streamingUserText = null
            streamingUserPhotos = emptyList()
            busy = false
            activeCancellation = null
            sendJob = null
            if (candidateGauge != null) launchGaugePreview(candidateGauge)
            if (candidateDashboard != null) openSourcePicker(candidateDashboard)
        }
        sendJob = job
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
    val listState = rememberLazyListState()
    val nearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount == 0 || last >= info.totalItemsCount - 2
        }
    }
    val showWelcome = messages.isEmpty() && !busy && streamingUserText == null
    val itemCount = messages.size +
        (if (streamingUserText != null) 1 else 0) +
        (if (busy) 1 else 0) +
        (if (pendingDashboard != null) 1 else 0) +
        (if (ephemeralNotice != null) 1 else 0) +
        (if (showWelcome) 1 else 0)
    LaunchedEffect(itemCount, streamingText.length / 256) {
        if (itemCount > 0 && nearBottom) {
            listState.scrollToItem(itemCount - 1)
        }
    }

    val activeStaged = staged
    val fullScreen = active && activeStaged != null
    val latestFullScreen by rememberUpdatedState(onFullScreen)
    LaunchedEffect(fullScreen) { latestFullScreen(fullScreen) }
    DisposableEffect(Unit) {
        onDispose { latestFullScreen(false) }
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
        DashboardScreen(
            entry = activeStaged.entry.copy(name = previewName),
            bundle = (opened as? OpenResult.Ready)?.bundle,
            bundleJson = (opened as? OpenResult.Ready)?.bundleJson,
            openError = (opened as? OpenResult.Unreadable)?.message,
            store = store,
            settings = settings,
            onSettings = onSettings,
            authoringConfig = authoringConfig,
            onAuthoringConfig = onAuthoringConfig,
            onBack = { discardStagedPreview() },
            preview = StagedPreviewUi(
                warnings = activeStaged.warnings,
                busy = stagedBusy,
                message = stagedMessage,
                onAccept = { acceptStagedPreview() },
                onDiscard = { discardStagedPreview() },
                editableName = stagedName,
                onEditableNameChange = { stagedName = it },
            ),
        )
        return
    }

    BackHandler(enabled = active) {
        if (busy) stopStreaming()
        onBack()
    }

    Scaffold(
        topBar = {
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
                    DropdownMenu(
                        expanded = chatMenuOpen,
                        onDismissRequest = { chatMenuOpen = false },
                    ) {
                        AuthoringTabModel.items().forEach { item ->
                            DropdownMenuItem(
                                text = { Text(item.label) },
                                leadingIcon = { AuthoringMenuIcon(item.action) },
                                onClick = {
                                    chatMenuOpen = false
                                    when (item.action) {
                                        AuthoringMenuAction.SaveSkill -> onSaveSkill()
                                        AuthoringMenuAction.ShareSkill -> onShareSkill()
                                        AuthoringMenuAction.PasteDashboard -> onPasteDashboard()
                                    }
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding(),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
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
                                "Describe the gauge or dashboard you want. Attach reference photos, " +
                                    "or start from an existing design. Every reply is validated and " +
                                    "previewed before it can enter your library.",
                            )
                        }
                    }
                }
                items(messages, key = { it.id }) { message ->
                    Box(
                        modifier = Modifier.animateItem(
                            fadeInSpec = tween(durationMillis = 180),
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
                            onRemovePhoto = { attachment ->
                                removeStoredPhoto(message, attachment)
                            },
                        )
                    }
                }
                if (streamingUserText != null) {
                    item(key = "streaming-user") {
                        Box(
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(durationMillis = 200),
                                placementSpec = null,
                                fadeOutSpec = tween(durationMillis = 120),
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
                                fadeInSpec = tween(durationMillis = 200),
                                // Streaming grows the bubble every token: fade the
                                // arrival/removal but never animate placement against
                                // the token stream.
                                placementSpec = null,
                                fadeOutSpec = tween(durationMillis = 120),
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
                pendingDashboard?.let { candidate ->
                    item(key = "pending-dashboard") {
                        Box(
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(durationMillis = 200),
                                placementSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                                fadeOutSpec = tween(durationMillis = 150),
                            ),
                        ) {
                            RevealOnMount {
                                PendingDashboardCard(
                                    candidate = candidate,
                                    busy = sourceBusy,
                                    onPreview = { openSourcePicker(candidate) },
                                    onDismiss = { pendingDashboard = null },
                                )
                            }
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
                onRemove = { photo -> pendingPhotos = pendingPhotos - photo },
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
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                shape = RoundedCornerShape(28.dp),
                color = composerContainer,
                tonalElevation = 2.dp,
            ) {
                Row(
                    modifier = Modifier.padding(start = 4.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = { attachMenuOpen = true },
                        enabled = !busy,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_attach_file),
                            contentDescription = "Attach photo",
                            tint = attachTint,
                        )
                    }
                    TextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 4.dp)
                            .onFocusChanged { composerFocused = it.isFocused },
                        maxLines = 6,
                        placeholder = { Text("Describe a gauge or dashboard…") },
                        shape = RoundedCornerShape(24.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                        ),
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

    if (attachMenuOpen) {
        ModalBottomSheet(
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
                Text("Attach photo", style = MaterialTheme.typography.titleLarge)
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
                    "Up to ${AuthoringImagePolicy.MAX_PHOTOS} photos per message. Photos are " +
                        "downscaled and stored with this conversation; they are sent to your " +
                        "provider when it accepts images.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (sourcePickerOpen) {
        val candidate = pendingDashboard
        if (candidate != null) {
            DashboardSourcePickerDialog(
                donors = donors,
                busy = sourceBusy,
                message = sourceMessage,
                onStage = { donorId ->
                    sourceBusy = true
                    sourceMessage = null
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            store.stagePasted(candidate.dashboardJson, donorId)
                        }
                        sourceBusy = false
                        when (result) {
                            is StageResult.Ok -> {
                                staged = result.staged
                                stagedName = candidate.suggestedName
                                    .ifBlank { result.staged.entry.name }
                                stagedMessage = null
                                sourcePickerOpen = false
                            }
                            is StageResult.Refused -> sourceMessage = result.message
                        }
                    }
                },
                onImport = {
                    dashImportLauncher.launch(
                        arrayOf("application/json", "application/octet-stream", "text/plain", "*/*"),
                    )
                },
                onDismiss = {
                    sourcePickerOpen = false
                    sourceMessage = null
                },
            )
        }
    }
}

private fun replyTextOf(result: AuthoringChat.SendResult): String? = when (result) {
    is AuthoringChat.SendResult.NoJson -> result.reply
    is AuthoringChat.SendResult.Refused -> result.reply
    is AuthoringChat.SendResult.Candidate -> result.reply
    is AuthoringChat.SendResult.CandidateDashboard -> result.reply
    else -> null
}

private fun thinkingOf(result: AuthoringChat.SendResult): String? = when (result) {
    is AuthoringChat.SendResult.NoJson -> result.thinking
    is AuthoringChat.SendResult.Refused -> result.thinking
    is AuthoringChat.SendResult.Candidate -> result.thinking
    is AuthoringChat.SendResult.CandidateDashboard -> result.thinking
    else -> null
}

private fun reasoningMetaOf(result: AuthoringChat.SendResult): String? = when (result) {
    is AuthoringChat.SendResult.NoJson -> result.reasoningMeta
    is AuthoringChat.SendResult.Refused -> result.reasoningMeta
    is AuthoringChat.SendResult.Candidate -> result.reasoningMeta
    is AuthoringChat.SendResult.CandidateDashboard -> result.reasoningMeta
    else -> null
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

/**
 * Expands and fades content as it first enters composition. Used for transient
 * chat cards that appear as a LazyColumn item (the item's own animateItem still
 * handles its list placement/exit); initial visible=true alone would snap in.
 */
@Composable
private fun RevealOnMount(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val visibleState = remember {
        MutableTransitionState(false).apply { targetState = true }
    }
    AnimatedVisibility(
        visibleState = visibleState,
        modifier = modifier,
        enter = fadeIn(tween(durationMillis = 180)) + expandVertically(
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            expandFrom = Alignment.Top,
        ),
        exit = fadeOut(tween(durationMillis = 120)) + shrinkVertically(
            animationSpec = tween(durationMillis = 160, easing = FastOutLinearInEasing),
            shrinkTowards = Alignment.Top,
        ),
    ) {
        content()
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
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (slot in displayed) {
                key(slot.id) {
                    AnimatedPendingPhotoChip(
                        slot = slot,
                        active = slot.id in currentIds,
                        enabled = enabled,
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
            onRemove = { onRemove(slot.photo) },
        )
    }
}

@Composable
private fun PendingPhotoChip(
    photo: PreparedPhoto,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PreparedPhotoThumb(photo)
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

@Composable
private fun ConversationMessageRow(
    message: ConversationMessage,
    conversations: AuthoringConversations,
    conversationId: String,
    onRemovePhoto: (ConversationAttachment) -> Unit,
) {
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
            content = message.content,
            thinking = message.thinking,
        )
        ConversationRole.NOTICE -> NoticeBubble(message.content)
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
                    if (content.isNotBlank()) Spacer(Modifier.height(8.dp))
                }
                if (content.isNotBlank()) {
                    MarkdownContent(content)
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

@Composable
private fun NoticeBubble(text: String) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
    }
}

@Composable
private fun PendingDashboardCard(
    candidate: PendingDashboard,
    busy: Boolean,
    onPreview: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    modifier = Modifier.size(32.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.18f),
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(R.drawable.ic_dashboard),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    "Dashboard \"${candidate.suggestedName}\" is ready to preview.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) { Text("Dismiss") }
                Spacer(Modifier.width(4.dp))
                Button(onClick = onPreview, enabled = !busy) { Text("Preview…") }
            }
        }
    }
}

@Composable
private fun DashboardSourcePickerDialog(
    donors: List<LibraryEntry>,
    busy: Boolean,
    message: String?,
    onStage: (String) -> Unit,
    onImport: () -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedId by remember(donors) { mutableStateOf(donors.firstOrNull()?.id) }
    val choice = DashboardPasteUi.sourceChoice(donors)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Channels source") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                when (choice) {
                    is DashboardPasteUi.SourceChoice.None -> {
                        RevealOnMount {
                            Column {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                ) {
                                    Text(
                                        PastedDashboards.NO_SOURCE_MESSAGE,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                Button(onClick = onImport, enabled = !busy) { Text("Import") }
                            }
                        }
                    }
                    is DashboardPasteUi.SourceChoice.Single -> {
                        SourceRow(choice.entry, selected = true, onClick = {})
                        Spacer(Modifier.height(8.dp))
                        Button(
                            enabled = !busy,
                            onClick = { onStage(choice.entry.id) },
                        ) { Text(if (busy) "Staging…" else "Preview") }
                    }
                    is DashboardPasteUi.SourceChoice.Many -> {
                        choice.entries.forEach { entry ->
                            SourceRow(
                                entry = entry,
                                selected = entry.id == selectedId,
                                onClick = { selectedId = entry.id },
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Button(
                            enabled = !busy && selectedId != null,
                            onClick = { selectedId?.let(onStage) },
                        ) { Text(if (busy) "Staging…" else "Preview") }
                    }
                }
                AnimatedVisibility(
                    visible = choice is DashboardPasteUi.SourceChoice.None && busy,
                    enter = fadeIn(tween(durationMillis = 160)),
                    exit = fadeOut(tween(durationMillis = 100)),
                ) {
                    Text(
                        "Importing…",
                        modifier = Modifier.padding(top = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                var lastMessage by remember { mutableStateOf<String?>(null) }
                if (message != null) lastMessage = message
                AnimatedVisibility(
                    visible = message != null,
                    enter = fadeIn(tween(durationMillis = 160)) + expandVertically(
                        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                    ),
                    exit = fadeOut(tween(durationMillis = 100)) + shrinkVertically(
                        animationSpec = tween(durationMillis = 160, easing = FastOutLinearInEasing),
                    ),
                ) {
                    lastMessage?.let { text ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ) {
                            Text(
                                text,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
        },
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 6.dp,
    )
}
