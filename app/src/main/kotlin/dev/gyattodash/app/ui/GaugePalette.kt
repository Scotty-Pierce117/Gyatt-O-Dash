package dev.gyattodash.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.GaugeFamilies
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import kotlinx.serialization.json.JsonObject

/**
 * The **Add-gauge palette** (issue #65): the Edit bubble's "Add gauge" opens
 * this sheet, which lists the phone's saved gauges and one blank starter per
 * curated renderer. Tapping a row opens the preview window (issue #68
 * re-scope) instead of placing directly: the preview renders the gauge on its
 * test-signal sweep, and Place commits the add through the buffered session
 * (Back cancels and leaves this sheet open).
 *
 * - **Factory gauges** (issue #68) lists the seeded, read-only set above the
 *   user's own gauges, grouped into renderer-family sections (curated family
 *   order; alphabetical by name inside a family — issue #68 re-scope).
 *   Long-press offers Duplicate (the fork into a fully editable user entry)
 *   and Export, never Rename or Delete; the store refuses those writes as well.
 * - **Your gauges** loads the user's entries newest first; long-press opens the
 *   row actions (duplicate, rename, delete, export), and the trailing Export is
 *   the same action without the press.
 * - **Start from type** has no actions: a starter is disposable, so renaming or
 *   deleting one would describe nothing; a tap also previews before placing.
 * - **Import** reads a `.ltgauge` through the system picker; the store refuses
 *   a dashboard or any other JSON by name.
 * - **Paste gauge JSON** (issue #69) opens a text field that runs the same
 *   reader, sandbox gate and 4 MB / finite-value refusals as a file import —
 *   the fast return path from a chat on a phone. [onPaste] returns null on
 *   success or the refusal message so the dialog can stay open with the
 *   pasted text intact.
 *
 * Nothing here writes: a row tap calls [onPreview] / [onPreviewStarter] (the
 * caller opens the preview window and commits on Place), and the sheet closes
 * only after the add has succeeded. This split is what lets the palette be
 * exercised off-device through [LibraryStore].
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun GaugePaletteSheet(
    entries: List<GaugeLibrary.Entry>,
    /** The curated renderer ids with their labels, in engine order. */
    starters: List<Pair<String, String>>,
    /** An import or action result, in the store's words. */
    message: String?,
    /** Whether [message] is a refusal (shown as an error) or a confirmation. */
    messageIsError: Boolean,
    onDismiss: () -> Unit,
    onImport: () -> Unit,
    /** Pasted gauge JSON: returns null on success, or the refusal message. */
    onPaste: (String) -> String?,
    /** A saved gauge's document: the caller opens the preview window for it. */
    onPreview: (JsonObject) -> Unit,
    /** A curated renderer id: the caller mints the blank document and previews it. */
    onPreviewStarter: (String) -> Unit,
    onDuplicate: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onExport: (GaugeLibrary.Entry) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var actionsFor by remember { mutableStateOf<GaugeLibrary.Entry?>(null) }
    var renameFor by remember { mutableStateOf<GaugeLibrary.Entry?>(null) }
    var deleteFor by remember { mutableStateOf<GaugeLibrary.Entry?>(null) }
    var pasteOpen by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text("Add gauge", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Tap a gauge to preview it on the test signal, then tap Place to add it " +
                        "at the frame's centre; drag it where you want it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onImport) { Text("Import .ltgauge") }
                    TextButton(onClick = { pasteOpen = true }) { Text("Paste gauge JSON") }
                }
            }
            message?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (messageIsError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            val factoryEntries = entries.filter { it.readOnly }
                .sortedBy { it.name.lowercase() }
            val userEntries = entries.filterNot { it.readOnly }
            if (factoryEntries.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text("Factory gauges", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Tuned and ready to use, grouped by family. Your first edit saves a " +
                        "copy to Your gauges; long-press to Duplicate or Export.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                for (section in GaugeFamilies.sections(factoryEntries)) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "${section.family.label} · ${section.entries.size}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    for (entry in section.entries) {
                        PaletteRow(
                            title = entry.name,
                            detail = "Factory · ${entry.rendererId ?: "gauge"}",
                            onClick = { onPreview(entry.document) },
                            onLongClick = { actionsFor = entry },
                        )
                    }
                }
                Spacer(Modifier.height(20.dp))
                HorizontalDivider()
            }
            Spacer(Modifier.height(16.dp))
            Text("Your gauges", style = MaterialTheme.typography.titleMedium)
            if (userEntries.isEmpty()) {
                Spacer(Modifier.height(4.dp))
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
                    onClick = { onPreview(entry.document) },
                    onLongClick = { actionsFor = entry },
                    trailing = {
                        TextButton(onClick = { onExport(entry) }) { Text("Export") }
                    },
                )
            }

            Spacer(Modifier.height(20.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            Text("Start from type", style = MaterialTheme.typography.titleMedium)
            Text(
                "A blank gauge from the curated renderers, with its family defaults.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for ((renderer, label) in starters) {
                PaletteRow(
                    title = label,
                    detail = renderer,
                    onClick = { onPreviewStarter(renderer) },
                )
            }
        }
    }

    if (pasteOpen) {
        GaugePasteDialog(
            onDismiss = { pasteOpen = false },
            onConfirm = { text ->
                if (text.isBlank()) {
                    "Paste a gauge document (.ltgauge JSON) first."
                } else {
                    onPaste(text)
                }
            },
            onSuccess = { pasteOpen = false },
        )
    }

    // -- row actions ------------------------------------------------------------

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
                            onDuplicate(entry.id)
                        }
                        PaletteAction("Export .ltgauge") {
                            actionsFor = null
                            onExport(entry)
                        }
                    } else {
                        PaletteAction("Export .ltgauge") {
                            actionsFor = null
                            onExport(entry)
                        }
                        PaletteAction("Duplicate") {
                            actionsFor = null
                            onDuplicate(entry.id)
                        }
                        PaletteAction("Rename") {
                            actionsFor = null
                            renameFor = entry
                        }
                        PaletteAction("Delete") {
                            actionsFor = null
                            deleteFor = entry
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
                onRename(entry.id, name)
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
                        onDelete(entry.id)
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteFor = null }) { Text("Cancel") }
            },
        )
    }
}

/** One tappable palette row; a saved gauge adds a long-press and a trailing action. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PaletteRow(
    title: String,
    detail: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
