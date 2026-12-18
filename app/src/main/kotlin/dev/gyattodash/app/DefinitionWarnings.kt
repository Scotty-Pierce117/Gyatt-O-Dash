package dev.gyattodash.app

import dev.gyattodash.decoder.DefinitionMatching
import dev.gyattodash.decoder.DeviceChannel
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.PreviewChannel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Process-lifetime memory for unmapped-channel notices (Spec #98, Ticket D).
 *
 * Nothing here is persisted: the conversion wizard offers once per session for
 * an entry + active definition, and a dismissed banner stays dismissed until
 * the app restarts. A fresh process constructs a fresh session, so offers and
 * dismissed warnings come back.
 */
class DefinitionWarningSession {

    private val offered = HashSet<String>()
    private val dismissed = HashSet<String>()

    private fun offerKey(entryId: String, activeDefinitionId: String): String =
        "$entryId\u0000$activeDefinitionId"

    private fun bannerKey(
        entryId: String,
        activeDefinitionId: String,
        channels: List<String>,
    ): String {
        val names = channels
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .joinToString(",")
        return "$entryId\u0000$activeDefinitionId\u0000$names"
    }

    fun hasOfferedConversion(entryId: String, activeDefinitionId: String): Boolean =
        offerKey(entryId, activeDefinitionId) in offered

    fun markConversionOffered(entryId: String, activeDefinitionId: String) {
        offered.add(offerKey(entryId, activeDefinitionId))
    }

    fun isBannerDismissed(
        entryId: String,
        activeDefinitionId: String,
        channels: List<String>,
    ): Boolean = bannerKey(entryId, activeDefinitionId, channels) in dismissed

    fun dismissBanner(entryId: String, activeDefinitionId: String, channels: List<String>) {
        dismissed.add(bannerKey(entryId, activeDefinitionId, channels))
    }
}

/** The running app's single session memory; tests construct their own. */
internal object DefinitionWarningProcess {
    val session = DefinitionWarningSession()
}

/**
 * Pure rules behind conversion offers and unmapped-channel warnings (Spec #98,
 * Ticket D), kept out of composables so they test on the JVM.
 */
object DefinitionWarnings {

    /**
     * Whether opening [entry] should offer definition conversion against
     * [active]: the entry's linked definition id differs from the active one,
     * or an unlinked entry's recorded signature differs from the active
     * signature. With no active definition there is nothing to offer.
     */
    fun conversionNeeded(entry: LibraryEntry, active: EcuDefinition?): Boolean {
        if (active == null) return false
        val linkedId = entry.definitionId?.trim()?.takeIf { it.isNotEmpty() }
        if (linkedId != null) return linkedId != active.id
        val signature = entry.signature?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return !DefinitionMatching.sameSignature(signature, active.signature)
    }

    /**
     * Whether the unmapped-channels banner shows: warnings enabled, channels
     * present, not dismissed this session, and — when conversion is needed —
     * only after the one-per-session conversion wizard has been offered.
     */
    fun bannerVisible(
        warningsEnabled: Boolean,
        conversionNeeded: Boolean,
        conversionOffered: Boolean,
        unmappedChannels: List<String>,
        dismissed: Boolean,
    ): Boolean = warningsEnabled &&
        unmappedChannels.isNotEmpty() &&
        !dismissed &&
        (!conversionNeeded || conversionOffered)

    /**
     * Whether the warning offers **Create definition from this dashboard**:
     * only when the dashboard records a signature and no stored definition
     * matches it.
     */
    fun canDeriveFromDashboard(entry: LibraryEntry, stored: List<EcuDefinition>): Boolean {
        val signature = entry.signature?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return stored.none { DefinitionMatching.sameSignature(it.signature, signature) }
    }
}

/**
 * Palette gauge missing-channel warnings (Spec #98, Ticket D): a palette gauge
 * whose channel bind does not resolve against the active definition shows a
 * small badge and a preview warning. Resolution is bind-level, matching the
 * decoder: a bind resolves when its primary or any fallback is published by
 * the definition (case-insensitively) or supplied by a device channel.
 */
object PaletteDefinitionWarnings {

    fun missingChannels(gauge: JsonObject, definition: EcuDefinition?): List<String> {
        if (definition == null) return emptyList()
        val known = HashSet<String>()
        for (entry in definition.channels.entries) known.add(entry.name.lowercase())
        for (entry in definition.channels.catalogue) known.add(entry.name.lowercase())

        val missing = LinkedHashSet<String>()
        fun text(element: kotlinx.serialization.json.JsonElement?): String? =
            (element as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        fun fallbacksOf(element: kotlinx.serialization.json.JsonElement?): List<String> =
            (element as? JsonArray)?.mapNotNull(::text).orEmpty()

        fun bind(container: JsonObject, fallbacks: List<String>?) {
            val primary = text(container["channel"]) ?: return
            if (PreviewChannel.matches(primary)) return
            val candidates = listOf(primary) + fallbacks.orEmpty()
            if (candidates.any { DeviceChannel.of(it) != null }) return
            if (candidates.any { it.lowercase() in known }) return
            if (missing.none { it.equals(primary, ignoreCase = true) }) missing.add(primary)
        }

        val data = gauge["data"] as? JsonObject ?: return emptyList()
        bind(data, fallbacksOf(data["fallbacks"]))
        (data["inputs"] as? JsonObject)?.values?.forEach { inputElement ->
            val input = inputElement as? JsonObject ?: return@forEach
            bind(input, fallbacksOf(input["fallbacks"]))
        }
        return missing.toList()
    }

    /** The palette entry ids that need the missing-channel badge. */
    fun warningEntryIds(
        entries: List<GaugeLibrary.Entry>,
        definition: EcuDefinition?,
    ): Set<String> = entries
        .filter { missingChannels(it.document, definition).isNotEmpty() }
        .mapTo(LinkedHashSet()) { it.id }
}
