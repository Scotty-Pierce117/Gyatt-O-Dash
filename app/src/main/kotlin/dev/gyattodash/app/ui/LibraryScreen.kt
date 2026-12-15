package dev.gyattodash.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    entries: List<LibraryEntry>,
    /** Imported entries a new dashboard can clone its channels from. */
    donors: List<LibraryEntry>,
    message: String?,
    exportError: String?,
    pendingImport: PendingImport?,
    thumbnailFor: (String) -> File?,
    onDismissMessage: () -> Unit,
    onDismissExportError: () -> Unit,
    onChooseReimport: (ReimportChoice) -> Unit,
    onDismissReimport: () -> Unit,
    onImport: () -> Unit,
    onCreateDashboard: (name: String, donorId: String) -> Unit,
    onOpen: (LibraryEntry) -> Unit,
    onExport: (LibraryEntry) -> Unit,
    onShare: (LibraryEntry) -> Unit,
    onRename: (LibraryEntry, String) -> Unit,
    onShareLog: () -> Unit,
    onSettings: () -> Unit,
) {
    var newDashboardOpen by remember { mutableStateOf(false) }
    // The card's action dialog (issue #57): save through the picker (the
    // primary path), share, or rename — one entry point, so the card keeps its
    // single row.
    var actionsFor by remember { mutableStateOf<LibraryEntry?>(null) }
    var renameFor by remember { mutableStateOf<LibraryEntry?>(null) }
    // Authoring pack (issue #69): the chooser lists the shipped pack's
    // copyable pieces; Share opens the system share sheet and Copy puts the
    // piece on the clipboard.
    val context = LocalContext.current
    var authorOpen by remember { mutableStateOf(false) }
    var authorPack by remember { mutableStateOf<AuthoringPack.Contents?>(null) }
    var authorMessage by remember { mutableStateOf<String?>(null) }

    fun copyPiece(piece: AuthoringPack.Piece) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            authorMessage = "There is no clipboard on this device."
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText(piece.title, piece.text))
        authorMessage = "Copied \"${piece.title}\" to the clipboard."
    }

    fun sharePiece(piece: AuthoringPack.Piece) {
        runCatching {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, piece.title)
                putExtra(Intent.EXTRA_TEXT, piece.text)
            }
            context.startActivity(Intent.createChooser(send, "Author with AI"))
        }.onFailure {
            authorMessage = "Could not open the share sheet: ${it.message}"
        }
    }

    if (authorOpen) {
        AuthorWithAIDialog(
            pieces = authorPack?.pieces.orEmpty(),
            message = authorMessage,
            onCopy = ::copyPiece,
            onShare = ::sharePiece,
            onDismiss = {
                authorOpen = false
                authorMessage = null
            },
        )
    }

    // ADR 0004: a from-scratch dashboard clones an imported entry's decode
    // contract. With no imported entry there is nothing to clone, so the
    // dialog explains the import that has to come first.
    if (newDashboardOpen) {
        NewDashboardDialog(
            donors = donors,
            onDismiss = { newDashboardOpen = false },
            onCreate = { name, donorId ->
                newDashboardOpen = false
                onCreateDashboard(name, donorId)
            },
        )
    }
    // ADR 0004: a re-import never replaces silently. Nothing is installed
    // until this is answered; dismissing it installs nothing at all.
    if (pendingImport != null) {
        ReimportDialog(
            pending = pendingImport,
            onChoose = onChooseReimport,
            onDismiss = onDismissReimport,
        )
    }
    actionsFor?.let { entry ->
        EntryActionsDialog(
            entry = entry,
            onSave = {
                actionsFor = null
                onExport(entry)
            },
            onShare = {
                actionsFor = null
                onShare(entry)
            },
            onRename = {
                actionsFor = null
                renameFor = entry
            },
            onDismiss = { actionsFor = null },
        )
    }
    renameFor?.let { entry ->
        RenameDialog(
            entry = entry,
            onDismiss = { renameFor = null },
            onRename = { name ->
                renameFor = null
                onRename(entry, name)
            },
        )
    }
    // A failed re-bundle names the gauge and the channel; a banner would be
    // read as "nothing happened", so it takes the screen until dismissed.
    if (exportError != null) {
        AlertDialog(
            onDismissRequest = onDismissExportError,
            title = { Text("Export failed") },
            text = { Text(exportError) },
            confirmButton = {
                TextButton(onClick = onDismissExportError) { Text("OK") }
            },
            shape = RoundedCornerShape(28.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            tonalElevation = 6.dp,
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Dashboards") },
                actions = {
                    TextButton(onClick = { newDashboardOpen = true }) { Text("New") }
                    TextButton(onClick = onShareLog) { Text("Log") }
                    FilledTonalButton(onClick = onImport) {
                        Text("Import")
                    }
                    // Settings is app-scoped — frame rate, poll rate, appearance
                    // — so it belongs on the home screen too, not only behind a
                    // dashboard's chrome bar (issue #46).
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (message != null) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            message,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        TextButton(onClick = onDismissMessage) { Text("OK") }
                    }
                }
            }

            // The authoring pack entry point is on the library screen, above
            // whatever is listed, so it is reachable with an empty library too
            // (issue #69). One tap opens the chooser; the return path is the
            // palette's file import or its Paste gauge JSON field.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = {
                        val contents = AuthoringPack.read(context)
                        authorPack = contents
                        authorMessage = if (contents == null) {
                            "The authoring pack could not be read."
                        } else {
                            null
                        }
                        authorOpen = true
                    },
                ) { Text("Author with AI") }
                Spacer(Modifier.width(12.dp))
                Text(
                    "Share the pack with any AI chat, then bring the gauge back " +
                        "as a .ltgauge file or pasted JSON.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (entries.isEmpty()) {
                EmptyState(onImport = onImport)
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(entries, key = { it.id }) { entry ->
                        EntryCard(
                            entry = entry,
                            thumbnailFor = thumbnailFor,
                            onOpen = { onOpen(entry) },
                            onActions = { actionsFor = entry },
                        )
                    }
                }
            }
        }
    }
}

/**
 * The **Author with AI** chooser (issue #69): the pack's copyable pieces —
 * the full authoring prompt and each worked example — with Share (the system
 * share sheet, ACTION_SEND text/plain) and Copy (the clipboard). The closing
 * note always says how the model's answer comes back, because the phone side
 * is both a `.ltgauge` file import and the palette's Paste gauge JSON field.
 */
@Composable
private fun AuthorWithAIDialog(
    pieces: List<AuthoringPack.Piece>,
    message: String?,
    onCopy: (AuthoringPack.Piece) -> Unit,
    onShare: (AuthoringPack.Piece) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Author with AI") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Share the authoring prompt or a worked example into any AI chat. " +
                        "Bring the answer back by saving it as a .ltgauge file and importing it, " +
                        "or by copying its JSON and using Paste gauge JSON in the gauge palette.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (pieces.isEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "The authoring pack could not be read.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                for (piece in pieces) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                piece.title,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (piece.title == AuthoringPack.PROMPT_TITLE) {
                                    "The full kit: schema, style and motion vocabulary, " +
                                        "ltgauge-draw/1 painter API, worked examples."
                                } else {
                                    "A complete worked gauge with its JSON."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { onCopy(piece) }) { Text("Copy") }
                        TextButton(onClick = { onShare(piece) }) { Text("Share") }
                    }
                }
                message?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 6.dp,
    )
}

/**
 * ADR 0004's "From-scratch dashes clone a manifest": a phone-authored
 * dashboard takes its channel contract from an imported entry, never from a
 * new export. With no imported entry there is nothing to clone, so the dialog
 * says so and offers only Cancel.
 */
@Composable
private fun NewDashboardDialog(
    donors: List<LibraryEntry>,
    onDismiss: () -> Unit,
    onCreate: (name: String, donorId: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var donorId by remember(donors) { mutableStateOf(donors.firstOrNull()?.id) }
    val canCreate = name.isNotBlank() && donorId != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New dashboard") },
        text = {
            if (donors.isEmpty()) {
                Text(
                    "A new dashboard needs a channel source. Import a .gdash bundle " +
                        "from LibreTune first — the new dashboard copies its channels " +
                        "(the decode contract) and its catalogue.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Name") },
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Channels source",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        "The new dashboard copies this dashboard's channels and catalogue. " +
                            "Compass and G-meter channels are always available.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    donors.forEach { donor ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { donorId = donor.id }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = donor.id == donorId,
                                onClick = { donorId = donor.id },
                            )
                            Text(
                                donor.name,
                                modifier = Modifier.padding(start = 4.dp),
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "The dashboard starts as one empty page.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            if (donors.isNotEmpty()) {
                TextButton(
                    enabled = canCreate,
                    onClick = { donorId?.let { onCreate(name.trim(), it) } },
                ) {
                    Text("Create")
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 6.dp,
    )
}

/**
 * The re-import decision from ADR 0004. The first option is selected by
 * default: the new bundle becomes the Baseline and the phone's documents
 * stand. Adopting is the destructive one, so its text says what is lost.
 */
@Composable
private fun ReimportDialog(
    pending: PendingImport,
    onChoose: (ReimportChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    var choice by remember(pending) { mutableStateOf(ReimportChoice.KeepEdits) }
    val name = pending.existing?.name ?: pending.summary.name

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Re-import \"$name\"") },
        text = {
            Column {
                Text(
                    "This dashboard is already installed and has documents on this phone.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                ReimportOption(
                    selected = choice == ReimportChoice.KeepEdits,
                    title = "Update baseline, keep my edits",
                    detail = "The new file becomes the reset target. Nothing you changed on this phone is lost.",
                    onClick = { choice = ReimportChoice.KeepEdits },
                )
                ReimportOption(
                    selected = choice == ReimportChoice.Adopt,
                    title = "Replace with new version (discard my edits)",
                    detail = "Your edits on this phone will be lost. The new file becomes the dashboard and its baseline.",
                    onClick = { choice = ReimportChoice.Adopt },
                )
                ReimportOption(
                    selected = choice == ReimportChoice.KeepBoth,
                    title = "Keep both",
                    detail = "The new version is added as a separate dashboard. The installed one stays exactly as it is.",
                    onClick = { choice = ReimportChoice.KeepBoth },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onChoose(choice) }) { Text("Import") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 6.dp,
    )
}

@Composable
private fun ReimportOption(
    selected: Boolean,
    title: String,
    detail: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.padding(start = 4.dp, top = 2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The card's actions (issue #57). Export opens this instead of the picker
 * directly, so share and rename live on the same surface the export does
 * without adding buttons to every card: on a phone in a car the card is one
 * row, and the name needs its width more than the actions do.
 *
 * Save to file is first because it is the primary path and stays exactly the
 * flow #56 verified: the system picker names and places the file.
 */
@Composable
private fun EntryActionsDialog(
    entry: LibraryEntry,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onRename: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        text = {
            Column {
                EntryAction(
                    title = "Save to file…",
                    detail = "Choose where the .gdash goes — Downloads, Drive, anywhere the picker offers.",
                    onClick = onSave,
                )
                EntryAction(
                    title = "Share…",
                    detail = "Send the .gdash to another app.",
                    onClick = onShare,
                )
                EntryAction(
                    title = "Rename…",
                    detail = "Change the name the library shows and every export carries.",
                    onClick = onRename,
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 6.dp,
    )
}

/** One tappable row in [EntryActionsDialog], in the re-import dialog's shape. */
@Composable
private fun EntryAction(title: String, detail: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(
            detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The rename dialog (issue #57), pre-filled with the name the library shows.
 * The dash document's name is the source of truth, so this is the name every
 * export carries; Cancel is harmless and a blank field cannot be confirmed.
 */
@Composable
private fun RenameDialog(
    entry: LibraryEntry,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
) {
    // Keyed on the entry: a rename of another dashboard never reuses this text.
    var name by remember(entry.id) { mutableStateOf(entry.name) }
    // A name the store would refuse cannot be confirmed: blank is a no-op and
    // the cap is the id cap. An imported name may already exceed it, so the
    // field can open over the counter and the user shortens it.
    val cleanName = name.trim()
    val canRename = cleanName.isNotEmpty() && cleanName.length <= MAX_DASHBOARD_NAME_LENGTH

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename dashboard") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    // Extra characters are refused, not silently trimmed: the
                    // cap is the id cap, so it is not a suggestion.
                    onValueChange = {
                        if (it.length <= MAX_DASHBOARD_NAME_LENGTH) name = it
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Name") },
                    supportingText = {
                        Text("${name.length} / $MAX_DASHBOARD_NAME_LENGTH")
                    },
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "The name travels with the dashboard's exports, and the library " +
                        "lists dashboards alphabetically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            // A blank dialog is a no-op, never a nameless entry.
            TextButton(enabled = canRename, onClick = { onRename(cleanName) }) {
                Text("Rename")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 6.dp,
    )
}

@Composable
private fun EmptyState(onImport: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("No dashboards yet", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(
            "Design the dash in LibreTune, export it as a .gdash bundle, then bring the file here. " +
                "The viewer only displays — it never writes to the ECU.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        FilledTonalButton(onClick = onImport) { Text("Import a bundle") }
        Spacer(Modifier.height(12.dp))
        Text(
            "A dashboard runs a test signal once you switch it on from the chrome bar.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EntryCard(
    entry: LibraryEntry,
    thumbnailFor: (String) -> File?,
    onOpen: () -> Unit,
    onActions: () -> Unit,
) {
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Thumbnail(entry.id, entry.name, thumbnailFor)
            Column(modifier = Modifier.padding(start = 14.dp).weight(1f)) {
                Text(
                    entry.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "${countLabel(entry.pages, "page")} · " +
                        "${countLabel(entry.gauges, "gauge")} · " +
                        countLabel(entry.instances, "instance"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (entry.signature != null) {
                    Spacer(Modifier.height(8.dp))
                    // The library holds the recorded signature only; the
                    // warning tone is reserved for a real live comparison.
                    SignatureChip(entry.signature, warning = false)
                }
            }
            // The entry's documents travel back to LibreTune as a .gdash; the
            // dialog behind this opens with save as the first, primary option
            // (issue #57).
            TextButton(onClick = onActions) { Text("Export") }
        }
    }
}

/** The INI the bundle was exported against, neutral until a comparison disagrees. */
@Composable
private fun SignatureChip(signature: String, warning: Boolean) {
    val container = if (warning) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val content = if (warning) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = container,
        contentColor = content,
    ) {
        Text(
            "INI · $signature",
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun countLabel(count: Int, noun: String): String =
    "$count $noun${if (count == 1) "" else "s"}"

/**
 * A rendered first page once the surface has cached one, otherwise a
 * deterministic placeholder. The PNG is written by [DashboardScreen] after the
 * first successful render.
 */
@Composable
private fun Thumbnail(id: String, name: String, thumbnailFor: (String) -> File?) {
    val file = remember(id) { thumbnailFor(id) }
    val bitmap = remember(file, file?.lastModified()) {
        file?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }
    }
    val shape = RoundedCornerShape(12.dp)

    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.size(104.dp, 59.dp).clip(shape),
        )
        return
    }

    val hue = remember(name) { (name.hashCode() and 0x7fffffff) % 360 }
    val start = Color.hsv(hue.toFloat(), 0.35f, 0.22f)
    val end = Color.hsv(hue.toFloat(), 0.55f, 0.10f)
    Box(
        modifier = Modifier
            .size(104.dp, 59.dp)
            .clip(shape)
            .background(Brush.linearGradient(listOf(start, end))),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.take(2).uppercase(),
            style = MaterialTheme.typography.titleLarge,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = Color(0xFFB8FFD0),
        )
    }
}
