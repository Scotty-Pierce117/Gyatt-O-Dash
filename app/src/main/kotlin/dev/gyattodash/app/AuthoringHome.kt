package dev.gyattodash.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.GaugeLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The global Author home: New chat, Revise existing… and saved history. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AuthoringHomeScreen(
    store: LibraryStore,
    conversations: AuthoringConversations,
    onNewChat: () -> Unit,
    onOpenConversation: (String) -> Unit,
    onReviseDashboard: (LibraryEntry, String) -> Unit,
    onReviseGauge: (GaugeLibrary.Entry) -> Unit,
    /** Standalone Activity back; null when embedded as the AI tab. */
    onClose: (() -> Unit)?,
    onSaveSkill: () -> Unit,
    onShareSkill: () -> Unit,
    onPasteDashboard: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var menuOpen by remember { mutableStateOf(false) }
    var summaries by remember { mutableStateOf<List<ConversationSummary>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    var renameFor by remember { mutableStateOf<ConversationSummary?>(null) }
    var deleteFor by remember { mutableStateOf<ConversationSummary?>(null) }
    var reviseOpen by remember { mutableStateOf(false) }
    var loadingRevise by remember { mutableStateOf(false) }
    var dashboards by remember { mutableStateOf<List<LibraryEntry>>(emptyList()) }
    var gauges by remember { mutableStateOf<List<GaugeLibrary.Entry>>(emptyList()) }

    fun refresh() {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { conversations.list() }
            }
            result.onSuccess { summaries = it }.onFailure {
                summaries = emptyList()
                message = it.message ?: "The conversation history could not be read."
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }

    fun openRevisePicker() {
        reviseOpen = true
        loadingRevise = true
        message = null
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { store.entries() to store.paletteEntries() }.getOrNull()
            }
            loadingRevise = false
            if (loaded == null) {
                message = "The library could not be read."
                reviseOpen = false
            } else {
                dashboards = loaded.first
                gauges = loaded.second
            }
        }
    }

    fun reviseDashboard(entry: LibraryEntry) {
        reviseOpen = false
        scope.launch {
            val opened = withContext(Dispatchers.IO) {
                runCatching { store.open(entry.id) }.getOrNull()
            }
            when (opened) {
                is OpenResult.Ready -> onReviseDashboard(entry, opened.bundleJson)
                is OpenResult.Unreadable -> message = opened.message
                null -> message = "This dashboard could not be read."
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "AI authoring",
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    if (onClose != null) {
                        IconButton(onClick = onClose) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "Authoring actions")
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        AuthoringTabModel.items().forEach { item ->
                            DropdownMenuItem(
                                text = { Text(item.label) },
                                leadingIcon = { AuthoringMenuIcon(item.action) },
                                onClick = {
                                    menuOpen = false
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
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                "Author a gauge or a whole dashboard with your own provider key. " +
                    "Every reply is validated and previewed; nothing enters your library " +
                    "until you accept it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onNewChat) { Text("New chat") }
                OutlinedButton(onClick = { openRevisePicker() }) { Text("Revise existing…") }
            }
            message?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text("History", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            if (summaries.isEmpty()) {
                Text(
                    "No conversations yet. Start a new chat or revise an existing gauge or dashboard.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(summaries, key = { it.id }) { summary ->
                        Card(
                            onClick = { onOpenConversation(summary.id) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            ),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        summary.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        historyDetail(summary),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                TextButton(onClick = { renameFor = summary }) { Text("Rename") }
                                TextButton(onClick = { deleteFor = summary }) { Text("Delete") }
                            }
                        }
                    }
                }
            }
        }
    }

    renameFor?.let { target ->
        RenameConversationDialog(
            current = target.title,
            onDismiss = { renameFor = null },
            onRename = { title ->
                renameFor = null
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { conversations.rename(target.id, title) } }
                    refresh()
                }
            },
        )
    }

    deleteFor?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteFor = null },
            title = { Text("Delete \"${target.title}\"?") },
            text = {
                Text(
                    "This removes the conversation and its stored photos from this device. " +
                        "Library gauges and dashboards it produced are not deleted.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteFor = null
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                runCatching { conversations.delete(target.id) }
                            }
                            refresh()
                        }
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteFor = null }) { Text("Cancel") }
            },
        )
    }

    if (reviseOpen) {
        AlertDialog(
            onDismissRequest = { reviseOpen = false },
            title = { Text("Revise existing…") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    if (loadingRevise) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.height(20.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(" Loading your library…", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        Text("Dashboards", style = MaterialTheme.typography.labelLarge)
                        if (dashboards.isEmpty()) {
                            Text(
                                "No dashboards yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        dashboards.forEach { entry ->
                            ReviseRow(
                                title = entry.name,
                                detail = "${entry.pages} page(s) · ${entry.gauges} gauge(s)",
                                onClick = { reviseDashboard(entry) },
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("Palette gauges", style = MaterialTheme.typography.labelLarge)
                        if (gauges.isEmpty()) {
                            Text(
                                "No palette gauges yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        gauges.forEach { entry ->
                            ReviseRow(
                                title = entry.name,
                                detail = if (entry.readOnly) "Factory gauge" else (entry.rendererId ?: "gauge"),
                                onClick = {
                                    reviseOpen = false
                                    onReviseGauge(entry)
                                },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { reviseOpen = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun ReviseRow(title: String, detail: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RenameConversationDialog(
    current: String,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
) {
    var title by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename conversation") },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Title") },
            )
        },
        confirmButton = {
            TextButton(onClick = { onRename(title) }) { Text("Rename") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

internal fun historyDetail(summary: ConversationSummary): String {
    val messages = if (summary.messageCount == 1) "1 message" else "${summary.messageCount} messages"
    val lineage = when (summary.targetKind) {
        ConversationTargetKind.GAUGE -> "Gauge" + (summary.linkedName?.let { " · $it" } ?: "")
        ConversationTargetKind.DASHBOARD -> "Dashboard" + (summary.linkedName?.let { " · $it" } ?: "")
        ConversationTargetKind.UNSET ->
            summary.linkedName?.let { "Design · $it" } ?: "New design"
    }
    return "$lineage · $messages"
}
