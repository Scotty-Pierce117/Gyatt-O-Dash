package dev.gyattodash.app

import androidx.compose.runtime.staticCompositionLocalOf
import dev.gyattodash.decoder.GaugeLibrary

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
 * Unique collapsible-group key within one editor visit: owning section +
 * subgroup title. No gauge id is embedded, so a factory-gauge fork on first
 * edit (which changes the working gauge id mid-visit) keeps expansion state.
 */
internal fun analogGroupStateKey(section: String, group: String): String = "$section/$group"

/**
 * Identity of a subgroup's composed expansion slot for `rememberSaveable`.
 * Unchanged across factory forks, mode/section switches and configuration
 * restores; changes when saved expansion is cleared for a gauge switch so an
 * already-composed subgroup reinitializes from the new visit's default instead
 * of keeping the previous gauge's boolean.
 */
internal data class AnalogCollapsibleSlotIdentity(
    val key: String,
    val generation: Int,
)

/**
 * Collapsible subgroup expansion for one gauge-editor visit. The holder is
 * remembered by the editor surface, so it survives mode/section switches but is
 * discarded when the editor closes (no cross-gauge or cross-visit leak).
 * `rememberSaveable` still carries the current composition's state across
 * configuration changes.
 */
internal class AnalogCollapsibleState {
    private val saved = mutableMapOf<String, Boolean>()
    private var visitGaugeId: String? = null
    private var factoryVisit: Boolean = false
    private var clearGeneration: Int = 0

    /** The composed slot token a subgroup keys its `rememberSaveable` state on. */
    fun slotIdentity(key: String): AnalogCollapsibleSlotIdentity =
        AnalogCollapsibleSlotIdentity(key, clearGeneration)

    /**
     * Tracks the visit's gauge identity. A factory gauge's first edit forks it
     * to a new gauge id in the same visit and must keep expansion state. The
     * factory-origin check covers both the read-only dashboard editor (whose
     * readOnly flips on edit) and the palette transient editor (which is always
     * editable but mints an ordinary id on the first edit of a factory-origin
     * copy). Any other gauge switch clears it.
     */
    fun bindVisit(gaugeId: String, factoryReadOnly: Boolean) {
        val previous = visitGaugeId
        if (previous != null && previous != gaugeId) {
            val forkedFromFactory = (factoryVisit && !factoryReadOnly) ||
                (
                    previous.startsWith(GaugeLibrary.FACTORY_ID_PREFIX) &&
                        !gaugeId.startsWith(GaugeLibrary.FACTORY_ID_PREFIX)
                    )
            if (!forkedFromFactory) clear()
        }
        visitGaugeId = gaugeId
        factoryVisit = factoryReadOnly
    }

    fun expanded(key: String, initial: Boolean): Boolean = saved[key] ?: initial

    fun save(key: String, expanded: Boolean) {
        saved[key] = expanded
    }

    fun clear() {
        saved.clear()
        clearGeneration += 1
    }
}

/** The current gauge-editor visit's collapsible state; null outside the editor. */
internal val LocalAnalogCollapsibleState = staticCompositionLocalOf<AnalogCollapsibleState?> { null }
