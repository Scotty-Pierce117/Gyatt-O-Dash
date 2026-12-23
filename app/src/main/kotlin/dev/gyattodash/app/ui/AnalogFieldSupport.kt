package dev.gyattodash.app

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

/**
 * Remembers collapsible subgroup expansion across composition disposal (mode
 * or section switches) for the process lifetime; `rememberSaveable` still
 * carries it across configuration changes and process death.
 */
internal object CollapsibleGroupState {
    private val saved = mutableMapOf<String, Boolean>()

    fun expanded(key: String, initial: Boolean): Boolean = saved[key] ?: initial

    fun save(key: String, expanded: Boolean) {
        saved[key] = expanded
    }

    fun clear() {
        saved.clear()
    }
}
