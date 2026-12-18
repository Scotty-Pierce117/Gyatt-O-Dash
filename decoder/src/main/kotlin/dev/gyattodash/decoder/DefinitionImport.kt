package dev.gyattodash.decoder

/** What the import picker parsed and needs the user to confirm (Ticket B item 6). */
data class ImportReview(
    val signature: String,
    val detectedFamily: EcuFamily?,
    val channelCount: Int,
    val blockSize: Int,
    /** Existing revisions of the same signature, sorted ascending. */
    val existingRevisions: List<Int>,
    val existingCount: Int,
    /** Next free revision: newest existing revision for this signature + 1. */
    val suggestedRevision: Int,
    /** The connected ECU signature the import must match, when one is expected. */
    val expectedSignature: String? = null,
) {
    val duplicateSignature: Boolean get() = existingCount > 0

    /** The signature could not be auto-detected; the confirm sheet needs an override. */
    val needsFamilyOverride: Boolean get() = detectedFamily == null

    /** The file's signature does not match the connected ECU's reported signature. */
    val signatureMismatch: Boolean
        get() = expectedSignature != null &&
            !DefinitionMatching.sameSignature(signature, expectedSignature)

    val canImport: Boolean get() = !signatureMismatch
}

sealed interface ImportReviewResult {
    data class Ok(val review: ImportReview) : ImportReviewResult

    data class Refused(val message: String) : ImportReviewResult
}

/**
 * Pure `.ini` import validation and installation (Spec #98, Ticket B item 6).
 *
 * Parsing runs on device through [IniDefinitionParser]; the family is detected
 * from the signature with an explicit override available; a connected ECU's
 * signature can be enforced; and a duplicate signature is imported as the next
 * revision so every revision coexists and nothing is overwritten.
 */
object DefinitionImport {

    fun review(
        text: String,
        definitions: List<EcuDefinition>,
        expectedSignature: String? = null,
    ): ImportReviewResult {
        val parsed = try {
            IniDefinitionParser.parse(text)
        } catch (e: IniDefinitionException) {
            return ImportReviewResult.Refused(e.message ?: "The definition could not be parsed.")
        }
        val existing = definitions.filter {
            DefinitionMatching.sameSignature(it.signature, parsed.signature)
        }
        val revisions = existing.map { it.revision }.distinct().sorted()
        return ImportReviewResult.Ok(
            ImportReview(
                signature = parsed.signature,
                detectedFamily = parsed.family,
                channelCount = parsed.channelCount,
                blockSize = parsed.manifest.blockSize,
                existingRevisions = revisions,
                existingCount = existing.size,
                suggestedRevision = (revisions.maxOrNull() ?: 0) + 1,
                expectedSignature = expectedSignature?.trim()?.takeIf { it.isNotEmpty() },
            ),
        )
    }

    /**
     * Imports [text] into [store]. A non-blank family override wins over the
     * detected family; an unknown family without an override is refused with a
     * message naming the signature. When [revision] is null the next free
     * revision for the signature is used, so a re-import coexists with the
     * previous one. An [expectedSignature] mismatch refuses before writing
     * unless [allowSignatureMismatch] is explicitly set by the caller (the
     * wizard's confirmed override).
     */
    fun import(
        store: EcuDefinitionsStore,
        text: String,
        fileName: String? = null,
        familyOverride: EcuFamily? = null,
        licence: String? = null,
        revision: Int? = null,
        name: String? = null,
        expectedSignature: String? = null,
        allowSignatureMismatch: Boolean = false,
    ): EcuDefinitionsStore.InstallResult {
        val definitions = store.definitions(includeHidden = true)
        val review = when (val result = review(text, definitions, expectedSignature)) {
            is ImportReviewResult.Refused ->
                return EcuDefinitionsStore.InstallResult.Refused(result.message)
            is ImportReviewResult.Ok -> result.review
        }
        if (review.signatureMismatch && !allowSignatureMismatch) {
            return EcuDefinitionsStore.InstallResult.Refused(
                "The definition's signature \"${review.signature}\" does not match the " +
                    "connected ECU's signature \"${review.expectedSignature}\".",
            )
        }
        val family = familyOverride ?: review.detectedFamily
            ?: return EcuDefinitionsStore.InstallResult.Refused(
                "Could not detect the ECU family from signature \"${review.signature}\"; " +
                    "choose a family to import it.",
            )
        return store.importIni(
            text = text,
            fileName = fileName,
            familyOverride = family,
            licence = licence ?: DefinitionLicences.forFamily(family),
            revision = revision ?: review.suggestedRevision,
            name = name,
        )
    }
}
