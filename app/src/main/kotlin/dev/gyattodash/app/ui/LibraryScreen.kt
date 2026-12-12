package dev.gyattodash.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    entries: List<LibraryEntry>,
    message: String?,
    exportError: String?,
    thumbnailFor: (String) -> File?,
    onDismissMessage: () -> Unit,
    onDismissExportError: () -> Unit,
    onImport: () -> Unit,
    onOpen: (LibraryEntry) -> Unit,
    onExport: (LibraryEntry) -> Unit,
    onShareLog: () -> Unit,
) {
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
                    TextButton(onClick = onShareLog) { Text("Log") }
                    FilledTonalButton(
                        onClick = onImport,
                        modifier = Modifier.padding(end = 12.dp),
                    ) {
                        Text("Import")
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
                            onExport = { onExport(entry) },
                        )
                    }
                }
            }
        }
    }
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
            "A dashboard runs a test signal until an ECU is connected.",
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
    onExport: () -> Unit,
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
            // The entry's documents travel back to LibreTune as a .gdash.
            TextButton(onClick = onExport) { Text("Export") }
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
