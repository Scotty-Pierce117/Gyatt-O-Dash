package dev.gyattodash.app

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.GaugeFamilies
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.PaletteDraft
import dev.gyattodash.decoder.PaletteExpansion
import dev.gyattodash.decoder.PalettePreview
import dev.gyattodash.decoder.PaletteSection
import dev.gyattodash.decoder.PaletteSelect
import dev.gyattodash.decoder.PaletteSelection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

/**
 * The catalogue column's **+** popup options (issue #72): the two ways a gauge
 * enters the palette besides picking an existing entry. [label] is both what
 * the menu row shows and what the phone-check looks for.
 */
internal enum class PaletteAddOption(val label: String) {
    /** The document-picker `.ltgauge` import flow. */
    ImportLtgauge("Import .ltgauge"),

    /** The existing paste-JSON dialog flow. */
    PasteJson("Paste gauge JSON"),
}

/** The popup's one routing decision; pure so its option routing is testable. */
internal fun routePaletteAddOption(
    option: PaletteAddOption,
    importFile: () -> Unit,
    pasteJson: () -> Unit,
) {
    when (option) {
        PaletteAddOption.ImportLtgauge -> importFile()
        PaletteAddOption.PasteJson -> pasteJson()
    }
}

/**
 * The palette window's content (issue #71, ADR 0006): a landscape split with
 * the catalogue on the left (~40%) and the live preview pane with Place on
 * the right (~60%).
 *
 * - Every section — the factory renderer-family sections from
 *   [GaugeFamilies.sections], Your gauges, Start from type — opens collapsed.
 *   Expansion is remembered in the process-lifetime [PaletteExpansion]
 *   passed in, so reopening the window in the session keeps it and a fresh
 *   app start resets it.
 * - Tapping a row selects that row's document for the preview pane; the pane
 *   shows an empty-state hint until then. The pane mounts the same
 *   `preview.html` / `preview.js` mount as PreviewActivity, reloading it when
 *   a different row is selected so the gauge sweeps on the test signal.
 * - Place calls [PalettePlacement], which runs DashboardScreen's existing
 *   add-through-session path (one undo step, frame centre, grid-snapped,
 *   selected, host pushed). A toast confirms the placement and the window
 *   stays open with its expansion state intact. Back is the only exit: no
 *   top-bar chrome and no Done button.
 * - Long-press row actions (duplicate, rename, delete, export) live here with
 *   the same behaviour they had in the old sheet. Import and Paste gauge JSON
 *   sit behind a compact **+** in the upper-left corner of the catalogue
 *   column (issues #72, #74), keeping the list itself for gauges.
 */
@Composable
internal fun PaletteWindowScreen(
    store: LibraryStore,
    expansion: PaletteExpansion,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var entries by remember { mutableStateOf<List<GaugeLibrary.Entry>>(emptyList()) }
    val starters = remember {
        runCatching { store.starterRenderers() }.getOrDefault(emptyList())
    }
    var message by remember { mutableStateOf<String?>(null) }
    var messageIsError by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf(PaletteSelection.NONE) }
    // Compose mirror of the pure expansion store: toggles update both, while a
    // recreated Activity reads the session memory again.
    var expandedKeys by remember { mutableStateOf(expansion.expandedKeys()) }
    var actionsFor by remember { mutableStateOf<GaugeLibrary.Entry?>(null) }
    var renameFor by remember { mutableStateOf<GaugeLibrary.Entry?>(null) }
    var deleteFor by remember { mutableStateOf<GaugeLibrary.Entry?>(null) }
    var pasteOpen by remember { mutableStateOf(false) }
    var addOpen by remember { mutableStateOf(false) }
    var placing by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<PaletteExport?>(null) }
    // The pre-place editor's transient draft (issue #72): edits land here only,
    // and are committed to the preview selection when the sheet returns.
    var editing by remember { mutableStateOf<PaletteEditSession?>(null) }
    var channels by remember { mutableStateOf<List<ChannelEntry>>(emptyList()) }

    LaunchedEffect(Unit) {
        channels = withContext(Dispatchers.IO) {
            runCatching {
                val last = store.lastUsed() ?: return@runCatching emptyList()
                when (val opened = store.open(last.id)) {
                    is OpenResult.Ready -> opened.bundle.channels.catalogue
                    is OpenResult.Unreadable -> emptyList()
                }
            }.getOrDefault(emptyList())
        }
    }

    fun refresh() {
        runCatching { store.paletteEntries() }
            .onSuccess { entries = it }
            .onFailure {
                entries = emptyList()
                message = it.message ?: "The palette could not be read."
                messageIsError = true
            }
    }

    LaunchedEffect(Unit) { refresh() }

    fun toggle(section: PaletteSection) {
        expansion.toggle(section)
        expandedKeys = expansion.expandedKeys()
    }

    fun selectEntry(entry: GaugeLibrary.Entry) {
        selection = selection.selectEntry(entry)
        message = null
        messageIsError = false
    }

    fun paletteAction(verb: String, block: () -> GaugeLibrary.Outcome): GaugeLibrary.Outcome {
        val outcome = runCatching(block).getOrElse {
            GaugeLibrary.Outcome.Refused(it.message ?: "The palette could not be read.")
        }
        message = when (outcome) {
            is GaugeLibrary.Outcome.Ok -> "$verb \"${outcome.entry.name}\"."
            is GaugeLibrary.Outcome.Refused -> outcome.message
        }
        messageIsError = outcome is GaugeLibrary.Outcome.Refused
        refresh()
        return outcome
    }

    val authoringLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        // Accepting a revised gauge adds a new Your gauges entry.
        refresh()
    }

    val importer = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { store.importPaletteGauge(uri, context.contentResolver) }
                    .getOrElse {
                        GaugeLibrary.Outcome.Refused("The file could not be read: ${it.message}")
                    }
            }
            message = when (outcome) {
                is GaugeLibrary.Outcome.Ok -> "Imported \"${outcome.entry.name}\"."
                is GaugeLibrary.Outcome.Refused -> outcome.message
            }
            messageIsError = outcome is GaugeLibrary.Outcome.Refused
            refresh()
        }
    }

    val exporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val pending = pendingExport
        pendingExport = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (pending == null) {
            // The window was recreated while the picker was open: writing now
            // would leave an empty document behind.
            message = "The export was interrupted before it could be written. " +
                "Export the gauge again."
            messageIsError = true
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { store.exportTo(uri, context.contentResolver, pending.text) }
            }
            message = saved.fold(
                onSuccess = { "Exported \"${pending.name}\"." },
                onFailure = { "The gauge could not be exported: ${it.message}" },
            )
            messageIsError = saved.isFailure
        }
    }

    fun exportGauge(entry: GaugeLibrary.Entry) {
        val text = runCatching { store.paletteExportText(entry.id) }.getOrNull()
        if (text == null) {
            message = "That palette entry is no longer there."
            messageIsError = true
            refresh()
            return
        }
        pendingExport = PaletteExport(entry.name, text)
        runCatching { exporter.launch(GaugeFiles.exportFileName(entry.name)) }
            .onFailure {
                pendingExport = null
                message = "There is no file picker to save the gauge: ${it.message}"
                messageIsError = true
            }
    }

    fun reviseWithAi(entry: GaugeLibrary.Entry) {
        runCatching {
            authoringLauncher.launch(
                AuthoringActivity.intent(
                    context = context,
                    targetKind = ConversationTargetKind.GAUGE,
                    entryId = entry.id,
                    entryName = entry.name,
                    currentDesignJson = entry.document.toString(),
                ),
            )
        }.onFailure {
            message = "There is no authoring window to open: ${it.message}"
            messageIsError = true
        }
    }

    fun openTransientEditor() {
        val preview = selection.preview ?: return
        val session = PaletteEditSession(preview.key, PaletteDraft.of(preview.document))
        editing = session
    }

    fun closeTransientEditor() {
        val session = editing ?: return
        editing = null
        val preview = selection.preview
        if (preview != null && preview.key == session.key && session.draft.edited) {
            selection = selection.withDocument(session.draft.document)
        }
    }

    fun place(preview: PalettePreview) {
        if (placing) return
        placing = true
        val accepted = PalettePlacement.place(preview.document) { refusal ->
            placing = false
            if (refusal == null) {
                Toast.makeText(
                    context,
                    "Placed \"${preview.title}\" — drag it where you want it.",
                    Toast.LENGTH_SHORT,
                ).show()
                message = null
                messageIsError = false
            } else {
                message = refusal
                messageIsError = true
            }
        }
        if (!accepted) {
            placing = false
            message = "No dashboard edit session is open to place this gauge into."
            messageIsError = true
        }
    }

    val factoryEntries = remember(entries) {
        entries.filter { it.readOnly }.sortedBy { it.name.lowercase() }
    }
    val userEntries = remember(entries) { entries.filterNot { it.readOnly } }
    val factorySections = remember(factoryEntries) { GaugeFamilies.sections(factoryEntries) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding(),
        ) {
        // -- left: the catalogue (~40%) -------------------------------------
        Column(
            modifier = Modifier
                .weight(0.4f)
                .fillMaxHeight()
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
        ) {
            // The catalogue's compact + (issues #72, #74): upper-left corner,
            // Import and Paste live in a small anchored popup instead of eating
            // the list's space.
            Box(modifier = Modifier.fillMaxWidth()) {
                val addColours = MaterialTheme.colorScheme
                Surface(
                    onClick = { addOpen = true },
                    modifier = Modifier
                        .size(40.dp)
                        .semantics { contentDescription = "Import or paste a gauge" },
                    shape = RoundedCornerShape(12.dp),
                    color = if (addOpen) {
                        addColours.primaryContainer
                    } else {
                        addColours.surfaceContainerHigh
                    },
                    contentColor = if (addOpen) {
                        addColours.onPrimaryContainer
                    } else {
                        addColours.onSurface
                    },
                    border = BorderStroke(1.dp, addColours.outlineVariant),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            "+",
                            fontSize = 22.sp,
                            lineHeight = 22.sp,
                            maxLines = 1,
                            color = if (addOpen) {
                                addColours.onPrimaryContainer
                            } else {
                                addColours.onSurface
                            },
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                }
                DropdownMenu(
                    expanded = addOpen,
                    onDismissRequest = { addOpen = false },
                ) {
                    PaletteAddOption.entries.forEach { option ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    option.label,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            },
                            colors = MenuDefaults.itemColors(
                                textColor = MaterialTheme.colorScheme.onSurface,
                            ),
                            onClick = {
                                addOpen = false
                                routePaletteAddOption(
                                    option,
                                    importFile = {
                                        importer.launch(
                                            arrayOf(
                                                "application/json",
                                                "application/octet-stream",
                                                "text/plain",
                                                "*/*",
                                            ),
                                        )
                                    },
                                    pasteJson = { pasteOpen = true },
                                )
                            },
                        )
                    }
                }
            }
            message?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (messageIsError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Spacer(Modifier.height(4.dp))
            }
            HorizontalDivider()
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                if (factorySections.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    for (section in factorySections) {
                        val key = PaletteSection.Factory(section.family)
                        val expanded = key.key in expandedKeys
                        PaletteSectionHeader(
                            title = section.family.label,
                            count = section.entries.size,
                            expanded = expanded,
                            onClick = { toggle(key) },
                        )
                        if (expanded) {
                            for (entry in section.entries) {
                                PaletteRow(
                                    title = entry.name,
                                    detail = "Factory · ${entry.rendererId ?: "gauge"}",
                                    selected = selection.preview?.key == "entry:${entry.id}",
                                    onClick = { selectEntry(entry) },
                                    onLongClick = { actionsFor = entry },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                }

                val yourKey = PaletteSection.YourGauges
                val yourExpanded = yourKey.key in expandedKeys
                PaletteSectionHeader(
                    title = "Your gauges",
                    count = null,
                    expanded = yourExpanded,
                    onClick = { toggle(yourKey) },
                )
                if (yourExpanded) {
                    if (userEntries.isEmpty()) {
                        Text(
                            "No saved gauges yet. Tune one and use Save to palette in its editor, " +
                                "or start from a type below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    for (entry in userEntries) {
                        PaletteRow(
                            title = entry.name,
                            detail = entry.rendererId ?: "gauge",
                            selected = selection.preview?.key == "entry:${entry.id}",
                            onClick = { selectEntry(entry) },
                            onLongClick = { actionsFor = entry },
                            trailing = {
                                TextButton(onClick = { exportGauge(entry) }) { Text("Export") }
                            },
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                val startKey = PaletteSection.StartFromType
                val startExpanded = startKey.key in expandedKeys
                PaletteSectionHeader(
                    title = "Start from type",
                    count = null,
                    expanded = startExpanded,
                    onClick = { toggle(startKey) },
                )
                if (startExpanded) {
                    Text(
                        "A blank gauge from the curated renderers, with its family defaults.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    for ((renderer, label) in starters) {
                        PaletteRow(
                            title = label,
                            detail = renderer,
                            selected = selection.preview?.key == "starter:$renderer",
                            onClick = {
                                when (val outcome = selection.selectStarter(renderer)) {
                                    is PaletteSelect.Selected -> {
                                        selection = outcome.selection
                                        message = null
                                        messageIsError = false
                                    }
                                    is PaletteSelect.Refused -> {
                                        message = outcome.message
                                        messageIsError = true
                                    }
                                }
                            },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }

        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.outlineVariant),
        )

        // -- right: the preview pane and Place (~60%) -----------------------
        Column(
            modifier = Modifier
                .weight(0.6f)
                .fillMaxHeight()
                .padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 12.dp),
        ) {
            val preview = selection.preview
            if (preview == null) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "Tap a gauge on the left to preview it on the test signal.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                Text(
                    preview.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "Test-signal preview — sweeps through the gauge's range.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    PalettePreviewSurface(
                        gaugeJson = preview.document.toString(),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { openTransientEditor() },
                    enabled = preview != null && !placing,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Edit")
                }
                Button(
                    onClick = {
                        val selected = selection.preview ?: return@Button
                        place(selected)
                    },
                    enabled = preview != null && !placing,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (placing) "Placing…" else "Place")
                }
            }
        }
        }
    }

    // -- the transient pre-place editor (issue #72) ---------------------------

    editing?.let { session ->
        TransientGaugeEditor(
            draft = session.draft,
            channels = channels,
            onDraft = { updated -> editing = editing?.copy(draft = updated) },
            onDismiss = { closeTransientEditor() },
        )
    }

    // -- dialogs -------------------------------------------------------------

    if (pasteOpen) {
        GaugePasteDialog(
            onDismiss = { pasteOpen = false },
            onConfirm = { text ->
                if (text.isBlank()) {
                    "Paste a gauge document (.ltgauge JSON) first."
                } else {
                    val outcome = runCatching { store.importPaletteGaugeText(text) }
                        .getOrElse {
                            GaugeLibrary.Outcome.Refused(
                                it.message ?: "The gauge could not be imported.",
                            )
                        }
                    message = when (outcome) {
                        is GaugeLibrary.Outcome.Ok -> "Imported \"${outcome.entry.name}\"."
                        is GaugeLibrary.Outcome.Refused -> outcome.message
                    }
                    messageIsError = outcome is GaugeLibrary.Outcome.Refused
                    refresh()
                    if (outcome is GaugeLibrary.Outcome.Refused) outcome.message else null
                }
            },
            onSuccess = { pasteOpen = false },
        )
    }

    actionsFor?.let { entry ->
        AlertDialog(
            onDismissRequest = { actionsFor = null },
            title = { Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    if (entry.readOnly) {
                        // Factory gauges are read-only: Duplicate forks them
                        // into a fully editable user entry. Rename/Delete are
                        // absent here and refused by the store too.
                        PaletteAction("Duplicate") {
                            actionsFor = null
                            paletteAction("Duplicated") { store.duplicatePaletteGauge(entry.id) }
                        }
                        PaletteAction("Export .ltgauge") {
                            actionsFor = null
                            exportGauge(entry)
                        }
                        PaletteAction("Revise with AI…") {
                            actionsFor = null
                            reviseWithAi(entry)
                        }
                    } else {
                        PaletteAction("Export .ltgauge") {
                            actionsFor = null
                            exportGauge(entry)
                        }
                        PaletteAction("Duplicate") {
                            actionsFor = null
                            paletteAction("Duplicated") { store.duplicatePaletteGauge(entry.id) }
                        }
                        PaletteAction("Rename") {
                            actionsFor = null
                            renameFor = entry
                        }
                        PaletteAction("Delete") {
                            actionsFor = null
                            deleteFor = entry
                        }
                        PaletteAction("Revise with AI…") {
                            actionsFor = null
                            reviseWithAi(entry)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { actionsFor = null }) { Text("Close") }
            },
        )
    }

    renameFor?.let { entry ->
        GaugeNameDialog(
            title = "Rename gauge",
            confirmLabel = "Rename",
            current = entry.name,
            onDismiss = { renameFor = null },
            onConfirm = { name ->
                renameFor = null
                val outcome = paletteAction("Renamed to") {
                    store.renamePaletteGauge(entry.id, name)
                }
                if (outcome is GaugeLibrary.Outcome.Ok &&
                    selection.preview?.key == "entry:${entry.id}"
                ) {
                    selection = selection.selectEntry(outcome.entry)
                }
            },
        )
    }

    deleteFor?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleteFor = null },
            title = { Text("Delete \"${entry.name}\"?") },
            text = {
                Text(
                    "It leaves the palette. Gauges already placed in a dashboard keep " +
                        "their own documents.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteFor = null
                        val deleted = runCatching { store.deletePaletteGauge(entry.id) }
                            .getOrDefault(false)
                        message = if (deleted) {
                            "Deleted \"${entry.name}\"."
                        } else {
                            "That palette entry is no longer there."
                        }
                        messageIsError = !deleted
                        if (deleted && selection.preview?.key == "entry:${entry.id}") {
                            selection = PaletteSelection.NONE
                        }
                        refresh()
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteFor = null }) { Text("Cancel") }
            },
        )
    }
}

/** One collapsible section header: a tappable card with a chevron badge and count pill. */
@Composable
private fun PaletteSectionHeader(
    title: String,
    count: Int?,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.size(26.dp),
                shape = RoundedCornerShape(8.dp),
                color = if (expanded) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
                contentColor = if (expanded) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        if (expanded) "▾" else "▸",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (expanded) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (count != null) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Text(
                        count.toString(),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
    }
}

/** One tappable palette row; a saved gauge adds a long-press and a trailing action. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PaletteRow(
    title: String,
    detail: String,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val container = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val detailColor = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(shape)
            .background(container)
            .border(
                BorderStroke(
                    1.dp,
                    if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                ),
                shape,
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = detailColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing?.invoke()
    }
}

/** One action in the long-press chooser: a full-width text button, not a menu. */
@Composable
private fun PaletteAction(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(label, modifier = Modifier.fillMaxWidth())
    }
}

/**
 * The palette's **Paste gauge JSON** dialog (issue #69): a multiline text
 * field for a gauge copied out of a chat. Confirm calls [onConfirm], whose
 * non-null return is the store's refusal message — shown in place, with the
 * pasted text kept so the user can fix it; null closes the dialog.
 */
@Composable
private fun GaugePasteDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> String?,
    onSuccess: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Paste gauge JSON") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Paste a complete .ltgauge JSON document from a chat. It runs the same " +
                        "check as importing a file, including the painter sandbox gate.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 5,
                    maxLines = 10,
                    label = { Text("Gauge JSON") },
                )
                error?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val refusal = onConfirm(text)
                    if (refusal == null) {
                        onSuccess()
                    } else {
                        error = refusal
                    }
                },
            ) { Text("Import") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

/**
 * The rename/save-as dialog (the library's pattern): blank is refused and the
 * cap is the 64-character id cap, so a name can never be one an export could
 * not carry. Shared by the palette's rename and the editor's Save to palette.
 */
@Composable
internal fun GaugeNameDialog(
    title: String,
    confirmLabel: String,
    current: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(current) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    singleLine = true,
                    label = { Text("Name") },
                    supportingText = {
                        Text("Up to ${GaugeFiles.MAX_NAME_LENGTH} characters.")
                    },
                )
                error?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val clean = text.trim()
                    when {
                        clean.isEmpty() -> error = "Give the gauge a name."
                        clean.length > GaugeFiles.MAX_NAME_LENGTH ->
                            error = "Names are limited to ${GaugeFiles.MAX_NAME_LENGTH} characters."
                        else -> onConfirm(clean)
                    }
                },
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

/**
 * The palette window's preview pane: the same `preview.html` / `preview.js`
 * mount and intercepted `/preview-gauge.ltgauge` wiring as [PreviewActivity],
 * reloaded when a different row is selected so the newly selected gauge
 * sweeps on the synthetic test signal.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PalettePreviewSurface(gaugeJson: String, modifier: Modifier) {
    val latestGauge = rememberUpdatedState(gaugeJson)
    val webViewRef = remember { mutableStateOf<WebView?>(null) }
    val loaderRef = remember { mutableStateOf<PreviewPageLoader?>(null) }
    var loadedGauge by remember { mutableStateOf(gaugeJson) }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            val assetLoader = WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
                .build()

            WebView(context).apply {
                setBackgroundColor(AndroidColor.BLACK)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.mediaPlaybackRequiresUserGesture = false
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                overScrollMode = WebView.OVER_SCROLL_NEVER

                addJavascriptInterface(PreviewBridge(this), "PreviewBridge")

                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? {
                        if (request.url.path?.endsWith("/preview-gauge.ltgauge") == true) {
                            return WebResourceResponse(
                                "application/json",
                                "utf-8",
                                ByteArrayInputStream(
                                    latestGauge.value.toByteArray(Charsets.UTF_8),
                                ),
                            )
                        }
                        return assetLoader.shouldInterceptRequest(request.url)
                    }
                }

                // The load is gated on attach + a non-zero measured layout
                // (PreviewPageLoader): a WebView created on the row tap can be
                // laid out at 0x0 if loadUrl runs inside this factory (#71).
                webViewRef.value = this
                loaderRef.value = PreviewPageLoader(this).also { it.start() }
            }
        },
    )

    // A different row tapped while the pane stays open: reload the same mount
    // so preview.js fetches the newly selected /preview-gauge.ltgauge. Before
    // the first load the deferred gate already serves the latest document.
    LaunchedEffect(gaugeJson) {
        if (gaugeJson == loadedGauge) return@LaunchedEffect
        loadedGauge = gaugeJson
        loaderRef.value?.reload()
    }

    DisposableEffect(Unit) {
        onDispose {
            loaderRef.value?.dispose()
            loaderRef.value = null
            webViewRef.value?.let { view ->
                (view.parent as? ViewGroup)?.removeView(view)
                view.removeAllViews()
                view.destroy()
            }
            webViewRef.value = null
        }
    }
}

/**
 * A palette gauge waiting for the Save-to-Files picker: the name the row
 * shows and the `.ltgauge` text. Deliberately not saveable — a recreate while
 * the picker is open writes nothing rather than an empty file, the same rule
 * the dashboard export follows.
 */
private data class PaletteExport(val name: String, val text: String)

/** An open transient editor: the previewed row and its edited copy. */
private data class PaletteEditSession(val key: String, val draft: PaletteDraft)
