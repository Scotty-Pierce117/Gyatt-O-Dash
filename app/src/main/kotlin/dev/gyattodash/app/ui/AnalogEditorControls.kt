package dev.gyattodash.app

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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.currentCompositeKeyHash
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.StateColours
import kotlinx.coroutines.delay

/** The minimum touch target for every analog editor control. */
internal const val ANALOG_TOUCH_TARGET_DP = 48

/**
 * Quiet period after the last valid keystroke before a typed analog field
 * writes its value: one document write (one undo step, one preview reload)
 * per edit instead of one per character.
 */
internal const val ANALOG_EDIT_SETTLE_MS = 500L

@Composable
internal fun rememberAnalogNumberDraft(stateKey: String, external: Double?): AnalogDraft {
    var text by rememberSaveable(stateKey) { mutableStateOf(numberText(external)) }
    var lastExternal by remember(stateKey) { mutableStateOf(external) }
    if (external != lastExternal) {
        val parsed = parseOptionalNumberDraft(text)
        val matches = parsed is AnalogDraftParse.Ok && parsed.value == external
        if (!matches) text = numberText(external)
        lastExternal = external
    }
    return AnalogDraft(text) { value -> text = value }
}

@Composable
internal fun rememberAnalogIntDraft(stateKey: String, external: Int?): AnalogDraft {
    var text by rememberSaveable(stateKey) { mutableStateOf(external?.toString().orEmpty()) }
    var lastExternal by remember(stateKey) { mutableStateOf(external) }
    if (external != lastExternal) {
        val parsed = parseOptionalIntDraft(text)
        val matches = parsed is AnalogDraftParse.Ok && parsed.value == external
        if (!matches) text = external?.toString().orEmpty()
        lastExternal = external
    }
    return AnalogDraft(text) { value -> text = value }
}

@Composable
internal fun rememberAnalogTextDraft(stateKey: String, external: String?): AnalogDraft {
    var text by rememberSaveable(stateKey) { mutableStateOf(external.orEmpty()) }
    var lastExternal by remember(stateKey) { mutableStateOf(external) }
    if (external != lastExternal) {
        if (text.trim() != external.orEmpty()) text = external.orEmpty()
        lastExternal = external
    }
    return AnalogDraft(text) { value -> text = value }
}

/**
 * Buffers valid in-progress typed edits until the quiet period elapses; focus
 * loss, IME completion or leaving composition flushes immediately so no value
 * is lost when the user navigates or closes the editor.
 */
private class AnalogEditSettler(
    private val submitEdit: (AnalogEditRequest) -> Unit,
    private val cancelEdit: () -> Unit,
    private val flushEdit: () -> Unit,
) {
    fun submit(request: AnalogEditRequest) = submitEdit(request)

    fun cancel() = cancelEdit()

    fun flush() = flushEdit()
}

@Composable
private fun rememberAnalogEditSettler(
    onEdit: (AnalogEditRequest) -> Unit,
): AnalogEditSettler {
    var pending by remember { mutableStateOf<AnalogEditRequest?>(null) }
    val latestOnEdit = rememberUpdatedState(onEdit)
    val settler = remember {
        AnalogEditSettler(
            submitEdit = { pending = it },
            cancelEdit = { pending = null },
            flushEdit = {
                val request = pending
                if (request != null) {
                    pending = null
                    latestOnEdit.value(request)
                }
            },
        )
    }
    LaunchedEffect(pending) {
        val request = pending ?: return@LaunchedEffect
        delay(ANALOG_EDIT_SETTLE_MS)
        if (pending === request) {
            pending = null
            latestOnEdit.value(request)
        }
    }
    DisposableEffect(settler) {
        onDispose { settler.flush() }
    }
    return settler
}

/** A numeric override field: blank clears the override; invalid text writes nothing. */
@Composable
internal fun AnalogNumberField(
    stateKey: String,
    label: String,
    external: Double?,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
    request: (Double?) -> AnalogEditRequest,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    supportingText: String? = null,
    placeholder: String? = null,
    allowNegative: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Decimal,
) {
    val draft = rememberAnalogNumberDraft(stateKey, external)
    val externalText = numberText(external)
    val latestExternalText = rememberUpdatedState(externalText)
    val latestDraftText = rememberUpdatedState(draft.text)
    var invalidTick by remember { mutableStateOf(0) }
    val settler = rememberAnalogEditSettler { request ->
        settleAnalogRequest(
            request = request,
            externalText = latestExternalText.value,
            onInvalid = onInvalid,
            onDraft = { text -> draft.onChange(text) },
            onEdit = onEdit,
        )
    }
    LaunchedEffect(invalidTick) {
        if (invalidTick == 0) return@LaunchedEffect
        delay(ANALOG_EDIT_SETTLE_MS)
        revertedInvalidNumberText(latestDraftText.value, latestExternalText.value)?.let { reverted ->
            draft.onChange(reverted)
            onInvalid(null)
        }
    }
    NumericField(
        value = draft.text,
        onValueChange = { newText ->
            draft.onChange(newText)
            if (enabled) {
                when (val parsed = parseOptionalNumberDraft(newText)) {
                    is AnalogDraftParse.Invalid -> {
                        settler.cancel()
                        invalidTick += 1
                        onInvalid("$label must be a number (comma or dot), or blank for default.")
                    }
                    is AnalogDraftParse.Ok -> {
                        onInvalid(null)
                        if (parsed.value != external) {
                            settler.submit(request(parsed.value))
                        } else {
                            settler.cancel()
                        }
                    }
                }
            }
        },
        label = label,
        modifier = modifier.onFocusChanged { if (!it.isFocused) settler.flush() },
        supportingText = supportingText,
        placeholder = placeholder,
        allowNegative = allowNegative,
        keyboardType = keyboardType,
        enabled = enabled,
    )
}

/** An integer override field: blank clears; invalid/partial text leaves the preview. */
@Composable
internal fun AnalogIntField(
    stateKey: String,
    label: String,
    external: Int?,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
    request: (Int?) -> AnalogEditRequest,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    supportingText: String? = null,
    placeholder: String? = null,
) {
    val draft = rememberAnalogIntDraft(stateKey, external)
    val externalText = external?.toString().orEmpty()
    val latestExternalText = rememberUpdatedState(externalText)
    val latestDraftText = rememberUpdatedState(draft.text)
    var invalidTick by remember { mutableStateOf(0) }
    val settler = rememberAnalogEditSettler { request ->
        settleAnalogRequest(
            request = request,
            externalText = latestExternalText.value,
            onInvalid = onInvalid,
            onDraft = { text -> draft.onChange(text) },
            onEdit = onEdit,
        )
    }
    LaunchedEffect(invalidTick) {
        if (invalidTick == 0) return@LaunchedEffect
        delay(ANALOG_EDIT_SETTLE_MS)
        revertedInvalidNumberText(latestDraftText.value, latestExternalText.value, integer = true)
            ?.let { reverted ->
                draft.onChange(reverted)
                onInvalid(null)
            }
    }
    NumericField(
        value = draft.text,
        onValueChange = { newText ->
            draft.onChange(newText)
            if (enabled) {
                when (val parsed = parseOptionalIntDraft(newText)) {
                    is AnalogDraftParse.Invalid -> {
                        settler.cancel()
                        invalidTick += 1
                        onInvalid("$label must be a whole number, or blank for default.")
                    }
                    is AnalogDraftParse.Ok -> {
                        onInvalid(null)
                        if (parsed.value != external) {
                            settler.submit(request(parsed.value))
                        } else {
                            settler.cancel()
                        }
                    }
                }
            }
        },
        label = label,
        modifier = modifier.onFocusChanged { if (!it.isFocused) settler.flush() },
        supportingText = supportingText,
        placeholder = placeholder,
        keyboardType = KeyboardType.Number,
        enabled = enabled,
    )
}

/** A required list-row number: blank is refused locally (never silently removes a row). */
@Composable
internal fun AnalogRequiredNumberField(
    stateKey: String,
    label: String,
    external: Double,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
    request: (Double) -> AnalogEditRequest,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    supportingText: String? = null,
    allowNegative: Boolean = false,
) {
    val draft = rememberAnalogNumberDraft(stateKey, external)
    val externalText = numberText(external)
    val latestExternalText = rememberUpdatedState(externalText)
    val latestDraftText = rememberUpdatedState(draft.text)
    var invalidTick by remember { mutableStateOf(0) }
    val settler = rememberAnalogEditSettler { request ->
        settleAnalogRequest(
            request = request,
            externalText = latestExternalText.value,
            onInvalid = onInvalid,
            onDraft = { text -> draft.onChange(text) },
            onEdit = onEdit,
        )
    }
    LaunchedEffect(invalidTick) {
        if (invalidTick == 0) return@LaunchedEffect
        delay(ANALOG_EDIT_SETTLE_MS)
        revertedInvalidNumberText(
            latestDraftText.value,
            latestExternalText.value,
            required = true,
        )?.let { reverted ->
            draft.onChange(reverted)
            onInvalid(null)
        }
    }
    NumericField(
        value = draft.text,
        onValueChange = { newText ->
            draft.onChange(newText)
            if (enabled) {
                when (val parsed = parseOptionalNumberDraft(newText)) {
                    is AnalogDraftParse.Invalid -> {
                        settler.cancel()
                        invalidTick += 1
                        onInvalid("$label must be a number (comma or dot).")
                    }
                    is AnalogDraftParse.Ok -> {
                        if (parsed.value == null) {
                            settler.cancel()
                            invalidTick += 1
                            onInvalid("$label is required.")
                        } else {
                            onInvalid(null)
                            if (parsed.value != external) {
                                settler.submit(request(parsed.value))
                            } else {
                                settler.cancel()
                            }
                        }
                    }
                }
            }
        },
        label = label,
        modifier = modifier.onFocusChanged { if (!it.isFocused) settler.flush() },
        supportingText = supportingText,
        allowNegative = allowNegative,
        enabled = enabled,
    )
}

/** An optional text override: blank clears the override. */
@Composable
internal fun AnalogTextOverrideField(
    stateKey: String,
    label: String,
    external: String?,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
    request: (String?) -> AnalogEditRequest,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    placeholder: String? = null,
    supportingText: String? = null,
) {
    val draft = rememberAnalogTextDraft(stateKey, external)
    val settler = rememberAnalogEditSettler(onEdit)
    androidx.compose.material3.OutlinedTextField(
        value = draft.text,
        onValueChange = { newText ->
            draft.onChange(newText)
            if (enabled) {
                onInvalid(null)
                val value = newText.trim().ifEmpty { null }
                if (value != external) {
                    settler.submit(request(value))
                } else {
                    settler.cancel()
                }
            }
        },
        modifier = modifier.onFocusChanged { if (!it.isFocused) settler.flush() },
        enabled = enabled,
        singleLine = true,
        label = { Text(label) },
        placeholder = placeholder?.let { hint -> { Text(hint) } },
        supportingText = supportingText?.let { copy -> { Text(copy) } },
    )
}

/** Enum/tri-state override choices as 48 dp Material 3 filter chips, Default first. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> AnalogChoiceField(
    label: String,
    options: List<Pair<String, T?>>,
    selected: T?,
    enabled: Boolean,
    onSelect: (T?) -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (detail != null) {
            LabelWithInfo(label = label, detail = detail, title = label)
        } else {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(4.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (name, value) ->
                FilterChip(
                    selected = selected == value,
                    onClick = { onSelect(value) },
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = ANALOG_TOUCH_TARGET_DP.dp),
                    label = { Text(name) },
                )
            }
        }
    }
}

@Composable
internal fun AnalogToggleField(
    label: String,
    selected: Boolean?,
    enabled: Boolean,
    onSelect: (Boolean?) -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
) {
    AnalogChoiceField(
        label = label,
        options = listOf("Default" to null, "On" to true, "Off" to false),
        selected = selected,
        enabled = enabled,
        onSelect = onSelect,
        modifier = modifier,
        detail = detail,
    )
}

@Composable
internal fun AnalogButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    filled: Boolean = false,
) {
    if (filled) {
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.heightIn(min = ANALOG_TOUCH_TARGET_DP.dp),
        ) { Text(label) }
    } else {
        TextButton(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.heightIn(min = ANALOG_TOUCH_TARGET_DP.dp),
        ) { Text(label) }
    }
}

/** A collapsible advanced sub-group with a 48 dp header and an InfoHint. */
@Composable
internal fun CollapsibleSubGroup(
    title: String,
    detail: String,
    initialExpanded: Boolean = false,
    modifier: Modifier = Modifier,
    stateKey: String? = null,
    expandWhen: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val visitState = LocalAnalogCollapsibleState.current
    val key = stateKey ?: "${currentCompositeKeyHash}/$title"
    val slot = visitState?.slotIdentity(key)
    var expanded by rememberSaveable(key, slot) {
        mutableStateOf(visitState?.expanded(key, initialExpanded) ?: initialExpanded)
    }
    var lastExpandWhen by remember(key) { mutableStateOf(expandWhen) }
    LaunchedEffect(expandWhen) {
        if (expandWhen && !lastExpandWhen) {
            expanded = true
            visitState?.save(key, true)
        }
        lastExpandWhen = expandWhen
    }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ANALOG_TOUCH_TARGET_DP.dp)
                .clickable {
                    val next = !expanded
                    expanded = next
                    visitState?.save(key, next)
                }
                .semantics { contentDescription = "$title, ${if (expanded) "expanded" else "collapsed"}" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
            )
            InfoHint(detail = detail, title = title)
            Icon(
                Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier
                    .size(24.dp)
                    .graphicsLayer { rotationZ = if (expanded) 180f else 0f },
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(140)) + expandVertically(tween(180)),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(140)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

/** A colour override row reusing the editor's existing colour picker dialog. */
@Composable
internal fun AnalogColourControl(
    label: String,
    colour: String?,
    enabled: Boolean,
    dialogTitle: String,
    validate: (String) -> String?,
    onColour: (String?) -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
) {
    var open by rememberSaveable(label) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val swatchColour by animateColorAsState(
        targetValue = parseColour(colour) ?: MaterialTheme.colorScheme.surfaceVariant,
        animationSpec = tween(durationMillis = 200),
        label = "analogColourSwatch",
    )
    val valueLabel = colour?.takeIf { it.isNotBlank() } ?: "Default"
    val hintTitle = colourHintTitle(label)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = ANALOG_TOUCH_TARGET_DP.dp)
            .clickable(enabled = enabled) {
                focusManager.clearFocus()
                open = true
            }
            .semantics { contentDescription = "$label: $valueLabel" }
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
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                valueLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        InfoHint(
            title = hintTitle,
            detail = (detail?.plus("\n") ?: "") + "Current: $valueLabel",
            contentDescription = "About $hintTitle",
        )
        Spacer(Modifier.width(4.dp))
        Text(
            "Change",
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (open) {
        ColourPickerDialog(
            title = dialogTitle,
            initial = colour?.trim()?.takeIf { it.isNotEmpty() && it.startsWith("#") } ?: "#ffffff",
            validate = validate,
            onDismiss = { open = false },
            onPick = { picked ->
                open = false
                onColour(picked)
            },
        )
    }
}

@Composable
internal fun AnalogResetFooter(
    enabled: Boolean,
    onReset: () -> Unit,
    label: String = "Reset section",
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        OutlinedButton(
            onClick = onReset,
            enabled = enabled,
            modifier = Modifier.heightIn(min = ANALOG_TOUCH_TARGET_DP.dp),
        ) { Text(label) }
    }
}

/** A standard CSS colour validator for the shared picker dialog. */
internal fun cssColourProblem(value: String): String? =
    if (StateColours.isValid(value)) {
        null
    } else {
        "\"$value\" is not a colour the desktop accepts (use #rrggbb, #rrggbbaa, rgb() or rgba())."
    }

/** The palette token wording shown in rows and the colour dialog. */
internal fun paletteTokenLabel(token: String): String = when (token) {
    "face" -> "Face"
    "face_accent" -> "Face accent"
    "trim" -> "Trim"
    "plate" -> "Plate"
    "bezel" -> "Bezel"
    "bezel_accent" -> "Bezel accent"
    "label" -> "Label"
    "value" -> "Value"
    "normal" -> "Normal"
    "needle" -> "Needle"
    "hub" -> "Hub"
    "glow" -> "Glow"
    else -> humanOptionLabel(token)
}

/** Human wording for a snake_case enum value (`top_left` -> `Top left`). */
internal fun humanOptionLabel(value: String): String =
    value.replace('_', ' ').replaceFirstChar { it.uppercase() }

/** Default / raw-value option list for an enum, with Default first. */
internal fun <T> withDefault(options: List<Pair<String, T>>): List<Pair<String, T?>> =
    listOf("Default" to null) + options.map { (label, value) -> label to value as T? }

internal fun enumOptions(allowed: List<String>): List<Pair<String, String?>> =
    withDefault(allowed.map { humanOptionLabel(it) to it })
