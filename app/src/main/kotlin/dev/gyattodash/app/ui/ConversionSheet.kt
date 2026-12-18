package dev.gyattodash.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.DefinitionConversion
import dev.gyattodash.decoder.EcuDefinition

/** State the conversion sheet needs: the loaded plan, or loading/error. */
internal data class ConversionSheetState(
    val entryName: String,
    val target: EcuDefinition,
    val suggestedName: String = "",
    val plan: DefinitionConversion.ConversionPlan? = null,
    val loading: Boolean = true,
    val error: String? = null,
)

/** What the converted-entry summary dialog lists after Apply. */
internal data class ConversionSummaryNotice(
    val entryName: String,
    val summary: DefinitionConversion.ConversionSummary,
)

/**
 * The definition conversion sheet (Spec #98, Ticket D item 3): an
 * [AppBottomSheet] (Material 3 modal sheet with a pinned top-end X, drags
 * swallowed so scrolling never dismisses it, outside-tap and Back intact) with
 * one row per unmatched channel, suggestion dropdowns, Skip / Leave unmapped
 * choices, auto-matched channels collapsed, and Apply. The X animates the
 * hide and respects the busy state.
 * Dismissing it is **Not now** — the active definition is never changed here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DefinitionConversionSheet(
    state: ConversionSheetState,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onApply: (Map<String, DefinitionConversion.ConversionChoice>) -> Unit,
) {
    var choices by remember(state.plan) {
        mutableStateOf<Map<String, DefinitionConversion.ConversionChoice>>(emptyMap())
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    AppBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = sheetState,
        closeEnabled = !busy,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                "Convert dashboard",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                state.entryName,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "Target: ${state.target.label}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))

            val plan = state.plan
            when {
                state.loading || plan == null && error == null -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Preparing conversion…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                plan == null -> {
                    Text(
                        error ?: state.error ?: "Conversion could not be prepared.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                else -> {
                    ConversionPlanBody(
                        plan = plan,
                        suggestedName = state.suggestedName,
                        choices = choices,
                        onChoice = { source, choice ->
                            choices = choices + (source to choice)
                        },
                    )
                    if (error != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(enabled = !busy, onClick = onDismiss) { Text("Not now") }
                        Spacer(Modifier.width(8.dp))
                        Button(enabled = !busy, onClick = { onApply(choices) }) {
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
                    }
                }
            }
            if (plan == null && error != null) {
                Spacer(Modifier.height(12.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = !busy, onClick = onDismiss) { Text("Not now") }
                }
            }
        }
    }
}

@Composable
private fun ConversionPlanBody(
    plan: DefinitionConversion.ConversionPlan,
    suggestedName: String,
    choices: Map<String, DefinitionConversion.ConversionChoice>,
    onChoice: (String, DefinitionConversion.ConversionChoice) -> Unit,
) {
    var showAuto by remember(plan) { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                "New entry: $suggestedName",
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
    Spacer(Modifier.height(12.dp))

    // Auto-matched channels are collapsed by default.
    OutlinedButton(
        onClick = { showAuto = !showAuto },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
    ) {
        Icon(
            painterResource(if (showAuto) R.drawable.ic_close else R.drawable.ic_chevron_right),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        val count = plan.autoMatched.size
        Text(
            when {
                showAuto -> "Hide auto-matched channels ($count)"
                count == 1 -> "1 auto-matched channel"
                else -> "$count auto-matched channels"
            },
        )
    }
    if (showAuto) {
        Spacer(Modifier.height(6.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (plan.autoMatched.isEmpty()) {
                Text(
                    "No channels matched by name automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            for (match in plan.autoMatched) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        match.source,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(" → ", style = MaterialTheme.typography.bodySmall)
                    Text(
                        match.target,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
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
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (plan.unmatched.isEmpty()) {
                "Every channel resolves against the active definition."
            } else if (plan.unmatched.size == 1) {
                "1 channel needs a decision"
            } else {
                "${plan.unmatched.size} channels need a decision"
            },
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
        )
        if (plan.unmatched.isNotEmpty()) {
            InfoHint(
                title = "Unmatched channels",
                detail = "Choose a target channel to rebind. Skip removes the binding; Leave " +
                    "unmapped keeps it as written, so the gauge renders unbound.",
            )
        }
    }
    Spacer(Modifier.height(6.dp))
    for (row in plan.unmatched) {
        ConversionRow(
            row = row,
            choice = choices[row.source] ?: DefinitionConversion.ConversionChoice.LeftUnmapped,
            onChoice = { onChoice(row.source, it) },
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ConversionRow(
    row: DefinitionConversion.Unmatched,
    choice: DefinitionConversion.ConversionChoice,
    onChoice: (DefinitionConversion.ConversionChoice) -> Unit,
) {
    var menuOpen by remember(row.source) { mutableStateOf(false) }
    val mappedTarget = (choice as? DefinitionConversion.ConversionChoice.Mapped)?.target
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.source,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                    fontFamily = FontFamily.Monospace,
                )
                if (row.requiresConfirmation) {
                    Text(
                        "Confirm",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            val reason = row.diff?.reason
            if (reason != null) {
                Text(
                    "Check units/scale: $reason",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            } else {
                Text(
                    "No exact name match in the active definition.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    OutlinedButton(
                        onClick = { menuOpen = true },
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(
                            mappedTarget ?: "Choose target",
                            maxLines = 1,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        if (row.suggestions.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("No suggested targets") },
                                onClick = { menuOpen = false },
                                enabled = false,
                            )
                        }
                        for (target in row.suggestions) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (target == row.flaggedTarget && row.requiresConfirmation) {
                                            "$target (confirm)"
                                        } else {
                                            target
                                        },
                                        fontFamily = FontFamily.Monospace,
                                    )
                                },
                                onClick = {
                                    menuOpen = false
                                    onChoice(DefinitionConversion.ConversionChoice.Mapped(target))
                                },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = choice == DefinitionConversion.ConversionChoice.Skipped,
                    onClick = { onChoice(DefinitionConversion.ConversionChoice.Skipped) },
                    label = { Text("Skip") },
                )
                FilterChip(
                    selected = choice == DefinitionConversion.ConversionChoice.LeftUnmapped,
                    onClick = { onChoice(DefinitionConversion.ConversionChoice.LeftUnmapped) },
                    label = { Text("Leave unmapped") },
                )
            }
        }
    }
}

/** The summary dialog shown after Apply opens the converted entry. */
@Composable
internal fun ConversionSummaryDialog(
    entryName: String,
    summary: DefinitionConversion.ConversionSummary,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Converted \"$entryName\"") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (summary.mapped.isNotEmpty()) {
                    SummarySectionTitle("Mapped (${summary.mapped.size})")
                    for (item in summary.mapped) {
                        SummaryLine("${item.source} → ${item.target}")
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (summary.leftUnmapped.isNotEmpty()) {
                    SummarySectionTitle("Left unmapped (${summary.leftUnmapped.size})")
                    for (name in summary.leftUnmapped) {
                        SummaryLine("$name — kept as written, renders unbound")
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (summary.dropped.isNotEmpty()) {
                    SummarySectionTitle("Dropped (${summary.dropped.size})")
                    for (name in summary.dropped) {
                        SummaryLine("$name — binding removed")
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (summary.mapped.isEmpty() && summary.leftUnmapped.isEmpty() && summary.dropped.isEmpty()) {
                    Text(
                        "Nothing needed mapping; the dashboard was copied against the active definition.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

@Composable
private fun SummarySectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun SummaryLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier.padding(vertical = 1.dp),
    )
}
