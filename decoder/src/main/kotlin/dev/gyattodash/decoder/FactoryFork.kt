package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonObject

/**
 * The fork-on-first-edit decision (issue #68 re-scope, 2026-12-15).
 *
 * A factory gauge is still read-only on disk, but the first edit attempt in
 * the gauge editor duplicates it into the user's library through
 * [GaugeLibrary.duplicate] and switches the editor to the copy. This object is
 * the pure half of that decision: given a placed gauge's document id and its
 * document, which factory palette entry is the source to duplicate?
 *
 * The common case is an exact document-id match. A second placement of the
 * same factory gauge in one dashboard is re-minted under the reserved factory
 * prefix by `LibraryStore.addGaugeToSession`, so no factory file carries its
 * id; it is matched by document content with the id removed, which is what
 * that re-mint changed.
 */
object FactoryFork {

    /** The factory entry to duplicate for [gaugeId], or null when not factory. */
    fun sourceFor(
        gaugeId: String,
        placedDocument: JsonObject?,
        factoryEntries: List<GaugeLibrary.Entry>,
    ): GaugeLibrary.Entry? {
        if (factoryEntries.isEmpty()) return null
        if (placedDocument == null) {
            return factoryEntries.firstOrNull { GaugeFiles.id(it.document) == gaugeId }
        }
        // The factory-content check: an edited copy (a pre-place transient
        // edit, issue #72) no longer matches the factory document, so it is
        // not forked when it is touched again in the dashboard.
        val content = JsonObject(placedDocument - "id")
        val exact = factoryEntries.firstOrNull { GaugeFiles.id(it.document) == gaugeId }
        if (exact != null && JsonObject(exact.document - "id") == content) return exact
        if (!gaugeId.startsWith(GaugeLibrary.FACTORY_ID_PREFIX)) return null
        return factoryEntries.firstOrNull { JsonObject(it.document - "id") == content }
    }
}
