package dev.gyattodash.app

import androidx.compose.runtime.staticCompositionLocalOf

/** A local field draft that preserves in-progress text while valid writes refresh facts. */
internal class AnalogDraft(
    val text: String,
    val onChange: (String) -> Unit,
)

/**
 * Settles one numeric request. A document-independent refusal shows its error
 * and reverts the field draft to the canonical value instead of leaving
 * rejected text on screen while the footer explains the refusal.
 */
internal fun settleAnalogRequest(
    request: AnalogEditRequest,
    externalText: String,
    onInvalid: (String?) -> Unit,
    onDraft: (String) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val refusal = request.localProblem
    if (refusal != null) {
        onInvalid(refusal)
        onDraft(externalText)
    } else {
        onEdit(request)
    }
}

/**
 * After the quiet period, invalid numeric text (or a blank required field)
 * reverts to the canonical external text so stale refused text does not linger.
 */
internal fun revertedInvalidNumberText(
    currentText: String,
    externalText: String,
    integer: Boolean = false,
    required: Boolean = false,
): String? {
    val parsed = if (integer) {
        parseOptionalIntDraft(currentText)
    } else {
        parseOptionalNumberDraft(currentText)
    }
    val invalid = parsed is AnalogDraftParse.Invalid ||
        (required && (parsed as? AnalogDraftParse.Ok)?.value == null)
    return if (invalid) externalText else null
}

/** Colour-row hint title without doubling a label that already ends in `colour`. */
internal fun colourHintTitle(label: String): String {
    val trimmed = label.trim()
    return if (trimmed.endsWith("colour", ignoreCase = true)) trimmed else "$trimmed colour"
}

/** Unique collapsible-group key: gauge + owning section + subgroup title. */
internal fun analogGroupStateKey(gaugeId: String, section: String, group: String): String =
    "$gaugeId/$section/$group"

/**
 * Collapsible subgroup expansion for one gauge-editor visit. The holder is
 * remembered by the editor surface, so it survives mode/section switches but is
 * discarded when the editor closes (no cross-gauge or cross-visit leak).
 * `rememberSaveable` still carries the current composition's state across
 * configuration changes.
 */
internal class AnalogCollapsibleState {
    private val saved = mutableMapOf<String, Boolean>()

    fun expanded(key: String, initial: Boolean): Boolean = saved[key] ?: initial

    fun save(key: String, expanded: Boolean) {
        saved[key] = expanded
    }

    fun clear() {
        saved.clear()
    }
}

/** The current gauge-editor visit's collapsible state; null outside the editor. */
internal val LocalAnalogCollapsibleState = staticCompositionLocalOf<AnalogCollapsibleState?> { null }
