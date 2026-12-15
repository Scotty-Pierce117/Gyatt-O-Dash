package dev.gyattodash.decoder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException

/**
 * The phone's **gauge palette** store (issue #65, decision #35): one
 * `.ltgauge`-shaped JSON document per saved gauge under an app-level `gauges/`
 * directory, beside the dashboards root.
 *
 * **A directory scan, not an index.** A saved gauge is a few hundred bytes and
 * its name and id live inside the document, so reading the directory is cheap
 * and there is no second copy of the truth to corrupt or drift. The dashboards
 * keep an index because a bundle is hundreds of KB and its facts are expensive
 * to read; neither reason applies here.
 *
 * **Identity.** A library entry is a **file** whose name is a slug of the
 * gauge's name, collision-suffixed exactly like a dashboard id; the listed name
 * is the document's own `name`. Saving, importing and duplicating never rewrite
 * the document's `id`: the gauge keeps its own ULID, so it still means the same
 * gauge after a round trip. Saving from the editor sets only `name` (the entry
 * name the user chose); every tuned field — thresholds, art, typography,
 * colours — travels verbatim, and so does the id. Renaming changes the
 * document's `name` and leaves the file (and id) where it was, matching
 * `LibraryStore.rename`.
 *
 * Plain files and JSON, so the rules test on the JVM exactly as the document
 * store does.
 *
 * **Factory gauges (issue #68)** live in a dedicated `factory/` subdirectory
 * under the palette root and are read-only by structure: every write path
 * (`save` overwrite, `rename`, `delete`) refuses an entry whose file lives
 * there, and the factory directory is never the target of a write outside
 * [seedFactory]. A directory rather than a flag inside the document keeps the
 * `.ltgauge` documents byte-pure for export/import by LibreTune while making
 * "read-only" a fact of where the file lives.
 */
class GaugeLibrary(private val root: File) {

    private val json = Json { ignoreUnknownKeys = true }

    private val factoryRoot: File get() = File(root, FACTORY_DIR)

    /** One saved gauge: its file-name id, its listed name and its document. */
    data class Entry(
        val id: String,
        val name: String,
        val document: JsonObject,
        val updatedAt: Long,
        /** True for a seeded factory gauge: read-only until duplicated. */
        val readOnly: Boolean = false,
    ) {
        val rendererId: String? get() = GaugeFiles.rendererId(document)
    }

    sealed interface Outcome {
        data class Ok(val entry: Entry) : Outcome

        data class Refused(val message: String) : Outcome
    }

    /** What one factory seed pass touched (issue #68). */
    data class SeedReport(
        /** Entry ids whose files were missing and have just been written. */
        val added: List<String>,
        /** Asset id -> reason it was not written (a damaged asset). */
        val refused: Map<String, String>,
    )

    private fun userFile(id: String): File = File(root, "$id.json")

    private fun factoryFile(id: String): File = File(factoryRoot, "$id.json")

    /**
     * The file that holds [id]: the user's root entry when one exists, else
     * the factory entry, else the user path (where a new entry would land).
     */
    fun entryFile(id: String): File {
        val user = userFile(id)
        if (user.isFile) return user
        val factory = factoryFile(id)
        return if (factory.isFile) factory else user
    }

    /**
     * Every saved gauge, **newest first** (the most recently written entry at
     * the top; the name breaks a tie).
     *
     * A file that exists and does not read as a gauge is a refusal naming the
     * file, not a silent omission — the same rule the document store applies
     * to a torn dashboard: the palette is the only copy of a saved gauge, and
     * hiding it would look like it was deleted.
     *
     * @throws DocumentException naming a `.json` file that is not a gauge.
     */
    fun entries(): List<Entry> = files()
        .mapNotNull { (file, readOnly) -> read(file, readOnly) }
        .sortedWith(compareByDescending<Entry> { it.updatedAt }.thenBy { it.name.lowercase() })

    /** Just the seeded factory entries, for the palette's Factory gauges section. */
    fun factoryEntries(): List<Entry> =
        entries().filter { it.readOnly }

    /**
     * One entry by its file-name id: null when absent.
     *
     * @throws DocumentException when the file exists and cannot be read.
     */
    fun entry(id: String): Entry? {
        if (!FILE_ID_PATTERN.matches(id)) return null
        val user = userFile(id)
        if (user.isFile) return read(user, readOnly = false)
        val factory = factoryFile(id)
        if (factory.isFile) return read(factory, readOnly = true)
        return null
    }

    /**
     * The single library entry a gauge document came from, or null when none
     * (or more than one) carries the document's id. "Exactly one" is what
     * makes overwrite safe: a document id shared by two entries cannot tell
     * the editor which one to replace, so it is offered as a new entry instead.
     */
    fun entryForGauge(gaugeId: String): Entry? =
        entries().filter { GaugeFiles.id(it.document) == gaugeId }.singleOrNull()

    /**
     * The factory entry whose document carries [gaugeId], or null. A placed
     * gauge keeps its document id, so this is how the dashboard/editor knows
     * a placement came from the factory set and must open read-only.
     */
    fun factoryEntryForGauge(gaugeId: String): Entry? =
        factoryFiles()
            .mapNotNull { file -> read(file, readOnly = true) }
            .firstOrNull { GaugeFiles.id(it.document) == gaugeId }

    /**
     * The factory palette entry a placed gauge's first edit (issue #68
     * re-scope) should duplicate through [duplicate], or null when the gauge
     * is not one of the factory set. Also resolves a re-minted second
     * placement — its document carries the reserved factory prefix but no
     * factory file carries its id — by matching the placed document's content.
     */
    fun factoryEntryToFork(gaugeId: String, placedDocument: JsonObject? = null): Entry? =
        FactoryFork.sourceFor(
            gaugeId = gaugeId,
            placedDocument = placedDocument,
            factoryEntries = factoryFiles().mapNotNull { file -> read(file, readOnly = true) },
        )

    /**
     * Whether [gaugeId] names a factory gauge document — either a seeded
     * document id, or a placement re-minted under the factory prefix when the
     * same factory gauge is placed twice in one dash. A user fork gets a fresh
     * random ULID from [GaugeFiles.newId], never this prefix, so it stays
     * editable.
     */
    fun isFactoryGauge(gaugeId: String): Boolean =
        factoryEntryForGauge(gaugeId) != null ||
            (gaugeId.length == 26 && gaugeId.startsWith(FACTORY_ID_PREFIX))

    /**
     * Saves [document] as a palette entry.
     *
     * With [overwrite] the named entry is replaced and keeps its name; without
     * it the user's [name] becomes the entry's name and file slug. The document
     * is validated first, so a torn or foreign document never lands in the
     * palette.
     */
    fun save(document: JsonObject, name: String, overwrite: String? = null): Outcome {
        GaugeFiles.problem(document, "That gauge")?.let { return Outcome.Refused(it) }
        val existing = overwrite?.let(::entry)
        if (overwrite != null && existing == null) {
            return Outcome.Refused("That palette entry is no longer there; save it as a new one.")
        }
        if (existing?.readOnly == true) return Outcome.Refused(FACTORY_READ_ONLY)
        val clean = existing?.name ?: cleanName(name) ?: return Outcome.Refused(blankOrLong(name))
        val id = existing?.id ?: firstFree(Manifests.slug(clean, "gauge"))
        val saved = GaugeFiles.withName(document, clean)
        return try {
            root.mkdirs()
            writeAtomically(userFile(id), saved.toString())
            val written = entry(id)
                ?: return Outcome.Refused("The saved gauge could not be read back.")
            Outcome.Ok(written)
        } catch (e: IOException) {
            Outcome.Refused("The gauge could not be saved: ${e.message ?: "storage failed"}")
        }
    }

    /**
     * A copy of one entry. The copy gets a fresh entry name and file, while the
     * document keeps its own id — the same rule a saved copy follows.
     *
     * Duplicating a **factory** entry is the fork the read-only rule points
     * at: the copy is a user entry with a fresh gauge document id, so every
     * placement of the fork is editable and can never be mistaken for the
     * factory gauge again.
     */
    fun duplicate(id: String): Outcome {
        val source = entry(id)
            ?: return Outcome.Refused("That palette entry is no longer there.")
        // Keep room for the suffix inside the cap, so a long name still gets a
        // distinguishable copy instead of the same name and a `-2` file.
        val base = source.name.take(GaugeFiles.MAX_NAME_LENGTH - 5).trimEnd()
        val name = cleanName("$base copy") ?: base
        val renamed = GaugeFiles.withName(source.document, name)
        val copy = if (source.readOnly) GaugeFiles.withId(renamed, GaugeFiles.newId()) else renamed
        return save(copy, name)
    }

    /** Renames an entry, following the library's 64-character blank-refusing rule. */
    fun rename(id: String, name: String): Outcome {
        val source = entry(id)
            ?: return Outcome.Refused("That palette entry is no longer there.")
        if (source.readOnly) return Outcome.Refused(FACTORY_READ_ONLY)
        val clean = cleanName(name) ?: return Outcome.Refused(blankOrLong(name))
        val renamed = GaugeFiles.withName(source.document, clean)
        return try {
            writeAtomically(userFile(source.id), renamed.toString())
            Outcome.Ok(entry(source.id) ?: source.copy(name = clean, document = renamed))
        } catch (e: IOException) {
            Outcome.Refused("The gauge could not be renamed: ${e.message ?: "storage failed"}")
        }
    }

    /**
     * Removes one user entry. False when it was already gone or names a
     * factory entry: seeded factory files are never deleted through the
     * palette (re-seeding would restore them anyway).
     */
    fun delete(id: String): Boolean {
        if (!FILE_ID_PATTERN.matches(id)) return false
        val file = userFile(id)
        return file.isFile && file.delete()
    }

    /**
     * Reads a `.ltgauge` file into the palette. The document travels verbatim;
     * a dashboard bundle or any other JSON is refused **by name**, and the
     * file-name slug comes from the gauge's own name.
     */
    fun importText(text: String): Outcome {
        val document = when (val checked = validateText(text)) {
            is TextCheck.Refused -> return Outcome.Refused(checked.message)
            is TextCheck.Ok -> checked.document
        }
        val name = (GaugeFiles.name(document) ?: "Gauge").take(GaugeFiles.MAX_NAME_LENGTH)
        val id = firstFree(Manifests.slug(name, "gauge"))
        return try {
            root.mkdirs()
            writeAtomically(userFile(id), document.toString())
            val written = entry(id)
                ?: return Outcome.Refused("The imported gauge could not be read back.")
            Outcome.Ok(written)
        } catch (e: IOException) {
            Outcome.Refused("The gauge could not be imported: ${e.message ?: "storage failed"}")
        }
    }

    /**
     * Seeds the factory gauges (issue #68): each source is an asset id (the
     * file name without `.ltgauge`) and its document text. A file that already
     * exists in the factory directory is left exactly as it is, as is any
     * user file — the pass fills only what is missing, so it is safe to run on
     * every launch and never overwrites a user's copy or edits. A damaged
     * asset is refused by id rather than written or allowed to abort the set.
     */
    fun seedFactory(sources: Map<String, String>): SeedReport {
        val added = ArrayList<String>()
        val refused = LinkedHashMap<String, String>()
        for ((rawId, text) in sources) {
            val id = rawId.removeSuffix(".ltgauge")
            if (!FILE_ID_PATTERN.matches(id)) {
                refused[rawId] = "the asset name is not a safe document id"
                continue
            }
            // Existing factory file: keep it. A user file with this id: never
            // overwrite it and never shadow it with a second entry of the
            // same id.
            if (factoryFile(id).isFile || userFile(id).isFile) continue
            val document = runCatching {
                json.parseToJsonElement(text) as? JsonObject
            }.getOrNull()
            if (document == null) {
                refused[id] = "the asset is not a JSON gauge document"
                continue
            }
            val problem = GaugeFiles.problem(document, "Factory gauge \"$id\"")
            if (problem != null) {
                refused[id] = problem
                continue
            }
            val data = document["data"] as? JsonObject
            if (data != null) {
                val thresholdProblem = Thresholds.problem(Thresholds.of(data))
                if (thresholdProblem != null) {
                    refused[id] = thresholdProblem
                    continue
                }
            }
            try {
                factoryRoot.mkdirs()
                writeAtomically(factoryFile(id), text)
                added += id
            } catch (e: IOException) {
                refused[id] = "could not write: ${e.message ?: "storage failed"}"
            }
        }
        return SeedReport(added = added, refused = refused)
    }

    /** The `.ltgauge` text of one entry, or null when it is gone. */
    fun exportText(id: String): String? = entry(id)?.document?.toString()

    // -- internals -------------------------------------------------------------

    private fun factoryFiles(): List<File> =
        factoryRoot.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.sortedBy { it.name }
            ?: emptyList()

    private fun files(): List<Pair<File, Boolean>> {
        val user = root.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.sortedBy { it.name }
            ?.map { it to false }
            ?: emptyList()
        val factory = factoryFiles().map { it to true }
        return user + factory
    }

    private fun read(file: File, readOnly: Boolean): Entry? {
        if (!file.isFile) return null
        val id = file.name.removeSuffix(".json")
        val document = runCatching {
            json.parseToJsonElement(file.readText()) as? JsonObject
        }.getOrNull()
        if (!FILE_ID_PATTERN.matches(id)) {
            throw DocumentException(
                "The saved gauge \"${file.name}\" has a name this app cannot read; " +
                    "its file was left untouched.",
            )
        }
        if (document == null) {
            throw DocumentException(
                "The saved gauge \"${file.name}\" could not be read; its file was left untouched.",
            )
        }
        GaugeFiles.problem(document, "The saved gauge \"${file.name}\"")?.let {
            throw DocumentException("$it Its file was left untouched.")
        }
        return Entry(
            id = id,
            name = GaugeFiles.name(document) ?: id,
            document = document,
            updatedAt = file.lastModified(),
            readOnly = readOnly,
        )
    }

    private fun cleanName(name: String): String? {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > GaugeFiles.MAX_NAME_LENGTH) return null
        return clean
    }

    private fun blankOrLong(name: String): String {
        val clean = name.trim()
        return if (clean.isEmpty()) {
            "Give the gauge a name."
        } else {
            "Names are limited to ${GaugeFiles.MAX_NAME_LENGTH} characters."
        }
    }

    /**
     * The first free file-name slug: `base`, then `base-2`, `base-3`, … The
     * 64-character id cap is honoured by trimming the base, exactly as
     * [DocumentStore]'s dashboard ids are.
     */
    private fun firstFree(base: String): String {
        fun taken(id: String): Boolean = userFile(id).exists() || factoryFile(id).exists()
        if (!taken(base)) return base
        var n = 2
        while (true) {
            val suffix = "-$n"
            val candidate = base.take(64 - suffix.length).trimEnd('-') + suffix
            if (!taken(candidate)) return candidate
            n++
        }
    }

    /** The result of validating `.ltgauge` text without writing anything. */
    sealed interface TextCheck {
        data class Ok(val document: JsonObject) : TextCheck
        data class Refused(val message: String) : TextCheck
    }

    companion object {
        private val validationJson = Json { ignoreUnknownKeys = true }

        /**
         * The exact sandbox-gated reader the palette's Paste gauge JSON field
         * and `.ltgauge` file import share (issue #69): the 4 MB cap, JSON
         * object parse, [GaugeFiles.problem] (schema, range/threshold finite
         * and ascending, painter sandbox gate) — without writing anything.
         *
         * In-app authoring runs model output through this check before opening
         * the preview window, so a refusal names the same reason as a paste
         * and nothing is ever written until the user confirms.
         */
        fun validateText(text: String): TextCheck {
            if (text.toByteArray(Charsets.UTF_8).size > MAX_DOCUMENT_BYTES) {
                return TextCheck.Refused(TOO_LARGE)
            }
            val document = runCatching {
                validationJson.parseToJsonElement(text) as? JsonObject
            }.getOrNull()
                ?: return TextCheck.Refused("That file is not a gauge document (.ltgauge).")
            GaugeFiles.problem(document, "That file")?.let {
                return TextCheck.Refused(it)
            }
            return TextCheck.Ok(document)
        }

        /** The subdirectory under the palette root that holds seeded factory gauges. */
        const val FACTORY_DIR = "factory"

        /**
         * The ULID prefix every factory gauge document carries. A second
         * placement of the same factory gauge (the edit session mints a fresh
         * id on collision) is minted under this prefix so it stays read-only.
         */
        const val FACTORY_ID_PREFIX = "01J8DASHFG"

        /** The one refusal wording every read-only factory surface uses. */
        const val FACTORY_READ_ONLY =
            "Factory gauges are read-only. Duplicate it into your own library to make changes."

        /** A `.ltgauge` document's size budget, shared by file and paste import. */
        const val MAX_DOCUMENT_BYTES: Long = 4L * 1024 * 1024

        /** The one refusal wording an oversized gauge import uses. */
        const val TOO_LARGE = "That file is larger than 4 MB — not a gauge document (.ltgauge)."
    }
}
