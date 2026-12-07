package dev.gyattodash.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.Bundles
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    entries: List<LibraryEntry>,
    message: String?,
    thumbnailFor: (String) -> File?,
    onDismissMessage: () -> Unit,
    onImport: () -> Unit,
    onOpen: (LibraryEntry) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Dashboards") },
                actions = { Button(onClick = onImport, modifier = Modifier.padding(end = 12.dp)) { Text("Import") } },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (message != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = onDismissMessage) { Text("OK") }
                }
            }

            if (entries.isEmpty()) {
                EmptyState(onImport = onImport)
            } else {
                LazyColumn(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(entries, key = { it.id }) { entry ->
                        EntryCard(
                            entry = entry,
                            thumbnailFor = thumbnailFor,
                            onOpen = { onOpen(entry) },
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
            "Design the dash in LibreTune, export it as a .gydash bundle, then bring the file here. " +
                "The viewer only displays — it never writes to the ECU.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onImport) { Text("Import a bundle") }
        Spacer(Modifier.height(12.dp))
        Text(
            "Import, storage and orientation work today. The gauge surface and the ECU link arrive next.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EntryCard(entry: LibraryEntry, thumbnailFor: (String) -> File?, onOpen: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumbnail(entry.id, entry.name, thumbnailFor)
            Column(modifier = Modifier.padding(start = 14.dp)) {
                Text(entry.name, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "${entry.pages} page${if (entry.pages == 1) "" else "s"} · " +
                        "${entry.gauges} gauge${if (entry.gauges == 1) "" else "s"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * A rendered first page when one has been cached, otherwise a deterministic
 * placeholder. `#8` writes `<id>.png` at import time; until then the tile is
 * honest about being a placeholder rather than pretending to be a render.
 */
@Composable
private fun Thumbnail(id: String, name: String, thumbnailFor: (String) -> File?) {
    val file = remember(id) { thumbnailFor(id) }
    val bitmap = remember(file) {
        file?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }
    }
    val shape = RoundedCornerShape(8.dp)

    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.size(96.dp, 54.dp).clip(shape),
        )
        return
    }

    val hue = remember(name) { (name.hashCode() and 0x7fffffff) % 360 }
    val start = Color.hsv(hue.toFloat(), 0.35f, 0.22f)
    val end = Color.hsv(hue.toFloat(), 0.55f, 0.10f)
    Box(
        modifier = Modifier
            .size(96.dp, 54.dp)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    entry: LibraryEntry,
    bundle: Bundle?,
    onBack: () -> Unit,
    onOrientation: (String) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(entry.name) },
                navigationIcon = {
                    OutlinedButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp)) {
                        Text("Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (bundle == null) {
                Text("This bundle could not be read.", color = MaterialTheme.colorScheme.error)
                return@Column
            }

            Text(
                "${entry.pages} page${if (entry.pages == 1) "" else "s"} · " +
                    "${entry.instances} placement${if (entry.instances == 1) "" else "s"} · " +
                    "${bundle.channels.entries.size} channels",
                style = MaterialTheme.typography.bodyMedium,
            )

            bundle.iniSignature?.let { signature ->
                Text(
                    "Exported against $signature",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(4.dp))
            Text("Orientation", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("landscape" to "Landscape", "portrait" to "Portrait", "sensor" to "Sensor").forEach { (value, label) ->
                    FilterChip(
                        selected = entry.orientation == value,
                        onClick = { onOrientation(value) },
                        label = { Text(label) },
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
            Text("Channels this dashboard needs", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Bundles.channels(bundle).take(3).forEach { AssistChip(onClick = {}, label = { Text(it) }) }
            }

            Spacer(Modifier.height(12.dp))
            Card {
                Column(Modifier.padding(16.dp)) {
                    Text("Live rendering is not in this build yet.", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Import, storage and orientation are done. The gauge surface — gauge-core in a " +
                            "WebView, driven by the decoder — lands with the viewer ticket, followed by the " +
                            "USB link.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
