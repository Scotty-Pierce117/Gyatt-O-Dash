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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.EcuDefinition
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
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
 * The palette window's content (issue #71, ADR 0006; issue #115): a landscape
 * split with the catalogue on the left (~40%) and the live preview pane with
 * Edit / Place on the right (~60%), or a portrait stack with the preview pane
 * (and its actions) above the scrolling catalogue, chosen from the window's
 * current size by [paletteArrangementFor].
 *
 * - Every section — the factory renderer-family sections from
 *   [GaugeFamilies.sections], Your gauges, Start from type — opens collapsed.
 *   Expansion is remembered in the process-lifetime [PaletteExpansion]
 *   passed in, so reopening the window in the session keeps it and a fresh
 *   app start resets it.
 * - Tapping a row selects that row's document for the preview pane; the pane
 *   shows an empty-state hint until then. The pane uses the shared
 *   [PreviewGaugeSurface] mount (`preview.html` / `preview.js`), reloading it
 *   when a different row is selected so the gauge sweeps on the test signal.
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
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PaletteWindowScreen(
    store: LibraryStore,
    expansion: PaletteExpansion,
    activeDefinitionId: String? = null,
    warningsEnabled: Boolean = true,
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
    // and are committed to the preview selection when the editor returns. The
    // open session and draft survive an Activity recreation without writing
    // anything early.
    var editing by rememberSaveable(stateSaver = PaletteEditSessionSaver) {
        mutableStateOf<PaletteEditSession?>(null)
    }
    var activeDefinition by remember { mutableStateOf<EcuDefinition?>(null) }

    LaunchedEffect(activeDefinitionId) {
        activeDefinition = withContext(Dispatchers.IO) {
            runCatching { store.activeDefinition(activeDefinitionId) }.getOrNull()
        }
    }
    val channels = remember(activeDefinition) {
        ActiveDefinition.channelList(activeDefinition)
    }
    val warningIds = remember(entries, activeDefinition, warningsEnabled) {
        if (warningsEnabled) {
            PaletteDefinitionWarnings.warningEntryIds(entries, activeDefinition)
        } else {
            emptySet()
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

    // A recreated Activity restores the open transient editor session; rebuild
    // the preview selection behind it from the session's source document so
    // closing the editor still lands the edited draft in the palette preview.
    LaunchedEffect(Unit) {
        val session = editing ?: return@LaunchedEffect
        if (selection.preview == null) {
            selection = PaletteSelection(
                PalettePreview(session.key, session.title, session.draft.source),
            )
        }
    }

    fun openTransientEditor() {
        val preview = selection.preview ?: return
        val session = PaletteEditSession(
            key = preview.key,
            title = preview.title,
            draft = PaletteDraft.of(preview.document),
        )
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

    val catalogue: @Composable (Modifier) -> Unit = { columnModifier ->
        Column(modifier = columnModifier) {
            // The catalogue's compact + (issues #72, #74): upper-left corner,
            // Import and Paste live in a small anchored popup instead of eating
            // the list's space.
            Box(modifier = Modifier.fillMaxWidth()) {
                val addColours = MaterialTheme.colorScheme
                val addContainer by animateColorAsState(
                    targetValue = if (addOpen) {
                        addColours.primaryContainer
                    } else {
                        addColours.surfaceContainerHigh
                    },
                    animationSpec = tween(durationMillis = 180),
                    label = "paletteAddContainer",
                )
                val addContent by animateColorAsState(
                    targetValue = if (addOpen) {
                        addColours.onPrimaryContainer
                    } else {
                        addColours.onSurface
                    },
                    animationSpec = tween(durationMillis = 180),
                    label = "paletteAddContent",
                )
                val addRotation by animateFloatAsState(
                    targetValue = if (addOpen) 45f else 0f,
                    animationSpec = tween(
                        durationMillis = 180,
                        easing = FastOutSlowInEasing,
                    ),
                    label = "paletteAddRotation",
                )
                Surface(
                    onClick = { addOpen = true },
                    modifier = Modifier
                        .size(44.dp)
                        .semantics { contentDescription = "Import or paste a gauge" },
                    shape = RoundedCornerShape(14.dp),
                    color = addContainer,
                    contentColor = addContent,
                    border = BorderStroke(1.dp, addColours.outlineVariant),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.Add,
                            contentDescription = null,
                            modifier = Modifier
                                .size(22.dp)
                                .graphicsLayer { rotationZ = addRotation },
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
                            leadingIcon = {
                                when (option) {
                                    PaletteAddOption.ImportLtgauge -> Icon(
                                        painterResource(R.drawable.ic_upload),
                                        contentDescription = null,
                                    )
                                    PaletteAddOption.PasteJson -> Icon(
                                        painterResource(R.drawable.ic_content_copy),
                                        contentDescription = null,
                                    )
                                }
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
            var lastMessage by remember { mutableStateOf<String?>(null) }
            var lastMessageIsError by remember { mutableStateOf(false) }
            if (message != null) {
                lastMessage = message
                lastMessageIsError = messageIsError
            }
            AnimatedVisibility(
                visible = message != null,
                enter = fadeIn(tween(durationMillis = 180)) + expandVertically(
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                    expandFrom = Alignment.Top,
                ),
                exit = fadeOut(tween(durationMillis = 120)) + shrinkVertically(
                    animationSpec = tween(durationMillis = 180, easing = FastOutLinearInEasing),
                    shrinkTowards = Alignment.Top,
                ),
            ) {
                lastMessage?.let { text ->
                    PaletteMessageBanner(text = text, isError = lastMessageIsError)
                }
            }
            Spacer(Modifier.height(6.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                if (factorySections.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    for (section in factorySections) {
                        val key = PaletteSection.Factory(section.family)
                        val expanded = key.key in expandedKeys
                        PaletteSectionHeader(
                            title = section.family.label,
                            count = section.entries.size,
                            expanded = expanded,
                            icon = {
                                Icon(
                                    painterResource(R.drawable.ic_dashboard),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = { toggle(key) },
                        )
                        PaletteSectionContent(expanded = expanded) {
                            for (entry in section.entries) {
                                PaletteRow(
                                    title = entry.name,
                                    detail = "Factory · ${entry.rendererId ?: "gauge"}",
                                    selected = selection.preview?.key == "entry:${entry.id}",
                                    warning = if (entry.id in warningIds) "Missing" else null,
                                    onClick = { selectEntry(entry) },
                                    onLongClick = { actionsFor = entry },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }

                val yourKey = PaletteSection.YourGauges
                val yourExpanded = yourKey.key in expandedKeys
                PaletteSectionHeader(
                    title = "Your gauges",
                    count = null,
                    expanded = yourExpanded,
                    icon = {
                        Icon(
                            painterResource(R.drawable.ic_auto_awesome),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = { toggle(yourKey) },
                )
                PaletteSectionContent(expanded = yourExpanded) {
                    if (userEntries.isEmpty()) {
                        Text(
                            "No saved gauges yet. Use Save to palette in a gauge editor.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                        )
                    }
                    for (entry in userEntries) {
                        PaletteRow(
                            title = entry.name,
                            detail = entry.rendererId ?: "gauge",
                            selected = selection.preview?.key == "entry:${entry.id}",
                            warning = if (entry.id in warningIds) "Missing" else null,
                            onClick = { selectEntry(entry) },
                            onLongClick = { actionsFor = entry },
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))
                val startKey = PaletteSection.StartFromType
                val startExpanded = startKey.key in expandedKeys
                PaletteSectionHeader(
                    title = "Start from type",
                    count = null,
                    expanded = startExpanded,
                    icon = {
                        Icon(
                            painterResource(R.drawable.ic_grid),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = { toggle(startKey) },
                )
                PaletteSectionContent(expanded = startExpanded) {
                    Text(
                        "Blank gauges with family defaults.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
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

    }
    // -- the preview pane with Edit / Place ---------------------------------
    val previewPane: @Composable (Modifier) -> Unit = { columnModifier ->
        Column(modifier = columnModifier) {
            val preview = selection.preview
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp),
                ) {
                    if (preview == null) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(16.dp),
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_auto_awesome),
                                    contentDescription = null,
                                    modifier = Modifier.size(32.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "Tap a gauge to preview it on the test signal.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    } else {
                        // Only the title/subtitle crossfade on a selection
                        // change; the preview WebView below stays one opaque
                        // mount and reloads through PreviewPageLoader.
                        AnimatedContent(
                            targetState = preview,
                            modifier = Modifier.fillMaxWidth(),
                            transitionSpec = {
                                fadeIn(tween(durationMillis = 180)) togetherWith
                                    fadeOut(tween(durationMillis = 120))
                            },
                            label = "palettePreviewHeader",
                        ) { shown ->
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    shown.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "Test-signal preview — sweeps its range.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val missing = if (warningsEnabled) {
                                    PaletteDefinitionWarnings.missingChannels(
                                        shown.document,
                                        activeDefinition,
                                    )
                                } else {
                                    emptyList()
                                }
                                if (missing.isNotEmpty()) {
                                    Text(
                                        "Missing from the active definition: " +
                                            "${missing.joinToString(", ")} — this gauge renders unbound.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        ) {
                            PreviewGaugeSurface(
                                gaugeJson = preview.document.toString(),
                                modifier = Modifier.fillMaxSize(),
                                reloadOnChange = true,
                            )
                        }
                    }
                }
            }
            val actionEnabled = preview != null && !placing
            val editInteraction = remember { MutableInteractionSource() }
            val placeInteraction = remember { MutableInteractionSource() }
            val editContainer by animateColorAsState(
                targetValue = if (actionEnabled) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                },
                animationSpec = tween(durationMillis = 180),
                label = "paletteEditContainer",
            )
            val editContent by animateColorAsState(
                targetValue = if (actionEnabled) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                },
                animationSpec = tween(durationMillis = 180),
                label = "paletteEditContent",
            )
            val placeContainer by animateColorAsState(
                targetValue = if (actionEnabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                },
                animationSpec = tween(durationMillis = 180),
                label = "palettePlaceContainer",
            )
            val placeContent by animateColorAsState(
                targetValue = if (actionEnabled) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                },
                animationSpec = tween(durationMillis = 180),
                label = "palettePlaceContent",
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = { openTransientEditor() },
                    enabled = actionEnabled,
                    modifier = Modifier
                        .weight(1f)
                        .pressScale(editInteraction, enabled = actionEnabled),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = editContainer,
                        contentColor = editContent,
                        disabledContainerColor = editContainer,
                        disabledContentColor = editContent,
                    ),
                    interactionSource = editInteraction,
                ) {
                    Icon(
                        Icons.Filled.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Edit")
                }
                Button(
                    onClick = {
                        val selected = selection.preview ?: return@Button
                        place(selected)
                    },
                    enabled = actionEnabled,
                    modifier = Modifier
                        .weight(1f)
                        .pressScale(placeInteraction, enabled = actionEnabled),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = placeContainer,
                        contentColor = placeContent,
                        disabledContainerColor = placeContainer,
                        disabledContentColor = placeContent,
                    ),
                    interactionSource = placeInteraction,
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    AnimatedContent(
                        targetState = placing,
                        transitionSpec = {
                            fadeIn(tween(durationMillis = 160)) togetherWith
                                fadeOut(tween(durationMillis = 100))
                        },
                        label = "palettePlaceLabel",
                    ) { isPlacing ->
                        Text(if (isPlacing) "Placing…" else "Place")
                    }
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .imePadding(),
            ) {
                when (paletteArrangementFor(maxWidth.value, maxHeight.value)) {
                    PaletteArrangement.Split -> Row(modifier = Modifier.fillMaxSize()) {
                        catalogue(
                            Modifier
                                .weight(0.4f)
                                .fillMaxHeight()
                                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
                        )
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.outlineVariant),
                        )
                        previewPane(
                            Modifier
                                .weight(0.6f)
                                .fillMaxHeight()
                                .padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 12.dp),
                        )
                    }
                    PaletteArrangement.Stacked -> Column(modifier = Modifier.fillMaxSize()) {
                        previewPane(
                            Modifier
                                .weight(0.46f)
                                .fillMaxWidth()
                                .padding(start = 12.dp, top = 8.dp, bottom = 4.dp, end = 12.dp),
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        catalogue(
                            Modifier
                                .weight(0.54f)
                                .fillMaxWidth()
                                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 12.dp),
                        )
                    }
                }
            }
        }

        // -- the transient pre-place editor (issue #72, full-screen #146) -------

        editing?.let { session ->
            TransientGaugeEditor(
                draft = session.draft,
                channels = channels,
                onDraft = { updated -> editing = editing?.copy(draft = updated) },
                onDismiss = { closeTransientEditor() },
            )
        }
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
        PaletteActionsSheet(
            entry = entry,
            onDismiss = { actionsFor = null },
            onDuplicate = {
                actionsFor = null
                paletteAction("Duplicated") { store.duplicatePaletteGauge(entry.id) }
            },
            onExport = {
                actionsFor = null
                exportGauge(entry)
            },
            onRename = {
                actionsFor = null
                renameFor = entry
            },
            onDelete = {
                actionsFor = null
                deleteFor = entry
            },
            onRevise = {
                actionsFor = null
                reviseWithAi(entry)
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
                DialogTextColumn {
                    Text(
                        "It leaves the palette. Gauges already placed in a dashboard keep " +
                            "their own documents.",
                    )
                }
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
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteFor = null }) { Text("Cancel") }
            },
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            tonalElevation = 6.dp,
        )
    }
}

/**
 * A success/refusal banner that expands in and shrinks out; colours animate
 * when a newer message flips between success and error while still visible.
 */
@Composable
private fun PaletteMessageBanner(text: String, isError: Boolean) {
    val container by animateColorAsState(
        targetValue = if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        animationSpec = tween(durationMillis = 180),
        label = "paletteMessageContainer",
    )
    val content by animateColorAsState(
        targetValue = if (isError) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
        animationSpec = tween(durationMillis = 180),
        label = "paletteMessageContent",
    )
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        shape = MaterialTheme.shapes.medium,
        color = container,
        contentColor = content,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (isError) Icons.Filled.Info else Icons.Filled.Check,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Expands/collapses one catalogue section without disposing the scroll column. */
@Composable
private fun PaletteSectionContent(
    expanded: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    AnimatedVisibility(
        visible = expanded,
        enter = fadeIn(tween(durationMillis = 180)) + expandVertically(
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            expandFrom = Alignment.Top,
        ),
        exit = fadeOut(tween(durationMillis = 120)) + shrinkVertically(
            animationSpec = tween(durationMillis = 180, easing = FastOutLinearInEasing),
            shrinkTowards = Alignment.Top,
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            content = content,
        )
    }
}

/** One collapsible section header: a tappable card with an icon, count pill and chevron. */
@Composable
private fun PaletteSectionHeader(
    title: String,
    count: Int?,
    expanded: Boolean,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    val iconContainer by animateColorAsState(
        targetValue = if (expanded) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = tween(durationMillis = 180),
        label = "paletteSectionIconContainer",
    )
    val iconContent by animateColorAsState(
        targetValue = if (expanded) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(durationMillis = 180),
        label = "paletteSectionIconContent",
    )
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "paletteSectionChevron",
    )
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.size(28.dp),
                shape = MaterialTheme.shapes.medium,
                color = iconContainer,
                contentColor = iconContent,
            ) {
                Box(contentAlignment = Alignment.Center) { icon() }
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
                Spacer(Modifier.width(4.dp))
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One tappable palette row; a saved gauge row opens actions from overflow or long-press. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PaletteRow(
    title: String,
    detail: String,
    selected: Boolean,
    warning: String? = null,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val container by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = tween(durationMillis = 180),
        label = "paletteRowContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = tween(durationMillis = 180),
        label = "paletteRowContent",
    )
    val detailColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(durationMillis = 180),
        label = "paletteRowDetail",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            Color.Transparent
        },
        animationSpec = tween(durationMillis = 180),
        label = "paletteRowBorder",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (selected) 1.dp else 0.dp,
        animationSpec = tween(durationMillis = 180),
        label = "paletteRowBorderWidth",
    )
    val shape = MaterialTheme.shapes.medium
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(shape)
            .background(container)
            .border(
                width = borderWidth,
                color = borderColor,
                shape = shape,
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = 10.dp, end = if (onLongClick != null) 2.dp else 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (warning != null) {
                    Spacer(Modifier.width(6.dp))
                    Badge(
                        warning,
                        MaterialTheme.colorScheme.errorContainer,
                        MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = detailColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        AnimatedVisibility(
            visible = selected,
            enter = fadeIn(tween(durationMillis = 160)),
            exit = fadeOut(tween(durationMillis = 100)),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.Filled.Check,
                    contentDescription = "Selected",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
        if (onLongClick != null) {
            IconButton(
                onClick = onLongClick,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    Icons.Filled.MoreVert,
                    contentDescription = "Actions for $title",
                    modifier = Modifier.size(20.dp),
                    tint = if (selected) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

/** The gauge row's actions as a Material 3 bottom sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PaletteActionsSheet(
    entry: GaugeLibrary.Entry,
    onDismiss: () -> Unit,
    onDuplicate: () -> Unit,
    onExport: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onRevise: () -> Unit,
) {
    AppBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            Text(
                entry.name,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                style = MaterialTheme.typography.titleLarge,
            )
            if (entry.readOnly) {
                // Factory gauges are read-only: Duplicate forks them into a
                // fully editable user entry. Rename/Delete are absent here and
                // refused by the store too.
                PaletteSheetAction(
                    label = "Duplicate",
                    icon = { Icon(painterResource(R.drawable.ic_content_copy), contentDescription = null) },
                    onClick = onDuplicate,
                )
                PaletteSheetAction(
                    label = "Export .ltgauge",
                    icon = { Icon(painterResource(R.drawable.ic_upload), contentDescription = null) },
                    onClick = onExport,
                )
                PaletteSheetAction(
                    label = "Revise with AI…",
                    icon = { Icon(painterResource(R.drawable.ic_auto_awesome), contentDescription = null) },
                    onClick = onRevise,
                )
            } else {
                PaletteSheetAction(
                    label = "Export .ltgauge",
                    icon = { Icon(painterResource(R.drawable.ic_upload), contentDescription = null) },
                    onClick = onExport,
                )
                PaletteSheetAction(
                    label = "Duplicate",
                    icon = { Icon(painterResource(R.drawable.ic_content_copy), contentDescription = null) },
                    onClick = onDuplicate,
                )
                PaletteSheetAction(
                    label = "Rename",
                    icon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                    onClick = onRename,
                )
                PaletteSheetAction(
                    label = "Delete",
                    icon = {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    },
                    tint = MaterialTheme.colorScheme.error,
                    onClick = onDelete,
                )
                PaletteSheetAction(
                    label = "Revise with AI…",
                    icon = { Icon(painterResource(R.drawable.ic_auto_awesome), contentDescription = null) },
                    onClick = onRevise,
                )
            }
        }
    }
}

@Composable
private fun PaletteSheetAction(
    label: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(18.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = tint,
        )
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
            DialogTextColumn {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Complete .ltgauge JSON document.",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    InfoHint(
                        title = "Paste gauge JSON",
                        detail = "Runs the same checks as importing a .ltgauge file, " +
                            "including the painter sandbox gate.",
                    )
                }
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 5,
                    maxLines = 10,
                    shape = MaterialTheme.shapes.medium,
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
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 6.dp,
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
            DialogTextColumn {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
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
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 6.dp,
    )
}

/**
 * A palette gauge waiting for the Save-to-Files picker: the name the row
 * shows and the `.ltgauge` text. Deliberately not saveable — a recreate while
 * the picker is open writes nothing rather than an empty file, the same rule
 * the dashboard export follows.
 */
private data class PaletteExport(val name: String, val text: String)

/** An open transient editor: the previewed row and its edited copy. */
internal data class PaletteEditSession(
    val key: String,
    val title: String,
    val draft: PaletteDraft,
)

/**
 * Saves/recreates the palette transient editor session (row identity, title,
 * source and working document JSON) across an Activity recreation; restoring
 * never writes the library or dashboard.
 */
internal val PaletteEditSessionSaver: Saver<PaletteEditSession?, Any> = listSaver(
    save = { session ->
        if (session == null) {
            emptyList()
        } else {
            listOf(
                session.key,
                session.title,
                session.draft.source.toString(),
                session.draft.document.toString(),
            )
        }
    },
    restore = { saved ->
        if (saved.size != 4) return@listSaver null
        val key = saved[0] as? String ?: return@listSaver null
        val title = saved[1] as? String ?: return@listSaver null
        val sourceText = saved[2] as? String ?: return@listSaver null
        val documentText = saved[3] as? String ?: return@listSaver null
        val source = runCatching { Json.parseToJsonElement(sourceText).jsonObject }.getOrNull()
            ?: return@listSaver null
        val document = runCatching { Json.parseToJsonElement(documentText).jsonObject }.getOrNull()
            ?: return@listSaver null
        PaletteEditSession(key, title, PaletteDraft.restore(source, document))
    },
)
