package dev.gyattodash.app

import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.EcuDefinition

/**
 * Pure rules for the one active ECU definition (Spec #98, Ticket C; ADR 0008):
 * authoring requires one, every editor's channel list reads it, and its
 * identity is shown in library rows and the chrome.
 */
object ActiveDefinition {
    /** The prompt shown wherever authoring is blocked without an active definition. */
    const val NONE_MESSAGE: String =
        "Add or choose an active ECU definition in Settings → Definitions first."

    /** Resolves [activeId] to a visible stored definition, or null when none is active. */
    fun resolve(activeId: String?, definitions: List<EcuDefinition>): EcuDefinition? =
        definitions.firstOrNull { it.id == activeId && !it.hidden }

    /**
     * The channel list the dashboard and palette editors offer: the active
     * definition's catalogue (every output channel), falling back to its
     * entries for a definition whose manifest has no catalogue dump.
     */
    fun channelList(definition: EcuDefinition?): List<ChannelEntry> =
        definition?.channels?.let { manifest ->
            manifest.catalogue.ifEmpty { manifest.entries }
        }.orEmpty()
}
