package dev.gyattodash.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.LlmProviderConfig
import dev.gyattodash.decoder.UnresolvedBinding
import kotlinx.coroutines.launch

/**
 * Shared staged-dashboard preview surface for both the live Accept/Discard
 * flow and a historical design card's read-only preview (Spec #93).
 *
 * The Rendered / Code tabs sit over the same live [DashboardScreen]: the
 * WebView stays composed and untouched underneath the opaque Code pane, so
 * switching tabs never resets the dashboard or its test-signal state. Header
 * actions carry Save to device / Share on both tabs; the bottom
 * [StagedPreviewUi] keeps the test-signal toggle, editable name, warnings and
 * Accept / Discard (hidden when [readOnly]).
 */
@Composable
internal fun StagedDashboardPreviewHost(
    previewKey: String,
    entry: LibraryEntry,
    bundle: Bundle?,
    bundleJson: String?,
    openError: String?,
    store: LibraryStore,
    settings: Settings,
    onSettings: (Settings) -> Unit,
    authoringConfig: LlmProviderConfig?,
    onAuthoringConfig: (LlmProviderConfig) -> Unit,
    authoringProfiles: AuthoringProfilesState?,
    authoringProfilesUnavailable: Boolean,
    authoringProfileActions: AuthoringProfileActions,
    rawJson: String,
    headerName: String,
    readOnly: Boolean,
    busy: Boolean,
    message: String?,
    messageIsError: Boolean,
    warnings: List<UnresolvedBinding>,
    editableName: String? = null,
    onEditableNameChange: ((String) -> Unit)? = null,
    onAccept: () -> Unit = {},
    onDiscard: () -> Unit,
    onSaveToDevice: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    activeDefinition: EcuDefinition? = null,
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var tabState by rememberSaveable(previewKey, stateSaver = PreviewTabStateSaver) {
        mutableStateOf(StagedPreviewTabs.initial())
    }
    val tab = tabState.tab
    val codeCollapsed = tabState.codeCollapsed

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        val previewLayout = stagedPreviewLayoutFor(
            widthDp = maxWidth.value,
            heightDp = maxHeight.value,
            imeVisible = rememberImeVisible(),
            readOnly = readOnly,
        )
        DashboardScreen(
            entry = entry,
            bundle = bundle,
            bundleJson = bundleJson,
            openError = openError,
            store = store,
            settings = settings,
            onSettings = onSettings,
            authoringConfig = authoringConfig,
            onAuthoringConfig = onAuthoringConfig,
            authoringProfiles = authoringProfiles,
            authoringProfilesUnavailable = authoringProfilesUnavailable,
            authoringProfileActions = authoringProfileActions,
            onBack = onDiscard,
            activeDefinition = activeDefinition,
            preview = StagedPreviewUi(
                warnings = warnings,
                busy = busy,
                message = message,
                onAccept = onAccept,
                onDiscard = onDiscard,
                editableName = editableName,
                onEditableNameChange = onEditableNameChange,
                messageIsError = messageIsError,
                readOnly = readOnly,
            ),
            stagedPreviewShowsCode = tabState.showsCode,
            overlayContent = {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (previewLayout.showHeader) {
                        if (previewLayout.compact) {
                            StagedPreviewCompactHeader(
                                name = headerName,
                                busy = busy,
                                tab = tab,
                                onSelectTab = { next ->
                                    tabState = StagedPreviewTabs.select(tabState, next)
                                },
                                onBack = onDiscard,
                                onSaveToDevice = onSaveToDevice,
                                onShare = onShare,
                            )
                        } else {
                            StagedPreviewHeader(
                                name = headerName,
                                readOnly = readOnly,
                                busy = busy,
                                tab = tab,
                                onSelectTab = { next ->
                                    tabState = StagedPreviewTabs.select(tabState, next)
                                },
                                onBack = onDiscard,
                                onSaveToDevice = onSaveToDevice,
                                onShare = onShare,
                            )
                        }
                    }
                    if (tabState.showsCode) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            awaitPointerEvent()
                                        }
                                    }
                                },
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            PreviewCodePane(
                                text = rawJson,
                                collapsed = codeCollapsed,
                                onToggleCollapse = {
                                    tabState = StagedPreviewTabs.toggleCodeCollapsed(tabState)
                                },
                                onCopy = {
                                    clipboard.setText(AnnotatedString(rawJson))
                                    scope.launch {
                                        snackbarHostState.showSnackbar("Copied JSON.")
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .navigationBarsPadding()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    } else {
                        // Transparent hit-test hole: touches below the header
                        // reach the live dashboard WebView; the overlay itself
                        // owns no input.
                        Spacer(modifier = Modifier.fillMaxWidth().weight(1f))
                    }
                }
            },
        )
        // The dashboard stays composed behind an opaque Code pane, preserving
        // the live WebView and test-signal state across tab switches.
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding(),
        )
    }
}

private val PreviewTabStateSaver = listSaver<StagedPreviewTabState, Any>(
    save = { listOf(it.tab.name, it.codeCollapsed) },
    restore = { saved ->
        StagedPreviewTabState(
            tab = PreviewTab.entries.firstOrNull { it.name == saved.getOrNull(0) }
                ?: PreviewTab.Rendered,
            codeCollapsed = saved.getOrNull(1) as? Boolean ?: false,
        )
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StagedPreviewHeader(
    name: String,
    readOnly: Boolean,
    busy: Boolean,
    tab: PreviewTab,
    onSelectTab: (PreviewTab) -> Unit,
    onBack: () -> Unit,
    onSaveToDevice: (() -> Unit)?,
    onShare: (() -> Unit)?,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (readOnly) {
                            "Preview — read-only"
                        } else {
                            "Preview — not in the library yet"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            navigationIcon = {
                IconButton(onClick = onBack, enabled = !busy) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to chat",
                    )
                }
            },
            actions = {
                if (onSaveToDevice != null) {
                    IconButton(onClick = onSaveToDevice, enabled = !busy) {
                        Icon(
                            painterResource(R.drawable.ic_save),
                            contentDescription = "Save to device",
                        )
                    }
                }
                if (onShare != null) {
                    IconButton(onClick = onShare, enabled = !busy) {
                        Icon(
                            painterResource(R.drawable.ic_share),
                            contentDescription = "Share",
                        )
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
                titleContentColor = MaterialTheme.colorScheme.onSurface,
                navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        )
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
 * The compact single-row header for landscape and short staged-preview
 * windows: Back, title, the Rendered / Code tabs and Save to device / Share
 * share one 48 dp row so the live preview and bottom Accept card keep the
 * remaining height.
 */
@Composable
private fun StagedPreviewCompactHeader(
    name: String,
    busy: Boolean,
    tab: PreviewTab,
    onSelectTab: (PreviewTab) -> Unit,
    onBack: () -> Unit,
    onSaveToDevice: (() -> Unit)?,
    onShare: (() -> Unit)?,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, enabled = !busy) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to chat",
                )
            }
            Text(
                name,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(modifier = Modifier.width(200.dp)) {
                TabRow(
                    selectedTabIndex = tab.ordinal,
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    PreviewTab.entries.forEach { item ->
                        Tab(
                            selected = tab == item,
                            onClick = { onSelectTab(item) },
                            text = {
                                Text(
                                    item.label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }
            }
            if (onSaveToDevice != null) {
                IconButton(onClick = onSaveToDevice, enabled = !busy) {
                    Icon(
                        painterResource(R.drawable.ic_save),
                        contentDescription = "Save to device",
                    )
                }
            }
            if (onShare != null) {
                IconButton(onClick = onShare, enabled = !busy) {
                    Icon(
                        painterResource(R.drawable.ic_share),
                        contentDescription = "Share",
                    )
                }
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
    authoringConfig: LlmProviderConfig?,
    onAuthoringConfig: (LlmProviderConfig) -> Unit,
    authoringProfiles: AuthoringProfilesState?,
    authoringProfilesUnavailable: Boolean,
    authoringProfileActions: AuthoringProfileActions,
    message: String?,
    messageIsError: Boolean,
    busy: Boolean,
    onSaveToDevice: () -> Unit,
    onShare: () -> Unit,
    onBack: () -> Unit,
    activeDefinition: EcuDefinition? = null,
) {
    val stagedId = state.staged.stagedId
    val opened = remember(stagedId) { store.open(stagedId) }
    val name = DesignCardExport.exportName(state.document, state.document.name)
    StagedDashboardPreviewHost(
        previewKey = stagedId,
        entry = state.staged.entry.copy(name = name),
        bundle = (opened as? OpenResult.Ready)?.bundle,
        bundleJson = (opened as? OpenResult.Ready)?.bundleJson,
        openError = (opened as? OpenResult.Unreadable)?.message,
        store = store,
        settings = settings,
        onSettings = onSettings,
        authoringConfig = authoringConfig,
        onAuthoringConfig = onAuthoringConfig,
        authoringProfiles = authoringProfiles,
        authoringProfilesUnavailable = authoringProfilesUnavailable,
        authoringProfileActions = authoringProfileActions,
        rawJson = state.document.json,
        headerName = name,
        readOnly = true,
        busy = busy,
        message = message,
        messageIsError = messageIsError,
        warnings = state.staged.warnings,
        onDiscard = onBack,
        onSaveToDevice = onSaveToDevice,
        onShare = onShare,
        activeDefinition = activeDefinition,
    )
}
