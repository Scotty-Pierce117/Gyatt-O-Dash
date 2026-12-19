package dev.gyattodash.app

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.DefinitionConversion
import dev.gyattodash.decoder.EcuDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * The unmapped-channels Info hint body: the first [limit] channel names plus a
 * "+K more" remainder so a long list never overflows a short landscape window
 * (issue #116 M4).
 */
internal fun unmappedChannelsHintDetail(
    targetLabel: String,
    channels: List<String>,
    limit: Int = 8,
): String {
    val shownCount = limit.coerceAtLeast(1).coerceAtMost(channels.size)
    val shown = channels.take(shownCount).joinToString(", ")
    val remaining = channels.size - shownCount
    val suffix = if (remaining > 0) ", +$remaining more" else ""
    return "Not in $targetLabel: $shown$suffix"
}

/**
 * Definition conversion trigger, full-screen wizard and unmapped-channels
 * banner for one open dashboard (Spec #98, Ticket D; issue #109). The wizard
 * auto-opens once per session when the entry's linked definition differs from
 * the active one; after Map / Not now a dismissible banner remains while
 * channels are missing from the active definition. Apply stages and opens a new
 * entry; the active definition itself is never changed here.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DefinitionConversionHost(
    modifier: Modifier = Modifier,
    entry: LibraryEntry,
    bundle: Bundle?,
    dash: JsonObject?,
    activeDefinition: EcuDefinition?,
    storedDefinitions: List<EcuDefinition>,
    settings: Settings,
    store: LibraryStore,
    previewMode: Boolean,
    onOpenConverted: (LibraryEntry, DefinitionConversion.ConversionSummary) -> Unit,
    /** Reports when the full-screen conversion wizard is up (releases the viewer lock). */
    onWizardVisibleChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session = DefinitionWarningProcess.session
    val target = activeDefinition

    val gauges = remember(bundle) {
        (bundle?.gaugesJson ?: emptyList()).mapNotNull { text ->
            runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
        }
    }
    val conversionNeeded = remember(entry.id, entry.definitionId, entry.signature, target?.id, target?.signature) {
        DefinitionWarnings.conversionNeeded(entry, target)
    }
    val unmappedChannels = remember(target?.id, target?.signature, target?.channels, dash, gauges) {
        if (target == null || dash == null) {
            emptyList()
        } else {
            DefinitionConversion.unresolvedChannels(target.channels, dash, gauges)
        }
    }

    var sheet by remember { mutableStateOf<ConversionSheetState?>(null) }
    // Saveable open marker: an Activity/configuration recreation while the
    // wizard is open reloads the current plan and resumes the saved progress
    // instead of stranding conversion with only a session-offered memory.
    var sheetOpen by rememberSaveable(entry.id, target?.id) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var deriving by remember { mutableStateOf(false) }
    // Progress survives Not now/reopen, rotation and process recreation while
    // the same dashboard + active definition remain; apply/entry/target reset.
    val progressState = rememberSaveable(
        entry.id,
        target?.id,
        stateSaver = ConversionWizardState.Saver,
    ) {
        mutableStateOf(ConversionWizardState.EMPTY)
    }
    var progress by progressState
    var offeredNow by remember(entry.id, target?.id) {
        mutableStateOf(target != null && session.hasOfferedConversion(entry.id, target.id))
    }
    var dismissedNow by remember(entry.id, target?.id, unmappedChannels) {
        mutableStateOf(
            target != null &&
                session.isBannerDismissed(entry.id, target.id, unmappedChannels),
        )
    }

    fun beginSheet(chosen: EcuDefinition) {
        if (sheet?.loading == true) return
        error = null
        busy = false
        sheetOpen = true
        session.markConversionOffered(entry.id, chosen.id)
        offeredNow = true
        sheet = ConversionSheetState(
            entryName = entry.name,
            target = chosen,
            loading = true,
        )
        val requestTargetId = chosen.id
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                store.conversionPlan(entry.id, requestTargetId)
            }
            val current = sheet
            if (current == null || !current.loading || current.target.id != requestTargetId) {
                return@launch
            }
            when (result) {
                is ConversionPlanResult.Ok -> {
                    sheet = ConversionSheetState(
                        entryName = result.entryName,
                        target = result.target,
                        suggestedName = result.suggestedName,
                        plan = result.plan,
                        dash = result.dash,
                        gauges = result.gauges,
                        sourceManifest = result.sourceManifest,
                        loading = false,
                    )
                    // Resume saved progress only when the freshly loaded plan
                    // matches the one it was made against.
                    progress = ConversionWizardLogic.reconcile(progress, result.plan)
                }
                is ConversionPlanResult.Refused -> {
                    error = result.message
                    sheet = current.copy(loading = false, plan = null)
                }
            }
        }
    }

    LaunchedEffect(entry.id, target?.id, previewMode) {
        val chosen = target ?: return@LaunchedEffect
        // Recreation/process restore reloads the live plan for a restored open
        // wizard; otherwise auto-open remains once per session and never in preview.
        if (
            ConversionWizardLogic.shouldOpenWizard(
                previewMode = previewMode,
                hasTarget = true,
                restoredOpen = sheetOpen,
                sheetPresent = sheet != null,
                conversionNeeded = conversionNeeded,
                offered = session.hasOfferedConversion(entry.id, chosen.id),
            )
        ) {
            beginSheet(chosen)
        }
    }

    LaunchedEffect(sheet != null) {
        onWizardVisibleChange(sheet != null)
    }

    val showBanner = !previewMode &&
        sheet == null &&
        target != null &&
        DefinitionWarnings.bannerVisible(
            warningsEnabled = settings.unmappedWarningsEnabled,
            conversionNeeded = conversionNeeded,
            conversionOffered = offeredNow,
            unmappedChannels = unmappedChannels,
            dismissed = dismissedNow,
        )

    Box(modifier = modifier.fillMaxSize()) {
        if (showBanner) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp)
                    .padding(top = 56.dp),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                tonalElevation = 4.dp,
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painterResource(R.drawable.ic_info),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Unmapped channels",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        InfoHint(
                            title = "Unmapped channels",
                            detail = unmappedChannelsHintDetail(target.label, unmappedChannels),
                        )
                    }
                    Text(
                        if (unmappedChannels.size == 1) {
                            "${unmappedChannels.first()} is not in the active definition " +
                                "(${target.label})."
                        } else {
                            "${unmappedChannels.size} channels are not in the active " +
                                "definition (${target.label}): " +
                                unmappedChannels.joinToString(", ")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        TextButton(
                            enabled = !busy && sheet == null,
                            onClick = { beginSheet(target) },
                        ) { Text("Map") }
                        if (DefinitionWarnings.canDeriveFromDashboard(entry, storedDefinitions)) {
                            OutlinedButton(
                                enabled = !deriving,
                                onClick = {
                                    if (!deriving) {
                                        deriving = true
                                        scope.launch {
                                            val outcome = withContext(Dispatchers.IO) {
                                                DefinitionConversionActions.createDerivedFromDashboard(
                                                    entryId = entry.id,
                                                    store = store,
                                                    settings = settings,
                                                )
                                            }
                                            deriving = false
                                            Toast.makeText(
                                                context,
                                                outcome.message,
                                                if (outcome.definition != null) {
                                                    Toast.LENGTH_SHORT
                                                } else {
                                                    Toast.LENGTH_LONG
                                                },
                                            ).show()
                                        }
                                    }
                                },
                            ) { Text("Create definition from this dashboard") }
                        }
                        TextButton(
                            onClick = {
                                session.dismissBanner(entry.id, target.id, unmappedChannels)
                                dismissedNow = true
                            },
                        ) { Text("Dismiss") }
                    }
                }
            }
        }
    }

    sheet?.let { current ->
        DefinitionConversionWizard(
            state = current,
            busy = busy,
            error = error,
            progress = progress,
            onProgress = { next -> progress = next },
            onDismiss = {
                if (!busy) {
                    sheet = null
                    sheetOpen = false
                    error = null
                }
            },
            onApply = { choices ->
                if (!busy) {
                    val plan = current.plan
                    if (plan == null) {
                        error = "Conversion is still being prepared."
                    } else {
                        busy = true
                        error = null
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                store.convert(entry.id, current.target.id, choices)
                            }
                            busy = false
                            when (result) {
                                is ConvertResult.Ok -> {
                                    sheet = null
                                    sheetOpen = false
                                    error = null
                                    progress = ConversionWizardState.EMPTY
                                    onOpenConverted(result.entry, result.summary)
                                }
                                is ConvertResult.Failed -> error = result.message
                            }
                        }
                    }
                }
            },
        )
    }
}
