package dev.gyattodash.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.ChannelManifest
import dev.gyattodash.decoder.DefinitionConversion
import kotlinx.serialization.json.JsonObject

/** A UI-local copy of the decoder usage facts so composables never name its type. */
private data class UsageSummary(
    val gaugeLabels: List<String>,
    val groupIds: List<String>,
    val overrideCount: Int,
    val primaryGaugeNames: List<String>,
    val primaryGaugeCount: Int,
    val bindingLines: List<String>,
)

/**
 * The full-screen definition conversion wizard (issue #109): one page per
 * unmatched source channel in plan order, four explicit decisions, near-match
 * suggestions plus a searchable picker over every active-definition channel,
 * unit/scale confirmation, and a final review before Apply. Back walks the
 * wizard's own pages/picker/review before the dashboard's Back can close.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DefinitionConversionWizard(
    state: ConversionSheetState,
    busy: Boolean,
    error: String?,
    progress: ConversionWizardState,
    onProgress: (ConversionWizardState) -> Unit,
    onDismiss: () -> Unit,
    onApply: (Map<String, DefinitionConversion.ConversionChoice>) -> Unit,
) {
    val plan = state.plan
    val targetManifest = state.target.channels
    // Usage/diff/source facts come from the exact snapshot the loaded plan was
    // built from, never a stale open-time bundle snapshot.
    val sourceManifest = state.sourceManifest
    val dashObject: JsonObject = remember(state.dash) { state.dash ?: JsonObject(emptyMap()) }
    val gauges = state.gauges
    var searchOpen by rememberSaveable { mutableStateOf(false) }

    val sourceEntries: Map<String, ChannelEntry> = remember(sourceManifest) {
        sourceManifest?.let { manifest ->
            DefinitionConversion.channelsOf(manifest).associateBy { it.name.lowercase() }
        } ?: emptyMap()
    }
    val targetEntries: Map<String, ChannelEntry> = remember(targetManifest) {
        DefinitionConversion.channelsOf(targetManifest).associateBy { it.name.lowercase() }
    }
    val usages: Map<String, UsageSummary> = remember(plan, dashObject, gauges) {
        if (plan == null) {
            emptyMap()
        } else {
            plan.unmatched.associate { row ->
                val usage = DefinitionConversion.usage(row.source, dashObject, gauges)
                row.source to UsageSummary(
                    gaugeLabels = usage.gaugeLabels,
                    groupIds = usage.groupIds,
                    overrideCount = usage.overrideCount,
                    primaryGaugeNames = usage.primaryGaugeNames,
                    primaryGaugeCount = usage.primaryGaugeCount,
                    bindingLines = usage.bindings.map(::usageBindingText),
                )
            }
        }
    }
    val deleteAllowed: (String) -> Boolean = remember(usages) {
        { source -> (usages[source]?.primaryGaugeCount ?: 0) > 0 }
    }
    val requiresConfirm: (String, String) -> Boolean = remember(sourceEntries, targetEntries) {
        { source, target ->
            ConversionWizardLogic.unitScaleDiff(
                sourceEntries[source.trim().lowercase()],
                targetEntries[target.trim().lowercase()],
            ) != null
        }
    }

    BackHandler(enabled = true) {
        if (busy) return@BackHandler
        if (plan == null) {
            onDismiss()
        } else if (searchOpen) {
            searchOpen = false
        } else {
            when (val result = ConversionWizardLogic.back(progress, plan)) {
                is ConversionWizardBack.Moved -> onProgress(result.state)
                ConversionWizardBack.Exit -> onDismiss()
            }
        }
    }

    ConversionWizardSurface {
        when {
            plan == null -> ConversionWizardStatus(
                loading = state.loading || error == null,
                error = error,
                onDismiss = { if (!busy) onDismiss() },
            )
            searchOpen -> {
                val pageRow = ConversionWizardLogic.currentRow(progress, plan)
                val selected = pageRow?.let { row ->
                    (ConversionWizardLogic.choiceFor(progress, row.source)
                        as? DefinitionConversion.ConversionChoice.Mapped)?.target
                }
                ConversionChannelPicker(
                    targetNames = plan.targetNames,
                    targetEntries = targetEntries,
                    selectedTarget = selected,
                    onBack = { searchOpen = false },
                    onPick = { target ->
                        searchOpen = false
                        val source = pageRow?.source
                        if (source != null) {
                            onProgress(ConversionWizardLogic.selectMapped(progress, source, target))
                        }
                    },
                )
            }
            else -> {
                val index = ConversionWizardLogic.pageIndex(progress, plan)
                val review = ConversionWizardLogic.isReview(progress, plan)
                val row = ConversionWizardLogic.currentRow(progress, plan)
                val canProceed = ConversionWizardLogic.canProceed(
                    state = progress,
                    plan = plan,
                    canDeleteGauges = deleteAllowed,
                    requiresConfirmation = requiresConfirm,
                )
                ConversionWizardFrame(
                    title = if (review) "Review conversion" else "Convert dashboard",
                    onBack = {
                        when (val result = ConversionWizardLogic.back(progress, plan)) {
                            is ConversionWizardBack.Moved -> onProgress(result.state)
                            ConversionWizardBack.Exit -> onDismiss()
                        }
                    },
                    backEnabled = !busy,
                    onNotNow = { if (!busy) onDismiss() },
                    notNowEnabled = !busy,
                    bottom = {
                        ConversionWizardBottomBar(
                            review = review,
                            busy = busy,
                            error = error,
                            canProceed = canProceed,
                            isLastPage = !review && index == plan.unmatched.size - 1,
                            onNext = { onProgress(ConversionWizardLogic.moveNext(progress, plan)) },
                            onApply = { onApply(ConversionWizardLogic.assembleChoices(progress, plan)) },
                        )
                    },
                ) {
                    if (review) {
                        ConversionReviewPage(
                            state = state,
                            plan = plan,
                            progress = progress,
                            usages = usages,
                            onJump = { targetIndex ->
                                onProgress(ConversionWizardLogic.jumpTo(progress, plan, targetIndex))
                            },
                        )
                    } else if (row != null) {
                        ConversionChannelPage(
                            state = state,
                            plan = plan,
                            progress = progress,
                            row = row,
                            pageIndex = index,
                            sourceEntry = sourceEntries[row.source.lowercase()],
                            targetEntries = targetEntries,
                            usage = usages[row.source],
                            canDeleteGauges = deleteAllowed(row.source),
                            onProgress = onProgress,
                            onOpenSearch = { searchOpen = true },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversionWizardSurface(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                // Keep the searchable picker and its results above the IME;
                // safe-drawing consumption avoids stacking with the gesture bar.
                .imePadding(),
        ) {
            content()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversionWizardFrame(
    title: String,
    onBack: () -> Unit,
    backEnabled: Boolean,
    onNotNow: () -> Unit,
    notNowEnabled: Boolean,
    bottom: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = backEnabled) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                actions = {
                    TextButton(onClick = onNotNow, enabled = notNowEnabled) {
                        Text("Not now")
                    }
                },
                windowInsets = WindowInsets(0, 0, 0, 0),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                    navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                ),
            )
        },
        bottomBar = bottom,
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding),
        ) {
            content()
        }
    }
}

@Composable
private fun ConversionWizardStatus(
    loading: Boolean,
    error: String?,
    onDismiss: () -> Unit,
) {
    ConversionWizardFrame(
        title = "Convert dashboard",
        onBack = onDismiss,
        backEnabled = true,
        onNotNow = onDismiss,
        notNowEnabled = true,
        bottom = {},
    ) {
        CenteredScrollColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(24.dp),
        ) {
            if (loading) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(32.dp),
                        strokeWidth = 3.dp,
                    )
                    Text("Preparing conversion…", style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        error ?: "Conversion could not be prepared.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                    OutlinedButton(onClick = onDismiss) { Text("Not now") }
                }
            }
        }
    }
}

@Composable
private fun ConversionWizardBottomBar(
    review: Boolean,
    busy: Boolean,
    error: String?,
    canProceed: Boolean,
    isLastPage: Boolean,
    onNext: () -> Unit,
    onApply: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (error != null) {
                Text(
                    error,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (review) {
                Button(onClick = onApply, enabled = !busy && canProceed) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Converting…")
                    } else {
                        Text("Apply")
                    }
                }
            } else {
                Button(onClick = onNext, enabled = !busy && canProceed) {
                    Text(if (isLastPage) "Review" else "Next")
                }
            }
        }
    }
}

@Composable
private fun ConversionProgressHeader(
    state: ConversionSheetState,
    plan: DefinitionConversion.ConversionPlan,
    progress: ConversionWizardState,
    pageIndex: Int,
) {
    val count = plan.unmatched.size
    val review = ConversionWizardLogic.isReview(progress, plan)
    val config = LocalConfiguration.current
    val compact = wizardCompactHeaderFor(
        config.screenWidthDp.toFloat(),
        config.screenHeightDp.toFloat(),
        rememberImeVisible(),
    )
    val fraction = when {
        review -> 1f
        count == 0 -> 1f
        else -> (pageIndex + 1).toFloat() / count
    }
    if (compact) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    state.entryName,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (review) "Review" else "Channel ${pageIndex + 1} of $count",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
                if (!review && count > 0) {
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "${pageIndex + 1}/$count",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                "Target: ${state.target.label}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        return
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            state.entryName,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            "Target: ${state.target.label}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (review) "Review" else "Channel ${pageIndex + 1} of $count",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            if (!review && count > 0) {
                Text(
                    "${pageIndex + 1}/$count",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ConversionChannelPage(
    state: ConversionSheetState,
    plan: DefinitionConversion.ConversionPlan,
    progress: ConversionWizardState,
    row: DefinitionConversion.Unmatched,
    pageIndex: Int,
    sourceEntry: ChannelEntry?,
    targetEntries: Map<String, ChannelEntry>,
    usage: UsageSummary?,
    canDeleteGauges: Boolean,
    onProgress: (ConversionWizardState) -> Unit,
    onOpenSearch: () -> Unit,
) {
    val choice = ConversionWizardLogic.choiceFor(progress, row.source)
    val mappedTarget = (choice as? DefinitionConversion.ConversionChoice.Mapped)?.target
    val confirmed = mappedTarget != null && row.source in progress.confirmed
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ConversionProgressHeader(state, plan, progress, pageIndex)
        ConversionSourceFactsCard(row.source, sourceEntry)
        ConversionUsagePanel(usage)
        ConversionChoiceSection(
            choice = choice,
            canDeleteGauges = canDeleteGauges,
            primaryGaugeNames = usage?.primaryGaugeNames.orEmpty(),
            primaryGaugeCount = usage?.primaryGaugeCount ?: 0,
            onOpenSearch = onOpenSearch,
            onLeaveUnmapped = {
                onProgress(ConversionWizardLogic.selectLeftUnmapped(progress, row.source))
            },
            onDeleteBinding = {
                onProgress(ConversionWizardLogic.selectDeleteBinding(progress, row.source))
            },
            onDeleteGauges = {
                onProgress(ConversionWizardLogic.selectDeleteGauges(progress, row.source, canDeleteGauges))
            },
        )
        ConversionMappingSection(
            sourceEntry = sourceEntry,
            suggestions = row.suggestions,
            mappedTarget = mappedTarget,
            targetEntries = targetEntries,
            confirmed = confirmed,
            onSelectTarget = { target ->
                onProgress(ConversionWizardLogic.selectMapped(progress, row.source, target))
            },
            onConfirmTarget = { target ->
                onProgress(ConversionWizardLogic.confirmMapped(progress, row.source, target))
            },
            onOpenSearch = onOpenSearch,
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ConversionSourceFactsCard(
    source: String,
    sourceEntry: ChannelEntry?,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Source channel",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                InfoHint(
                    title = "Source facts",
                    detail = "The channel's stored manifest entry: units, scale, offset " +
                        "and how it is read. 'not in source definition' means the dashboard's " +
                        "snapshot does not describe this bound name.",
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                source,
                style = MaterialTheme.typography.titleMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            WizardFactLine("Kind", sourceKindLabel(sourceEntry))
            if (sourceEntry != null) {
                WizardFactLine(
                    "Units",
                    sourceEntry.units?.takeIf { it.isNotBlank() } ?: "none",
                )
                WizardFactLine("Scale", formatWizardNumber(sourceEntry.scale))
                WizardFactLine("Offset", formatWizardNumber(sourceEntry.translate))
            }
        }
    }
}

@Composable
private fun WizardFactLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            label,
            modifier = Modifier.width(64.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun ConversionUsagePanel(usage: UsageSummary?) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Affected bindings",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                InfoHint(
                    title = "Affected bindings",
                    detail = "Every gauge primary, named-input channel, fallback, group " +
                        "and placement override that binds this channel, matched " +
                        "case-insensitively like conversion.",
                )
            }
            Spacer(Modifier.height(4.dp))
            if (usage == null ||
                (usage.gaugeLabels.isEmpty() &&
                    usage.groupIds.isEmpty() &&
                    usage.overrideCount == 0)
            ) {
                Text(
                    "No gauge, group or placement override binds this channel.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                if (usage.gaugeLabels.isNotEmpty()) {
                    WizardUsageLine("Gauges", usage.gaugeLabels.joinToString(", "))
                }
                if (usage.bindingLines.isNotEmpty()) {
                    WizardUsageLine("Gauge/input bindings", usage.bindingLines.joinToString("\n"))
                }
                if (usage.groupIds.isNotEmpty()) {
                    WizardUsageLine("Groups", usage.groupIds.joinToString(", "))
                }
                if (usage.overrideCount > 0) {
                    WizardUsageLine("Placement overrides", usage.overrideCount.toString())
                }
            }
        }
    }
}

@Composable
private fun WizardUsageLine(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ConversionChoiceSection(
    choice: DefinitionConversion.ConversionChoice?,
    canDeleteGauges: Boolean,
    primaryGaugeNames: List<String>,
    primaryGaugeCount: Int,
    onOpenSearch: () -> Unit,
    onLeaveUnmapped: () -> Unit,
    onDeleteBinding: () -> Unit,
    onDeleteGauges: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup()
                .padding(vertical = 4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Decision",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                InfoHint(
                    title = "Conversion choices",
                    detail = "Map rebinds every reference to a chosen active-definition " +
                        "channel. Leave unmapped keeps the binding as written and renders " +
                        "unbound. Delete binding drops primary and fallback references, " +
                        "overrides and group links; gauges stay. Delete gauges using it " +
                        "removes every gauge whose primary channel or named input's primary " +
                        "channel is this channel, along with its placements; fallback-only " +
                        "gauges stay with the reference removed.",
                )
            }
            WizardChoiceRow(
                label = "Map",
                supporting = when (choice) {
                    is DefinitionConversion.ConversionChoice.Mapped -> "Target: ${choice.target}"
                    else -> "Choose a target channel below or search all channels."
                },
                selected = choice is DefinitionConversion.ConversionChoice.Mapped,
                enabled = true,
                onClick = onOpenSearch,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
            )
            WizardChoiceRow(
                label = "Leave unmapped",
                supporting = "Bindings stay as written and render unbound.",
                selected = choice == DefinitionConversion.ConversionChoice.LeftUnmapped,
                enabled = true,
                onClick = onLeaveUnmapped,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
            )
            WizardChoiceRow(
                label = "Delete binding",
                supporting = "Drops primary and fallback bindings, overrides and group links; gauges stay.",
                selected = choice == DefinitionConversion.ConversionChoice.Skipped,
                enabled = true,
                onClick = onDeleteBinding,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
            )
            WizardChoiceRow(
                label = "Delete gauges using it",
                supporting = deleteGaugesSummary(primaryGaugeCount, primaryGaugeNames),
                selected = choice == DefinitionConversion.ConversionChoice.DeletedGauges,
                enabled = canDeleteGauges,
                onClick = onDeleteGauges,
            )
        }
    }
}

@Composable
private fun WizardChoiceRow(
    label: String,
    supporting: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val contentColor = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    val supportColor = if (enabled) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(start = 6.dp, end = 14.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
        )
        Column(modifier = Modifier.weight(1f).padding(top = 10.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = contentColor)
            Spacer(Modifier.height(2.dp))
            Text(supporting, style = MaterialTheme.typography.bodySmall, color = supportColor)
        }
    }
}

@Composable
private fun ConversionMappingSection(
    sourceEntry: ChannelEntry?,
    suggestions: List<String>,
    mappedTarget: String?,
    targetEntries: Map<String, ChannelEntry>,
    confirmed: Boolean,
    onSelectTarget: (String) -> Unit,
    onConfirmTarget: (String) -> Unit,
    onOpenSearch: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Near-match targets",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            InfoHint(
                title = "Target channels",
                detail = "Suggestions come from the conversion plan's near-match order. " +
                    "Search all channels lists every channel in the active definition " +
                    "with its units, scale and offset.",
            )
        }
        val selectedNotInSuggestions = mappedTarget?.takeIf { target ->
            suggestions.none { it.equals(target, ignoreCase = true) }
        }
        if (suggestions.isEmpty() && selectedNotInSuggestions == null) {
            Text(
                "No near-match suggestions.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (selectedNotInSuggestions != null) {
            WizardTargetRow(
                name = selectedNotInSuggestions,
                entry = targetEntries[selectedNotInSuggestions.lowercase()],
                selected = true,
                onClick = onOpenSearch,
            )
        }
        for (target in suggestions) {
            WizardTargetRow(
                name = target,
                entry = targetEntries[target.lowercase()],
                selected = mappedTarget?.equals(target, ignoreCase = true) == true,
                onClick = { onSelectTarget(target) },
            )
        }
        FilledTonalButton(
            onClick = onOpenSearch,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
        ) {
            Icon(
                Icons.Filled.Search,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text("Search all channels")
        }
        if (mappedTarget != null) {
            val diff = ConversionWizardLogic.unitScaleDiff(
                source = sourceEntry,
                target = targetEntries[mappedTarget.trim().lowercase()],
            )
            if (diff != null) {
                WizardDiffWarning(
                    target = mappedTarget,
                    reason = diff.reason,
                    confirmed = confirmed,
                    onConfirm = { onConfirmTarget(mappedTarget) },
                )
            }
        }
    }
}

@Composable
private fun WizardTargetRow(
    name: String,
    entry: ChannelEntry?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val isSelected = selected
    val container = if (isSelected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val content = if (isSelected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { this.selected = isSelected },
        shape = MaterialTheme.shapes.medium,
        color = container,
        contentColor = content,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    targetFacts(entry),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    painterResource(R.drawable.ic_check),
                    contentDescription = "Current target",
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private fun targetFacts(entry: ChannelEntry?): String {
    if (entry == null) return "Not in target definition"
    val units = entry.units?.takeIf { it.isNotBlank() } ?: "none"
    return "Units: $units · Scale: ${formatWizardNumber(entry.scale)} · " +
        "Offset: ${formatWizardNumber(entry.translate)}"
}

@Composable
private fun WizardDiffWarning(
    target: String,
    reason: String,
    confirmed: Boolean,
    onConfirm: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (confirmed) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.tertiaryContainer
        },
        contentColor = if (confirmed) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onTertiaryContainer
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Text(
                "Check units/scale: $target",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(4.dp))
            Text(reason, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            if (confirmed) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painterResource(R.drawable.ic_check),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Mapping confirmed", style = MaterialTheme.typography.labelLarge)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Confirm units and scale before continuing.",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onConfirm) { Text("Confirm") }
                }
            }
        }
    }
}

@Composable
private fun ConversionReviewPage(
    state: ConversionSheetState,
    plan: DefinitionConversion.ConversionPlan,
    progress: ConversionWizardState,
    usages: Map<String, UsageSummary>,
    onJump: (Int) -> Unit,
) {
    val decisions = remember(plan, progress) {
        ConversionWizardLogic.reviewDecisions(plan, progress)
    }
    var autoMatchedExpanded by rememberSaveable { mutableStateOf(false) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "progress") {
            ConversionProgressHeader(state, plan, progress, plan.unmatched.size)
        }
        item(key = "new-entry") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                    Text(
                        "New entry: ${state.suggestedName}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "The original dashboard and its definition link stay untouched.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (plan.unmatched.isEmpty()) {
            item(key = "all-resolved") {
                Text(
                    "Every channel resolves against the active definition.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            item(key = "decisions-title") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Decisions (${plan.unmatched.size})",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    InfoHint(
                        title = "Decisions",
                        detail = "Tap any decision to return to that channel's page. " +
                            "Every choice is preserved.",
                    )
                }
            }
            itemsIndexed(
                decisions,
                key = { _, decision -> "decision:${decision.row.source}" },
            ) { index, decision ->
                WizardDecisionRow(
                    source = decision.row.source,
                    choice = decision.choice,
                    usage = usages[decision.row.source],
                    onClick = { onJump(index) },
                )
            }
        }
        item(key = "auto-matched") {
            WizardAutoMatchedSection(
                autoMatched = plan.autoMatched,
                expanded = autoMatchedExpanded,
                onToggle = { autoMatchedExpanded = !autoMatchedExpanded },
            )
        }
    }
}

@Composable
private fun WizardDecisionRow(
    source: String,
    choice: DefinitionConversion.ConversionChoice?,
    usage: UsageSummary?,
    onClick: () -> Unit,
) {
    val title = when (choice) {
        is DefinitionConversion.ConversionChoice.Mapped -> "$source → ${choice.target}"
        else -> source
    }
    val detail = when (choice) {
        null -> "Needs a decision"
        is DefinitionConversion.ConversionChoice.Mapped -> "Map"
        DefinitionConversion.ConversionChoice.LeftUnmapped -> "Leave unmapped"
        DefinitionConversion.ConversionChoice.Skipped -> "Delete binding"
        DefinitionConversion.ConversionChoice.DeletedGauges -> {
            val count = usage?.primaryGaugeCount ?: 0
            val names = usage?.primaryGaugeNames.orEmpty()
            when {
                count <= 0 -> "Delete gauges using it"
                names.isEmpty() -> "Delete gauges using it ($count)"
                else -> "Delete gauges using it ($count: ${names.joinToString(", ")})"
            }
        }
    }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                painterResource(R.drawable.ic_chevron_right),
                contentDescription = "Edit decision",
            )
        }
    }
}

@Composable
private fun WizardAutoMatchedSection(
    autoMatched: List<DefinitionConversion.AutoMatch>,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val count = autoMatched.size
    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = onToggle,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
        ) {
            Icon(
                painterResource(
                    if (expanded) R.drawable.ic_close else R.drawable.ic_chevron_right,
                ),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                when {
                    expanded -> "Hide auto-matched channels ($count)"
                    count == 1 -> "1 auto-matched channel"
                    else -> "$count auto-matched channels"
                },
            )
        }
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (autoMatched.isEmpty()) {
                    Text(
                        "No channels matched by name automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                for (match in autoMatched) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            match.source,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(" → ", style = MaterialTheme.typography.bodySmall)
                        Text(
                            match.target,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when (match.kind) {
                                DefinitionConversion.MatchKind.EXACT -> "exact"
                                DefinitionConversion.MatchKind.CASE_INSENSITIVE -> "case-insensitive"
                                DefinitionConversion.MatchKind.ALIAS -> "alias"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversionChannelPicker(
    targetNames: List<String>,
    targetEntries: Map<String, ChannelEntry>,
    selectedTarget: String?,
    onBack: () -> Unit,
    onPick: (String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = remember(targetNames, targetEntries, query) {
        val needle = query.trim()
        if (needle.isEmpty()) {
            targetNames
        } else {
            targetNames.filter { name ->
                name.contains(needle, ignoreCase = true) ||
                    (targetEntries[name.lowercase()]?.units ?: "").contains(needle, ignoreCase = true)
            }
        }
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val compact = compactSurfaceFor(
            widthDp = maxWidth.value,
            heightDp = maxHeight.value,
            imeVisible = rememberImeVisible(),
        )
        Column(modifier = Modifier.fillMaxSize()) {
            if (compact) {
                // Short landscape/IME window: fold the title bar away and put
                // the back button beside a compact search field so the results
                // list keeps most of the remaining height.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        shape = RoundedCornerShape(28.dp),
                        placeholder = { Text("Search channels (${targetNames.size})") },
                        leadingIcon = {
                            Icon(Icons.Filled.Search, contentDescription = null)
                        },
                        trailingIcon = if (query.isNotEmpty()) {
                            {
                                IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Clear search")
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
            } else {
                TopAppBar(
                    title = {
                        Text(
                            "Search channels",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                            )
                        }
                    },
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                        navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                    ),
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                    label = { Text("Search channels") },
                    placeholder = { Text("${targetNames.size} channels") },
                    leadingIcon = {
                        Icon(Icons.Filled.Search, contentDescription = null)
                    },
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear search")
                            }
                        }
                    } else {
                        null
                    },
                )
            }
            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "No channels match \"${query.trim()}\".",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(filtered, key = { "target:$it" }) { name ->
                        WizardTargetRow(
                            name = name,
                            entry = targetEntries[name.lowercase()],
                            selected = selectedTarget?.equals(name, ignoreCase = true) == true,
                            onClick = { onPick(name) },
                        )
                    }
                }
            }
        }
    }
}
