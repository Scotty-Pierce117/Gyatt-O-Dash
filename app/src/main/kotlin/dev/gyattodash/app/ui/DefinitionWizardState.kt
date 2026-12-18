package dev.gyattodash.app

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver
import dev.gyattodash.decoder.DefinitionMatching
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

/** The four full-screen steps of the MegaSquirt definition wizard (#110). */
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
 * Saveable progress for the definition wizard (#110). Heavy `.ini` text and
 * review parse results stay out of saved state: only pick metadata and the
 * candidate list (path, name, declared signature/family/error) cross rotation
 * or process recreation, and the picked URI is re-read best-effort.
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

        /** Tolerant restore: missing or malformed values fall back to safe defaults. */
        fun fromSaved(saved: Map<String, Any?>): DefinitionWizardState {
            val candidates = decodeCandidates(saved[KEY_CANDIDATES] as? String)
            val rawSelected = saved[KEY_SELECTED] as? String
            val selected = rawSelected?.takeIf { path ->
                candidates.any { it.entryPath == path }
            }
            return DefinitionWizardState(
                step = DefinitionWizardStep.fromName(saved[KEY_STEP] as? String),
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
}

/**
 * Pure definition wizard transitions (#110): model/release compatibility,
 * connected-signature prefill, package auto-selection, storage shortcut
 * navigation, override resets and the mismatch-gated finish decision.
 */
internal object DefinitionWizardLogic {

    fun modelsFor(family: EcuFamily): List<MegaSquirtModel> =
        MegaSquirtPackages.modelsFor(family)

    fun releasesFor(model: MegaSquirtModel?): List<MegaSquirtRelease> =
        if (model == null) emptyList() else MegaSquirtPackages.releasesFor(model)

    fun release(key: String?): MegaSquirtRelease? = MegaSquirtPackages.release(key)

    /** The curated expected `.ini` names for the current guided context. */
    fun expectedIniNames(state: DefinitionWizardState): List<String> =
        if (state.storageShortcut) emptyList()
        else expectedIniNames(state.releaseKey, state.model)

    fun expectedIniNames(releaseKey: String?, model: MegaSquirtModel?): List<String> =
        MegaSquirtPackages.expectedIniNames(releaseKey, model)

    /** Suggested package line: the curated filename, or the release label when unknown. */
    fun packageHint(release: MegaSquirtRelease?): String = when {
        release == null -> ""
        release.packageName != null -> "Look for ${release.packageName} in Downloads."
        else -> release.label
    }

    /** The MS2/MS3 family a connected signature names, or null when unknown/other. */
    fun knownFamily(signature: String?): EcuFamily? {
        val clean = signature?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return DefinitionMatching.detectFamily(clean)?.takeIf {
            it == EcuFamily.MS2 || it == EcuFamily.MS3
        }
    }

    fun initialFor(connectedSignature: String?): DefinitionWizardState {
        val clean = connectedSignature?.trim()?.takeIf { it.isNotEmpty() } ?: return DefinitionWizardState.EMPTY
        return applyConnectedSignature(DefinitionWizardState.EMPTY, clean)
    }

    private fun resetPackage(state: DefinitionWizardState): DefinitionWizardState = state.copy(
        candidates = emptyList(),
        selectedEntryPath = null,
        pickedKind = null,
        pickedFileName = null,
        pickedUri = null,
        storageShortcut = false,
        familyOverride = null,
        mismatchConfirmed = false,
    )

    fun selectModel(state: DefinitionWizardState, model: MegaSquirtModel): DefinitionWizardState {
        if (state.model == model) return state
        val releaseStillFits = state.releaseKey?.let { key ->
            MegaSquirtPackages.release(key)?.supports(model) == true
        } == true
        val next = state.copy(model = model, releaseKey = if (releaseStillFits) state.releaseKey else null)
        return resetPackage(next)
    }

    fun selectRelease(state: DefinitionWizardState, releaseKey: String): DefinitionWizardState {
        val release = MegaSquirtPackages.release(releaseKey) ?: return state
        val model = state.model ?: return state
        if (!release.supports(model)) return state
        if (state.releaseKey == releaseKey) return state
        return resetPackage(state).copy(releaseKey = releaseKey)
    }

    /**
     * Records a connected signature and, when the curated table recognizes it,
     * prefills the matching release (and model only when the prefill names
     * one). An unknown signature keeps the user's manual choices.
     */
    fun applyConnectedSignature(
        state: DefinitionWizardState,
        signature: String,
    ): DefinitionWizardState {
        val clean = signature.trim()
        if (clean.isEmpty()) return state
        val prefill = MegaSquirtPackages.prefillForConnectedSignature(clean)
            ?: return state.copy(connectedSignature = clean)
        val release = prefill.release
        val model = prefill.model ?: state.model?.takeIf { release.supports(it) }
        val contextChanged = model != state.model || state.releaseKey != release.key
        val next = state.copy(
            connectedSignature = clean,
            model = model,
            releaseKey = release.key,
        )
        return if (contextChanged) resetPackage(next) else next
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
        DefinitionWizardStep.CONTROLLER -> {
            val model = state.model
            val release = state.releaseKey?.let(MegaSquirtPackages::release)
            model != null && release != null && release.supports(model)
        }
        DefinitionWizardStep.DEFINITION -> hasSelection(state)
        DefinitionWizardStep.PACKAGE, DefinitionWizardStep.REVIEW -> false
    }

    fun next(state: DefinitionWizardState): DefinitionWizardState = when (state.step) {
        DefinitionWizardStep.CONTROLLER -> if (!canGoNext(state)) {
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

    fun back(state: DefinitionWizardState): DefinitionWizardBack = when {
        state.step == DefinitionWizardStep.CONTROLLER -> DefinitionWizardBack.Exit
        state.storageShortcut -> DefinitionWizardBack.Moved(
            state.copy(step = DefinitionWizardStep.CONTROLLER),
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

    fun isSignatureMismatch(state: DefinitionWizardState, signature: String): Boolean {
        val connected = state.connectedSignature?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return !DefinitionMatching.sameSignature(signature, connected)
    }

    fun confirmMismatch(state: DefinitionWizardState): DefinitionWizardState =
        state.copy(mismatchConfirmed = true)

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
}
