package dev.gyattodash.app

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver
import dev.gyattodash.decoder.CatalogueEntry
import dev.gyattodash.decoder.CatalogueEntryKind
import dev.gyattodash.decoder.DefinitionAcquisition
import dev.gyattodash.decoder.DefinitionCatalogue
import dev.gyattodash.decoder.DefinitionMatching
import dev.gyattodash.decoder.DefinitionProvenance
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.EcuDefinitionsStore
import dev.gyattodash.decoder.EcuFamily
import dev.gyattodash.decoder.ImportReviewResult
import dev.gyattodash.decoder.MegaSquirtModel
import dev.gyattodash.decoder.MegaSquirtPackages
import dev.gyattodash.decoder.MegaSquirtRelease
import dev.gyattodash.decoder.PackageIniCandidate
import dev.gyattodash.decoder.PackageSelection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Open families guided in two steps by the definition wizard (issue #111). */
internal val DEFINITION_OPEN_FAMILIES: List<EcuFamily> = listOf(
    EcuFamily.RUSEFI,
    EcuFamily.FOME,
    EcuFamily.SPEEDUINO,
)

internal fun EcuFamily.isOpenFamily(): Boolean =
    this == EcuFamily.RUSEFI || this == EcuFamily.FOME || this == EcuFamily.SPEEDUINO

/** The explicit source choice for Speeduino; there is no default without a connection. */
internal enum class SpeeduinoSource(val label: String) {
    BUNDLED("Bundled"),
    LATEST_UPSTREAM("Latest upstream"),
    ;

    companion object {
        fun fromName(raw: String?): SpeeduinoSource? =
            values().firstOrNull { it.name == raw }
    }
}

/** Where an open-family source descriptor comes from. */
internal enum class WizardSourceKind {
    CONNECTED_UPSTREAM,
    CURATED_DOWNLOAD,
    BUNDLED,
    ;

    companion object {
        fun fromName(raw: String?): WizardSourceKind? =
            values().firstOrNull { it.name == raw }
    }
}

/** The saveable descriptor of the open-family source the wizard will fetch or use. */
internal data class WizardSource(
    val family: EcuFamily,
    val kind: WizardSourceKind,
    val label: String,
    val url: String? = null,
    val licence: String? = null,
    val revision: Int = 1,
    val expectedSignature: String? = null,
    val sha256: String? = null,
) {
    val isBundled: Boolean get() = kind == WizardSourceKind.BUNDLED
    val requiresFetch: Boolean get() = !isBundled && !url.isNullOrBlank()
    val fromConnected: Boolean get() = kind == WizardSourceKind.CONNECTED_UPSTREAM
}

/** Which review surface the wizard is showing: full parity or open-family read-only. */
internal enum class WizardReviewMode {
    FULL,
    OPEN_FAMILY,
    ;

    companion object {
        fun fromName(raw: String?): WizardReviewMode =
            values().firstOrNull { it.name == raw } ?: FULL
    }
}

/** The four full-screen steps of the definition wizard (#110, #111). */
internal enum class DefinitionWizardStep(val title: String) {
    CONTROLLER("Controller & firmware"),
    PACKAGE("Firmware package"),
    DEFINITION("Definition"),
    REVIEW("Review & finish"),
    ;

    companion object {
        fun fromName(raw: String?): DefinitionWizardStep =
            values().firstOrNull { it.name == raw } ?: CONTROLLER
    }
}

/** What the user picked from device storage. */
internal enum class WizardPickKind {
    INI,
    ZIP,
    ;

    companion object {
        fun fromName(raw: String?): WizardPickKind? =
            values().firstOrNull { it.name == raw }
    }
}

/**
 * Saveable progress for the definition wizard (#110, #111). Heavy `.ini` text,
 * fetched bytes and review parse results stay out of saved state: only pick
 * metadata, the open-family source descriptor and the candidate list (path,
 * name, declared signature/family/error) cross rotation or process recreation.
 * A restored open-family Review re-fetches from its saved source descriptor, or
 * re-resolves Speeduino's bundled definition from the store.
 */
internal data class DefinitionWizardState(
    val step: DefinitionWizardStep = DefinitionWizardStep.CONTROLLER,
    val model: MegaSquirtModel? = null,
    val releaseKey: String? = null,
    val connectedSignature: String? = null,
    val candidates: List<PackageIniCandidate> = emptyList(),
    val selectedEntryPath: String? = null,
    val pickedKind: WizardPickKind? = null,
    val pickedFileName: String? = null,
    val pickedUri: String? = null,
    val storageShortcut: Boolean = false,
    val familyOverride: EcuFamily? = null,
    val mismatchConfirmed: Boolean = false,
    val openFamily: EcuFamily? = null,
    val speeduinoSource: SpeeduinoSource? = null,
    val source: WizardSource? = null,
    val reviewMode: WizardReviewMode = WizardReviewMode.FULL,
) {
    fun saved(): Map<String, Any?> = mapOf(
        KEY_STEP to step.name,
        KEY_MODEL to model?.id,
        KEY_RELEASE to releaseKey,
        KEY_CONNECTED to connectedSignature,
        KEY_CANDIDATES to encodeCandidates(candidates),
        KEY_SELECTED to selectedEntryPath,
        KEY_PICK_KIND to pickedKind?.name,
        KEY_PICK_FILE to pickedFileName,
        KEY_PICK_URI to pickedUri,
        KEY_SHORTCUT to storageShortcut,
        KEY_FAMILY to familyOverride?.name,
        KEY_MISMATCH_CONFIRMED to mismatchConfirmed,
        KEY_OPEN_FAMILY to openFamily?.name,
        KEY_SPEEDUINO_SOURCE to speeduinoSource?.name,
        KEY_REVIEW_MODE to reviewMode.name,
        KEY_SOURCE_FAMILY to source?.family?.name,
        KEY_SOURCE_KIND to source?.kind?.name,
        KEY_SOURCE_LABEL to source?.label,
        KEY_SOURCE_URL to source?.url,
        KEY_SOURCE_LICENCE to source?.licence,
        KEY_SOURCE_REVISION to source?.revision,
        KEY_SOURCE_EXPECTED to source?.expectedSignature,
        KEY_SOURCE_SHA to source?.sha256,
    )

    companion object {
        val EMPTY = DefinitionWizardState()

        private const val KEY_STEP = "step"
        private const val KEY_MODEL = "model"
        private const val KEY_RELEASE = "releaseKey"
        private const val KEY_CONNECTED = "connectedSignature"
        private const val KEY_CANDIDATES = "candidates"
        private const val KEY_SELECTED = "selectedEntryPath"
        private const val KEY_PICK_KIND = "pickedKind"
        private const val KEY_PICK_FILE = "pickedFileName"
        private const val KEY_PICK_URI = "pickedUri"
        private const val KEY_SHORTCUT = "storageShortcut"
        private const val KEY_FAMILY = "familyOverride"
        private const val KEY_MISMATCH_CONFIRMED = "mismatchConfirmed"
        private const val KEY_OPEN_FAMILY = "openFamily"
        private const val KEY_SPEEDUINO_SOURCE = "speeduinoSource"
        private const val KEY_REVIEW_MODE = "reviewMode"
        private const val KEY_SOURCE_FAMILY = "sourceFamily"
        private const val KEY_SOURCE_KIND = "sourceKind"
        private const val KEY_SOURCE_LABEL = "sourceLabel"
        private const val KEY_SOURCE_URL = "sourceUrl"
        private const val KEY_SOURCE_LICENCE = "sourceLicence"
        private const val KEY_SOURCE_REVISION = "sourceRevision"
        private const val KEY_SOURCE_EXPECTED = "sourceExpectedSignature"
        private const val KEY_SOURCE_SHA = "sourceSha256"

        /** Tolerant restore: missing or malformed values fall back to safe defaults. */
        fun fromSaved(saved: Map<String, Any?>): DefinitionWizardState {
            val candidates = decodeCandidates(saved[KEY_CANDIDATES] as? String)
            val rawSelected = saved[KEY_SELECTED] as? String
            val selected = rawSelected?.takeIf { path ->
                candidates.any { it.entryPath == path }
            }
            val openFamily = (saved[KEY_OPEN_FAMILY] as? String)
                ?.let(::familyFromName)
                ?.takeIf { it.isOpenFamily() }
            val rawStep = DefinitionWizardStep.fromName(saved[KEY_STEP] as? String)
            val step = if (openFamily != null &&
                rawStep != DefinitionWizardStep.CONTROLLER &&
                rawStep != DefinitionWizardStep.REVIEW
            ) {
                DefinitionWizardStep.CONTROLLER
            } else {
                rawStep
            }
            val speeduinoSource = if (openFamily == EcuFamily.SPEEDUINO) {
                SpeeduinoSource.fromName(saved[KEY_SPEEDUINO_SOURCE] as? String)
            } else {
                null
            }
            val decodedMode = WizardReviewMode.fromName(saved[KEY_REVIEW_MODE] as? String)
            val reviewMode = if (openFamily != null && step == DefinitionWizardStep.REVIEW) {
                decodedMode
            } else {
                WizardReviewMode.FULL
            }
            return DefinitionWizardState(
                step = step,
                model = MegaSquirtModel.fromId(saved[KEY_MODEL] as? String),
                releaseKey = (saved[KEY_RELEASE] as? String)?.takeIf { it.isNotBlank() },
                connectedSignature = (saved[KEY_CONNECTED] as? String)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() },
                candidates = candidates,
                selectedEntryPath = selected,
                pickedKind = WizardPickKind.fromName(saved[KEY_PICK_KIND] as? String),
                pickedFileName = (saved[KEY_PICK_FILE] as? String)?.takeIf { it.isNotBlank() },
                pickedUri = (saved[KEY_PICK_URI] as? String)?.takeIf { it.isNotBlank() },
                storageShortcut = saved[KEY_SHORTCUT] as? Boolean ?: false,
                familyOverride = (saved[KEY_FAMILY] as? String)?.let(::familyFromName),
                mismatchConfirmed = saved[KEY_MISMATCH_CONFIRMED] as? Boolean ?: false,
                openFamily = openFamily,
                speeduinoSource = speeduinoSource,
                source = decodeSource(saved, openFamily),
                reviewMode = reviewMode,
            )
        }

        val Saver: Saver<DefinitionWizardState, Any> = mapSaver(
            save = { it.saved() },
            restore = { fromSaved(it) },
        )
    }
}

private fun familyFromName(raw: String): EcuFamily? =
    EcuFamily.values().firstOrNull { it.name == raw || it.label.equals(raw, ignoreCase = true) }

private fun decodeSource(
    saved: Map<String, Any?>,
    openFamily: EcuFamily?,
): WizardSource? {
    if (openFamily == null) return null
    val family = (saved["sourceFamily"] as? String)
        ?.let(::familyFromName)
        ?.takeIf { it.isOpenFamily() }
        ?: return null
    if (family != openFamily) return null
    val kind = WizardSourceKind.fromName(saved["sourceKind"] as? String) ?: return null
    val label = (saved["sourceLabel"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val url = (saved["sourceUrl"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
    val licence = (saved["sourceLicence"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
    val revision = (saved["sourceRevision"] as? Int)?.takeIf { it > 0 } ?: 1
    val expected = (saved["sourceExpectedSignature"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
    val sha = (saved["sourceSha256"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
    return WizardSource(
        family = family,
        kind = kind,
        label = label,
        url = url,
        licence = licence,
        revision = revision,
        expectedSignature = expected,
        sha256 = sha,
    )
}

private fun encodeCandidates(candidates: List<PackageIniCandidate>): String = buildJsonArray {
    for (candidate in candidates) {
        add(
            buildJsonObject {
                put("entryPath", candidate.entryPath)
                put("fileName", candidate.fileName)
                candidate.signature?.let { put("signature", it) }
                candidate.family?.let { put("family", it.name) }
                candidate.error?.let { put("error", it) }
            },
        )
    }
}.toString()

private fun decodeCandidates(text: String?): List<PackageIniCandidate> {
    if (text.isNullOrEmpty()) return emptyList()
    val array = runCatching { Json.parseToJsonElement(text) as? JsonArray }.getOrNull()
        ?: return emptyList()
    val out = ArrayList<PackageIniCandidate>()
    for (element in array) {
        val obj = element as? JsonObject ?: continue
        val entryPath = (obj["entryPath"] as? JsonPrimitive)?.content ?: continue
        val fileName = (obj["fileName"] as? JsonPrimitive)?.content ?: continue
        if (entryPath.isBlank() || fileName.isBlank()) continue
        out += PackageIniCandidate(
            entryPath = entryPath,
            fileName = fileName,
            signature = (obj["signature"] as? JsonPrimitive)?.content,
            family = (obj["family"] as? JsonPrimitive)?.content?.let(::familyFromName),
            error = (obj["error"] as? JsonPrimitive)?.content,
        )
    }
    return out
}

/** What system Back did inside the definition wizard. */
internal sealed interface DefinitionWizardBack {
    data class Moved(val state: DefinitionWizardState) : DefinitionWizardBack
    data object Exit : DefinitionWizardBack
}

/** What the review step's primary action may do. */
internal sealed interface DefinitionWizardFinish {
    data object Blocked : DefinitionWizardFinish
    data object ConfirmMismatch : DefinitionWizardFinish
    data class Import(val family: EcuFamily, val allowMismatch: Boolean) : DefinitionWizardFinish

    /** Finish a new fetched open-family definition with DOWNLOADED provenance. */
    data class ImportDownloaded(
        val family: EcuFamily,
        val source: WizardSource,
        val signature: String,
        val revision: Int,
        val sourceUrl: String,
        val allowMismatch: Boolean,
    ) : DefinitionWizardFinish

    /** Finish an already-stored (or bundled) open-family definition without writing a duplicate. */
    data class ActivateExisting(
        val definitionId: String,
        val signature: String,
        val revision: Int,
        val bundled: Boolean,
        val source: WizardSource,
        val unhide: Boolean,
        val allowMismatch: Boolean,
    ) : DefinitionWizardFinish
}

/** The review status of an open-family fetched/bundled definition. */
internal enum class OpenReviewStatus {
    NEW,
    ALREADY_INSTALLED,
    BUNDLED,
}

/** Facts shown on the read-only open-family Review step. */
internal data class OpenDefinitionReview(
    val signature: String,
    val channelCount: Int,
    val blockSize: Int,
    val family: EcuFamily,
    val source: WizardSource,
    val bundled: Boolean,
    val existing: EcuDefinition? = null,
    val finalSourceUrl: String? = source.url,
) {
    val status: OpenReviewStatus
        get() = when {
            bundled -> OpenReviewStatus.BUNDLED
            existing != null -> OpenReviewStatus.ALREADY_INSTALLED
            else -> OpenReviewStatus.NEW
        }
}

/** What applying a finish decision did to the store. */
internal sealed interface DefinitionWizardFinishOutcome {
    data class Imported(val definition: EcuDefinition) : DefinitionWizardFinishOutcome
    data class Activated(val definition: EcuDefinition) : DefinitionWizardFinishOutcome
    data class Failed(val message: String) : DefinitionWizardFinishOutcome
}

/**
 * Pure definition wizard transitions (#110, #111): MegaSquirt model/release
 * compatibility, open-family selection/source resolution, connected-signature
 * prefill across all families, adaptive navigation/progress, package/storage
 * shortcut navigation, override resets, review fact builders and the
 * mismatch-gated finish decisions plus their store write/activation.
 */
internal object DefinitionWizardLogic {

    /** The curated expected `.ini` names for the current guided context. */
    fun expectedIniNames(state: DefinitionWizardState): List<String> =
        if (state.storageShortcut) emptyList()
        else MegaSquirtPackages.expectedIniNames(state.releaseKey, state.model)

    /** Suggested package line: the curated filename, or the release label when unknown. */
    fun packageHint(release: MegaSquirtRelease?): String = when {
        release == null -> ""
        release.packageName != null -> "Look for ${release.packageName} in Downloads."
        else -> release.label
    }

    /** The non-derived family a signature names, or null when unknown. */
    fun knownFamily(signature: String?): EcuFamily? {
        val clean = signature?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return DefinitionMatching.detectFamily(clean)
    }

    fun initialFor(connectedSignature: String?): DefinitionWizardState {
        val clean = connectedSignature?.trim()?.takeIf { it.isNotEmpty() } ?: return DefinitionWizardState.EMPTY
        return applyConnectedSignature(DefinitionWizardState.EMPTY, clean)
    }

    /** Whether the 2-step open-family guided flow owns this state. */
    fun isOpenFamilyFlow(state: DefinitionWizardState): Boolean =
        state.openFamily != null && !state.storageShortcut

    fun isOpenReviewMode(state: DefinitionWizardState): Boolean =
        state.reviewMode == WizardReviewMode.OPEN_FAMILY &&
            state.openFamily != null &&
            !state.storageShortcut

    fun totalSteps(state: DefinitionWizardState): Int =
        if (isOpenFamilyFlow(state)) 2 else 4

    fun stepNumber(state: DefinitionWizardState): Int =
        if (isOpenFamilyFlow(state)) {
            when (state.step) {
                DefinitionWizardStep.CONTROLLER -> 1
                DefinitionWizardStep.REVIEW -> 2
                else -> state.step.ordinal + 1
            }
        } else {
            state.step.ordinal + 1
        }

    fun progressLabel(state: DefinitionWizardState): String =
        "Step ${stepNumber(state)} of ${totalSteps(state)}"

    fun progressFraction(state: DefinitionWizardState): Float =
        stepNumber(state).toFloat() / totalSteps(state).toFloat()

    fun stepTitle(state: DefinitionWizardState): String =
        if (isOpenFamilyFlow(state)) {
            when (state.step) {
                DefinitionWizardStep.CONTROLLER -> "ECU & source"
                DefinitionWizardStep.REVIEW -> "Review & activate"
                else -> state.step.title
            }
        } else {
            state.step.title
        }

    /** True when an open-family Review was restored without fetched bytes and must re-fetch. */
    fun restoreNeedsRefetch(state: DefinitionWizardState): Boolean =
        state.step == DefinitionWizardStep.REVIEW &&
            state.reviewMode == WizardReviewMode.OPEN_FAMILY &&
            !state.storageShortcut &&
            state.openFamily != null &&
            state.source != null &&
            state.source.kind != WizardSourceKind.BUNDLED &&
            !state.source.url.isNullOrBlank()

    private fun resetPackage(state: DefinitionWizardState): DefinitionWizardState = state.copy(
        candidates = emptyList(),
        selectedEntryPath = null,
        pickedKind = null,
        pickedFileName = null,
        pickedUri = null,
        storageShortcut = false,
        familyOverride = null,
        mismatchConfirmed = false,
        reviewMode = WizardReviewMode.FULL,
    )

    fun selectModel(state: DefinitionWizardState, model: MegaSquirtModel): DefinitionWizardState {
        val clearingOpen = state.openFamily != null || state.speeduinoSource != null || state.source != null
        if (!clearingOpen && state.model == model) return state
        val releaseStillFits = !clearingOpen && state.releaseKey?.let { key ->
            MegaSquirtPackages.release(key)?.supports(model) == true
        } == true
        val next = state.copy(
            model = model,
            releaseKey = if (releaseStillFits) state.releaseKey else null,
            openFamily = null,
            speeduinoSource = null,
            source = null,
        )
        return resetPackage(next)
    }

    fun selectRelease(state: DefinitionWizardState, releaseKey: String): DefinitionWizardState {
        if (state.openFamily != null) return state
        val release = MegaSquirtPackages.release(releaseKey) ?: return state
        val model = state.model ?: return state
        if (!release.supports(model)) return state
        if (state.releaseKey == releaseKey) return state
        return resetPackage(state).copy(releaseKey = releaseKey)
    }

    /**
     * Selects an open family (rusEFI, FOME or Speeduino) and clears MegaSquirt
     * selection, package/review context and mismatch confirmation. rusEFI/FOME
     * resolve their source immediately (connected-derived or curated); Speeduino
     * leaves the source unselected until the user chooses Bundled or Latest
     * upstream.
     */
    fun selectOpenFamily(state: DefinitionWizardState, family: EcuFamily): DefinitionWizardState {
        if (!family.isOpenFamily()) return state
        if (state.openFamily == family && !state.storageShortcut && state.pickedKind == null) {
            if (family == EcuFamily.SPEEDUINO) return state
            val resolved = resolveOpenSource(state)
            if (resolved == state.source) return state
            return state.copy(
                source = resolved,
                step = DefinitionWizardStep.CONTROLLER,
                reviewMode = WizardReviewMode.FULL,
            )
        }
        val fresh = state.copy(
            step = DefinitionWizardStep.CONTROLLER,
            model = null,
            releaseKey = null,
            openFamily = family,
            speeduinoSource = null,
            source = null,
            candidates = emptyList(),
            selectedEntryPath = null,
            pickedKind = null,
            pickedFileName = null,
            pickedUri = null,
            storageShortcut = false,
            familyOverride = null,
            mismatchConfirmed = false,
            reviewMode = WizardReviewMode.FULL,
        )
        return fresh.copy(source = resolveOpenSource(fresh))
    }

    /** Explicit Speeduino choice: Bundled or Latest upstream. */
    fun selectSpeeduinoSource(
        state: DefinitionWizardState,
        speeduinoSource: SpeeduinoSource,
    ): DefinitionWizardState {
        if (state.openFamily != EcuFamily.SPEEDUINO) return state
        if (state.speeduinoSource == speeduinoSource) {
            val resolved = resolveOpenSource(state)
            if (resolved == state.source) return state
            return state.copy(
                source = resolved,
                step = DefinitionWizardStep.CONTROLLER,
                reviewMode = WizardReviewMode.FULL,
            )
        }
        val fresh = state.copy(
            step = DefinitionWizardStep.CONTROLLER,
            speeduinoSource = speeduinoSource,
            source = null,
            candidates = emptyList(),
            selectedEntryPath = null,
            pickedKind = null,
            pickedFileName = null,
            pickedUri = null,
            storageShortcut = false,
            familyOverride = null,
            mismatchConfirmed = false,
            reviewMode = WizardReviewMode.FULL,
        )
        return fresh.copy(source = resolveOpenSource(fresh))
    }

    /**
     * Resolves the open-family source descriptor from the chosen family, the
     * explicit Speeduino choice and the connected signature. Connected-derived
     * URLs win only when they belong to the chosen family; otherwise curated
     * catalogue entries are used.
     */
    fun resolveOpenSource(state: DefinitionWizardState): WizardSource? {
        val family = state.openFamily?.takeIf { it.isOpenFamily() } ?: return null
        if (family == EcuFamily.SPEEDUINO) {
            if (state.speeduinoSource == null) return null
            if (state.speeduinoSource == SpeeduinoSource.BUNDLED) {
                val licence = DefinitionCatalogue.entry(CATALOGUE_KEY_SPEEDUINO)?.licence
                    ?: DefinitionAcquisition.LICENCE_SPEEDUINO
                return WizardSource(
                    family = EcuFamily.SPEEDUINO,
                    kind = WizardSourceKind.BUNDLED,
                    label = "Bundled with the app",
                    url = null,
                    licence = licence,
                    revision = 1,
                )
            }
        }
        val connected = state.connectedSignature?.trim()?.takeIf { it.isNotEmpty() }
        val derived = connected?.let(DefinitionAcquisition::upstreamUrl)
        if (connected != null && derived != null && derived.family == family) {
            return WizardSource(
                family = family,
                kind = WizardSourceKind.CONNECTED_UPSTREAM,
                label = "From connected ECU",
                url = derived.url,
                licence = derived.licence,
                revision = 1,
                expectedSignature = connected,
                sha256 = null,
            )
        }
        val entry = DefinitionCatalogue.entry(catalogueKey(family) ?: return null) ?: return null
        val download = entry.kind as? CatalogueEntryKind.Download ?: return null
        return WizardSource(
            family = family,
            kind = WizardSourceKind.CURATED_DOWNLOAD,
            label = curatedSourceLabel(entry),
            url = download.url,
            licence = entry.licence,
            revision = download.revision,
            expectedSignature = download.expectedSignature,
            sha256 = download.sha256,
        )
    }

    private const val CATALOGUE_KEY_RUSEFI = "rusefi"
    private const val CATALOGUE_KEY_FOME = "fome"
    private const val CATALOGUE_KEY_SPEEDUINO = "speeduino"

    private fun catalogueKey(family: EcuFamily): String? = when (family) {
        EcuFamily.RUSEFI -> CATALOGUE_KEY_RUSEFI
        EcuFamily.FOME -> CATALOGUE_KEY_FOME
        EcuFamily.SPEEDUINO -> CATALOGUE_KEY_SPEEDUINO
        else -> null
    }

    private fun curatedSourceLabel(entry: CatalogueEntry): String = when (entry.key) {
        CATALOGUE_KEY_RUSEFI -> "Curated · rusEFI proteus_f4"
        CATALOGUE_KEY_FOME -> "Curated · FOME upstream"
        CATALOGUE_KEY_SPEEDUINO -> "Curated · Speeduino upstream"
        else -> "Curated · ${entry.title}"
    }

    /**
     * Applies a connected ECU signature across every family. A recognized
     * open-family signature selects the family and its connected-derived source
     * (Speeduino selects Latest upstream when the signature derives a URL);
     * rusEFI/FOME fall back to the curated source when the signature cannot be
     * addressed upstream while recording the signature for the mismatch warning.
     * MegaSquirt prefills the curated release as before; unknown/unaddressable
     * signatures keep the user's manual choices.
     */
    fun applyConnectedSignature(
        state: DefinitionWizardState,
        signature: String,
    ): DefinitionWizardState {
        val clean = signature.trim()
        if (clean.isEmpty()) return state
        val sameSignature = state.connectedSignature?.let {
            DefinitionMatching.sameSignature(it, clean)
        } == true
        val prefill = MegaSquirtPackages.prefillForConnectedSignature(clean)
        if (prefill != null) {
            val release = prefill.release
            val model = prefill.model ?: state.model?.takeIf { release.supports(it) }
            val openContext = state.openFamily != null ||
                state.speeduinoSource != null ||
                state.source != null
            val contextChanged = openContext || model != state.model || state.releaseKey != release.key
            val cleared = if (contextChanged) resetPackage(state) else state
            return cleared.copy(
                step = if (contextChanged && !state.storageShortcut) {
                    DefinitionWizardStep.CONTROLLER
                } else {
                    cleared.step
                },
                connectedSignature = clean,
                openFamily = null,
                speeduinoSource = null,
                source = null,
                model = model,
                releaseKey = release.key,
                reviewMode = if (contextChanged && !state.storageShortcut) {
                    WizardReviewMode.FULL
                } else {
                    cleared.reviewMode
                },
                mismatchConfirmed = if (sameSignature && !contextChanged) {
                    state.mismatchConfirmed
                } else {
                    false
                },
            )
        }
        val base = state.copy(
            connectedSignature = clean,
            mismatchConfirmed = if (sameSignature) state.mismatchConfirmed else false,
        )
        return when (DefinitionMatching.detectFamily(clean)) {
            EcuFamily.RUSEFI, EcuFamily.FOME -> {
                val family = DefinitionMatching.detectFamily(clean)!!
                selectOpenFamily(base, family)
            }
            EcuFamily.SPEEDUINO -> {
                val derived = DefinitionAcquisition.upstreamUrl(clean)
                if (derived?.family == EcuFamily.SPEEDUINO) {
                    val opened = selectOpenFamily(base, EcuFamily.SPEEDUINO)
                    selectSpeeduinoSource(opened, SpeeduinoSource.LATEST_UPSTREAM)
                } else {
                    base
                }
            }
            else -> base
        }
    }

    /** A concise status line for the connected-ECU card, or null without a signature. */
    fun connectedStatus(state: DefinitionWizardState): String? {
        val signature = state.connectedSignature ?: return null
        val openFamily = state.openFamily
        if (openFamily == null) {
            val prefill = MegaSquirtPackages.prefillForConnectedSignature(signature)
            if (prefill != null) {
                return "Recognized: ${prefill.family.label} · ${prefill.release.label}"
            }
            return when (DefinitionMatching.detectFamily(signature)) {
                EcuFamily.MS2, EcuFamily.MS3 ->
                    "Detected ${DefinitionMatching.detectFamily(signature)?.label}; " +
                        "signature is not in the curated release table."
                null -> "Signature is not recognized. Choose options manually."
                else ->
                    "Detected ${DefinitionMatching.detectFamily(signature)?.label}; " +
                        "choose the definition source manually."
            }
        }
        val source = state.source
        return when {
            source?.kind == WizardSourceKind.CONNECTED_UPSTREAM ->
                "Recognized: ${openFamily.label} · ${source.label}"
            source != null && openFamily == EcuFamily.SPEEDUINO ->
                "Using curated Speeduino upstream. Choose Bundled or read the ECU again."
            source != null ->
                "Detected ${openFamily.label}; no upstream file for this signature, " +
                    "using the curated source."
            openFamily == EcuFamily.SPEEDUINO ->
                "Detected Speeduino; choose Bundled or Latest upstream."
            else -> "Signature is not recognized. Choose options manually."
        }
    }

    /**
     * Applies a picked `.zip`: guided flow auto-selects using the curated
     * expected filenames; storage shortcut uses only a unique connected
     * signature match.
     */
    fun applyPickedZip(
        state: DefinitionWizardState,
        fileName: String,
        uri: String,
        candidates: List<PackageIniCandidate>,
        storageShortcut: Boolean = false,
    ): DefinitionWizardState {
        val expected = if (storageShortcut) {
            emptyList()
        } else {
            MegaSquirtPackages.expectedIniNames(state.releaseKey, state.model)
        }
        val selected = PackageSelection.autoSelect(candidates, expected, state.connectedSignature)
        return state.copy(
            step = DefinitionWizardStep.DEFINITION,
            candidates = candidates,
            selectedEntryPath = selected,
            pickedKind = WizardPickKind.ZIP,
            pickedFileName = fileName,
            pickedUri = uri,
            storageShortcut = storageShortcut,
            familyOverride = null,
            mismatchConfirmed = false,
            openFamily = null,
            speeduinoSource = null,
            source = null,
            reviewMode = WizardReviewMode.FULL,
        )
    }

    /** A single `.ini` picked from storage goes straight to Review and backs to Controller. */
    fun applySingleIni(
        state: DefinitionWizardState,
        fileName: String,
        uri: String,
    ): DefinitionWizardState = state.copy(
        step = DefinitionWizardStep.REVIEW,
        candidates = emptyList(),
        selectedEntryPath = null,
        pickedKind = WizardPickKind.INI,
        pickedFileName = fileName,
        pickedUri = uri,
        storageShortcut = true,
        familyOverride = null,
        mismatchConfirmed = false,
        openFamily = null,
        speeduinoSource = null,
        source = null,
        reviewMode = WizardReviewMode.FULL,
    )

    fun selectedCandidate(state: DefinitionWizardState): PackageIniCandidate? =
        state.selectedEntryPath?.let { path ->
            state.candidates.firstOrNull { it.entryPath == path }
        }

    fun hasSelection(state: DefinitionWizardState): Boolean =
        state.pickedKind == WizardPickKind.INI || selectedCandidate(state) != null

    fun selectCandidate(
        state: DefinitionWizardState,
        entryPath: String,
    ): DefinitionWizardState {
        if (state.candidates.none { it.entryPath == entryPath }) return state
        if (state.selectedEntryPath == entryPath) return state
        return state.copy(
            selectedEntryPath = entryPath,
            familyOverride = null,
            mismatchConfirmed = false,
        )
    }

    fun selectFamily(state: DefinitionWizardState, family: EcuFamily): DefinitionWizardState {
        if (state.familyOverride == family) return state
        return state.copy(familyOverride = family, mismatchConfirmed = false)
    }

    fun canGoNext(state: DefinitionWizardState): Boolean = when (state.step) {
        DefinitionWizardStep.CONTROLLER -> when (state.openFamily) {
            null -> {
                val model = state.model
                val release = state.releaseKey?.let(MegaSquirtPackages::release)
                model != null && release != null && release.supports(model)
            }
            EcuFamily.SPEEDUINO -> state.speeduinoSource != null && state.source != null
            else -> state.source != null
        }
        DefinitionWizardStep.DEFINITION -> hasSelection(state)
        DefinitionWizardStep.PACKAGE, DefinitionWizardStep.REVIEW -> false
    }

    fun next(state: DefinitionWizardState): DefinitionWizardState = when (state.step) {
        DefinitionWizardStep.CONTROLLER -> if (!canGoNext(state)) {
            state
        } else if (state.openFamily != null) {
            // Open-family Next fetches/resolves in the host; openFetchSucceeded advances.
            state
        } else {
            resetPackage(state.copy(step = DefinitionWizardStep.PACKAGE))
        }
        DefinitionWizardStep.DEFINITION -> if (canGoNext(state)) {
            state.copy(step = DefinitionWizardStep.REVIEW)
        } else {
            state
        }
        DefinitionWizardStep.PACKAGE, DefinitionWizardStep.REVIEW -> state
    }

    /** Advances an open-family controller step to Review after fetch/verify or bundle resolution. */
    fun openFetchSucceeded(state: DefinitionWizardState): DefinitionWizardState {
        if (!isOpenFamilyFlow(state) || state.step != DefinitionWizardStep.CONTROLLER) return state
        if (!canGoNext(state) || state.source == null) return state
        return state.copy(
            step = DefinitionWizardStep.REVIEW,
            reviewMode = WizardReviewMode.OPEN_FAMILY,
            familyOverride = null,
        )
    }

    /** A failed or cancelled open-family fetch stays on Step 1 with full-review mode cleared. */
    fun openFetchFailed(state: DefinitionWizardState): DefinitionWizardState =
        if (!isOpenFamilyFlow(state)) state
        else state.copy(step = DefinitionWizardStep.CONTROLLER, reviewMode = WizardReviewMode.FULL)

    fun back(state: DefinitionWizardState): DefinitionWizardBack = when {
        state.step == DefinitionWizardStep.CONTROLLER -> DefinitionWizardBack.Exit
        state.storageShortcut -> DefinitionWizardBack.Moved(
            state.copy(step = DefinitionWizardStep.CONTROLLER),
        )
        isOpenFamilyFlow(state) -> DefinitionWizardBack.Moved(
            state.copy(step = DefinitionWizardStep.CONTROLLER, reviewMode = WizardReviewMode.FULL),
        )
        else -> DefinitionWizardBack.Moved(
            state.copy(
                step = when (state.step) {
                    DefinitionWizardStep.REVIEW -> DefinitionWizardStep.DEFINITION
                    DefinitionWizardStep.DEFINITION -> DefinitionWizardStep.PACKAGE
                    DefinitionWizardStep.PACKAGE -> DefinitionWizardStep.CONTROLLER
                    DefinitionWizardStep.CONTROLLER -> DefinitionWizardStep.CONTROLLER
                },
            ),
        )
    }

    /** The newest stored definition with the same signature (including hidden), or null. */
    fun newestSameSignature(definitions: List<EcuDefinition>, signature: String): EcuDefinition? =
        definitions
            .filter { DefinitionMatching.sameSignature(it.signature, signature) }
            .maxWithOrNull(compareBy<EcuDefinition> { it.revision }.thenBy { it.id })

    private fun findBundledSpeeduino(definitions: List<EcuDefinition>): EcuDefinition? =
        definitions
            .filter { it.family == EcuFamily.SPEEDUINO && it.provenance == DefinitionProvenance.BUNDLED }
            .sortedWith(
                compareBy<EcuDefinition> { it.id != "bundled-speeduino" }
                    .thenByDescending { it.revision }
                    .thenBy { it.id },
            )
            .firstOrNull()

    /** Builds read-only Review facts for a fetched open-family definition. */
    fun buildOpenFetchedReview(
        state: DefinitionWizardState,
        signature: String,
        channelCount: Int,
        blockSize: Int,
        definitions: List<EcuDefinition>,
        finalSourceUrl: String? = null,
    ): OpenDefinitionReview? {
        val source = state.source?.takeIf { !it.isBundled } ?: return null
        val existing = newestSameSignature(definitions, signature)
        return OpenDefinitionReview(
            signature = signature,
            channelCount = channelCount,
            blockSize = blockSize,
            family = source.family,
            source = source,
            bundled = false,
            existing = existing,
            finalSourceUrl = finalSourceUrl?.trim()?.takeIf { it.isNotEmpty() } ?: source.url,
        )
    }

    /** Builds read-only Review facts for Speeduino's stored bundled definition, or null if missing. */
    fun buildOpenBundledReview(
        state: DefinitionWizardState,
        definitions: List<EcuDefinition>,
    ): OpenDefinitionReview? {
        val source = state.source?.takeIf { it.kind == WizardSourceKind.BUNDLED } ?: return null
        val bundled = findBundledSpeeduino(definitions) ?: return null
        return OpenDefinitionReview(
            signature = bundled.signature,
            channelCount = bundled.channelCount,
            blockSize = bundled.channels.blockSize,
            family = bundled.family,
            source = source,
            bundled = true,
            existing = bundled,
            finalSourceUrl = null,
        )
    }

    fun openReviewStatusLabel(review: OpenDefinitionReview): String = when (review.status) {
        OpenReviewStatus.NEW -> "New definition"
        OpenReviewStatus.ALREADY_INSTALLED ->
            "Already installed at revision ${review.existing?.revision ?: 1}"
        OpenReviewStatus.BUNDLED -> "Bundled with the app"
    }

    fun openReviewStatusDetail(review: OpenDefinitionReview): String = when (review.status) {
        OpenReviewStatus.NEW -> "Will be imported at revision ${review.source.revision}."
        OpenReviewStatus.ALREADY_INSTALLED ->
            "Finish activates the existing definition; no duplicate is added."
        OpenReviewStatus.BUNDLED ->
            "Finish activates the bundled definition; no duplicate is added."
    }

    fun openPrimaryLabel(review: OpenDefinitionReview?): String =
        if (review?.status == OpenReviewStatus.NEW) "Import & activate" else "Activate"

    fun isSignatureMismatch(state: DefinitionWizardState, signature: String): Boolean {
        val connected = state.connectedSignature?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return !DefinitionMatching.sameSignature(signature, connected)
    }

    fun confirmMismatch(state: DefinitionWizardState): DefinitionWizardState =
        state.copy(mismatchConfirmed = true)

    /** Finish decision for a storage-picked `.ini` or MegaSquirt package candidate. */
    fun finishDecision(
        state: DefinitionWizardState,
        result: ImportReviewResult?,
    ): DefinitionWizardFinish {
        val review = (result as? ImportReviewResult.Ok)?.review
            ?: return DefinitionWizardFinish.Blocked
        val family = state.familyOverride ?: review.detectedFamily
            ?: return DefinitionWizardFinish.Blocked
        if (!isSignatureMismatch(state, review.signature)) {
            return DefinitionWizardFinish.Import(family, allowMismatch = false)
        }
        return if (state.mismatchConfirmed) {
            DefinitionWizardFinish.Import(family, allowMismatch = true)
        } else {
            DefinitionWizardFinish.ConfirmMismatch
        }
    }

    /**
     * Finish decision for the open-family read-only Review: imports a new
     * fetched definition, activates an existing/bundled definition without
     * writing a duplicate, and gates a connected-signature mismatch on the
     * explicit confirmation dialog.
     */
    fun openFinishDecision(
        state: DefinitionWizardState,
        review: OpenDefinitionReview?,
    ): DefinitionWizardFinish {
        if (review == null) return DefinitionWizardFinish.Blocked
        if (state.step != DefinitionWizardStep.REVIEW || !isOpenReviewMode(state)) {
            return DefinitionWizardFinish.Blocked
        }
        if (state.source == null || state.source != review.source) return DefinitionWizardFinish.Blocked
        if (review.source.family != review.family) return DefinitionWizardFinish.Blocked
        val mismatch = isSignatureMismatch(state, review.signature)
        if (mismatch && !state.mismatchConfirmed) return DefinitionWizardFinish.ConfirmMismatch
        val allowMismatch = mismatch
        if (review.bundled) {
            val existing = review.existing ?: return DefinitionWizardFinish.Blocked
            return DefinitionWizardFinish.ActivateExisting(
                definitionId = existing.id,
                signature = existing.signature,
                revision = existing.revision,
                bundled = true,
                source = review.source,
                unhide = existing.hidden,
                allowMismatch = allowMismatch,
            )
        }
        val existing = review.existing
        if (existing != null) {
            return DefinitionWizardFinish.ActivateExisting(
                definitionId = existing.id,
                signature = existing.signature,
                revision = existing.revision,
                bundled = existing.provenance == DefinitionProvenance.BUNDLED,
                source = review.source,
                unhide = existing.hidden,
                allowMismatch = allowMismatch,
            )
        }
        if (!review.source.requiresFetch) return DefinitionWizardFinish.Blocked
        val url = (review.finalSourceUrl ?: review.source.url)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return DefinitionWizardFinish.Blocked
        if (review.source.revision <= 0) return DefinitionWizardFinish.Blocked
        return DefinitionWizardFinish.ImportDownloaded(
            family = review.family,
            source = review.source,
            signature = review.signature,
            revision = review.source.revision,
            sourceUrl = url,
            allowMismatch = allowMismatch,
        )
    }

    /** Applies an open-family finish decision to [store]; never called before Finish. */
    fun applyOpenFinish(
        decision: DefinitionWizardFinish,
        bytes: ByteArray?,
        store: EcuDefinitionsStore,
    ): DefinitionWizardFinishOutcome {
        return when (decision) {
        is DefinitionWizardFinish.ImportDownloaded -> {
            val url = decision.sourceUrl.trim().takeIf { it.isNotEmpty() }
                ?: decision.source.url?.trim()?.takeIf { it.isNotEmpty() }
                ?: return DefinitionWizardFinishOutcome.Failed(
                    "A downloaded definition needs its source URL.",
                )
            val licence = decision.source.licence?.trim()?.takeIf { it.isNotEmpty() }
                ?: return DefinitionWizardFinishOutcome.Failed(
                    "A downloaded definition needs its licence.",
                )
            if (decision.revision <= 0) {
                return DefinitionWizardFinishOutcome.Failed("Definition revision must be positive.")
            }
            val existing = newestSameSignature(store.definitions(includeHidden = true), decision.signature)
            if (existing != null) {
                return activateExisting(store, existing)
            }
            val data = bytes
                ?: return DefinitionWizardFinishOutcome.Failed(
                    "The fetched definition is no longer available. Fetch it again.",
                )
            when (
                val saved = store.saveDownloaded(
                    bytes = data,
                    sourceUrl = url,
                    licence = licence,
                    familyOverride = decision.family,
                    revision = decision.revision,
                )
            ) {
                is EcuDefinitionsStore.InstallResult.Ok ->
                    DefinitionWizardFinishOutcome.Imported(saved.definition)
                is EcuDefinitionsStore.InstallResult.Refused ->
                    DefinitionWizardFinishOutcome.Failed(saved.message)
            }
        }
        is DefinitionWizardFinish.ActivateExisting -> {
            val existing = store.definitions(includeHidden = true)
                .firstOrNull { it.id == decision.definitionId }
                ?: return DefinitionWizardFinishOutcome.Failed(
                    "That definition is not installed any more.",
                )
            activateExisting(store, existing)
        }
        else -> DefinitionWizardFinishOutcome.Failed("Nothing to finish.")
        }
    }

    private fun activateExisting(
        store: EcuDefinitionsStore,
        existing: EcuDefinition,
    ): DefinitionWizardFinishOutcome {
        if (!existing.hidden) return DefinitionWizardFinishOutcome.Activated(existing)
        if (!store.unhide(existing.id)) {
            return DefinitionWizardFinishOutcome.Failed(
                "The bundled definition could not be restored.",
            )
        }
        val visible = store.definition(existing.id) ?: existing.copy(hidden = false)
        return DefinitionWizardFinishOutcome.Activated(visible)
    }
}
