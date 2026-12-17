package dev.gyattodash.decoder

import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.serialization.json.Json

/**
 * The persisted definition store (Spec #98, Ticket A item 3): one JSON index
 * under `definitions/` holding every installed [EcuDefinition] and its
 * channels block. Every write goes through [writeAtomically], so an
 * interrupted write leaves the previous index whole.
 *
 * Revisions of the same signature coexist — every install creates a new stable
 * id, nothing is replaced. A bundled definition can only be hidden (never
 * deleted); imported, downloaded and derived definitions can be deleted.
 * Seeding fills only what is missing and never overwrites an import, a
 * download or a derivation that already covers the signature.
 *
 * Plain files and JSON, so every rule tests on the JVM.
 */
class EcuDefinitionsStore(private val root: File) {

    sealed interface InstallResult {
        data class Ok(val definition: EcuDefinition) : InstallResult
        data class Refused(val message: String) : InstallResult
    }

    /** What one bundled seed pass touched; refused assets are reported by name. */
    data class SeedReport(
        val added: List<String>,
        val refused: Map<String, String>,
    )

    /** One signature group inside a family, newest revision first. */
    data class SignatureGroup(
        val signature: String,
        val definitions: List<EcuDefinition>,
    ) {
        val latest: EcuDefinition get() = definitions.first()
    }

    /** One family group in display order, each holding its signatures. */
    data class FamilyGroup(
        val family: EcuFamily,
        val signatures: List<SignatureGroup>,
    )

    private val lock = Any()

    private val indexFile: File get() = File(root, "index.json")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
        classDiscriminator = "k"
    }

    /** Visible definitions in install order; hidden bundled ones are opt-in. */
    fun definitions(includeHidden: Boolean = false): List<EcuDefinition> = synchronized(lock) {
        val all = readIndex().definitions
        if (includeHidden) all else all.filterNot { it.hidden }
    }

    /**
     * One definition by its stable id, hidden or not, or null when absent.
     *
     * @throws DocumentException when the index exists but cannot be read.
     */
    fun definition(id: String): EcuDefinition? = synchronized(lock) {
        readIndex().definitions.firstOrNull { it.id == id }
    }

    /** The visible definitions grouped family → signature → revisions. */
    fun listGrouped(includeHidden: Boolean = false): List<FamilyGroup> =
        group(definitions(includeHidden))

    companion object {
        /**
         * Pure grouping for a caller that already holds the definition list (the
         * UI loads the index once off the main thread): family → signature →
         * newest revision first.
         */
        fun group(definitions: List<EcuDefinition>): List<FamilyGroup> {
            val byFamily = definitions.groupBy { it.family }
            return EcuFamily.values().mapNotNull { family ->
                val inFamily = byFamily[family] ?: return@mapNotNull null
                val signatures = inFamily
                    .groupBy { it.signature }
                    .entries
                    .sortedWith(compareBy({ it.key.lowercase() }, { it.key }))
                    .map { (signature, list) ->
                        SignatureGroup(
                            signature = signature,
                            definitions = list.sortedWith(
                                compareByDescending<EcuDefinition> { it.revision }.thenBy { it.id },
                            ),
                        )
                    }
                FamilyGroup(family, signatures)
            }
        }
    }

    // -- acquisition ----------------------------------------------------------

    /**
     * Seeds bundled definitions (e.g. `speeduino.ini`) from an asset map of
     * file name to `.ini` text. Fills only what is missing: a bundled id or any
     * existing definition with the same signature (imported, downloaded or
     * derived) is left exactly as it is, and a hidden bundled definition stays
     * hidden. Safe to run on every launch.
     */
    fun seedBundled(sources: Map<String, String>): SeedReport = synchronized(lock) {
        val current = try {
            readIndex().definitions
        } catch (e: Exception) {
            val reason = e.message ?: "index unreadable"
            return SeedReport(emptyList(), sources.keys.associateWith { reason })
        }
        val working = current.toMutableList()
        val added = ArrayList<String>()
        val addedKeys = ArrayList<String>()
        val refused = LinkedHashMap<String, String>()
        val taken = current.mapTo(HashSet()) { it.id }
        for ((assetName, text) in sources) {
            val stem = assetName.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".ini")
            val parsed = try {
                IniDefinitionParser.parse(text)
            } catch (e: IniDefinitionException) {
                refused[assetName] = e.message ?: "the asset could not be parsed"
                continue
            }
            val family = parsed.family
            if (family == null) {
                refused[assetName] = "could not detect the ECU family from signature \"${parsed.signature}\""
                continue
            }
            // Never overwrite or shadow an existing definition that already
            // covers this signature, and never revive a hidden bundled id.
            if (working.any {
                    it.id == Manifests.slug("bundled-$stem", "definition") ||
                        DefinitionMatching.sameSignature(it.signature, parsed.signature)
                }
            ) {
                continue
            }
            val baseId = "bundled-$stem"
            val id = nextId(baseId, taken)
            val definition = EcuDefinition(
                id = id,
                family = family,
                name = stem,
                signature = parsed.signature,
                revision = 1,
                provenance = DefinitionProvenance.BUNDLED,
                sourceUrl = null,
                licence = bundledLicence(family),
                channels = parsed.manifest,
                channelCount = parsed.channelCount,
                addedAt = Instant.now().toString(),
                hidden = false,
            )
            working.add(definition)
            taken.add(id)
            added.add(id)
            addedKeys.add(assetName)
        }
        if (added.isNotEmpty()) {
            try {
                writeIndex(EcuDefinitionsIndex(working))
            } catch (e: IOException) {
                return SeedReport(
                    emptyList(),
                    addedKeys.associateWith { "could not write: ${e.message ?: "storage failed"}" } + refused,
                )
            }
        }
        SeedReport(added, refused)
    }

    /**
     * Imports an `.ini` file from the user's own copy. The family is detected
     * from the signature unless [familyOverride] is supplied.
     */
    fun importIni(
        text: String,
        fileName: String? = null,
        familyOverride: EcuFamily? = null,
        licence: String? = null,
        revision: Int = 1,
        name: String? = null,
    ): InstallResult {
        if (revision <= 0) return InstallResult.Refused("Definition revision must be positive.")
        val (parsed, family) = when (
            val parsedIni = parseForInstall(text, familyOverride) { ini ->
                "Could not detect the ECU family from signature \"${ini.signature}\"; " +
                    "choose a family to import it."
            }
        ) {
            is ParsedInstall.Refused -> return parsedIni.result
            is ParsedInstall.Ok -> parsedIni.parsed to parsedIni.family
        }
        val cleanName = name?.trim()?.takeIf { it.isNotEmpty() }
            ?: fileName?.let(::fileStem)?.takeIf { it.isNotEmpty() }
            ?: parsed.signature
        val baseId = "imported-${family.name.lowercase()}-${parsed.signature}"
        return append(baseId) { id ->
            EcuDefinition(
                id = id,
                family = family,
                name = cleanName,
                signature = parsed.signature,
                revision = revision,
                provenance = DefinitionProvenance.IMPORTED,
                sourceUrl = null,
                licence = licence?.trim()?.takeIf { it.isNotEmpty() },
                channels = parsed.manifest,
                channelCount = parsed.channelCount,
                addedAt = Instant.now().toString(),
                hidden = false,
            )
        }
    }

    /** The bytes form of [importIni] (the file picker's read bytes). */
    fun importBytes(
        bytes: ByteArray,
        fileName: String? = null,
        familyOverride: EcuFamily? = null,
        licence: String? = null,
        revision: Int = 1,
        name: String? = null,
    ): InstallResult = importIni(
        text = IniDefinitionParser.decodeBytes(bytes),
        fileName = fileName,
        familyOverride = familyOverride,
        licence = licence,
        revision = revision,
        name = name,
    )

    /**
     * Saves bytes downloaded from the definition catalogue (Ticket B does the
     * fetching). Provenance, source URL, licence and revision are recorded.
     */
    fun saveDownloaded(
        bytes: ByteArray,
        sourceUrl: String,
        licence: String,
        familyOverride: EcuFamily? = null,
        revision: Int = 1,
        name: String? = null,
    ): InstallResult {
        if (sourceUrl.isBlank()) {
            return InstallResult.Refused("A downloaded definition needs its source URL.")
        }
        if (licence.isBlank()) {
            return InstallResult.Refused("A downloaded definition needs its licence.")
        }
        if (revision <= 0) return InstallResult.Refused("Definition revision must be positive.")
        val (parsed, family) = when (
            val parsedIni = parseForInstall(IniDefinitionParser.decodeBytes(bytes), familyOverride) { ini ->
                "Could not detect the ECU family from signature \"${ini.signature}\"; " +
                    "choose a family to save it."
            }
        ) {
            is ParsedInstall.Refused -> return parsedIni.result
            is ParsedInstall.Ok -> parsedIni.parsed to parsedIni.family
        }
        val cleanName = name?.trim()?.takeIf { it.isNotEmpty() } ?: parsed.signature
        val baseId = "downloaded-${family.name.lowercase()}-${parsed.signature}-r$revision"
        return append(baseId) { id ->
            EcuDefinition(
                id = id,
                family = family,
                name = cleanName,
                signature = parsed.signature,
                revision = revision,
                provenance = DefinitionProvenance.DOWNLOADED,
                sourceUrl = sourceUrl.trim(),
                licence = licence.trim(),
                channels = parsed.manifest,
                channelCount = parsed.channelCount,
                addedAt = Instant.now().toString(),
                hidden = false,
            )
        }
    }

    /**
     * Derives a definition from a dashboard's stored manifest (family Derived,
     * labelled from its signature). The manifest is copied into the definition.
     */
    fun deriveFromManifest(
        signature: String,
        manifest: ChannelManifest,
        name: String? = null,
        revision: Int = 1,
        sourceUrl: String? = null,
        licence: String? = null,
    ): InstallResult {
        val cleanSignature = signature.trim()
        if (cleanSignature.isEmpty()) {
            return InstallResult.Refused("A derived definition needs the dashboard's signature.")
        }
        if (revision <= 0) return InstallResult.Refused("Definition revision must be positive.")
        val count = if (manifest.catalogue.isNotEmpty()) {
            manifest.catalogue.size
        } else {
            manifest.entries.size
        }
        val cleanName = name?.trim()?.takeIf { it.isNotEmpty() } ?: cleanSignature
        val baseId = "derived-$cleanSignature"
        return append(baseId) { id ->
            EcuDefinition(
                id = id,
                family = EcuFamily.DERIVED,
                name = cleanName,
                signature = cleanSignature,
                revision = revision,
                provenance = DefinitionProvenance.DERIVED,
                sourceUrl = sourceUrl?.trim()?.takeIf { it.isNotEmpty() },
                licence = licence?.trim()?.takeIf { it.isNotEmpty() },
                channels = manifest,
                channelCount = count,
                addedAt = Instant.now().toString(),
                hidden = false,
            )
        }
    }

    /**
     * Edits a derived definition's display name (Spec #98 Ticket D: a Derived
     * definition is editable in the detail sheet). Its family, signature,
     * channels and id stay as they are; other provenances refuse edits here.
     */
    fun renameDerived(id: String, name: String): InstallResult {
        val clean = name.trim()
        if (clean.isEmpty()) return InstallResult.Refused("A definition needs a name.")
        return synchronized(lock) {
            try {
                val index = readIndex()
                val target = index.definitions.firstOrNull { it.id == id }
                    ?: return InstallResult.Refused("That definition is not installed any more.")
                if (target.provenance != DefinitionProvenance.DERIVED) {
                    return InstallResult.Refused("Only derived definitions can be edited.")
                }
                val updated = target.copy(name = clean)
                writeIndex(
                    EcuDefinitionsIndex(
                        index.definitions.map { if (it.id == id) updated else it },
                    ),
                )
                InstallResult.Ok(updated)
            } catch (e: Exception) {
                InstallResult.Refused(
                    "The definition could not be updated: ${e.message ?: "storage failed"}",
                )
            }
        }
    }

    // -- visibility and deletion ---------------------------------------------

    /** Hides a bundled definition (it stays in the index so seeding won't revive it). */
    fun hide(id: String): Boolean = setHidden(id, hidden = true)

    /** Restores a hidden bundled definition to the visible listings. */
    fun unhide(id: String): Boolean = setHidden(id, hidden = false)

    private fun setHidden(id: String, hidden: Boolean): Boolean = synchronized(lock) {
        val index = try {
            readIndex()
        } catch (e: Exception) {
            return false
        }
        val target = index.definitions.firstOrNull { it.id == id } ?: return false
        if (target.provenance != DefinitionProvenance.BUNDLED) return false
        if (target.hidden == hidden) return true
        try {
            writeIndex(
                EcuDefinitionsIndex(
                    index.definitions.map { if (it.id == id) it.copy(hidden = hidden) else it },
                ),
            )
            true
        } catch (e: IOException) {
            false
        }
    }

    /** Deletes an imported, downloaded or derived definition; bundled ones refuse. */
    fun delete(id: String): Boolean = synchronized(lock) {
        val index = try {
            readIndex()
        } catch (e: Exception) {
            return false
        }
        val target = index.definitions.firstOrNull { it.id == id } ?: return false
        if (target.provenance == DefinitionProvenance.BUNDLED) return false
        try {
            writeIndex(
                EcuDefinitionsIndex(index.definitions.filterNot { it.id == id }),
            )
            true
        } catch (e: IOException) {
            false
        }
    }

    // -- internals ------------------------------------------------------------

    private sealed interface ParsedInstall {
        data class Ok(val parsed: ParsedIni, val family: EcuFamily) : ParsedInstall
        data class Refused(val result: InstallResult) : ParsedInstall
    }

    private fun parseForInstall(
        text: String,
        familyOverride: EcuFamily?,
        unknownFamilyMessage: (ParsedIni) -> String,
    ): ParsedInstall {
        val parsed = try {
            IniDefinitionParser.parse(text)
        } catch (e: IniDefinitionException) {
            return ParsedInstall.Refused(
                InstallResult.Refused(e.message ?: "The definition could not be parsed."),
            )
        }
        val family = familyOverride ?: parsed.family
            ?: return ParsedInstall.Refused(InstallResult.Refused(unknownFamilyMessage(parsed)))
        return ParsedInstall.Ok(parsed, family)
    }

    private fun append(baseId: String, make: (String) -> EcuDefinition): InstallResult =
        synchronized(lock) {
            try {
                val index = readIndex()
                val taken = index.definitions.mapTo(HashSet()) { it.id }
                val id = nextId(baseId, taken)
                val definition = make(id)
                writeIndex(EcuDefinitionsIndex(index.definitions + definition))
                InstallResult.Ok(definition)
            } catch (e: IOException) {
                InstallResult.Refused(
                    "The definition could not be saved: ${e.message ?: "storage failed"}",
                )
            }
        }

    private fun readIndex(): EcuDefinitionsIndex {
        val file = indexFile
        if (!file.isFile) return EcuDefinitionsIndex()
        return try {
            json.decodeFromString(EcuDefinitionsIndex.serializer(), file.readText())
        } catch (e: Exception) {
            throw DocumentException(
                "The ECU definition index could not be read; its file was left untouched.",
            )
        }
    }

    private fun writeIndex(index: EcuDefinitionsIndex) {
        writeAtomically(
            indexFile,
            json.encodeToString(EcuDefinitionsIndex.serializer(), index),
        )
    }

    private fun nextId(rawBase: String, taken: Set<String>): String {
        val base = Manifests.slug(rawBase, "definition")
        if (base !in taken) return base
        var n = 2
        while (true) {
            val suffix = "-$n"
            val stem = base.take((64 - suffix.length).coerceAtLeast(1)).trimEnd('-')
                .ifEmpty { "definition" }
            val candidate = stem + suffix
            if (candidate !in taken) return candidate
            n++
        }
    }

    private fun fileStem(fileName: String): String =
        fileName.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".ini")

    private fun bundledLicence(family: EcuFamily): String? = when (family) {
        EcuFamily.SPEEDUINO -> DefinitionLicences.forFamily(family)
        else -> null
    }
}
