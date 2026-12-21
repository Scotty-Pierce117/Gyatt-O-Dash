package dev.gyattodash.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One action behind a saved conversation row's trailing overflow. */
internal enum class ConversationRowAction { Rename, Delete }

internal data class ConversationRowMenuItem(
    val action: ConversationRowAction,
    val label: String,
)

/** The AI home history-row overflow: Rename and Delete, nothing else. */
internal object ConversationRowMenu {
    val items: List<ConversationRowMenuItem> = listOf(
        ConversationRowMenuItem(ConversationRowAction.Rename, "Rename"),
        ConversationRowMenuItem(ConversationRowAction.Delete, "Delete"),
    )
}

internal fun routeConversationRowAction(
    action: ConversationRowAction,
    rename: () -> Unit,
    delete: () -> Unit,
) {
    when (action) {
        ConversationRowAction.Rename -> rename()
        ConversationRowAction.Delete -> delete()
    }
}

/** One trashed conversation whose Undo snackbar owns its trash token (#158). */
internal data class PendingConversationUndo(
    val token: String,
    val title: String,
)

/** The new pending Undo plus any older tokens a replaced snackbar must purge. */
internal data class ConversationUndoStart(
    val current: PendingConversationUndo,
    val purgeTokens: List<String>,
)

/** The current Undo snackbar owner plus any trash tokens to purge now. */
internal data class ConversationUndoUpdate(
    val current: PendingConversationUndo?,
    val purgeTokens: List<String>,
)

/** Whether deleting a history row can proceed or must warn about a running reply. */
internal enum class ConversationDeleteGate { DeleteNow, WarnRunningReply }

internal fun conversationDeleteGate(
    activeReplyConversationId: String?,
    targetId: String,
): ConversationDeleteGate =
    if (activeReplyConversationId != null && activeReplyConversationId == targetId) {
        ConversationDeleteGate.WarnRunningReply
    } else {
        ConversationDeleteGate.DeleteNow
    }

internal fun conversationDeletedMessage(title: String): String = "Deleted \"$title\""

/** What a finished Undo snackbar does to its temporary trash slot. */
internal enum class ConversationUndoDisposition { Restore, Purge }

internal fun conversationUndoDisposition(actionPerformed: Boolean): ConversationUndoDisposition =
    if (actionPerformed) ConversationUndoDisposition.Restore else ConversationUndoDisposition.Purge

/**
 * A newer delete replaces the single Undo snackbar; the older conversation's
 * snackbar is going away, so its token is permanently purged immediately.
 */
internal fun beginConversationUndo(
    previous: PendingConversationUndo?,
    next: PendingConversationUndo,
): ConversationUndoStart {
    val older = previous?.takeIf { it.token != next.token }?.token
    return ConversationUndoStart(
        current = next,
        purgeTokens = listOfNotNull(older),
    )
}

/**
 * Orders rapid conversation deletes by user action rather than IO completion:
 * a newer delete owns the single Undo snackbar, and any older token is purged
 * immediately even when its trash move finishes later.
 */
internal class ConversationUndoSequencer {
    private var nextSequence: Long = 0L
    private var currentSequence: Long = 0L
    private var current: PendingConversationUndo? = null

    /** Registers one delete action in user-action order. */
    fun beginDelete(): Long {
        nextSequence += 1
        return nextSequence
    }

    /** Records a successful trash move for [sequence]. */
    fun completeDelete(sequence: Long, token: String, title: String): ConversationUndoUpdate {
        val next = PendingConversationUndo(token = token, title = title)
        if (sequence < currentSequence) {
            return ConversationUndoUpdate(current = current, purgeTokens = listOf(token))
        }
        val started = beginConversationUndo(previous = current, next = next)
        current = started.current
        currentSequence = sequence
        return ConversationUndoUpdate(
            current = started.current,
            purgeTokens = started.purgeTokens,
        )
    }

    /** Clears the owner once its snackbar ended so a later delete cannot purge it. */
    fun clearOwner(undo: PendingConversationUndo) {
        if (current == undo) current = null
    }
}

/**
 * Runs the Undo snackbar's restore or purge outcome in a NonCancellable IO
 * context so leaving composition cannot skip the durable trash side effect.
 */
internal suspend fun applyConversationUndoOutcome(
    disposition: ConversationUndoDisposition,
    restore: suspend () -> ConversationRestoreResult,
    purge: suspend () -> Unit,
): ConversationRestoreResult? = withContext(NonCancellable + Dispatchers.IO) {
    when (disposition) {
        ConversationUndoDisposition.Restore -> runCatching { restore() }.getOrElse {
            ConversationRestoreResult.Failed(
                it.message ?: "The conversation could not be restored.",
            )
        }
        ConversationUndoDisposition.Purge -> {
            runCatching { purge() }
            null
        }
    }
}

/** Permanently drops one trash slot durably, even if the UI scope is gone. */
internal suspend fun purgeConversationTrashDurably(
    conversations: AuthoringConversations,
    token: String,
) {
    withContext(NonCancellable + Dispatchers.IO) {
        runCatching { conversations.purgeDeleted(token) }
    }
}

/** One action behind a chat design card's long-press sheet (Spec #93, Ticket C). */
internal enum class DesignCardAction { SaveToLibrary, SaveToDevice, Share }

internal data class DesignCardMenuItem(
    val action: DesignCardAction,
    val label: String,
    val supporting: String? = null,
)

/**
 * The design card's long-press sheet: exactly Save to library, Save to device
 * and Share, in that order. Exporting/sharing is non-destructive and never
 * leaves the chat; Save to library is the only action that writes the library.
 */
internal object DesignCardMenu {
    val items: List<DesignCardMenuItem> = listOf(
        DesignCardMenuItem(
            DesignCardAction.SaveToLibrary,
            "Save to library",
            "Adds a new library entry",
        ),
        DesignCardMenuItem(
            DesignCardAction.SaveToDevice,
            "Save to device",
        ),
        DesignCardMenuItem(
            DesignCardAction.Share,
            "Share",
        ),
    )
}

internal fun routeDesignCardAction(
    action: DesignCardAction,
    saveToLibrary: () -> Unit,
    saveToDevice: () -> Unit,
    share: () -> Unit,
) {
    when (action) {
        DesignCardAction.SaveToLibrary -> saveToLibrary()
        DesignCardAction.SaveToDevice -> saveToDevice()
        DesignCardAction.Share -> share()
    }
}

/** The Author home plus FAB stays visible except while the keyboard covers it. */
internal fun authoringHomeFabVisible(imeVisible: Boolean): Boolean = !imeVisible

/** The global Author home: saved history and the new-chat plus FAB. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AuthoringHomeScreen(
    conversations: AuthoringConversations,
    onNewChat: () -> Unit,
    onOpenConversation: (String) -> Unit,
    /** Standalone Activity back; null when embedded in the AI screen. */
    onClose: (() -> Unit)?,
    onSaveSkill: () -> Unit,
    onShareSkill: () -> Unit,
    onPasteDashboard: () -> Unit,
    /** The conversation whose AI reply is currently running, if any (#158). */
    activeReplyConversationId: () -> String? = { null },
    /** Cancels the running reply because its conversation is being deleted (#158). */
    cancelReplyForDeletion: (String) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var menuOpen by remember { mutableStateOf(false) }
    var openRowMenuId by remember { mutableStateOf<String?>(null) }
    var summaries by remember { mutableStateOf<List<ConversationSummary>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    var renameFor by remember { mutableStateOf<ConversationSummary?>(null) }
    var warningDeleteFor by remember { mutableStateOf<ConversationSummary?>(null) }
    var pendingUndo by remember { mutableStateOf<PendingConversationUndo?>(null) }
    val undoSequencer = remember { ConversationUndoSequencer() }
    val purgedTokens = remember { mutableSetOf<String>() }
    val snackbarHostState = remember { SnackbarHostState() }
    val imeVisible = WindowInsets.isImeVisible
    val rowGesturesEnabled = !menuOpen &&
        openRowMenuId == null &&
        renameFor == null &&
        warningDeleteFor == null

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

    /**
     * One delete path for both full swipe and the row overflow (#158): remove
     * the row from the visible history immediately, trash the folder off-main,
     * then show the Undo snackbar. Library entries it produced are untouched.
     */
    fun deleteConversation(target: ConversationSummary) {
        val sequence = undoSequencer.beginDelete()
        summaries = summaries.filterNot { it.id == target.id }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { conversations.deleteForUndo(target.id) }.getOrElse {
                    ConversationDeleteResult.Failed(
                        it.message ?: "The conversation could not be deleted.",
                    )
                }
            }
            when (result) {
                is ConversationDeleteResult.Ok -> {
                    val update = undoSequencer.completeDelete(
                        sequence = sequence,
                        token = result.token,
                        title = target.title,
                    )
                    if (update.current != pendingUndo) pendingUndo = update.current
                    update.purgeTokens.forEach { token ->
                        if (purgedTokens.add(token)) {
                            scope.launch {
                                purgeConversationTrashDurably(conversations, token)
                            }
                        }
                    }
                }
                is ConversationDeleteResult.Failed -> {
                    summaries = (summaries + target).sortedWith(conversationSummaryOrder)
                    message = result.message
                    refresh()
                }
            }
        }
    }

    fun requestDelete(target: ConversationSummary) {
        openRowMenuId = null
        when (conversationDeleteGate(activeReplyConversationId(), target.id)) {
            ConversationDeleteGate.WarnRunningReply -> warningDeleteFor = target
            ConversationDeleteGate.DeleteNow -> deleteConversation(target)
        }
    }

    LaunchedEffect(Unit) { refresh() }

    LaunchedEffect(pendingUndo) {
        val undo = pendingUndo ?: return@LaunchedEffect
        val result = try {
            snackbarHostState.showSnackbar(
                message = conversationDeletedMessage(undo.title),
                actionLabel = "Undo",
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
        } catch (e: CancellationException) {
            // A newer delete replaced this snackbar (or the screen left): the
            // older conversation is no longer restorable, so purge it durably.
            undoSequencer.clearOwner(undo)
            if (purgedTokens.add(undo.token)) {
                purgeConversationTrashDurably(conversations, undo.token)
            }
            throw e
        }
        val disposition = conversationUndoDisposition(result == SnackbarResult.ActionPerformed)
        // This token no longer owns the Undo action; clearing the sequencer
        // owner now keeps a newer delete from purging a token about to restore.
        undoSequencer.clearOwner(undo)
        val shouldPurge = disposition == ConversationUndoDisposition.Purge &&
            purgedTokens.add(undo.token)
        val restored = applyConversationUndoOutcome(
            disposition = disposition,
            restore = { conversations.restoreDeleted(undo.token) },
            purge = {
                if (shouldPurge) conversations.purgeDeleted(undo.token)
            },
        )
        if (restored is ConversationRestoreResult.Failed) {
            message = restored.message
        }
        if (disposition == ConversationUndoDisposition.Restore) {
            refresh()
        }
        if (pendingUndo == undo) pendingUndo = null
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            if (authoringHomeFabVisible(imeVisible)) {
                SmallFloatingActionButton(onClick = onNewChat) {
                    Icon(painterResource(R.drawable.ic_add), contentDescription = "New chat")
                }
            }
        },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "AI authoring",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        InfoHint(
                            title = "AI authoring",
                            detail = "Author a gauge or a whole dashboard with your own provider key. " +
                                "Each reply is validated structurally and against the active definition " +
                                "before it opens in preview.",
                        )
                    }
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
                "Nothing enters your library until you accept it.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            var lastMessage by remember { mutableStateOf<String?>(null) }
            if (message != null) lastMessage = message
            AnimatedVisibility(
                visible = message != null,
                enter = fadeIn(tween(durationMillis = 180)) + expandVertically(
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                ),
                exit = fadeOut(tween(durationMillis = 120)) + shrinkVertically(
                    animationSpec = tween(durationMillis = 180, easing = FastOutLinearInEasing),
                ),
            ) {
                lastMessage?.let { text ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Filled.Info,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(text, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "History",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(6.dp))
            Crossfade(
                targetState = summaries.isEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                label = "authoringHistoryState",
            ) { empty ->
                if (empty) {
                    // Scroll within the remaining height so a short landscape
                    // window can still reach the whole empty-state card
                    // (issue #116 M3).
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = AUTHORING_HOME_FAB_CLEARANCE_DP.dp),
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_history),
                                    contentDescription = null,
                                    modifier = Modifier.size(28.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "No conversations yet",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "Tap the + button to start a new chat.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = AUTHORING_HOME_FAB_CLEARANCE_DP.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(summaries, key = { it.id }) { summary ->
                            ConversationHistoryCard(
                                summary = summary,
                                gesturesEnabled = rowGesturesEnabled,
                                menuOpen = openRowMenuId == summary.id,
                                onMenuOpenChange = { open ->
                                    openRowMenuId = when {
                                        open -> summary.id
                                        openRowMenuId == summary.id -> null
                                        else -> openRowMenuId
                                    }
                                },
                                modifier = Modifier.animateItem(
                                    fadeInSpec = tween(durationMillis = 180),
                                    placementSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                    fadeOutSpec = tween(durationMillis = 150),
                                ),
                                onOpen = { onOpenConversation(summary.id) },
                                onRename = { renameFor = summary },
                                onDelete = { requestDelete(summary) },
                            )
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

    warningDeleteFor?.let { target ->
        AlertDialog(
            onDismissRequest = { warningDeleteFor = null },
            title = { Text("Delete \"${target.title}\"?") },
            text = {
                DialogTextColumn {
                    Text(
                        "An AI reply is still running in this conversation. " +
                            "Delete will stop the reply. Undo brings back the conversation " +
                            "and its photos, but not the stopped reply.",
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        warningDeleteFor = null
                        cancelReplyForDeletion(target.id)
                        deleteConversation(target)
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { warningDeleteFor = null }) { Text("Cancel") }
            },
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            tonalElevation = 6.dp,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationHistoryCard(
    summary: ConversationSummary,
    gesturesEnabled: Boolean,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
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
                    latestDelete()
                    true
                }
                SwipeDecision.Ignore -> direction == RowSwipeDirection.Settled
            }
        },
    )
    // A row must never stay stuck dismissed (e.g. when the active-reply warning
    // keeps it in the list); snap back after the swipe once deletion is routed.
    LaunchedEffect(dismissState.currentValue) {
        if (dismissState.currentValue != SwipeToDismissBoxValue.Settled) {
            dismissState.snapTo(SwipeToDismissBoxValue.Settled)
        }
    }
    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier.fillMaxWidth(),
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
                label = "conversationSwipeDeleteBackground",
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(backgroundColor),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = "Delete ${summary.title}",
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(end = 24.dp),
                )
            }
        },
    ) {
        Card(
            onClick = onOpen,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        ) {
            Row(
                modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.size(36.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(R.drawable.ic_auto_awesome),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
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
                Box {
                    IconButton(onClick = { onMenuOpenChange(true) }) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = "Actions for ${summary.title}",
                        )
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { onMenuOpenChange(false) },
                    ) {
                        ConversationRowMenu.items.forEach { item ->
                            DropdownMenuItem(
                                text = { Text(item.label) },
                                leadingIcon = { ConversationRowMenuIcon(item.action) },
                                colors = if (item.action == ConversationRowAction.Delete) {
                                    MenuDefaults.itemColors(
                                        textColor = MaterialTheme.colorScheme.error,
                                    )
                                } else {
                                    MenuDefaults.itemColors()
                                },
                                onClick = {
                                    onMenuOpenChange(false)
                                    routeConversationRowAction(
                                        item.action,
                                        rename = onRename,
                                        delete = onDelete,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationRowMenuIcon(action: ConversationRowAction) {
    when (action) {
        ConversationRowAction.Rename -> Icon(Icons.Filled.Edit, contentDescription = null)
        ConversationRowAction.Delete -> Icon(
            Icons.Filled.Delete,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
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
            DialogTextColumn {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    label = { Text("Title") },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onRename(title) }) { Text("Rename") }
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
