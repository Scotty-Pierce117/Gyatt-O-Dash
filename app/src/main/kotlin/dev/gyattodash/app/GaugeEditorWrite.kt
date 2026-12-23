package dev.gyattodash.app

/**
 * One interactive gauge-editor write: forks a factory-placed gauge into its
 * editable Your-gauges copy and runs [edit] against the effective gauge id in
 * the **same** buffered edit-session action, so Undo reverses the fork and the
 * edit together (mirrors the Edit-with-AI pending-draft path).
 */
internal data class GaugeEditorWriteResult(
    val applied: Boolean,
    val gaugeId: String? = null,
    val forked: Boolean = false,
    val refusal: String? = null,
)

internal fun runGaugeEditorWriteToDashboard(
    store: LibraryStore,
    entryId: String,
    originalGaugeId: String,
    edit: (String) -> Unit,
): GaugeEditorWriteResult {
    if (store.editSessionState(entryId) == null) {
        return GaugeEditorWriteResult(
            applied = false,
            refusal = "Open this dashboard's edit surface before editing a gauge.",
        )
    }
    var refusal: String? = null
    var forkedId: String? = null
    var editRan = false
    store.batchEditSession(entryId) {
        val factory = runCatching { store.isFactoryGauge(originalGaugeId) }.getOrDefault(false)
        val target = if (factory) {
            val outcome = runCatching { store.forkFactoryGauge(entryId, originalGaugeId) }.getOrElse {
                FactoryForkOutcome.Refused(it.message ?: "The gauge could not be copied.")
            }
            when (outcome) {
                is FactoryForkOutcome.Refused -> {
                    refusal = outcome.message
                    null
                }
                is FactoryForkOutcome.Forked -> {
                    forkedId = outcome.gaugeId
                    outcome.gaugeId
                }
            }
        } else {
            originalGaugeId
        }
        if (target != null && refusal == null) {
            editRan = true
            edit(target)
        }
    }
    return GaugeEditorWriteResult(
        applied = editRan && refusal == null,
        gaugeId = forkedId ?: originalGaugeId,
        forked = forkedId != null,
        refusal = refusal,
    )
}

/**
 * Retains the last non-null value through a transient null frame (a fork's
 * selection/placement swap), so an open editor stays composed with its mode,
 * scroll and field drafts instead of leaving composition and resetting.
 */
internal class LastNonNull<T> {
    private var current: T? = null

    fun retain(value: T?): T? {
        if (value != null) current = value
        return current
    }
}
