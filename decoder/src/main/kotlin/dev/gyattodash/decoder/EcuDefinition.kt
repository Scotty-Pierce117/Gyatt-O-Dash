package dev.gyattodash.decoder

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The firmware lineage an [EcuDefinition] belongs to (Spec #98, Ticket A).
 *
 * Pickers group by family first, then by signature, so the enum order is the
 * display order: the open families first, the proprietary MegaSquirt lineages
 * next, and the dashboard-derived definitions last.
 */
@Serializable
enum class EcuFamily(val label: String) {
    @SerialName("rusEFI")
    RUSEFI("rusEFI"),

    @SerialName("FOME")
    FOME("FOME"),

    @SerialName("Speeduino")
    SPEEDUINO("Speeduino"),

    @SerialName("MegaSquirt MS2")
    MS2("MegaSquirt MS2"),

    @SerialName("MegaSquirt MS3")
    MS3("MegaSquirt MS3"),

    @SerialName("Derived")
    DERIVED("Derived"),
    ;

    companion object {
        /** Parses a serialized or displayed family label, case-insensitively. */
        fun fromLabel(label: String): EcuFamily? {
            val clean = label.trim()
            return values().firstOrNull { it.label.equals(clean, ignoreCase = true) }
        }
    }
}

/** How an [EcuDefinition] reached the phone (ADR 0009 and Ticket A). */
@Serializable
enum class DefinitionProvenance(val label: String) {
    @SerialName("bundled")
    BUNDLED("bundled"),

    @SerialName("downloaded")
    DOWNLOADED("downloaded"),

    @SerialName("imported")
    IMPORTED("imported"),

    @SerialName("derived")
    DERIVED("derived"),
}

/**
 * A first-class ECU definition, stored by the phone (ADR 0007):
 * a variant's channels and realtime envelope, plus the identity and provenance
 * a picker, a detail sheet and an update check need.
 *
 * Revisions of the same signature coexist: every install creates its own
 * persistent entry and nothing is replaced. The later fields all have defaults
 * so a record written by an earlier build still decodes.
 */
@Serializable
data class EcuDefinition(
    val id: String,
    val family: EcuFamily,
    val name: String,
    val signature: String,
    val revision: Int = 1,
    val provenance: DefinitionProvenance = DefinitionProvenance.IMPORTED,
    val sourceUrl: String? = null,
    val licence: String? = null,
    val channels: ChannelManifest,
    val channelCount: Int = channels.catalogue.size,
    val addedAt: String = "",
    /** Only a bundled definition can be hidden; it is never deleted. */
    val hidden: Boolean = false,
) {
    /** `family · signature`, the label pickers and rows show. */
    val label: String get() = "${family.label} · $signature"
}

/**
 * The persisted definition index: every revision of every installed
 * definition, in install order. Hidden bundled definitions stay in the index
 * so a later seed cannot resurrect them as visible.
 */
@Serializable
data class EcuDefinitionsIndex(
    val definitions: List<EcuDefinition> = emptyList(),
)

/**
 * The link a dashboard entry records to the definition it was authored
 * against: the stable definition id and the revision/version in force when the
 * link was made. Entries keep their frozen manifest; the link is for display
 * and hints only.
 */
@Serializable
data class EntryDefinitionLink(
    val definitionId: String,
    val version: Int,
)

/** The outcome of matching a signature against stored definitions. */
sealed interface SignatureMatch {
    data object None : SignatureMatch

    data class Match(val definition: EcuDefinition) : SignatureMatch

    /**
     * More than one definition shares the winning signature revision. The
     * caller must not pick silently; entry migration leaves the entry unlinked
     * and a picker can offer the candidates.
     */
    data class Ambiguous(val candidates: List<EcuDefinition>) : SignatureMatch
}

/**
 * Signature matching and family detection (Ticket A item 4).
 *
 * Matching is tiered so an exact signature beats a trimmed match, which beats
 * a case-insensitive trimmed match. Once a tier is selected the newest
 * revision wins; a tie at that revision is reported as [SignatureMatch.Ambiguous]
 * rather than resolved by list order.
 */
object DefinitionMatching {

    private val FOME_PREFIXES = listOf("rusefi (fome)", "fome")
    private const val RUSEFI_PREFIX = "rusefi"
    private const val MS3_PREFIX = "ms3"
    private const val MS2_EXTRA_PREFIX = "ms2extra"
    private const val MS2_EXTRA_SLASH_PREFIX = "ms2/extra"
    private const val SPEEDUINO_PREFIX = "speeduino"

    /**
     * Detects the ECU family from a signature's prefix, case-insensitively and
     * ignoring surrounding whitespace. FOME is checked before rusEFI because a
     * FOME signature also names its upstream lineage.
     *
     * Returns null for an unknown lineage; import can then ask for an override.
     */
    fun detectFamily(signature: String): EcuFamily? {
        val clean = signature.trim().lowercase()
        if (clean.isEmpty()) return null
        return when {
            FOME_PREFIXES.any(clean::startsWith) -> EcuFamily.FOME
            clean.startsWith(RUSEFI_PREFIX) -> EcuFamily.RUSEFI
            clean.startsWith(MS3_PREFIX) -> EcuFamily.MS3
            clean.startsWith(MS2_EXTRA_PREFIX) || clean.startsWith(MS2_EXTRA_SLASH_PREFIX) ->
                EcuFamily.MS2
            clean.startsWith(SPEEDUINO_PREFIX) -> EcuFamily.SPEEDUINO
            else -> null
        }
    }

    /** Whether two signatures name the same definition: trimmed, case-insensitive. */
    fun sameSignature(a: String, b: String): Boolean =
        a.trim().equals(b.trim(), ignoreCase = true)

    fun match(signature: String, definitions: List<EcuDefinition>): SignatureMatch {
        if (signature.isBlank()) return SignatureMatch.None
        val exact = definitions.filter { it.signature == signature }
        val chosen = when {
            exact.isNotEmpty() -> exact
            else -> {
                val trimmedTarget = signature.trim()
                val trimmed = definitions.filter { it.signature.trim() == trimmedTarget }
                if (trimmed.isNotEmpty()) {
                    trimmed
                } else {
                    definitions.filter {
                        it.signature.trim().equals(trimmedTarget, ignoreCase = true)
                    }
                }
            }
        }
        if (chosen.isEmpty()) return SignatureMatch.None
        val newestRevision = chosen.maxOf { it.revision }
        val best = chosen.filter { it.revision == newestRevision }.sortedBy { it.id }
        return if (best.size == 1) {
            SignatureMatch.Match(best.single())
        } else {
            SignatureMatch.Ambiguous(best)
        }
    }
}
