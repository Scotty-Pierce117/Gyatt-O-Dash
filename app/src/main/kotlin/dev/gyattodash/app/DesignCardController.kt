package dev.gyattodash.app

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import dev.gyattodash.decoder.GaugeLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A dashboard card preview staged read-only under the staging root. */
internal data class ReadOnlyStagedPreviewState(
    val document: DesignDocument,
    val staged: StagedDashboard,
)

/** The long-press Save-to-library confirmation sheet state. */
internal data class DesignSaveSheetState(
    val document: DesignDocument,
    val request: DesignSaveRequest,
    val target: ConversationTarget,
    val enteredName: String,
    val selectedChannelSourceId: String? = null,
    val busy: Boolean = false,
    val message: String? = null,
    val messageIsError: Boolean = true,
)

/** The tap-preview channels-source picker state for a historical dashboard. */
internal data class DesignTapSourcePickerState(
    val document: DesignDocument,
    val target: ConversationTarget,
    val channelSources: List<LibraryEntry>,
    val busy: Boolean = false,
    val message: String? = null,
)

/** One pending CreateDocument launch for the card's non-destructive export. */
internal data class DesignDeviceSaveLaunch(
    val id: Long,
    val fileName: String,
)

private data class PendingCardDeviceSave(
    val pending: PendingPreviewExport,
    val fromReadOnlyPreview: Boolean,
)

private data class CardExport(
    val name: String,
    val text: String,
    val fileName: String,
)

private data class CardShare(
    val name: String,
    val file: java.io.File,
    val isDashboard: Boolean,
)

private sealed interface DashboardLibrarySaveOutcome {
    data class Accepted(val entry: LibraryEntry) : DashboardLibrarySaveOutcome

    data class Refused(val message: String) : DashboardLibrarySaveOutcome
}

/**
 * State and actions behind the AI chat's **design cards** (Spec #93):
 * tap → read-only preview; long-press → Save to library / Save to device /
 * Share. All extraction and validation run on [Dispatchers.IO]; viewing never
 * writes a library entry and cleans its staged preview on Back.
 */
internal class DesignCardController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val store: LibraryStore,
    private val conversations: AuthoringConversations,
    private val conversationId: () -> String?,
    private val target: () -> ConversationTarget,
    private val onConversationUpdated: (Conversation) -> Unit,
    private val onNotice: (String) -> Unit,
    private val onLibraryChanged: () -> Unit,
    private val onOpenDashboard: (String) -> Unit,
) {
    var actionSheetMessage by mutableStateOf<ConversationMessage?>(null)
        private set

    var saveSheet by mutableStateOf<DesignSaveSheetState?>(null)
        private set

    var tapSourcePicker by mutableStateOf<DesignTapSourcePickerState?>(null)
        private set

    var readOnlyStaged by mutableStateOf<ReadOnlyStagedPreviewState?>(null)
        private set

    var readOnlyBusy by mutableStateOf(false)
        private set

    var readOnlyMessage by mutableStateOf<String?>(null)
        private set

    var readOnlyMessageIsError by mutableStateOf(true)
        private set

    var deviceSaveLaunch by mutableStateOf<DesignDeviceSaveLaunch?>(null)
        private set

    private var pendingDeviceSave: PendingCardDeviceSave? = null
    private var saveLaunchId = 0L
    private var tapOpening = false

    fun longPress(message: ConversationMessage) {
        actionSheetMessage = message
    }

    fun dismissActionSheet() {
        actionSheetMessage = null
    }

    fun tap(message: ConversationMessage) {
        if (tapOpening || readOnlyStaged != null) return
        tapOpening = true
        val targetSnapshot = target()
        scope.launch {
            try {
                val document = withContext(Dispatchers.IO) {
                    DesignCardDocuments.resolve(message.content, message.candidate)
                }
                if (document == null) {
                    onNotice("This design could not be opened.")
                    return@launch
                }
                val sources = if (document.kind == ConversationTargetKind.DASHBOARD) {
                    withContext(Dispatchers.IO) {
                        runCatching { store.channelSources() }.getOrDefault(emptyList())
                    }
                } else {
                    emptyList()
                }
                when (val request = DesignCardFlow.tapRequest(document, targetSnapshot, sources)) {
                    is DesignTapRequest.GaugePreview -> {
                        runCatching {
                            context.startActivity(
                                PreviewActivity.readOnlyIntent(
                                    context = context,
                                    gaugeJson = request.document.json,
                                    name = request.document.name,
                                ),
                            )
                        }.onFailure { error ->
                            onNotice("There is no preview window to open: ${error.message}")
                        }
                    }
                    is DesignTapRequest.DashboardStage -> {
                        stageReadOnlyPreview(request.document, request.channelSourceId)
                    }
                    is DesignTapRequest.DashboardChooseSource -> {
                        tapSourcePicker = DesignTapSourcePickerState(
                            document = request.document,
                            target = targetSnapshot,
                            channelSources = request.channelSources,
                        )
                    }
                    is DesignTapRequest.DashboardImportSource -> {
                        tapSourcePicker = DesignTapSourcePickerState(
                            document = request.document,
                            target = targetSnapshot,
                            channelSources = emptyList(),
                        )
                    }
                }
            } finally {
                tapOpening = false
            }
        }
    }

    private suspend fun stageReadOnlyPreview(
        document: DesignDocument,
        channelSourceId: String,
    ): Boolean {
        val result = withContext(Dispatchers.IO) {
            runCatching { store.stagePasted(document.json, channelSourceId) }.getOrElse { error ->
                StageResult.Refused(error.message ?: "The dashboard could not be staged.")
            }
        }
        return when (result) {
            is StageResult.Ok -> {
                tapSourcePicker = null
                readOnlyMessage = null
                readOnlyMessageIsError = true
                readOnlyBusy = false
                readOnlyStaged = ReadOnlyStagedPreviewState(document, result.staged)
                true
            }
            is StageResult.Refused -> {
                val picker = tapSourcePicker
                if (picker != null) {
                    tapSourcePicker = picker.copy(busy = false, message = result.message)
                } else {
                    onNotice(result.message)
                }
                false
            }
        }
    }

    fun onTapPickerStage(channelSourceId: String) {
        val picker = tapSourcePicker ?: return
        if (picker.busy) return
        tapSourcePicker = picker.copy(busy = true, message = null)
        scope.launch {
            stageReadOnlyPreview(picker.document, channelSourceId)
        }
    }

    fun dismissTapPicker() {
        val picker = tapSourcePicker ?: return
        if (picker.busy) return
        tapSourcePicker = null
    }

    fun onTapPickerImport(uri: Uri?) {
        if (uri == null) return
        val picker = tapSourcePicker ?: return
        if (picker.busy) return
        tapSourcePicker = picker.copy(busy = true, message = null)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { store.import(uri, context.contentResolver) }.getOrNull()
            }
            val sources = withContext(Dispatchers.IO) {
                runCatching { store.channelSources() }.getOrDefault(emptyList())
            }
            val current = tapSourcePicker ?: return@launch
            val message = when (result) {
                is ImportResult.Ok -> null
                is ImportResult.Failed -> result.message
                is ImportResult.NeedsDecision ->
                    "That dashboard is already installed and can be used as a channels source."
                null -> "The dashboard could not be imported."
            }
            tapSourcePicker = current.copy(
                channelSources = sources,
                busy = false,
                message = message,
            )
        }
    }

    fun discardReadOnlyStaged() {
        val current = readOnlyStaged ?: return
        if (readOnlyBusy) return
        readOnlyBusy = true
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { store.discardStaged(current.staged) }
            }
            readOnlyBusy = false
            readOnlyStaged = null
            readOnlyMessage = null
            readOnlyMessageIsError = true
        }
    }

    fun saveReadOnlyStagedToDevice() {
        val current = readOnlyStaged ?: return
        if (readOnlyBusy) return
        readOnlyBusy = true
        readOnlyMessage = null
        readOnlyMessageIsError = true
        val name = DesignCardExport.exportName(current.document, current.document.name)
        scope.launch {
            val exported = withContext(Dispatchers.IO) {
                store.exportStagedText(current.staged.stagedId, name)
            }
            when (exported) {
                is StagedExportResult.Failed -> {
                    readOnlyBusy = false
                    readOnlyMessage = exported.message
                    readOnlyMessageIsError = true
                }
                is StagedExportResult.Ok -> {
                    readOnlyBusy = false
                    requestDeviceSave(
                        pending = PendingPreviewExport(
                            name = name,
                            text = exported.export.text,
                            unresolved = exported.export.unresolved,
                        ),
                        fileName = PreviewActionModel.suggestedFileName(
                            PreviewDocumentKind.DASHBOARD,
                            name,
                        ),
                        fromReadOnlyPreview = true,
                    )
                }
            }
        }
    }

    fun shareReadOnlyStaged() {
        val current = readOnlyStaged ?: return
        if (readOnlyBusy) return
        readOnlyBusy = true
        readOnlyMessage = null
        readOnlyMessageIsError = true
        val name = DesignCardExport.exportName(current.document, current.document.name)
        scope.launch {
            val shared = withContext(Dispatchers.IO) {
                runCatching { store.export(current.staged.stagedId, name) }
            }
            readOnlyBusy = false
            shared.onSuccess { outcome ->
                runCatching {
                    shareExportedFile(
                        context,
                        outcome.file,
                        name,
                        shareChooserTitle(PreviewDocumentKind.DASHBOARD),
                    )
                }.onSuccess {
                    unresolvedMessage(name, outcome.unresolved)?.let { message ->
                        readOnlyMessage = message
                        readOnlyMessageIsError = false
                    }
                }.onFailure { error ->
                    Diag.event("export", "sharing \"$name\" failed: ${error.message}")
                    readOnlyMessage = previewShareFailedMessage("preview", error)
                    readOnlyMessageIsError = true
                }
            }.onFailure { error ->
                readOnlyMessage = error.message ?: "The preview could not be exported."
                readOnlyMessageIsError = true
            }
        }
    }

    fun chooseSaveToLibrary() {
        val message = actionSheetMessage ?: return
        actionSheetMessage = null
        val targetSnapshot = target()
        scope.launch {
            val document = withContext(Dispatchers.IO) {
                DesignCardDocuments.resolve(message.content, message.candidate)
            }
            if (document == null) {
                onNotice("This design could not be read.")
                return@launch
            }
            val sources = withContext(Dispatchers.IO) {
                runCatching { store.channelSources() }.getOrDefault(emptyList())
            }
            val request = DesignCardFlow.saveRequest(document, targetSnapshot, sources)
            val linkedSource = (request as? DesignSaveRequest.Dashboard)?.channelSourceId
            val firstSource = (request as? DesignSaveRequest.Dashboard)
                ?.channelSources
                ?.firstOrNull()
                ?.id
            val defaultName = when (request) {
                is DesignSaveRequest.Gauge -> request.defaultName
                is DesignSaveRequest.Dashboard -> request.defaultName
            }
            saveSheet = DesignSaveSheetState(
                document = document,
                request = request,
                target = targetSnapshot,
                enteredName = defaultName,
                selectedChannelSourceId = linkedSource ?: firstSource,
            )
        }
    }

    fun onSaveSheetNameChange(value: String) {
        val sheet = saveSheet ?: return
        if (sheet.busy) return
        saveSheet = sheet.copy(enteredName = value, message = null)
    }

    fun onSaveSheetChannelSourceSelected(id: String) {
        val sheet = saveSheet ?: return
        if (sheet.busy) return
        saveSheet = sheet.copy(selectedChannelSourceId = id, message = null)
    }

    fun dismissSaveSheet() {
        val sheet = saveSheet ?: return
        if (sheet.busy) return
        saveSheet = null
    }

    fun onSaveSheetImport(uri: Uri?) {
        if (uri == null) return
        val sheet = saveSheet ?: return
        if (sheet.busy) return
        saveSheet = sheet.copy(busy = true, message = null, messageIsError = true)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { store.import(uri, context.contentResolver) }.getOrNull()
            }
            val sources = withContext(Dispatchers.IO) {
                runCatching { store.channelSources() }.getOrDefault(emptyList())
            }
            val current = saveSheet ?: return@launch
            val request = current.request
            if (request !is DesignSaveRequest.Dashboard) {
                saveSheet = current.copy(busy = false)
                return@launch
            }
            val recomputed = DesignCardFlow.saveRequest(
                request.document,
                current.target,
                sources,
            ) as DesignSaveRequest.Dashboard
            val preferred = when (result) {
                is ImportResult.Ok -> result.entry.id
                is ImportResult.NeedsDecision -> result.pending.id
                else -> current.selectedChannelSourceId
            }
            val selected = recomputed.channelSourceId
                ?: recomputed.channelSources.firstOrNull { it.id == preferred }?.id
                ?: recomputed.channelSources.firstOrNull()?.id
            val message = when (result) {
                is ImportResult.Ok -> null
                is ImportResult.Failed -> result.message
                is ImportResult.NeedsDecision ->
                    "That dashboard is already installed and can be used as a channels source."
                null -> "The dashboard could not be imported."
            }
            saveSheet = current.copy(
                request = recomputed,
                selectedChannelSourceId = selected,
                busy = false,
                message = message,
                messageIsError = result is ImportResult.Failed || result == null,
            )
        }
    }

    fun confirmSaveToLibrary() {
        val sheet = saveSheet ?: return
        if (sheet.busy) return
        val request = sheet.request
        val name = DesignLibrarySave.effectiveName(request, sheet.enteredName)
        when (request) {
            is DesignSaveRequest.Gauge -> confirmGaugeSave(sheet, request, name)
            is DesignSaveRequest.Dashboard -> confirmDashboardSave(sheet, request, name)
        }
    }

    private fun confirmGaugeSave(
        sheet: DesignSaveSheetState,
        request: DesignSaveRequest.Gauge,
        name: String,
    ) {
        val conversationAt = conversationId()
        saveSheet = sheet.copy(busy = true, message = null, messageIsError = true)
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val finalJson = AuthoringAccept.renameGaugeJson(request.document.json, name)
                when (val checked = GaugeLibrary.validateText(finalJson)) {
                    is GaugeLibrary.TextCheck.Refused ->
                        GaugeLibrary.Outcome.Refused(checked.message)
                    is GaugeLibrary.TextCheck.Ok -> runCatching {
                        store.importPaletteGaugeText(finalJson)
                    }.getOrElse { error ->
                        GaugeLibrary.Outcome.Refused(
                            error.message ?: "The gauge could not be added.",
                        )
                    }
                }
            }
            when (outcome) {
                is GaugeLibrary.Outcome.Ok -> {
                    val entry = outcome.entry
                    val updated = withContext(Dispatchers.IO) {
                        bindAcceptedConversation(
                            conversationAt = conversationAt,
                            kind = ConversationTargetKind.GAUGE,
                            entryId = entry.id,
                            entryName = entry.name,
                            designJson = entry.document.toString(),
                            notice = DesignLibrarySave.notice(
                                ConversationTargetKind.GAUGE,
                                entry.name,
                            ),
                        )
                    }
                    saveSheet = null
                    if (updated != null) {
                        onConversationUpdated(updated)
                    } else {
                        onNotice(
                            DesignLibrarySave.notice(ConversationTargetKind.GAUGE, entry.name),
                        )
                    }
                    val effects = LibrarySavePolicy.afterGaugeSaved()
                    if (effects.refreshLibrary) onLibraryChanged()
                    effects.openDashboardId?.let(onOpenDashboard)
                }
                is GaugeLibrary.Outcome.Refused -> {
                    saveSheet = saveSheet?.copy(
                        busy = false,
                        message = "The gauge was refused: ${outcome.message}",
                        messageIsError = true,
                    )
                }
            }
        }
    }

    private fun confirmDashboardSave(
        sheet: DesignSaveSheetState,
        request: DesignSaveRequest.Dashboard,
        name: String,
    ) {
        val channelSourceId = request.channelSourceId ?: sheet.selectedChannelSourceId
        if (channelSourceId == null) {
            saveSheet = sheet.copy(
                message = request.importMessage ?: "Choose a channels source.",
                messageIsError = true,
            )
            return
        }
        val conversationAt = conversationId()
        saveSheet = sheet.copy(busy = true, message = null, messageIsError = true)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                when (val staged = store.stagePasted(request.document.json, channelSourceId)) {
                    is StageResult.Refused -> DashboardLibrarySaveOutcome.Refused(staged.message)
                    is StageResult.Ok -> {
                        when (val accepted = store.acceptStaged(staged.staged, name)) {
                            is AcceptResult.Failed -> {
                                runCatching { store.discardStaged(staged.staged) }
                                DashboardLibrarySaveOutcome.Refused(accepted.message)
                            }
                            is AcceptResult.Ok -> DashboardLibrarySaveOutcome.Accepted(accepted.entry)
                        }
                    }
                }
            }
            when (result) {
                is DashboardLibrarySaveOutcome.Refused -> {
                    saveSheet = saveSheet?.copy(
                        busy = false,
                        message = result.message,
                        messageIsError = true,
                    )
                }
                is DashboardLibrarySaveOutcome.Accepted -> {
                    val entry = result.entry
                    val updated = withContext(Dispatchers.IO) {
                        val bundleJson = (store.open(entry.id) as? OpenResult.Ready)?.bundleJson
                        bindAcceptedConversation(
                            conversationAt = conversationAt,
                            kind = ConversationTargetKind.DASHBOARD,
                            entryId = entry.id,
                            entryName = entry.name,
                            designJson = bundleJson,
                            notice = DesignLibrarySave.notice(
                                ConversationTargetKind.DASHBOARD,
                                entry.name,
                            ),
                        )
                    }
                    saveSheet = null
                    if (updated != null) {
                        onConversationUpdated(updated)
                    } else {
                        onNotice(
                            DesignLibrarySave.notice(ConversationTargetKind.DASHBOARD, entry.name),
                        )
                    }
                    val effects = LibrarySavePolicy.afterDashboardSaved(entry.id)
                    if (effects.refreshLibrary) onLibraryChanged()
                    effects.openDashboardId?.let(onOpenDashboard)
                }
            }
        }
    }

    private fun bindAcceptedConversation(
        conversationAt: String?,
        kind: ConversationTargetKind,
        entryId: String,
        entryName: String,
        designJson: String?,
        notice: String,
    ): Conversation? {
        val id = conversationAt ?: return null
        var conv = conversations.load(id) ?: return null
        conv = conv.copy(
            target = AuthoringLineage.bindAccepted(
                existing = conv.target,
                kind = kind,
                entryId = entryId,
                entryName = entryName,
                designJson = designJson,
            ),
        )
        conversations.save(conv)
        return conversations.appendMessage(id, ConversationRole.NOTICE, notice) ?: conv
    }

    fun saveToDevice() {
        val message = actionSheetMessage ?: return
        actionSheetMessage = null
        scope.launch {
            val export = withContext(Dispatchers.IO) {
                val document = DesignCardDocuments.resolve(message.content, message.candidate)
                    ?: return@withContext null
                val name = DesignCardExport.exportName(document, null)
                CardExport(
                    name = name,
                    text = DesignCardExport.json(document, null),
                    fileName = DesignCardExport.fileName(document, null),
                )
            }
            if (export == null) {
                onNotice("This design could not be saved.")
                return@launch
            }
            requestDeviceSave(
                pending = PendingPreviewExport(name = export.name, text = export.text),
                fileName = export.fileName,
                fromReadOnlyPreview = false,
            )
        }
    }

    fun share() {
        val message = actionSheetMessage ?: return
        actionSheetMessage = null
        scope.launch {
            val export = withContext(Dispatchers.IO) {
                val document = DesignCardDocuments.resolve(message.content, message.candidate)
                    ?: return@withContext null
                val name = DesignCardExport.exportName(document, null)
                val fileName = DesignCardExport.fileName(document, null)
                val text = DesignCardExport.json(document, null)
                val written = runCatching { writeShareExportFile(context, fileName, text) }
                written.getOrNull()?.let { file ->
                    CardShare(
                        name = name,
                        file = file,
                        isDashboard = document.kind == ConversationTargetKind.DASHBOARD,
                    )
                }
            }
            if (export == null) {
                onNotice("This design could not be shared.")
                return@launch
            }
            val chooser = if (export.isDashboard) {
                shareChooserTitle(PreviewDocumentKind.DASHBOARD)
            } else {
                shareChooserTitle(PreviewDocumentKind.GAUGE)
            }
            runCatching { shareExportedFile(context, export.file, export.name, chooser) }
                .onFailure { error ->
                    Diag.event("export", "sharing \"${export.name}\" failed: ${error.message}")
                    onNotice(previewShareFailedMessage("design", error))
                }
        }
    }

    private fun requestDeviceSave(
        pending: PendingPreviewExport,
        fileName: String,
        fromReadOnlyPreview: Boolean,
    ) {
        pendingDeviceSave = PendingCardDeviceSave(
            pending = pending,
            fromReadOnlyPreview = fromReadOnlyPreview,
        )
        saveLaunchId += 1
        deviceSaveLaunch = DesignDeviceSaveLaunch(id = saveLaunchId, fileName = fileName)
    }

    fun onDeviceSaveLaunchConsumed(id: Long) {
        if (deviceSaveLaunch?.id == id) deviceSaveLaunch = null
    }

    fun onDeviceSavePickerFailed(id: Long, error: Throwable?) {
        if (deviceSaveLaunch?.id == id) deviceSaveLaunch = null
        val pending = pendingDeviceSave
        pendingDeviceSave = null
        val text = "There is no file picker to save the design: ${error?.message}"
        if (pending?.fromReadOnlyPreview == true && readOnlyStaged != null) {
            readOnlyMessage = text
            readOnlyMessageIsError = true
        } else {
            onNotice(text)
        }
    }

    fun onDeviceSaveResult(uri: Uri?) {
        val pending = pendingDeviceSave
        pendingDeviceSave = null
        if (uri == null) return
        if (pending == null) {
            onNotice("The export was interrupted before it could be written. Save the design again.")
            return
        }
        scope.launch {
            val saved = writePreviewExportToUri(context.contentResolver, uri, pending.pending)
            saved.onSuccess {
                val message = previewSavedMessage(pending.pending)
                if (pending.fromReadOnlyPreview && readOnlyStaged != null) {
                    readOnlyMessage = message
                    readOnlyMessageIsError = false
                } else {
                    onNotice(message)
                }
            }.onFailure { error ->
                val message = previewSaveFailedMessage("preview", error)
                if (pending.fromReadOnlyPreview && readOnlyStaged != null) {
                    readOnlyMessage = message
                    readOnlyMessageIsError = true
                } else {
                    onNotice(message)
                }
            }
        }
    }

    fun dispose() {
        actionSheetMessage = null
        saveSheet = null
        tapSourcePicker = null
        val current = readOnlyStaged
        readOnlyStaged = null
        if (current != null) {
            runCatching { store.discardStaged(current.staged) }
        }
    }
}

/** Remembers the controller with the chat's latest conversation/target state. */
@Composable
internal fun rememberDesignCardController(
    context: Context,
    scope: CoroutineScope,
    store: LibraryStore,
    conversations: AuthoringConversations,
    conversationId: () -> String?,
    target: () -> ConversationTarget,
    onConversationUpdated: (Conversation) -> Unit,
    onNotice: (String) -> Unit,
    onLibraryChanged: () -> Unit,
    onOpenDashboard: (String) -> Unit,
): DesignCardController {
    val latestConversationId = rememberUpdatedState(conversationId)
    val latestTarget = rememberUpdatedState(target)
    val latestConversationUpdated = rememberUpdatedState(onConversationUpdated)
    val latestNotice = rememberUpdatedState(onNotice)
    val latestLibraryChanged = rememberUpdatedState(onLibraryChanged)
    val latestOpenDashboard = rememberUpdatedState(onOpenDashboard)
    return remember(context, store, conversations, scope) {
        DesignCardController(
            context = context,
            scope = scope,
            store = store,
            conversations = conversations,
            conversationId = { latestConversationId.value() },
            target = { latestTarget.value() },
            onConversationUpdated = { latestConversationUpdated.value(it) },
            onNotice = { latestNotice.value(it) },
            onLibraryChanged = { latestLibraryChanged.value() },
            onOpenDashboard = { latestOpenDashboard.value(it) },
        )
    }
}
