package dev.gyattodash.decoder

/** A signature-addressed `.ini` published by an open upstream ECU project. */
data class UpstreamIni(
    val family: EcuFamily,
    val url: String,
    val licence: String,
)

/**
 * Where the definition for a connected ECU's reported signature comes from
 * (Spec #98, Ticket B item 7; ADR 0009). The ECU only reports its signature —
 * it never supplies the file.
 */
sealed interface ConnectedAcquisition {
    /** The signature matches stored definitions locally. */
    data class Stored(val match: SignatureMatch) : ConnectedAcquisition

    /** rusEFI, FOME or Speeduino publishes the `.ini` at a signature-addressed URL. */
    data class Upstream(val source: UpstreamIni) : ConnectedAcquisition

    /** MegaSquirt MS2/MS3 is proprietary: open the firmware page and import the user's own `.ini`. */
    data class FirmwarePage(val family: EcuFamily, val url: String) : ConnectedAcquisition

    /** No upstream file is published: import the user's own `.ini`. */
    data class ManualImport(val family: EcuFamily?) : ConnectedAcquisition
}

/**
 * The pure connected-ECU lookup decision: what the phone knows about a
 * reported signature, whether it matches the active definition, and the
 * explicit offer a mismatch must make (never switch silently).
 */
data class ConnectedDecision(
    val signature: String,
    val family: EcuFamily?,
    val acquisition: ConnectedAcquisition,
    val activeDefinitionId: String?,
    val activeSignature: String?,
    val matchesActive: Boolean,
    /** The uniquely matched stored definition, or null when absent/ambiguous. */
    val storedDefinition: EcuDefinition?,
    val ambiguousCandidates: List<EcuDefinition> = emptyList(),
    /** A stored matching definition the user may explicitly switch to. */
    val switchTarget: EcuDefinition? = null,
    /** Whether the mismatch offer can add a definition not stored yet. */
    val canAdd: Boolean = false,
) {
    /** True when a mismatch needs an explicit Add / Switch offer. */
    val needsOffer: Boolean
        get() = !matchesActive && (switchTarget != null || canAdd || ambiguousCandidates.isNotEmpty())
}

/**
 * Signature lookup and upstream URL derivation (Spec #98, Ticket B item 7).
 *
 * Pure string rules: no IO, no network. The download/fetch itself lives behind
 * [DefinitionFetcher] in the app layer.
 */
object DefinitionAcquisition {

    const val RUSEFI_ONLINE_BASE = "https://rusefi.com/online/ini/rusefi"
    const val FOME_RAW_BASE = "https://raw.githubusercontent.com/FOME-Tech/fome-fw"
    const val SPEEDUINO_RAW_BASE = "https://raw.githubusercontent.com/speeduino/speeduino"
    const val MSEXTRA_DOWNLOADS_URL = "https://www.msextra.com/downloads/"

    const val LICENCE_RUSEFI = "GPL-3.0-or-later"
    const val LICENCE_FOME = "GPL-3.0-or-later"
    const val LICENCE_SPEEDUINO = "GPL-2.0"
    const val LICENCE_PROPRIETARY = "proprietary"

    // `rusEFI master.2026.12.16.proteus_f4.3987388026` (and the legacy
    // build-stamp branch such as `2025062409.2025.06.26.epicECU.2089451084`).
    private val RUSEFI_VERSION = Regex(
        "(?i)^rusefi\\s+(?<branch>[A-Za-z0-9_-]+)\\.(?<year>\\d{4})\\.(?<month>\\d{1,2})" +
            "\\.(?<day>\\d{1,2})\\.(?<board>[A-Za-z0-9_-]+)\\.(?<hash>\\d+)\\s*$",
    )
    private val FOME_VERSION = Regex(
        "(?i)^rusefi\\s+\\(fome\\)\\s+(?<branch>[A-Za-z0-9_-]+)\\.(?<year>\\d{4})\\.(?<month>\\d{1,2})" +
            "\\.(?<day>\\d{1,2})\\.(?<board>[A-Za-z0-9_-]+)\\.(?<hash>\\d+)\\s*$",
    )
    private val SPEEDUINO_VERSION = Regex("(?i)^speeduino\\s+(?<version>[A-Za-z0-9._-]+)\\s*$")

    /**
     * The signature-addressed upstream `.ini` for a reported signature, or
     * null when the family publishes none (MegaSquirt, unknown, or a malformed
     * signature that cannot be addressed safely).
     */
    fun upstreamUrl(signature: String): UpstreamIni? {
        val clean = signature.trim()
        return when (DefinitionMatching.detectFamily(clean)) {
            EcuFamily.RUSEFI -> RUSEFI_VERSION.matchEntire(clean)?.let { m ->
                val url = "$RUSEFI_ONLINE_BASE/${m.groupValues[1]}/${m.groupValues[2]}/" +
                    "${pad2(m.groupValues[3])}/${pad2(m.groupValues[4])}/" +
                    "${m.groupValues[5]}/${m.groupValues[6]}.ini"
                UpstreamIni(EcuFamily.RUSEFI, url, LICENCE_RUSEFI)
            }
            EcuFamily.FOME -> FOME_VERSION.matchEntire(clean)?.let { m ->
                val branch = m.groupValues[1]
                val board = m.groupValues[5]
                UpstreamIni(
                    EcuFamily.FOME,
                    "$FOME_RAW_BASE/$branch/firmware/tunerstudio/generated/fome_$board.ini",
                    LICENCE_FOME,
                )
            }
            EcuFamily.SPEEDUINO -> SPEEDUINO_VERSION.matchEntire(clean)?.let { m ->
                val version = m.groupValues[1]
                val ref = if (version.lowercase().endsWith("-dev")) "master" else version
                UpstreamIni(
                    EcuFamily.SPEEDUINO,
                    "$SPEEDUINO_RAW_BASE/$ref/reference/speeduino.ini",
                    LICENCE_SPEEDUINO,
                )
            }
            else -> null
        }
    }

    /**
     * Looks [signature] up against the stored definitions and the active
     * definition. A stored match that differs from the active definition
     * carries [ConnectedDecision.switchTarget]; an unstored signature carries
     * its acquisition path and [ConnectedDecision.canAdd]. Nothing changes the
     * active definition or installs anything here.
     */
    fun decide(
        signature: String,
        definitions: List<EcuDefinition>,
        activeDefinitionId: String?,
        activeDefinition: EcuDefinition? = definitions.firstOrNull { it.id == activeDefinitionId },
    ): ConnectedDecision {
        val clean = signature.trim()
        val family = DefinitionMatching.detectFamily(clean)
        val active = activeDefinition
            ?: activeDefinitionId?.let { id -> definitions.firstOrNull { it.id == id } }
        val matchesActive = active != null &&
            clean.isNotEmpty() &&
            DefinitionMatching.sameSignature(active.signature, clean)
        val match = DefinitionMatching.match(clean, definitions)
        val stored = (match as? SignatureMatch.Match)?.definition
        val ambiguous = (match as? SignatureMatch.Ambiguous)?.candidates.orEmpty()
        val acquisition: ConnectedAcquisition = when (match) {
            is SignatureMatch.Match -> ConnectedAcquisition.Stored(match)
            is SignatureMatch.Ambiguous -> ConnectedAcquisition.Stored(match)
            SignatureMatch.None -> {
                val upstream = upstreamUrl(clean)
                when {
                    upstream != null -> ConnectedAcquisition.Upstream(upstream)
                    family == EcuFamily.MS2 || family == EcuFamily.MS3 ->
                        ConnectedAcquisition.FirmwarePage(family, MSEXTRA_DOWNLOADS_URL)
                    else -> ConnectedAcquisition.ManualImport(family)
                }
            }
        }
        val hasStored = match !is SignatureMatch.None
        val switchTarget = stored?.takeIf { !matchesActive }
        val canAdd = !hasStored && clean.isNotEmpty()
        return ConnectedDecision(
            signature = clean,
            family = family,
            acquisition = acquisition,
            activeDefinitionId = active?.id,
            activeSignature = active?.signature,
            matchesActive = matchesActive,
            storedDefinition = stored,
            ambiguousCandidates = ambiguous,
            switchTarget = switchTarget,
            canAdd = canAdd,
        )
    }

    private fun pad2(raw: String): String {
        val value = raw.toIntOrNull() ?: return raw
        return value.toString().padStart(2, '0')
    }
}

/** The licence a definition family carries (ADR 0009). */
object DefinitionLicences {
    fun forFamily(family: EcuFamily): String? = when (family) {
        EcuFamily.RUSEFI -> DefinitionAcquisition.LICENCE_RUSEFI
        EcuFamily.FOME -> DefinitionAcquisition.LICENCE_FOME
        EcuFamily.SPEEDUINO -> DefinitionAcquisition.LICENCE_SPEEDUINO
        EcuFamily.MS2, EcuFamily.MS3 -> DefinitionAcquisition.LICENCE_PROPRIETARY
        EcuFamily.DERIVED -> null
    }
}
