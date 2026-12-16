package dev.gyattodash.app

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.LlmProviderConfig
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
    val selectedDonorId: String? = null,
    val busy: Boolean = false,
    val message: String? = null,
    val messageIsError: Boolean = true,
)

/** The tap-preview channels-source picker state for a historical dashboard. */
internal data class DesignTapSourcePickerState(
    val document: DesignDocument,
    val target: ConversationTarget,
    val donors: List<LibraryEntry>,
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
    val fromPreview: Boolean,
)

private data class CardExport(
    val name: String,
    val text: String,
    val fileName: String,
    val isDashboard: Boolean,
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
 * State and actions behind the AI chat's **design cards** (Ticket C):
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
                        stageReadOnlyPreview(request.document, request.donorId)
                    }
                    is DesignTapRequest.DashboardChooseSource -> {
                        tapSourcePicker = DesignTapSourcePickerState(
                            document = request.document,
                            target = targetSnapshot,
                            donors = request.sources,
                        )
                    }
                    is DesignTapRequest.DashboardImportSource -> {
                        tapSourcePicker = DesignTapSourcePickerState(
                            document = request.document,
                            target = targetSnapshot,
                            donors = emptyList(),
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
        donorId: String,
    ): Boolean {
        val result = withContext(Dispatchers.IO) {
            runCatching { store.stagePasted(document.json, donorId) }.getOrElse { error ->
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

    fun onTapPickerStage(donorId: String) {
        val picker = tapSourcePicker ?: return
        if (picker.busy) return
        tapSourcePicker = picker.copy(busy = true, message = null)
        scope.launch {
            stageReadOnlyPreview(picker.document, donorId)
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
                donors = sources,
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
                        fromPreview = true,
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
                    shareExportedFile(context, outcome.file, name, "Share dashboard")
                }.onSuccess {
                    unresolvedMessage(name, outcome.unresolved)?.let { message ->
                        readOnlyMessage = message
                        readOnlyMessageIsError = false
                    }
                }.onFailure { error ->
                    Diag.event("export", "sharing \"$name\" failed: ${error.message}")
                    readOnlyMessage = "The preview could not be shared: ${error.message}"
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
            val linkedDonor = (request as? DesignSaveRequest.Dashboard)?.donorId
            val firstSource = (request as? DesignSaveRequest.Dashboard)
                ?.sources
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
                selectedDonorId = linkedDonor ?: firstSource,
            )
        }
    }

    fun onSaveSheetNameChange(value: String) {
        val sheet = saveSheet ?: return
        if (sheet.busy) return
        saveSheet = sheet.copy(enteredName = value, message = null)
    }

    fun onSaveSheetDonorSelected(id: String) {
        val sheet = saveSheet ?: return
        if (sheet.busy) return
        saveSheet = sheet.copy(selectedDonorId = id, message = null)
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
                else -> current.selectedDonorId
            }
            val selected = recomputed.donorId
                ?: recomputed.sources.firstOrNull { it.id == preferred }?.id
                ?: recomputed.sources.firstOrNull()?.id
            val message = when (result) {
                is ImportResult.Ok -> null
                is ImportResult.Failed -> result.message
                is ImportResult.NeedsDecision ->
                    "That dashboard is already installed and can be used as a channels source."
                null -> "The dashboard could not be imported."
            }
            saveSheet = current.copy(
                request = recomputed,
                selectedDonorId = selected,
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
        val donorId = request.donorId ?: sheet.selectedDonorId
        if (donorId == null) {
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
                when (val staged = store.stagePasted(request.document.json, donorId)) {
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
                    onLibraryChanged()
                    onOpenDashboard(entry.id)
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
                val name = DesignCardExport.exportName(document, document.name)
                CardExport(
                    name = name,
                    text = DesignCardExport.json(document, name),
                    fileName = DesignCardExport.fileName(document, name),
                    isDashboard = document.kind == ConversationTargetKind.DASHBOARD,
                )
            }
            if (export == null) {
                onNotice("This design could not be saved.")
                return@launch
            }
            requestDeviceSave(
                pending = PendingPreviewExport(name = export.name, text = export.text),
                fileName = export.fileName,
                fromPreview = false,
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
                val name = DesignCardExport.exportName(document, document.name)
                val fileName = DesignCardExport.fileName(document, name)
                val text = DesignCardExport.json(document, name)
                val written = runCatching { writeGaugeShareFile(context, fileName, text) }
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
            val chooser = if (export.isDashboard) "Share dashboard" else "Share gauge"
            runCatching { shareExportedFile(context, export.file, export.name, chooser) }
                .onFailure { error ->
                    Diag.event("export", "sharing \"${export.name}\" failed: ${error.message}")
                    onNotice("The design could not be shared: ${error.message}")
                }
        }
    }

    private fun requestDeviceSave(
        pending: PendingPreviewExport,
        fileName: String,
        fromPreview: Boolean,
    ) {
        pendingDeviceSave = PendingCardDeviceSave(pending = pending, fromPreview = fromPreview)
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
        if (pending?.fromPreview == true && readOnlyStaged != null) {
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
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    writeTextToDocument(context.contentResolver, uri, pending.pending.text)
                }
            }
            saved.onSuccess {
                Diag.event("export", "saved \"${pending.pending.name}\" to $uri")
                val message = unresolvedMessage(
                    pending.pending.name,
                    pending.pending.unresolved,
                ) ?: "Saved \"${pending.pending.name}\"."
                if (pending.fromPreview && readOnlyStaged != null) {
                    readOnlyMessage = message
                    readOnlyMessageIsError = false
                } else {
                    onNotice(message)
                }
            }.onFailure { error ->
                Diag.event("export", "saving \"${pending.pending.name}\" failed: ${error.message}")
                val message = "The preview could not be saved: ${error.message}"
                if (pending.fromPreview && readOnlyStaged != null) {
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

/** The chat's compact Material design card: glyph, name and Gauge/Dashboard. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AssistantDesignCard(
    card: DesignCard,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onTap,
                onLongClick = onLongPress,
                onClickLabel = "Preview ${card.kindLabel}",
                onLongClickLabel = "Design actions",
            ),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painterResource(
                            if (card.kind == ConversationTargetKind.DASHBOARD) {
                                R.drawable.ic_dashboard
                            } else {
                                R.drawable.ic_auto_awesome
                            },
                        ),
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    card.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    card.kindLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DesignCardActionSheet(
    card: DesignCard,
    onDismiss: () -> Unit,
    onAction: (DesignCardAction) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
        ) {
            Text("Design actions", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                "${card.kindLabel} · ${card.name}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            for (item in DesignCardMenu.items) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onAction(item.action) }
                        .padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val tint = MaterialTheme.colorScheme.onSurfaceVariant
                    when (item.action) {
                        DesignCardAction.SaveToLibrary -> Icon(
                            Icons.Filled.Add,
                            contentDescription = null,
                            tint = tint,
                        )
                        DesignCardAction.SaveToDevice -> Icon(
                            painterResource(R.drawable.ic_save),
                            contentDescription = null,
                            tint = tint,
                        )
                        DesignCardAction.Share -> Icon(
                            Icons.Filled.Share,
                            contentDescription = null,
                            tint = tint,
                        )
                    }
                    Spacer(Modifier.width(16.dp))
                    Text(item.label, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DesignSaveToLibrarySheet(
    sheet: DesignSaveSheetState,
    onNameChange: (String) -> Unit,
    onSelectDonor: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onImport: () -> Unit,
) {
    val kindLabel = if (sheet.document.kind == ConversationTargetKind.DASHBOARD) {
        "Dashboard"
    } else {
        "Gauge"
    }
    val fallbackName = when (val request = sheet.request) {
        is DesignSaveRequest.Gauge -> request.defaultName
        is DesignSaveRequest.Dashboard -> request.defaultName
    }
    ModalBottomSheet(
        onDismissRequest = { if (!sheet.busy) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Text("Save to library", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                "$kindLabel · Saving creates a new library entry.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = sheet.enteredName,
                onValueChange = onNameChange,
                modifier = Modifier.fillMaxWidth(),
                enabled = !sheet.busy,
                singleLine = true,
                label = { Text("Name") },
                supportingText = { Text("Leave blank to use \"$fallbackName\".") },
            )
            val request = sheet.request
            if (request is DesignSaveRequest.Dashboard && request.donorId == null) {
                if (request.importMessage != null) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Text(
                            request.importMessage,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = onImport, enabled = !sheet.busy) { Text("Import") }
                } else {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Channels source",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(Modifier.height(6.dp))
                    for (entry in request.sources) {
                        SourceRow(
                            entry = entry,
                            selected = entry.id == sheet.selectedDonorId,
                            onClick = {
                                if (!sheet.busy) onSelectDonor(entry.id)
                            },
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                }
            } else if (request is DesignSaveRequest.Dashboard) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Uses this conversation's linked channels source.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            sheet.message?.let { message ->
                Spacer(Modifier.height(8.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (sheet.messageIsError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss, enabled = !sheet.busy) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = onConfirm, enabled = !sheet.busy) {
                    if (sheet.busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Saving…")
                    } else {
                        Text("Save to library")
                    }
                }
            }
        }
    }
}

/** The design-card overlays: long-press sheet, save confirmation and source picker. */
@Composable
internal fun DesignCardOverlays(controller: DesignCardController) {
    val deviceSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri -> controller.onDeviceSaveResult(uri) }
    val deviceLaunch = controller.deviceSaveLaunch
    if (deviceLaunch != null) {
        LaunchedEffect(deviceLaunch.id) {
            val launched = runCatching { deviceSaver.launch(deviceLaunch.fileName) }
            controller.onDeviceSaveLaunchConsumed(deviceLaunch.id)
            launched.onFailure { error ->
                controller.onDeviceSavePickerFailed(deviceLaunch.id, error)
            }
        }
    }
    val importMimeTypes = arrayOf(
        "application/json",
        "application/octet-stream",
        "text/plain",
        "*/*",
    )
    val tapImport = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> controller.onTapPickerImport(uri) }
    val saveImport = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> controller.onSaveSheetImport(uri) }

    controller.actionSheetMessage?.let { message ->
        val card = remember(message.id, message.content, message.candidate) {
            DesignCardMapper.forMessage(message)
        }
        if (card != null) {
            DesignCardActionSheet(
                card = card,
                onDismiss = { controller.dismissActionSheet() },
                onAction = { action ->
                    routeDesignCardAction(
                        action = action,
                        saveToLibrary = { controller.chooseSaveToLibrary() },
                        saveToDevice = { controller.saveToDevice() },
                        share = { controller.share() },
                    )
                },
            )
        }
    }

    controller.saveSheet?.let { sheet ->
        DesignSaveToLibrarySheet(
            sheet = sheet,
            onNameChange = { controller.onSaveSheetNameChange(it) },
            onSelectDonor = { controller.onSaveSheetDonorSelected(it) },
            onDismiss = { controller.dismissSaveSheet() },
            onConfirm = { controller.confirmSaveToLibrary() },
            onImport = { saveImport.launch(importMimeTypes) },
        )
    }

    controller.tapSourcePicker?.let { picker ->
        DashboardSourcePickerDialog(
            donors = picker.donors,
            busy = picker.busy,
            message = picker.message,
            onStage = { donorId -> controller.onTapPickerStage(donorId) },
            onImport = { tapImport.launch(importMimeTypes) },
            onDismiss = { controller.dismissTapPicker() },
        )
    }
}

@Composable
private fun ReadOnlyPreviewHeader(
    name: String,
    busy: Boolean,
    tab: PreviewTab,
    onSelectTab: (PreviewTab) -> Unit,
    onBack: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, enabled = !busy) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to chat",
                )
            }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "Preview — read-only",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        TabRow(
            selectedTabIndex = tab.ordinal,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            PreviewTab.entries.forEach { item ->
                Tab(
                    selected = tab == item,
                    onClick = { onSelectTab(item) },
                    text = { Text(item.label) },
                )
            }
        }
    }
}

/**
 * A historical dashboard design card's read-only staged preview: the normal
 * dashboard surface read-only with Back = discard, a test-signal toggle and
 * Save to device / Share, plus Rendered / Code tabs (the raw reply JSON).
 */
@Composable
internal fun ReadOnlyStagedDashboardPreview(
    state: ReadOnlyStagedPreviewState,
    store: LibraryStore,
    settings: Settings,
    onSettings: (Settings) -> Unit,
    authoringConfig: LlmProviderConfig,
    onAuthoringConfig: (LlmProviderConfig) -> Unit,
    message: String?,
    messageIsError: Boolean,
    busy: Boolean,
    onSaveToDevice: () -> Unit,
    onShare: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val stagedId = state.staged.stagedId
    var tab by rememberSaveable(stagedId) { mutableStateOf(PreviewTab.Rendered) }
    var codeCollapsed by rememberSaveable(stagedId) { mutableStateOf(false) }
    val opened = remember(stagedId) { store.open(stagedId) }
    val name = DesignCardExport.exportName(state.document, state.document.name)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        DashboardScreen(
            entry = state.staged.entry.copy(name = name),
            bundle = (opened as? OpenResult.Ready)?.bundle,
            bundleJson = (opened as? OpenResult.Ready)?.bundleJson,
            openError = (opened as? OpenResult.Unreadable)?.message,
            store = store,
            settings = settings,
            onSettings = onSettings,
            authoringConfig = authoringConfig,
            onAuthoringConfig = onAuthoringConfig,
            onBack = onBack,
            preview = StagedPreviewUi(
                warnings = state.staged.warnings,
                busy = busy,
                message = message,
                onAccept = {},
                onDiscard = onBack,
                messageIsError = messageIsError,
                onSaveToDevice = onSaveToDevice,
                onShare = onShare,
                readOnly = true,
            ),
        )
        Surface(
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
        ) {
            ReadOnlyPreviewHeader(
                name = name,
                busy = busy,
                tab = tab,
                onSelectTab = { tab = it },
                onBack = onBack,
            )
        }
        if (tab == PreviewTab.Code) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent()
                            }
                        }
                    },
                color = MaterialTheme.colorScheme.background,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding(),
                ) {
                    ReadOnlyPreviewHeader(
                        name = name,
                        busy = busy,
                        tab = tab,
                        onSelectTab = { tab = it },
                        onBack = onBack,
                    )
                    Spacer(Modifier.height(8.dp))
                    PreviewCodePane(
                        text = state.document.json,
                        collapsed = codeCollapsed,
                        onToggleCollapse = { codeCollapsed = !codeCollapsed },
                        onCopy = {
                            clipboard.setText(AnnotatedString(state.document.json))
                            Toast.makeText(context, "Copied JSON.", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}
