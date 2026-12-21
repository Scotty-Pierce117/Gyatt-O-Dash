package dev.gyattodash.app

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import dev.gyattodash.decoder.EcuDefinition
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
    val enteredName: String,
    val busy: Boolean = false,
    val message: String? = null,
    val messageIsError: Boolean = true,
    /** Validation refusal for the inline Ask AI to fix action; null for local errors. */
    val refusal: ConversationRefusal? = null,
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

    data class Failed(val failure: DesignSaveFailure) : DashboardLibrarySaveOutcome
}

private sealed interface GaugeLibrarySaveOutcome {
    data class Accepted(val entry: GaugeLibrary.Entry) : GaugeLibrarySaveOutcome

    data class Failed(val failure: DesignSaveFailure) : GaugeLibrarySaveOutcome
}

/**
 * State and actions behind the AI chat's **design cards** (Spec #93): tap →
 * read-only preview; long-press → Save to library / Save to device / Share.
 * All extraction and validation run on [Dispatchers.IO]; dashboard actions
 * validate and stage against the one active ECU definition (Spec #98 Ticket C).
 * Viewing never writes a library entry and cleans its staged preview on Back.
 */
internal class DesignCardController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val store: LibraryStore,
    private val conversations: AuthoringConversations,
    private val activeDefinitionId: () -> String?,
    private val onOpenDefinitions: () -> Unit,
    private val conversationId: () -> String?,
    private val onConversationUpdated: (Conversation) -> Unit,
    private val onNotice: (String) -> Unit,
    private val onLibraryChanged: () -> Unit,
    private val onOpenDashboard: (String) -> Unit,
) {
    var actionSheetMessage by mutableStateOf<ConversationMessage?>(null)
        private set

    var saveSheet by mutableStateOf<DesignSaveSheetState?>(null)
        private set

    /** The add/choose-definition prompt when a dashboard card is blocked. */
    var blockedPrompt by mutableStateOf<String?>(null)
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

    private suspend fun currentActiveDefinition(): EcuDefinition? = withContext(Dispatchers.IO) {
        runCatching { store.activeDefinition(activeDefinitionId()) }.getOrNull()
    }

    fun longPress(message: ConversationMessage) {
        actionSheetMessage = message
    }

    fun dismissActionSheet() {
        actionSheetMessage = null
    }

    fun openDefinitions() {
        if (saveSheet?.busy == true) return
        blockedPrompt = null
        saveSheet = null
        onOpenDefinitions()
    }

    fun dismissBlockedPrompt() {
        blockedPrompt = null
    }

    fun tap(message: ConversationMessage) {
        if (tapOpening || readOnlyStaged != null) return
        tapOpening = true
        scope.launch {
            try {
                val document = withContext(Dispatchers.IO) {
                    DesignCardDocuments.resolve(message.content, message.candidate)
                }
                if (document == null) {
                    val refusal = withContext(Dispatchers.IO) {
                        AuthoringRefusalFlow.cardRevalidationRefusal(message)
                    }
                    if (refusal != null) {
                        if (!persistRefusalNotice(refusal)) {
                            onNotice(AuthoringRefusal.noticeText(refusal.error))
                        }
                    } else {
                        onNotice("This design could not be opened.")
                    }
                    return@launch
                }
                val active = if (document.kind == ConversationTargetKind.DASHBOARD) {
                    currentActiveDefinition()
                } else {
                    null
                }
                when (val request = DesignCardFlow.tapRequest(document, active)) {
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
                        stageReadOnlyPreview(request.document)
                    }
                    is DesignTapRequest.DashboardBlocked -> {
                        blockedPrompt = request.message
                    }
                }
            } finally {
                tapOpening = false
            }
        }
    }

    private suspend fun stageReadOnlyPreview(document: DesignDocument): Boolean {
        val result = withContext(Dispatchers.IO) {
            runCatching { store.stagePasted(document.json, activeDefinitionId()) }.getOrElse { error ->
                StageResult.Refused(
                    error.message ?: "The dashboard could not be staged.",
                    StageResult.RefusalReason.LocalFailure,
                )
            }
        }
        return when (result) {
            is StageResult.Ok -> {
                blockedPrompt = null
                readOnlyMessage = null
                readOnlyMessageIsError = true
                readOnlyBusy = false
                readOnlyStaged = ReadOnlyStagedPreviewState(document, result.staged)
                true
            }
            is StageResult.Refused -> {
                when (val surface = AuthoringRefusalFlow.classifyStageRefusal(result)) {
                    is StageRefusalSurface.DefinitionPrompt -> blockedPrompt = surface.message
                    is StageRefusalSurface.Refusal -> {
                        if (!persistRefusalNotice(surface.refusal)) {
                            onNotice(AuthoringRefusal.noticeText(surface.refusal.error))
                        }
                    }
                    is StageRefusalSurface.PlainNotice -> onNotice(surface.message)
                }
                false
            }
        }
    }

    /**
     * Persists a **refusal notice** into the active conversation so **Ask AI
     * to fix** survives reopening; falls back to the caller's plain notice
     * when no conversation can be written.
     */
    private suspend fun persistRefusalNotice(refusal: ConversationRefusal): Boolean {
        val id = conversationId() ?: return false
        val updated = withContext(Dispatchers.IO) {
            runCatching {
                conversations.appendMessage(
                    id,
                    ConversationRole.NOTICE,
                    AuthoringRefusal.noticeText(refusal.error),
                    refusal = refusal,
                )
            }.getOrNull()
        } ?: return false
        onConversationUpdated(updated)
        return true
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
        scope.launch {
            val document = withContext(Dispatchers.IO) {
                DesignCardDocuments.resolve(message.content, message.candidate)
            }
            if (document == null) {
                onNotice("This design could not be read.")
                return@launch
            }
            val active = if (document.kind == ConversationTargetKind.DASHBOARD) {
                currentActiveDefinition()
            } else {
                null
            }
            val request = DesignCardFlow.saveRequest(document, active)
            val defaultName = when (request) {
                is DesignSaveRequest.Gauge -> request.defaultName
                is DesignSaveRequest.Dashboard -> request.defaultName
            }
            saveSheet = DesignSaveSheetState(
                document = document,
                request = request,
                enteredName = defaultName,
            )
        }
    }

    fun onSaveSheetNameChange(value: String) {
        val sheet = saveSheet ?: return
        if (sheet.busy) return
        saveSheet = DesignSaveSheetLogic.nameChanged(sheet, value)
    }

    fun dismissSaveSheet() {
        val sheet = saveSheet ?: return
        if (sheet.busy) return
        saveSheet = null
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
        saveSheet = DesignSaveSheetLogic.started(sheet)
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val finalJson = AuthoringAccept.renameGaugeJson(request.document.json, name)
                when (val checked = GaugeLibrary.validateText(finalJson)) {
                    is GaugeLibrary.TextCheck.Refused -> GaugeLibrarySaveOutcome.Failed(
                        DesignSaveSheetLogic.gaugeValidation(checked.message),
                    )
                    is GaugeLibrary.TextCheck.Ok -> runCatching {
                        when (val imported = store.importPaletteGaugeText(finalJson)) {
                            is GaugeLibrary.Outcome.Ok ->
                                GaugeLibrarySaveOutcome.Accepted(imported.entry)
                            is GaugeLibrary.Outcome.Refused -> GaugeLibrarySaveOutcome.Failed(
                                DesignSaveSheetLogic.gaugeLocal(imported.message),
                            )
                        }
                    }.getOrElse { error ->
                        GaugeLibrarySaveOutcome.Failed(
                            DesignSaveSheetLogic.gaugeLocal(
                                error.message ?: "The gauge could not be added.",
                            ),
                        )
                    }
                }
            }
            when (outcome) {
                is GaugeLibrarySaveOutcome.Accepted -> {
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
                is GaugeLibrarySaveOutcome.Failed -> {
                    saveSheet = saveSheet?.let {
                        DesignSaveSheetLogic.afterFailure(it, outcome.failure)
                    }
                }
            }
        }
    }

    private fun confirmDashboardSave(
        sheet: DesignSaveSheetState,
        request: DesignSaveRequest.Dashboard,
        name: String,
    ) {
        if (request.blockedMessage != null) {
            saveSheet = sheet.copy(
                message = request.blockedMessage,
                messageIsError = true,
                refusal = null,
            )
            return
        }
        val conversationAt = conversationId()
        saveSheet = DesignSaveSheetLogic.started(sheet)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val staged = runCatching {
                    store.stagePasted(request.document.json, activeDefinitionId())
                }.getOrElse { error ->
                    StageResult.Refused(
                        error.message ?: "The dashboard could not be staged.",
                        StageResult.RefusalReason.LocalFailure,
                    )
                }
                when (staged) {
                    is StageResult.Refused -> DashboardLibrarySaveOutcome.Failed(
                        DesignSaveSheetLogic.dashboardStageRefusal(staged),
                    )
                    is StageResult.Ok -> {
                        when (val accepted = store.acceptStaged(staged.staged, name)) {
                            is AcceptResult.Failed -> {
                                runCatching { store.discardStaged(staged.staged) }
                                DashboardLibrarySaveOutcome.Failed(
                                    DesignSaveSheetLogic.local(accepted.message),
                                )
                            }
                            is AcceptResult.Ok -> DashboardLibrarySaveOutcome.Accepted(accepted.entry)
                        }
                    }
                }
            }
            when (result) {
                is DashboardLibrarySaveOutcome.Failed -> {
                    saveSheet = saveSheet?.let {
                        DesignSaveSheetLogic.afterFailure(it, result.failure)
                    }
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
        blockedPrompt = null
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
    activeDefinitionId: () -> String?,
    onOpenDefinitions: () -> Unit,
    conversationId: () -> String?,
    onConversationUpdated: (Conversation) -> Unit,
    onNotice: (String) -> Unit,
    onLibraryChanged: () -> Unit,
    onOpenDashboard: (String) -> Unit,
): DesignCardController {
    val latestActiveDefinitionId = rememberUpdatedState(activeDefinitionId)
    val latestOnOpenDefinitions = rememberUpdatedState(onOpenDefinitions)
    val latestConversationId = rememberUpdatedState(conversationId)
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
            activeDefinitionId = { latestActiveDefinitionId.value() },
            onOpenDefinitions = { latestOnOpenDefinitions.value() },
            conversationId = { latestConversationId.value() },
            onConversationUpdated = { latestConversationUpdated.value(it) },
            onNotice = { latestNotice.value(it) },
            onLibraryChanged = { latestLibraryChanged.value() },
            onOpenDashboard = { latestOpenDashboard.value(it) },
        )
    }
}
