package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The pieces a **from-scratch** dashboard needs (ADR 0004: "From-scratch
 * dashes clone a manifest"; ADR 0008: the active definition is the one
 * source).
 *
 * A phone-authored dash never saw a desktop export, so it has no Baseline to
 * re-bundle against. It clones the active ECU definition's decode contract
 * instead — the `channels` block plus the definition's source identity — and
 * owns everything else: its documents are the dashboard.
 */
internal object Manifests {

    /** The identity pattern [Bundle.parse] enforces, as a slug's target. */
    private const val MAX_ID_LENGTH = 64

    /**
     * A name as a document id: lowercase ASCII alphanumerics, runs of anything
     * else collapsed to one `-`, no leading/trailing separator, at most 64
     * characters. A name with nothing usable left becomes [fallback].
     *
     * This is the same shape LibreTune slugs a dashboard's library filename to
     * (spec: `dashboard_id`), so a phone-authored id is indistinguishable from
     * an imported one. The gauge palette uses the same rule with `gauge` as its
     * fallback, so a saved gauge's file name is the same kind of id.
     */
    fun slug(name: String, fallback: String = "dashboard"): String {
        val out = StringBuilder(name.length)
        for (char in name.lowercase()) {
            val safe = char in 'a'..'z' || char in '0'..'9'
            if (!safe && (out.isEmpty() || out.last() == '-')) continue
            out.append(if (safe) char else '-')
        }
        val trimmed = out.toString().trim('-').take(MAX_ID_LENGTH).trimEnd('-')
        return trimmed.ifEmpty { fallback }
    }

    /**
     * The smallest `DashFile` the v2 model accepts: a schema version, a name
     * and one empty page. No instances and no gauges — zero gauges reach
     * nothing, which is a valid (empty) closure.
     */
    fun minimalDash(name: String): JsonObject = JsonObject(
        linkedMapOf(
            "schema_version" to JsonPrimitive(2),
            "name" to JsonPrimitive(name),
            "pages" to JsonArray(
                listOf(
                    JsonObject(
                        linkedMapOf(
                            "id" to JsonPrimitive("page-main"),
                            "name" to JsonPrimitive("Main"),
                            "items" to JsonArray(emptyList()),
                        ),
                    ),
                ),
            ),
        ),
    )
}
