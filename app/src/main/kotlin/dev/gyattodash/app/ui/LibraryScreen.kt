package dev.gyattodash.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.EcuDefinition
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The **Dashboards home** shell destination (spec #155): one compact Material 3
 * top bar with the tappable app logo (opening the Credits popup), an inline
 * fixed live-filter search pill, an AI action and a Settings action. The body
 * lists compact tonal rows with thumbnail, name and metadata (signature folded
 * in). Each row opens on tap, has a trailing overflow (and long-press) action
 * sheet with Share / Save to file / Duplicate / Rename / Delete, and a full
 * end-to-start swipe deletes through the durable-trash store with an Undo
 * snackbar owned by the shell. The shell's small plus FAB opens a speed dial
 * with New dashboard (this screen's sheet) and Import .gdash bundle.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    entries: List<LibraryEntry>,
    /** False while the first off-main library index read is in flight. */
    libraryLoaded: Boolean = true,
    /** Stored definitions by id, for each row's linked family · signature. */
    definitionsById: Map<String, EcuDefinition> = emptyMap(),
    /** The one active definition; a new dashboard clones it. */
    activeDefinition: EcuDefinition? = null,
    crashBanner: String?,
    onDismissCrashBanner: () -> Unit,
    exportError: String?,
    pendingImport: PendingImport?,
    thumbnailFor: (String) -> File?,
    /** Per-entry render generations, bumped when that row's PNG commits. */
    thumbnailRevisions: Map<String, State<Int>> = emptyMap(),
    newDashboardOpen: Boolean,
    onNewDashboardOpenChange: (Boolean) -> Unit,
    onDismissExportError: () -> Unit,
    onChooseReimport: (ReimportChoice) -> Unit,
    onDismissReimport: () -> Unit,
    onImport: () -> Unit,
    onCreateDashboard: (name: String) -> Unit,
    onOpenDefinitions: () -> Unit = {},
    onOpenAi: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpen: (LibraryEntry) -> Unit,
    onExport: (LibraryEntry) -> Unit,
    onShare: (LibraryEntry) -> Unit,
    onRename: (LibraryEntry, String) -> Unit,
    onDuplicate: (LibraryEntry) -> Unit,
    onDelete: (LibraryEntry) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var searchFocused by remember { mutableStateOf(false) }
    val searchContainer by animateColorAsState(
        targetValue = if (searchFocused) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = tween(durationMillis = 180),
        label = "searchFieldContainer",
    )
    var creditsOpen by rememberSaveable { mutableStateOf(false) }
    // The row action sheet, rename dialog, credits popup and sheets are modal:
    // swipes are disabled while any modal is up so a gesture cannot delete
    // behind it.
    var actionsFor by remember { mutableStateOf<LibraryEntry?>(null) }
    var renameFor by remember { mutableStateOf<LibraryEntry?>(null) }
    val modalOpen = actionsFor != null ||
        renameFor != null ||
        creditsOpen ||
        newDashboardOpen ||
        pendingImport != null ||
        exportError != null
    val visible = remember(entries, query, definitionsById) {
        filterDashboards(entries, query, definitionsById)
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
    // A failed re-bundle names the gauge and the channel; a banner would be
    // read as "nothing happened", so it takes the screen until dismissed.
    if (exportError != null) {
        AlertDialog(
            onDismissRequest = onDismissExportError,
            title = { Text("Export failed") },
            text = {
                DialogTextColumn {
                    Text(exportError)
                }
            },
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
    if (creditsOpen) {
        CreditsDialog(onDismiss = { creditsOpen = false })
    }

    Scaffold(
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.union(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
        ),
        topBar = {
            TopAppBar(
                windowInsets = TopAppBarDefaults.windowInsets.union(
                    WindowInsets.displayCutout.only(
                        WindowInsetsSides.Horizontal + WindowInsetsSides.Top,
                    ),
                ),
                navigationIcon = {
                    IconButton(
                        onClick = { creditsOpen = true },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Image(
                            painter = painterResource(R.mipmap.ic_launcher),
                            contentDescription = "Credits",
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape),
                        )
                    }
                },
                title = {
                    TextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { searchFocused = it.isFocused },
                        placeholder = {
                            Text(
                                "Search dashboards",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Filled.Search,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription = "Clear search",
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        shape = MaterialTheme.shapes.extraLarge,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = searchContainer,
                            unfocusedContainerColor = searchContainer,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                        ),
                    )
                },
                actions = {
                    IconButton(onClick = onOpenAi) {
                        Icon(
                            painterResource(R.drawable.ic_auto_awesome),
                            contentDescription = "AI",
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            Icons.Filled.Settings,
                            contentDescription = "Settings",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                    actionIconContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                // Scaffold's padding already reserves nav-bar/cutout insets;
                // consume it before IME padding so search results scroll clear
                // of the keyboard without stacking a nav-bar gap above it
                // (issue #116 M5/M6).
                .consumeWindowInsets(padding)
                .imePadding(),
        ) {
            var lastCrashBanner by remember { mutableStateOf(crashBanner) }
            if (crashBanner != null) lastCrashBanner = crashBanner
            AnimatedVisibility(
                visible = crashBanner != null,
                enter = fadeIn(tween(durationMillis = 180)) + expandVertically(
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                ),
                exit = fadeOut(tween(durationMillis = 140)) + shrinkVertically(
                    animationSpec = tween(durationMillis = 180, easing = FastOutLinearInEasing),
                ),
            ) {
                lastCrashBanner?.let { banner ->
                    CrashBanner(
                        text = banner,
                        onDismiss = onDismissCrashBanner,
                    )
                }
            }

            when {
                entries.isEmpty() && !libraryLoaded -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
                entries.isEmpty() -> EmptyState(onImport = onImport)
                visible.isEmpty() -> SearchEmptyState(
                    query = query,
                    onClear = { query = "" },
                )
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 96.dp),
                ) {
                    items(visible, key = { it.id }) { entry ->
                        val thumbnailRevision = thumbnailRevisions[entry.id]?.value ?: 0
                        Column(
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(durationMillis = 180),
                                placementSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                                fadeOutSpec = tween(durationMillis = 150),
                            ),
                        ) {
                            DashboardRow(
                                entry = entry,
                                definition = definitionsById[entry.definitionId],
                                thumbnailFor = thumbnailFor,
                                thumbnailRevision = thumbnailRevision,
                                gesturesEnabled = !modalOpen,
                                onOpen = { onOpen(entry) },
                                onActions = { actionsFor = entry },
                                onDelete = onDelete,
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            )
                        }
                    }
                }
            }
        }
    }

    actionsFor?.let { entry ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        AppBottomSheet(
            onDismissRequest = { actionsFor = null },
            sheetState = sheetState,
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
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                SheetAction(
                    label = "Share",
                    onClick = {
                        actionsFor = null
                        onShare(entry)
                    },
                    icon = {
                        Icon(Icons.Filled.Share, contentDescription = null)
                    },
                )
                SheetAction(
                    label = "Save to file",
                    onClick = {
                        actionsFor = null
                        onExport(entry)
                    },
                    icon = {
                        Icon(painterResource(R.drawable.ic_save), contentDescription = null)
                    },
                )
                SheetAction(
                    label = "Duplicate",
                    onClick = {
                        actionsFor = null
                        onDuplicate(entry)
                    },
                    icon = {
                        Icon(painterResource(R.drawable.ic_content_copy), contentDescription = null)
                    },
                )
                SheetAction(
                    label = "Rename",
                    onClick = {
                        actionsFor = null
                        renameFor = entry
                    },
                    icon = {
                        Icon(Icons.Filled.Edit, contentDescription = null)
                    },
                )
                SheetAction(
                    label = "Delete",
                    onClick = {
                        actionsFor = null
                        onDelete(entry)
                    },
                    tint = MaterialTheme.colorScheme.error,
                    icon = {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    },
                )
            }
        }
    }

    if (newDashboardOpen) {
        NewDashboardSheet(
            activeDefinition = activeDefinition,
            onDismiss = { onNewDashboardOpenChange(false) },
            onOpenDefinitions = onOpenDefinitions,
            onCreate = { name ->
                onNewDashboardOpenChange(false)
                onCreateDashboard(name)
            },
        )
    }
}

@Composable
private fun CrashBanner(text: String, onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = onDismiss) {
                Text("Dismiss", color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun DashboardRow(
    entry: LibraryEntry,
    definition: EcuDefinition?,
    thumbnailFor: (String) -> File?,
    thumbnailRevision: Int,
    gesturesEnabled: Boolean,
    onOpen: () -> Unit,
    onActions: () -> Unit,
    onDelete: (LibraryEntry) -> Unit,
) {
    val latestDelete by rememberUpdatedState(onDelete)
    val latestGestures by rememberUpdatedState(gesturesEnabled)
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { target ->
            val direction = when (target) {
                SwipeToDismissBoxValue.StartToEnd -> RowSwipeDirection.StartToEnd
                SwipeToDismissBoxValue.EndToStart -> RowSwipeDirection.EndToStart
                else -> RowSwipeDirection.Settled
            }
            when (swipeDeleteDecision(direction, latestGestures)) {
                SwipeDecision.Delete -> {
                    latestDelete(entry)
                    true
                }
                SwipeDecision.Ignore -> direction == RowSwipeDirection.Settled
            }
        },
    )
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        gesturesEnabled = gesturesEnabled,
        backgroundContent = {
            val backgroundColor by animateColorAsState(
                targetValue = if (dismissState.dismissDirection == SwipeToDismissBoxValue.EndToStart) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0f)
                },
                animationSpec = tween(durationMillis = 180),
                label = "swipeDeleteBackground",
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(backgroundColor),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = "Delete ${entry.name}",
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(end = 24.dp),
                )
            }
        },
    ) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = onOpen,
                        onLongClick = onActions,
                    )
                    .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Thumbnail(entry.id, thumbnailFor, thumbnailRevision)
                Column(
                    modifier = Modifier
                        .padding(start = 14.dp)
                        .weight(1f),
                ) {
                    Text(
                        entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        dashboardMeta(entry, definition),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onActions) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = "Actions for ${entry.name}",
                    )
                }
            }
        }
    }
}

@Composable
private fun SheetAction(
    label: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    icon: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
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
 * ADR 0004's "From-scratch dashes clone a manifest" and ADR 0008's one active
 * definition: a phone-authored dashboard takes its channel contract from the
 * active ECU definition. The sheet is a Material 3 bottom sheet opened by the
 * shell's New dashboard FAB; with no active definition it explains why and
 * offers Add definitions instead of a dead Create.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewDashboardSheet(
    activeDefinition: EcuDefinition?,
    onDismiss: () -> Unit,
    onOpenDefinitions: () -> Unit,
    onCreate: (name: String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by remember { mutableStateOf("") }
    val cleanName = name.trim()
    val canCreate = cleanName.isNotEmpty() &&
        cleanName.length <= MAX_DASHBOARD_NAME_LENGTH &&
        activeDefinition != null

    AppBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "New dashboard",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineSmall,
                )
                InfoHint(
                    title = "New dashboard",
                    detail = "Copies the active ECU definition's channels and catalogue; " +
                        "compass and G-meter device channels are always available.",
                )
            }
            Spacer(Modifier.height(4.dp))
            if (activeDefinition == null) {
                Text(
                    "Add or choose an active ECU definition first.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = {
                    onDismiss()
                    onOpenDefinitions()
                }) {
                    Text("Add definitions")
                }
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = onDismiss) { Text("Cancel") }
            } else {
                OutlinedTextField(
                    value = name,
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
                Spacer(Modifier.height(12.dp))
                Text(
                    "Active ECU definition",
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(4.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Text(
                        activeDefinition.label,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Starts as one empty page.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = canCreate,
                        onClick = { onCreate(cleanName) },
                    ) {
                        Text("Create")
                    }
                }
            }
        }
    }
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
            DialogTextColumn {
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
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Rename dashboard", modifier = Modifier.weight(1f))
                InfoHint(
                    title = "Dashboard name",
                    detail = "The name travels with the dashboard's exports, and the " +
                        "library lists dashboards alphabetically.",
                )
            }
        },
        text = {
            DialogTextColumn {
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
    CenteredScrollColumn(contentPadding = PaddingValues(32.dp)) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Icon(
                painterResource(R.drawable.ic_dashboard),
                contentDescription = null,
                modifier = Modifier.padding(18.dp).size(36.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("No dashboards yet", style = MaterialTheme.typography.headlineSmall)
            InfoHint(
                title = "Dashboards",
                detail = "Dashboards display ECU data read-only; the phone never writes to the ECU.",
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Import a .gdash bundle or create one from the active ECU definition.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onImport) {
            Icon(
                painterResource(R.drawable.ic_upload),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text("Import a bundle")
        }
    }
}

@Composable
private fun SearchEmptyState(query: String, onClear: () -> Unit) {
    CenteredScrollColumn(contentPadding = PaddingValues(32.dp)) {
        Text(
            "No dashboards match \"${query.trim()}\"",
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onClear) { Text("Clear search") }
    }
}

/**
 * A rendered first page from the offscreen thumbnail renderer (issue #104).
 * While a render is pending or for an unreadable entry it shows a neutral
 * themed placeholder, never the dashboard name's initials: rows are tied to
 * their actual rendered cluster.
 */
@Composable
private fun Thumbnail(id: String, thumbnailFor: (String) -> File?, revision: Int) {
    val lookup by rememberUpdatedState(thumbnailFor)
    val density = LocalDensity.current
    val targetWidth = with(density) { 88.dp.roundToPx() }
    val targetHeight = with(density) { 50.dp.roundToPx() }
    // Cached bitmaps show immediately on scroll/search re-entry; file checks
    // and decoding stay on Dispatchers.IO (issue #107).
    var bitmap by remember(id, targetWidth, targetHeight) {
        mutableStateOf(LibraryThumbnailImages.peek(id, targetWidth, targetHeight))
    }
    LaunchedEffect(id, revision, targetWidth, targetHeight) {
        val request = LibraryThumbnailImages.beginLoad(id, targetWidth, targetHeight)
        val resolve = lookup
        bitmap = withContext(Dispatchers.IO) {
            val file = runCatching { resolve(id) }.getOrNull()
            if (file == null) {
                LibraryThumbnailImages.evict(id)
                null
            } else {
                LibraryThumbnailImages.load(request, file, targetWidth, targetHeight)
            }
        }
    }
    val shown = bitmap
    val shape = RoundedCornerShape(10.dp)
    val background = MaterialTheme.colorScheme.surfaceContainerHigh

    if (shown != null) {
        Image(
            bitmap = shown.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier
                .size(88.dp, 50.dp)
                .clip(shape)
                .background(background),
        )
        return
    }

    Box(
        modifier = Modifier
            .size(88.dp, 50.dp)
            .clip(shape)
            .background(background),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_dashboard),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.size(22.dp),
        )
    }
}
