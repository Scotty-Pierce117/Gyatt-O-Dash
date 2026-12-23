package dev.gyattodash.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.Backgrounds
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.StateColours
import dev.gyattodash.decoder.Thresholds
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** The authored facts the editor needs, read once from the bundle's gauges. */
internal data class GaugeInfo(
    val id: String,
    val name: String,
    val channel: String?,
    val units: String?,
    val motionPreset: String?,
    /** The renderer id; the family decides which editor sections exist. */
    val rendererId: String? = null,
) {
    /** The readout family (`digital-readout`) has editable typography (issue #60, stage 3). */
    val isReadout: Boolean get() = rendererId == "digital-readout"

    /** A `label` authors its own text + typography and binds nothing (issue #64). */
    val isLabel: Boolean get() = rendererId == "label"

    /** A `pictogram` is the five-state threshold-art instrument (issue #64). */
    val isPictogram: Boolean get() = rendererId == "pictogram"
}

private val gaugeJson = Json { ignoreUnknownKeys = true }

internal fun Bundle.gaugeInfo(): Map<String, GaugeInfo> = gaugesJson.gaugeInfo()

/**
 * The gauge documents' authored facts, keyed by id. Callers hand the session's
 * whole buffer as well as the bundle's committed documents (issue #65): the
 * bundle cannot know a gauge the buffer just added, and the editor must.
 */
internal fun List<String>.gaugeInfo(): Map<String, GaugeInfo> = mapNotNull { text ->
    val root = runCatching { gaugeJson.parseToJsonElement(text).jsonObject }.getOrNull()
        ?: return@mapNotNull null
    val id = root.string("id") ?: return@mapNotNull null
    val data = root["data"] as? JsonObject
    GaugeInfo(
        id = id,
        name = root.string("name") ?: id,
        channel = data?.string("channel"),
        units = data?.string("units"),
        motionPreset = (root["motion"] as? JsonObject)?.string("preset"),
        rendererId = (root["renderer"] as? JsonObject)?.string("id"),
    )
}.associateBy { it.id }

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

/** The six presets gauge-core ships, with the specs written out for the editor. */
internal data class MotionPresetChoice(
    val id: String,
    val label: String,
    val detail: String,
)

internal val MOTION_PRESETS = listOf(
    MotionPresetChoice("instant", "Instant", "snaps to each sample"),
    MotionPresetChoice("responsive", "Responsive", "EMA τ45 ms"),
    MotionPresetChoice("smooth", "Smooth", "EMA τ160 ms"),
    MotionPresetChoice("analog", "Analog", "spring 300 / 0.9 / fall 0.7"),
    MotionPresetChoice("heavy", "Heavy", "spring 90 / 1.0 / fall 0.8"),
    MotionPresetChoice("racing", "Racing", "spring 900 / 0.55 / fall 0.5"),
)


/** The single editor-level notice when the gauge document is missing or unreadable (G-20). */
@Composable
internal fun MissingDocumentNotice() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 12.dp, bottom = 4.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Text(
            "This gauge has no readable document in this dashboard, so its editable " +
                "settings are unavailable. Re-import the dash to repair it.",
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** A read-only factory gauge's banner: concise rule plus the fork consequence behind InfoHint. */
@Composable
internal fun FactoryGaugeNotice() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 12.dp, bottom = 12.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "First edit saves a copy to Your gauges.",
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
            InfoHint(
                title = "Factory gauge",
                detail = "Factory entries ship read-only and are never modified. " +
                    "After the first edit, this placement points at your copy in " +
                    "Your gauges and later edits touch only that copy.",
            )
        }
    }
}

/** A small section label with its full explanation behind an InfoHint. */
@Composable
internal fun LabelWithInfo(
    label: String,
    detail: String,
    title: String = label,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        InfoHint(detail = detail, title = title)
    }
}

/** A concise caption with the fuller explanation behind a trailing InfoHint. */
@Composable
internal fun CaptionWithInfo(
    text: String,
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = color,
        )
        InfoHint(detail = detail, title = title)
    }
}

/**
 * Two fields side by side in equal weighted columns when the row is wide and
 * the font scale is moderate; stacked full-width otherwise (G-09/G-14). A
 * narrow window therefore keeps full-width fields instead of a half-empty row.
 * Paired fields share the row's intrinsic height so differing supporting copy
 * never leaves one field visibly shorter than the other (G-14).
 */
@Composable
internal fun AdaptiveFieldPair(
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val twoColumns = denseFieldColumns(
            availableWidthDp = maxWidth.value,
            fontScale = LocalDensity.current.fontScale,
        ) >= 2
        if (twoColumns) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                first(Modifier.weight(1f).fillMaxHeight())
                second(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
                first(Modifier.fillMaxWidth())
                second(Modifier.fillMaxWidth())
            }
        }
    }
}

/**
 * Shared numeric text field (G-21): keeps the numeric keypad and comma/dot
 * parsing, and for a model field that accepts negatives ([allowNegative]) adds
 * a compact trailing ± toggle that flips the sign of the current text. Some
 * IMEs omit `-` from the numeric keypad, so the toggle is the guaranteed signed
 * affordance. Its 48 dp icon button preserves the field's touch target.
 */
@Composable
internal fun NumericField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    supportingText: String? = null,
    placeholder: String? = null,
    allowNegative: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Decimal,
    enabled: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        singleLine = true,
        isError = isError,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        placeholder = placeholder?.let { hint -> { Text(hint) } },
        supportingText = supportingText?.let { copy -> { Text(copy) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        trailingIcon = if (allowNegative) {
            {
                IconButton(
                    onClick = { onValueChange(EditTransform.toggleSign(value)) },
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = "Toggle sign" },
                ) {
                    Text(
                        "±",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }
            }
        } else {
            null
        },
    )
}

/** One boundary field's label, draft text, signedness and change callback (shared data-clump type). */
internal data class BoundaryFieldInput(
    val label: String,
    val value: String,
    val onChange: (String) -> Unit,
    val allowNegative: Boolean = false,
)

/**
 * Builds the four boundary fields in model order from a boundary-token to
 * draft-text map, routing each edit back by its token. Shared by the
 * threshold, group-jitter and group-create forms so their labels and order
 * cannot drift apart.
 */
internal fun boundaryFieldInputs(
    values: Map<String, String>,
    allowNegative: Boolean,
    onChange: (boundary: String, text: String) -> Unit,
): List<BoundaryFieldInput> = Thresholds.BOUNDARIES.map { boundary ->
    BoundaryFieldInput(
        label = stateLabel(boundary),
        value = values[boundary].orEmpty(),
        onChange = { text -> onChange(boundary, text) },
        allowNegative = allowNegative,
    )
}

@Composable
private fun BoundaryField(
    field: BoundaryFieldInput,
    modifier: Modifier,
) {
    NumericField(
        value = field.value,
        onValueChange = field.onChange,
        label = field.label,
        modifier = modifier,
        allowNegative = field.allowNegative,
    )
}

/** Four boundary fields as an adaptive two-column grid (weighted) or one full-width column. */
@Composable
private fun BoundaryFieldGrid(
    fields: List<BoundaryFieldInput>,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val twoColumns = denseFieldColumns(
            availableWidthDp = maxWidth.value,
            fontScale = LocalDensity.current.fontScale,
        ) >= 2
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (twoColumns) {
                fields.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pair.forEach { field ->
                            BoundaryField(
                                field,
                                Modifier.weight(1f).fillMaxHeight(),
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            } else {
                fields.forEach { field ->
                    BoundaryField(field, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
internal fun GaugeEditorSectionHeader(title: String, active: Boolean) {
    val container by animateColorAsState(
        targetValue = if (active) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "editorSectionHeaderContainer",
    )
    val content by animateColorAsState(
        targetValue = if (active) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = tween(durationMillis = 200),
        label = "editorSectionHeaderContent",
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = container,
        contentColor = content,
        tonalElevation = 1.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                title,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            HorizontalDivider()
        }
    }
}

/**
 * Validation/refusal feedback that expands in and fades out without moving the
 * sticky section layout abruptly. Keeps the last text while leaving so an exit
 * never collapses to an empty line the same frame.
 */
@Composable
internal fun EditorMessage(
    text: String?,
    color: Color = MaterialTheme.colorScheme.error,
    modifier: Modifier = Modifier,
) {
    var lastText by remember { mutableStateOf<String?>(null) }
    if (text != null) lastText = text
    AnimatedVisibility(
        visible = text != null,
        modifier = modifier,
        enter = fadeIn(tween(durationMillis = 160)) + expandVertically(
            animationSpec = tween(durationMillis = 180),
        ),
        exit = fadeOut(tween(durationMillis = 100)) + shrinkVertically(
            animationSpec = tween(durationMillis = 140),
        ),
    ) {
        lastText?.let { message ->
            Text(
                message,
                modifier = Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = color,
            )
        }
    }
}

// -- thresholds ----------------------------------------------------------------

@Composable
internal fun ThresholdsSection(
    facts: GaugeEdits.Facts?,
    group: GroupEdits.Facts?,
    message: String?,
    writesPaused: Boolean,
    onApplyThresholds: (Thresholds.Values, Double?, Double?) -> Unit,
    onApplyGroupThresholds: (
        groupId: String,
        thresholds: Thresholds.Values,
        jitter: Map<String, Double?>,
        fadeMs: Double?,
    ) -> Unit,
) {
    if (group != null) {
        // A group member edits the shared group model inline (issue #146):
        // four boundaries, per-boundary jitter and the members' shared fade;
        // Apply updates the group atomically for every member.
        val seed = remember(group) { GaugeEditorThresholds.fieldsFor(group) }
        var lowCrit by rememberSaveable(group) {
            mutableStateOf(seed.boundaries["low_crit"].orEmpty())
        }
        var lowWarn by rememberSaveable(group) {
            mutableStateOf(seed.boundaries["low_warn"].orEmpty())
        }
        var warn by rememberSaveable(group) {
            mutableStateOf(seed.boundaries["warn"].orEmpty())
        }
        var crit by rememberSaveable(group) {
            mutableStateOf(seed.boundaries["crit"].orEmpty())
        }
        var jitterLowCrit by rememberSaveable(group) {
            mutableStateOf(seed.jitter["low_crit"].orEmpty())
        }
        var jitterLowWarn by rememberSaveable(group) {
            mutableStateOf(seed.jitter["low_warn"].orEmpty())
        }
        var jitterWarn by rememberSaveable(group) {
            mutableStateOf(seed.jitter["warn"].orEmpty())
        }
        var jitterCrit by rememberSaveable(group) {
            mutableStateOf(seed.jitter["crit"].orEmpty())
        }
        var fade by rememberSaveable(group) { mutableStateOf(seed.fade) }
        var localError by rememberSaveable(group) { mutableStateOf<String?>(null) }

        fun applyGroup() {
            val outcome = GaugeEditorThresholds.parseGroup(
                GroupThresholdInputs(
                    boundaries = mapOf(
                        "low_crit" to lowCrit,
                        "low_warn" to lowWarn,
                        "warn" to warn,
                        "crit" to crit,
                    ),
                    jitter = mapOf(
                        "low_crit" to jitterLowCrit,
                        "low_warn" to jitterLowWarn,
                        "warn" to jitterWarn,
                        "crit" to jitterCrit,
                    ),
                    fade = fade,
                ),
            )
            when (outcome) {
                is GroupThresholdsOutcome.Invalid -> localError = outcome.message
                is GroupThresholdsOutcome.Ok -> {
                    localError = null
                    onApplyGroupThresholds(group.id, outcome.thresholds, outcome.jitter, outcome.fadeMs)
                }
            }
        }

        CaptionWithInfo(
            text = GaugeEditorThresholds.groupCaption(group.memberCount),
            title = "Group thresholds",
            detail = "The group owns these thresholds, jitter and fade for every " +
                "member; applying updates the group and all its members at once.",
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Low to high; blanks allowed.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        ThresholdFields(
            lowCrit = lowCrit,
            lowWarn = lowWarn,
            warn = warn,
            crit = crit,
            onChange = { boundary, text ->
                when (boundary) {
                    "low_crit" -> lowCrit = text
                    "low_warn" -> lowWarn = text
                    "warn" -> warn = text
                    "crit" -> crit = text
                }
                localError = null
            },
            onError = { localError = null },
        )
        Spacer(Modifier.height(8.dp))
        LabelWithInfo(
            label = "Jitter (per boundary, channel units)",
            detail = "Each boundary has its own hysteresis margin in the group; " +
                "a standalone gauge has one zone-wide jitter instead.",
        )
        Spacer(Modifier.height(4.dp))
        BoundaryFieldGrid(
            fields = boundaryFieldInputs(
                values = mapOf(
                    "low_crit" to jitterLowCrit,
                    "low_warn" to jitterLowWarn,
                    "warn" to jitterWarn,
                    "crit" to jitterCrit,
                ),
                allowNegative = false,
                onChange = { boundary, text ->
                    when (boundary) {
                        "low_crit" -> jitterLowCrit = text
                        "low_warn" -> jitterLowWarn = text
                        "warn" -> jitterWarn = text
                        "crit" -> jitterCrit = text
                    }
                    localError = null
                },
            ),
        )
        Spacer(Modifier.height(8.dp))
        NumericField(
            value = fade,
            onValueChange = {
                fade = it
                localError = null
            },
            label = "Fade (ms)",
            modifier = Modifier.fillMaxWidth(),
            supportingText = "0 = instant; blank clears the override.",
            keyboardType = KeyboardType.Number,
        )
        EditorMessage(text = localError ?: message)
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(
                onClick = { applyGroup() },
                enabled = !writesPaused,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Apply thresholds") }
        }
        return
    }
    if (facts == null) return

    Text(
        "Low to high; blanks allowed.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))
    var lowCrit by rememberSaveable(facts) { mutableStateOf(numberText(facts.thresholds.lowCrit)) }
    var lowWarn by rememberSaveable(facts) { mutableStateOf(numberText(facts.thresholds.lowWarn)) }
    var warn by rememberSaveable(facts) { mutableStateOf(numberText(facts.thresholds.warn)) }
    var crit by rememberSaveable(facts) { mutableStateOf(numberText(facts.thresholds.crit)) }
    var jitter by rememberSaveable(facts) { mutableStateOf(numberText(facts.zoneJitter)) }
    var fade by rememberSaveable(facts) { mutableStateOf(numberText(facts.zoneFadeMs)) }
    var localError by rememberSaveable(facts) { mutableStateOf<String?>(null) }

    fun apply() {
        when (
            val outcome = GaugeEditorThresholds.parseStandalone(
                lowCrit = lowCrit,
                lowWarn = lowWarn,
                warn = warn,
                crit = crit,
                jitter = jitter,
                fade = fade,
            )
        ) {
            is StandaloneThresholdsOutcome.Invalid -> localError = outcome.message
            is StandaloneThresholdsOutcome.Ok -> {
                localError = null
                onApplyThresholds(outcome.thresholds, outcome.jitter, outcome.fadeMs)
            }
        }
    }

    ThresholdFields(
        lowCrit = lowCrit,
        lowWarn = lowWarn,
        warn = warn,
        crit = crit,
        onChange = { boundary, text ->
            when (boundary) {
                "low_crit" -> lowCrit = text
                "low_warn" -> lowWarn = text
                "warn" -> warn = text
                "crit" -> crit = text
            }
            localError = null
        },
        onError = { localError = null },
    )
    Spacer(Modifier.height(8.dp))
    AdaptiveFieldPair(
        first = { fieldModifier ->
            NumericField(
                value = jitter,
                onValueChange = {
                    jitter = it
                    localError = null
                },
                label = "Jitter",
                modifier = fieldModifier,
                supportingText = "Zone-wide",
            )
        },
        second = { fieldModifier ->
            NumericField(
                value = fade,
                onValueChange = {
                    fade = it
                    localError = null
                },
                label = "Fade (ms)",
                modifier = fieldModifier,
                supportingText = "0 = instant",
                keyboardType = KeyboardType.Number,
            )
        },
    )
    EditorMessage(text = localError ?: message)
    Spacer(Modifier.height(8.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Button(
            onClick = { apply() },
            enabled = !writesPaused,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("Apply thresholds") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThresholdFields(
    lowCrit: String,
    lowWarn: String,
    warn: String,
    crit: String,
    onChange: (boundary: String, text: String) -> Unit,
    onError: (String?) -> Unit,
) {
    BoundaryFieldGrid(
        fields = boundaryFieldInputs(
            values = mapOf(
                "low_crit" to lowCrit,
                "low_warn" to lowWarn,
                "warn" to warn,
                "crit" to crit,
            ),
            allowNegative = true,
            onChange = { boundary, text ->
                onChange(boundary, text)
                onError(null)
            },
        ),
    )
}

// -- groups --------------------------------------------------------------------

/**
 * The groups this placement's effective channel and fallbacks can join,
 * mirroring the store's `join` guard so the UI offers only compatible targets.
 */
internal fun groupJoinCandidates(
    group: GroupEdits.Section?,
    binding: String?,
): List<GroupEdits.Facts> {
    if (group == null) return emptyList()
    return GroupEdits.compatibleGroups(group.groups, binding, group.fallbacks)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GroupSection(
    gaugeName: String,
    binding: String?,
    facts: GaugeEdits.Facts?,
    group: GroupEdits.Section?,
    channels: List<ChannelEntry>,
    message: String?,
    writesPaused: Boolean,
    onCreateGroup: (
        String,
        String,
        Thresholds.Values,
        Map<String, Double?>,
        Double?,
    ) -> Unit,
    onJoinGroup: (String) -> Unit,
    onLeaveGroup: () -> Unit,
    onClearMessage: () -> Unit,
    onGroupLayoutChange: () -> Unit,
) {
    if (group == null) {
        Text(
            "This dashboard's document could not be read, so its groups are not available.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        return
    }

    fun clearRefusal() {
        if (message != null) onClearMessage()
    }

    var creating by rememberSaveable { mutableStateOf(false) }
    val member = group.group
    LaunchedEffect(member != null) {
        if (member != null) creating = false
    }
    if (member != null) {
        CaptionWithInfo(
            text = "Member of \"${member.id}\".",
            title = "Group membership",
            detail = "A group owns one channel binding and one threshold set shared " +
                "by all its members; edit the shared thresholds in Thresholds.",
        )
        Spacer(Modifier.height(4.dp))
        ValeRow("Channel", member.channel)
        ValeRow("Members", member.memberCount.toString())
        EditorMessage(text = message)
        Spacer(Modifier.height(8.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(
                onClick = onLeaveGroup,
                enabled = !writesPaused,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Leave group") }
        }
        return
    }

    group.dangling?.let { dangling ->
        Text(
            "Stale group reference \"$dangling\" — it does not list this gauge.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(4.dp))
        TextButton(
            onClick = onLeaveGroup,
            enabled = !writesPaused,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("Clear the stale group reference") }
    }

    val nameFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    if (!creating) {
        Button(
            onClick = {
                clearRefusal()
                creating = true
                onGroupLayoutChange()
            },
            enabled = !writesPaused,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) { Text("Create a group around this gauge") }
        Spacer(Modifier.height(12.dp))
        Text(
            "Or join an existing group",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val candidates = groupJoinCandidates(group, binding)
        if (group.groups.isEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                "This dashboard has no groups yet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (candidates.isEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                "No groups here match this gauge's channel.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            candidates.forEach { candidate ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(candidate.id, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${candidate.channel} · ${candidate.memberCount} " +
                                if (candidate.memberCount == 1) "member" else "members",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = { onJoinGroup(candidate.id) },
                        enabled = !writesPaused,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Join") }
                }
            }
        }
        EditorMessage(text = message)
        return
    }

    // The create form, inline: name, channel (the searchable picker reused),
    // thresholds, per-boundary jitter and fade. Defaults are this gauge's own
    // facts, so "around this gauge" starts from what it already shows.
    var name by rememberSaveable(facts) { mutableStateOf("") }
    var channel by rememberSaveable(facts, binding) { mutableStateOf(binding ?: "") }
    var picking by rememberSaveable { mutableStateOf(false) }
    var lowCrit by rememberSaveable(facts) { mutableStateOf(numberText(facts?.thresholds?.lowCrit)) }
    var lowWarn by rememberSaveable(facts) { mutableStateOf(numberText(facts?.thresholds?.lowWarn)) }
    var warn by rememberSaveable(facts) { mutableStateOf(numberText(facts?.thresholds?.warn)) }
    var crit by rememberSaveable(facts) { mutableStateOf(numberText(facts?.thresholds?.crit)) }
    var jitterCrit by rememberSaveable(facts) { mutableStateOf("") }
    var jitterLowCrit by rememberSaveable(facts) { mutableStateOf("") }
    var jitterLowWarn by rememberSaveable(facts) { mutableStateOf("") }
    var jitterWarn by rememberSaveable(facts) { mutableStateOf("") }
    var fade by rememberSaveable(facts) { mutableStateOf(numberText(facts?.zoneFadeMs)) }
    var localError by rememberSaveable(facts) { mutableStateOf<String?>(null) }

    fun clearCreateError() {
        localError = null
        clearRefusal()
    }

    fun dismissCreate() {
        creating = false
        clearCreateError()
        focusManager.clearFocus()
        onGroupLayoutChange()
    }

    LaunchedEffect(creating) {
        if (creating) runCatching { nameFocus.requestFocus() }
    }

    fun create() {
        focusManager.clearFocus()
        when (
            val outcome = GaugeEditorThresholds.parseGroup(
                GroupThresholdInputs(
                    boundaries = mapOf(
                        "low_crit" to lowCrit,
                        "low_warn" to lowWarn,
                        "warn" to warn,
                        "crit" to crit,
                    ),
                    jitter = mapOf(
                        "low_crit" to jitterLowCrit,
                        "low_warn" to jitterLowWarn,
                        "warn" to jitterWarn,
                        "crit" to jitterCrit,
                    ),
                    fade = fade,
                ),
            )
        ) {
            is GroupThresholdsOutcome.Invalid -> localError = outcome.message
            is GroupThresholdsOutcome.Ok -> {
                clearCreateError()
                onGroupLayoutChange()
                onCreateGroup(
                    name,
                    channel,
                    outcome.thresholds,
                    outcome.jitter,
                    outcome.fadeMs,
                )
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Create a group around $gaugeName",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
        )
        TextButton(
            onClick = { dismissCreate() },
        ) { Text("Cancel") }
    }
    Spacer(Modifier.height(4.dp))
    OutlinedTextField(
        value = name,
        onValueChange = {
            name = it
            clearCreateError()
        },
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(nameFocus),
        singleLine = true,
        label = { Text("Name") },
        placeholder = { Text("e.g. Coolant alarm") },
        supportingText = { Text("Stored as the group's id, e.g. coolant-alarm.") },
    )
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable {
                focusManager.clearFocus()
                picking = true
            }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "Channel",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(channel.ifBlank { "Unbound" }, style = MaterialTheme.typography.bodyLarge)
        }
        Text(
            "Choose",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    if (picking) {
        ChannelPicker(
            gaugeName = "Group channel",
            channels = channels,
            current = channel,
            deviceNote = if (channels.isEmpty()) NO_CHANNEL_CATALOGUE_NOTE else null,
            deviceNoteDetail = if (channels.isEmpty()) CHANNEL_CATALOGUE_EMPTY_DETAIL else null,
            onDismiss = { picking = false },
            onPick = {
                channel = it.name
                picking = false
                clearCreateError()
            },
        )
    }
    Spacer(Modifier.height(8.dp))
    ThresholdFields(
        lowCrit = lowCrit,
        lowWarn = lowWarn,
        warn = warn,
        crit = crit,
        onChange = { boundary, text ->
            when (boundary) {
                "low_crit" -> lowCrit = text
                "low_warn" -> lowWarn = text
                "warn" -> warn = text
                "crit" -> crit = text
            }
            clearCreateError()
        },
        onError = { clearCreateError() },
    )
    Spacer(Modifier.height(8.dp))
    LabelWithInfo(
        label = "Jitter (per boundary, channel units)",
        detail = "Each boundary has its own hysteresis margin in the group; " +
            "a standalone gauge has one zone-wide jitter instead.",
    )
    Spacer(Modifier.height(4.dp))
    BoundaryFieldGrid(
        fields = boundaryFieldInputs(
            values = mapOf(
                "low_crit" to jitterLowCrit,
                "low_warn" to jitterLowWarn,
                "warn" to jitterWarn,
                "crit" to jitterCrit,
            ),
            allowNegative = false,
            onChange = { boundary, text ->
                when (boundary) {
                    "low_crit" -> jitterLowCrit = text
                    "low_warn" -> jitterLowWarn = text
                    "warn" -> jitterWarn = text
                    "crit" -> jitterCrit = text
                }
                clearCreateError()
            },
        ),
    )
    Spacer(Modifier.height(8.dp))
    NumericField(
        value = fade,
        onValueChange = {
            fade = it
            clearCreateError()
        },
        label = "Fade (ms)",
        modifier = Modifier.fillMaxWidth(),
        supportingText = "Cross-fade shared by every member.",
        keyboardType = KeyboardType.Number,
    )
    EditorMessage(text = localError ?: message)
    Spacer(Modifier.height(8.dp))
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TextButton(
            onClick = { dismissCreate() },
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("Cancel") }
        Button(
            onClick = { create() },
            enabled = !writesPaused,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("Create group") }
    }
}

// -- state colours -------------------------------------------------------------

/**
 * The placement's member-only state colours: a group member's `state_style`
 * palette overrides, or empty when the gauge is standalone (a stale
 * `state_style` left on a non-member must never feed the view or preview).
 */
internal fun previewStateColours(group: GroupEdits.Section?): Map<String, String> =
    if (group?.group != null) group.stateColours else emptyMap()

/**
 * The colour shown for [token] in State colours: a group member's own
 * per-placement colour first, otherwise the gauge's base palette. Standalone
 * gauges always read the base palette even if a stale `state_style` exists.
 */
internal fun stateColourFor(
    group: GroupEdits.Section?,
    palette: Map<String, String>,
    token: String,
): String? = previewStateColours(group)[token] ?: palette[token]

@Composable
internal fun StateColoursSection(
    group: GroupEdits.Section?,
    facts: GaugeEdits.Facts?,
    palette: Map<String, String>,
    message: String?,
    writesPaused: Boolean,
    onStateColour: (String, String?) -> Unit,
) {
    if (group == null) {
        Text(
            "This dashboard's document could not be read, so its colours are not available.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        return
    }
    // A standalone gauge's base palette lives in its gauge document; a group
    // member's colours live on the placement. Without a document only the
    // member overrides remain editable (the editor-level notice explains why).
    if (facts == null && group.group == null) return
    if (group.group != null) {
        CaptionWithInfo(
            text = "Per-placement colours.",
            title = "State colours",
            detail = "Each group member paints its own five states; the group owns " +
                "thresholds, not the look.",
        )
    } else {
        Text(
            "Gauge base palette — shared by every placement.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Spacer(Modifier.height(8.dp))
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    val focusManager = LocalFocusManager.current
    for (token in StateColours.TOKENS) {
        val current = stateColourFor(group, palette, token)
        StateColourRow(
            token = token,
            colour = current,
            enabled = !writesPaused,
            onClick = {
                focusManager.clearFocus()
                picking = token
            },
        )
    }
    EditorMessage(text = message)
    val token = picking
    if (token != null) {
        val current = stateColourFor(group, palette, token)
            ?: DEFAULT_STATE_COLOURS[token] ?: "#ffffff"
        ColourPickerDialog(
            title = "${stateLabel(token)} colour",
            initial = current,
            validate = { StateColours.problem(token, it) },
            onDismiss = { picking = null },
            onPick = { colour ->
                picking = null
                onStateColour(token, colour)
            },
        )
    }
}

private val DEFAULT_STATE_COLOURS = mapOf(
    "low_crit" to "#8b5cf6",
    "low_warn" to "#38bdf8",
    "warn" to "#f59e0b",
    "crit" to "#ef4444",
)

/** A small palette offered before the hex field; any CSS colour is accepted. */
private val COLOUR_SWATCHES = listOf(
    "#ef4444", "#f59e0b", "#eab308", "#84cc16",
    "#22c55e", "#14b8a6", "#38bdf8", "#3b82f6",
    "#8b5cf6", "#d946ef", "#ec4899", "#f8fafc",
    "#94a3b8", "#334155", "#10161d", "#000000",
)

/** The complete state-colour value for accessibility announcements and the full-value hint (G-11). */
internal fun stateColourDescription(token: String, colour: String?): String =
    "${stateLabel(token)} colour: ${colour?.takeIf { it.isNotBlank() } ?: "Default"}"

@Composable
private fun StateColourRow(
    token: String,
    colour: String?,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val swatchColour by animateColorAsState(
        targetValue = parseColour(colour) ?: MaterialTheme.colorScheme.surfaceVariant,
        animationSpec = tween(durationMillis = 200),
        label = "stateColourSwatch",
    )
    val fullValue = stateColourDescription(token, colour)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = fullValue }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .background(swatchColour, CircleShape)
                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(stateLabel(token), style = MaterialTheme.typography.bodyLarge)
            Text(
                colour ?: "Default",
                modifier = Modifier.semantics {
                    contentDescription = colour?.takeIf { it.isNotBlank() } ?: "Default"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Long CSS colours ellipsize in the row; this hint announces/states
        // the complete value without opening the picker (G-11).
        InfoHint(
            title = "${stateLabel(token)} colour",
            detail = "Full CSS colour value: ${colour?.takeIf { it.isNotBlank() } ?: "Default"}",
            contentDescription = "Full colour value",
        )
        Spacer(Modifier.width(4.dp))
        Text(
            "Change",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColourPickerDialog(
    title: String,
    initial: String,
    validate: (String) -> String?,
    onDismiss: () -> Unit,
    onPick: (String?) -> Unit,
) {
    var hex by rememberSaveable(title) { mutableStateOf(initial) }
    var error by rememberSaveable(title) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            DialogTextColumn {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    COLOUR_SWATCHES.forEach { swatch ->
                        val selected = swatch.equals(hex.trim(), ignoreCase = true)
                        val scale by animateFloatAsState(
                            targetValue = if (selected) 1.08f else 1f,
                            animationSpec = tween(durationMillis = 160),
                            label = "colourSwatchScale",
                        )
                        val borderColour by animateColorAsState(
                            targetValue = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline
                            },
                            animationSpec = tween(durationMillis = 180),
                            label = "colourSwatchBorder",
                        )
                        val borderWidth by animateDpAsState(
                            targetValue = if (selected) 3.dp else 1.dp,
                            animationSpec = tween(durationMillis = 180),
                            label = "colourSwatchBorderWidth",
                        )
                        val swatchColour = parseColour(swatch) ?: Color.Gray
                        val checkTint = if (swatchColour.luminance() > 0.5f) {
                            Color.Black
                        } else {
                            Color.White
                        }
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clickable {
                                    hex = swatch
                                    error = null
                                }
                                .semantics {
                                    this.selected = selected
                                    contentDescription = "Colour $swatch"
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                    }
                                    .background(swatchColour, RoundedCornerShape(6.dp))
                                    .border(
                                        borderWidth,
                                        borderColour,
                                        RoundedCornerShape(6.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = checkTint,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = hex,
                    onValueChange = {
                        hex = it
                        error = validate(it)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = error != null,
                    label = { Text("Colour") },
                    supportingText = { error?.let { message -> Text(message) } },
                )
                TextButton(
                    onClick = { onPick(null) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) { Text("Reset to default") }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val problem = validate(hex)
                    if (problem != null) {
                        error = problem
                    } else {
                        onPick(hex.trim())
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Apply") }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Cancel") }
        },
    )
}

/** The six-digit/three-digit hex forms Compose can preview; others draw grey. */
internal fun parseColour(value: String?): Color? {
    val text = value?.trim() ?: return null
    if (!text.startsWith("#")) return null
    val hex = text.substring(1)
    return when (hex.length) {
        3, 4 -> runCatching {
            Color(
                red = "${hex[0]}${hex[0]}".toInt(16),
                green = "${hex[1]}${hex[1]}".toInt(16),
                blue = "${hex[2]}${hex[2]}".toInt(16),
            )
        }.getOrNull()
        6, 8 -> runCatching { Color(("ff" + hex.take(6)).toLong(16)) }.getOrNull()
        else -> null
    }
}

internal fun stateLabel(token: String): String = when (token) {
    "low_crit" -> "Low critical"
    "low_warn" -> "Low warning"
    "normal" -> "Normal"
    "warn" -> "Warning"
    "crit" -> "Critical"
    else -> token
}

// -- typography (the readout family) --------------------------------------------

/**
 * The readout's typography (issue #60, stage 3): exactly the fields the model
 * has — `style.readout.font` (family, weight, italic, tracking), `readout.size`,
 * `readout.align`, `readout.unit_inline`, and `data.digits` (the model keeps
 * the digit count on the data binding, not on the readout's style).
 *
 * Every control is an **override**: a blank text field or the "Default" chip
 * removes the field, and the family default returns through the cascade. The
 * readout's other style fields (`tabular`, `plate`, `plate_radius`) are not
 * part of this section and are left exactly as they were authored.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TypographySection(
    facts: GaugeEdits.Facts?,
    message: String?,
    writesPaused: Boolean,
    onApply: (GaugeEdits.Typography) -> Unit,
) {
    if (facts == null) return
    CaptionWithInfo(
        text = "Blank or Default clears an override.",
        title = "Typography overrides",
        detail = "Each field overrides the readout family's value; clearing restores " +
            "the family's value through the cascade. Weight is 100–900, size is a " +
            "fraction of the short edge, tracking is in ems and digits are 0–6 " +
            "(blank reads as 0). Font family is a system font or one embedded in " +
            "this gauge's assets.",
    )

    val typography = facts.typography
    var family by rememberSaveable(facts) { mutableStateOf(typography.family.orEmpty()) }
    var weight by rememberSaveable(facts) { mutableStateOf(typography.weight?.toString().orEmpty()) }
    var italic by rememberSaveable(facts) { mutableStateOf(typography.italic) }
    var tracking by rememberSaveable(facts) { mutableStateOf(numberText(typography.tracking)) }
    var size by rememberSaveable(facts) { mutableStateOf(numberText(typography.size)) }
    var align by rememberSaveable(facts) { mutableStateOf(typography.align) }
    var digits by rememberSaveable(facts) { mutableStateOf(typography.digits?.toString().orEmpty()) }
    var inlineUnits by rememberSaveable(facts) { mutableStateOf(typography.unitInline) }
    var localError by rememberSaveable(facts) { mutableStateOf<String?>(null) }

    fun apply() {
        val weightValue = weight.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (weight.isNotBlank() && weightValue == null) {
            localError = "The weight is a whole CSS weight from 100 to 900."
            return
        }
        val trackingValue = tracking.trim().takeIf { it.isNotEmpty() }?.let { EditTransform.parse(it) }
        if (tracking.isNotBlank() && trackingValue == null) {
            localError = "Tracking must be a number of ems."
            return
        }
        val sizeValue = size.trim().takeIf { it.isNotEmpty() }?.let { EditTransform.parse(it) }
        if (size.isNotBlank() && sizeValue == null) {
            localError = "The size must be a decimal fraction of the short edge."
            return
        }
        val digitsValue = digits.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (digits.isNotBlank() && digitsValue == null) {
            localError = "Digits must be a whole number from 0 to 6."
            return
        }
        val next = GaugeEdits.Typography(
            family = family.trim().ifBlank { null },
            weight = weightValue,
            italic = italic,
            tracking = trackingValue,
            size = sizeValue,
            align = align,
            digits = digitsValue,
            unitInline = inlineUnits,
        )
        localError = GaugeEdits.typographyProblem(next)
        if (localError != null) return
        onApply(next)
    }

    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = family,
        onValueChange = {
            family = it
            localError = null
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("Font family") },
        placeholder = { Text("IBM Plex Mono") },
        supportingText = { Text("System or embedded font") },
    )
    Spacer(Modifier.height(8.dp))
    AdaptiveFieldPair(
        spacing = 12.dp,
        first = { fieldModifier ->
            NumericField(
                value = weight,
                onValueChange = {
                    weight = it
                    localError = null
                },
                label = "Weight",
                modifier = fieldModifier,
                placeholder = "600",
                supportingText = "100–900",
                keyboardType = KeyboardType.Number,
            )
        },
        second = { fieldModifier ->
            NumericField(
                value = size,
                onValueChange = {
                    size = it
                    localError = null
                },
                label = "Size",
                modifier = fieldModifier,
                placeholder = "0.42",
                supportingText = "Share of short edge",
            )
        },
    )
    Spacer(Modifier.height(8.dp))
    AdaptiveFieldPair(
        spacing = 12.dp,
        first = { fieldModifier ->
            NumericField(
                value = tracking,
                onValueChange = {
                    tracking = it
                    localError = null
                },
                label = "Tracking",
                modifier = fieldModifier,
                placeholder = "0",
                supportingText = "Ems",
                allowNegative = true,
            )
        },
        second = { fieldModifier ->
            NumericField(
                value = digits,
                onValueChange = {
                    digits = it
                    localError = null
                },
                label = "Digits",
                modifier = fieldModifier,
                placeholder = "1",
                supportingText = "0–6 decimals",
                keyboardType = KeyboardType.Number,
            )
        },
    )

    Spacer(Modifier.height(12.dp))
    TypographyChoice(
        label = "Italic",
        options = listOf<Pair<String, Boolean?>>(
            "Default" to null,
            "Italic" to true,
            "Upright" to false,
        ),
        selected = italic,
        onSelect = {
            italic = it
            localError = null
        },
    )
    Spacer(Modifier.height(8.dp))
    TypographyChoice(
        label = "Alignment",
        options = listOf<Pair<String, String?>>("Default" to null) +
            GaugeEdits.ALIGNMENTS.map { value ->
                value.replaceFirstChar { it.uppercase() } to value as String?
            },
        selected = align,
        onSelect = {
            align = it
            localError = null
        },
    )
    Spacer(Modifier.height(8.dp))
    TypographyChoice(
        label = "Units",
        options = listOf<Pair<String, Boolean?>>(
            "Default" to null,
            "Inline" to true,
            "Below" to false,
        ),
        selected = inlineUnits,
        onSelect = {
            inlineUnits = it
            localError = null
        },
    )

    EditorMessage(text = localError ?: message)
    Spacer(Modifier.height(8.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Button(
            onClick = { apply() },
            enabled = !writesPaused,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("Apply typography") }
    }
}

// -- label text + typography (issue #64) --------------------------------------

/**
 * The `label` family's Typography section: the authored text first, then the
 * same FontRef/size/alignment fields the readout's section uses, all bound to
 * `style.label`. Blank text is refused on confirm with the model's own warning
 * wording ("a label draws its authored text, and the text is empty — nothing
 * is rendered") and nothing is written; every other field is an override that
 * a blank field or "Default" removes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LabelTypographySection(
    facts: GaugeEdits.Facts?,
    message: String?,
    writesPaused: Boolean,
    onApply: (GaugeEdits.LabelTypography) -> Unit,
) {
    if (facts == null) return
    CaptionWithInfo(
        text = "Authored caption drawn on the page.",
        title = "Label typography",
        detail = "Distinct from the gauge's name, and it cannot be blank. Weight is " +
            "100–900, size is a fraction of the short edge and tracking is in ems. " +
            "Blanking a type field or choosing Default removes that override; font " +
            "family is a system font or one embedded in this gauge's assets.",
    )

    val label = facts.label
    var text by rememberSaveable(facts) { mutableStateOf(label.text) }
    var family by rememberSaveable(facts) { mutableStateOf(label.family.orEmpty()) }
    var weight by rememberSaveable(facts) { mutableStateOf(label.weight?.toString().orEmpty()) }
    var italic by rememberSaveable(facts) { mutableStateOf(label.italic) }
    var tracking by rememberSaveable(facts) { mutableStateOf(numberText(label.tracking)) }
    var size by rememberSaveable(facts) { mutableStateOf(numberText(label.size)) }
    var align by rememberSaveable(facts) { mutableStateOf(label.align) }
    var localError by rememberSaveable(facts) { mutableStateOf<String?>(null) }

    fun apply() {
        val weightValue = weight.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (weight.isNotBlank() && weightValue == null) {
            localError = "The weight is a whole CSS weight from 100 to 900."
            return
        }
        val trackingValue = tracking.trim().takeIf { it.isNotEmpty() }?.let { EditTransform.parse(it) }
        if (tracking.isNotBlank() && trackingValue == null) {
            localError = "Tracking must be a number of ems."
            return
        }
        val sizeValue = size.trim().takeIf { it.isNotEmpty() }?.let { EditTransform.parse(it) }
        if (size.isNotBlank() && sizeValue == null) {
            localError = "The size must be a decimal fraction of the short edge."
            return
        }
        val next = GaugeEdits.LabelTypography(
            text = text,
            family = family.trim().ifBlank { null },
            weight = weightValue,
            italic = italic,
            tracking = trackingValue,
            size = sizeValue,
            align = align,
        )
        localError = GaugeEdits.labelProblem(next)
        if (localError != null) return
        onApply(next)
    }

    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            localError = null
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("Text") },
        placeholder = { Text("e.g. Coolant °F") },
        supportingText = { Text("Cannot be blank.") },
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = family,
        onValueChange = {
            family = it
            localError = null
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("Font family") },
        placeholder = { Text("IBM Plex Sans") },
        supportingText = { Text("System or embedded font") },
    )
    Spacer(Modifier.height(8.dp))
    AdaptiveFieldPair(
        spacing = 12.dp,
        first = { fieldModifier ->
            NumericField(
                value = weight,
                onValueChange = {
                    weight = it
                    localError = null
                },
                label = "Weight",
                modifier = fieldModifier,
                placeholder = "600",
                supportingText = "100–900",
                keyboardType = KeyboardType.Number,
            )
        },
        second = { fieldModifier ->
            NumericField(
                value = size,
                onValueChange = {
                    size = it
                    localError = null
                },
                label = "Size",
                modifier = fieldModifier,
                placeholder = "0.42",
                supportingText = "Share of short edge",
            )
        },
    )
    Spacer(Modifier.height(8.dp))
    NumericField(
        value = tracking,
        onValueChange = {
            tracking = it
            localError = null
        },
        label = "Tracking",
        modifier = Modifier.fillMaxWidth(),
        placeholder = "0",
        supportingText = "Letter spacing, ems",
        allowNegative = true,
    )
    Spacer(Modifier.height(12.dp))
    TypographyChoice(
        label = "Italic",
        options = listOf<Pair<String, Boolean?>>(
            "Default" to null,
            "Italic" to true,
            "Upright" to false,
        ),
        selected = italic,
        onSelect = {
            italic = it
            localError = null
        },
    )
    Spacer(Modifier.height(8.dp))
    TypographyChoice(
        label = "Alignment",
        options = listOf<Pair<String, String?>>("Default" to null) +
            GaugeEdits.ALIGNMENTS.map { value ->
                value.replaceFirstChar { it.uppercase() } to value as String?
            },
        selected = align,
        onSelect = {
            align = it
            localError = null
        },
    )

    EditorMessage(text = localError ?: message)
    Spacer(Modifier.height(8.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Button(
            onClick = { apply() },
            enabled = !writesPaused,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("Apply typography") }
    }
}

// -- pictogram art (issue #64) ------------------------------------------------

/** The documented state fallback shown on each pictogram art row. */
internal fun pictogramFallbackHint(state: String): String = when (state) {
    "normal" -> "Unset: falls back to the on-art dimmed by style.lamp.off_dim."
    else -> "Unset: falls back to the on-art (warn → crit → low warn → low crit)."
}

/**
 * The `pictogram` family's five per-state artwork rows. Each pick goes through
 * the shared image seam ([preparePickedImage]) — raw cap, photo downscale/EXIF
 * to PNG, budgets and SVG safety in `Backgrounds` — and writes that state's
 * asset id into the gauge document. Removing a row's art restores the engine
 * fallback shown on the row. Thresholds remain the existing section above,
 * read-only for a group member as the groups contract requires.
 */
@Composable
internal fun PictogramArtSection(
    facts: GaugeEdits.Facts?,
    message: String?,
    writesPaused: Boolean,
    onSetImage: (state: String, image: Backgrounds.PreparedImage?) -> Unit,
) {
    if (facts == null) {
        return
    }
    CaptionWithInfo(
        text = "One image per state.",
        title = "Pictogram art",
        detail = "PNG, JPEG, GIF, HEIC, WEBP or SVG. Photos are stored as PNG and " +
            "downscaled to ~2048 px. Files warn above 256 KiB and are refused above " +
            "2 MiB; SVG safety rules apply.",
    )

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingState by rememberSaveable { mutableStateOf<String?>(null) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val state = pendingState ?: return@rememberLauncherForActivityResult
        pendingState = null
        scope.launch {
            error = null
            when (val picked = preparePickedImage(context, uri)) {
                is PickedImage.Refused -> error = picked.message
                is PickedImage.Prepared -> {
                    notice = picked.image.warning
                    onSetImage(state, picked.image)
                }
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    for (state in GaugeEdits.PICTOGRAM_STATES) {
        val imageId = facts.pictogramImages[state]
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stateLabel(state),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    InfoHint(
                        title = "${stateLabel(state)} art",
                        detail = pictogramFallbackHint(state) +
                            (imageId?.let { "\nArt set: $it" } ?: ""),
                    )
                }
                Text(
                    if (imageId != null) "Art set" else "No art set",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                TextButton(
                    onClick = {
                        error = null
                        pendingState = state
                        picker.launch(arrayOf("image/*", "image/svg+xml"))
                    },
                    enabled = !writesPaused,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(if (imageId == null) "Choose…" else "Replace…")
                }
                if (imageId != null) {
                    TextButton(
                        onClick = {
                            error = null
                            notice = null
                            onSetImage(state, null)
                        },
                        enabled = !writesPaused,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Remove")
                    }
                }
            }
        }
    }

    EditorMessage(
        text = notice,
        color = MaterialTheme.colorScheme.tertiary,
    )
    EditorMessage(text = error ?: message)
}

/**
 * One tri-state override row: the model's fields are optional booleans and a
 * three-valued alignment, so "Default" is a real choice that removes the
 * override, next to the concrete values.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> TypographyChoice(
    label: String,
    options: List<Pair<String, T?>>,
    selected: T?,
    onSelect: (T?) -> Unit,
) {
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(4.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (name, value) ->
            FilterChip(
                selected = selected == value,
                onClick = { onSelect(value) },
                label = { Text(name) },
            )
        }
    }
}

@Composable
private fun ValeRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
    ) {
        Text(
            label,
            modifier = Modifier.weight(0.4f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            value.ifBlank { "—" },
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
        )
    }
}

/** A stored number as the field shows it: 0.0 reads as "0", not "0.0". */
internal fun numberText(value: Double?): String = when {
    value == null -> ""
    value == value.toLong().toDouble() -> value.toLong().toString()
    else -> value.toString()
}
