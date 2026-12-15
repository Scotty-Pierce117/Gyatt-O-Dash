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
 */
class GaugeLibrary(private val root: File) {

    private val json = Json { ignoreUnknownKeys = true }

    /** One saved gauge: its file-name id, its listed name and its document. */
    data class Entry(
        val id: String,
        val name: String,
        val document: JsonObject,
        val updatedAt: Long,
    ) {
        val rendererId: String? get() = GaugeFiles.rendererId(document)
    }

    sealed interface Outcome {
        data class Ok(val entry: Entry) : Outcome

        data class Refused(val message: String) : Outcome
    }

    fun entryFile(id: String): File = File(root, "$id.json")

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
        .mapNotNull(::read)
        .sortedWith(compareByDescending<Entry> { it.updatedAt }.thenBy { it.name.lowercase() })

    /**
     * One entry by its file-name id: null when absent.
     *
     * @throws DocumentException when the file exists and cannot be read.
     */
    fun entry(id: String): Entry? {
        if (!FILE_ID_PATTERN.matches(id)) return null
        return read(entryFile(id))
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
        val clean = existing?.name ?: cleanName(name) ?: return Outcome.Refused(blankOrLong(name))
        val id = existing?.id ?: firstFree(Manifests.slug(clean, "gauge"))
        val saved = GaugeFiles.withName(document, clean)
        return try {
            root.mkdirs()
            writeAtomically(entryFile(id), saved.toString())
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
     */
    fun duplicate(id: String): Outcome {
        val source = entry(id)
            ?: return Outcome.Refused("That palette entry is no longer there.")
        // Keep room for the suffix inside the cap, so a long name still gets a
        // distinguishable copy instead of the same name and a `-2` file.
        val base = source.name.take(GaugeFiles.MAX_NAME_LENGTH - 5).trimEnd()
        val name = cleanName("$base copy") ?: base
        val copy = GaugeFiles.withName(source.document, name)
        return save(copy, name)
    }

    /** Renames an entry, following the library's 64-character blank-refusing rule. */
    fun rename(id: String, name: String): Outcome {
        val source = entry(id)
            ?: return Outcome.Refused("That palette entry is no longer there.")
        val clean = cleanName(name) ?: return Outcome.Refused(blankOrLong(name))
        val renamed = GaugeFiles.withName(source.document, clean)
        return try {
            writeAtomically(entryFile(source.id), renamed.toString())
            Outcome.Ok(entry(source.id) ?: source.copy(name = clean, document = renamed))
        } catch (e: IOException) {
            Outcome.Refused("The gauge could not be renamed: ${e.message ?: "storage failed"}")
        }
    }

    /** Removes one entry. False when it was already gone. */
    fun delete(id: String): Boolean {
        if (!FILE_ID_PATTERN.matches(id)) return false
        val file = entryFile(id)
        return file.isFile && file.delete()
    }

    /**
     * Reads a `.ltgauge` file into the palette. The document travels verbatim;
     * a dashboard bundle or any other JSON is refused **by name**, and the
     * file-name slug comes from the gauge's own name.
     */
    fun importText(text: String): Outcome {
        val document = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return Outcome.Refused("That file is not a gauge document (.ltgauge).")
        GaugeFiles.problem(document, "That file")?.let { return Outcome.Refused(it) }
        val name = (GaugeFiles.name(document) ?: "Gauge").take(GaugeFiles.MAX_NAME_LENGTH)
        val id = firstFree(Manifests.slug(name, "gauge"))
        return try {
            root.mkdirs()
            writeAtomically(entryFile(id), document.toString())
            val written = entry(id)
                ?: return Outcome.Refused("The imported gauge could not be read back.")
            Outcome.Ok(written)
        } catch (e: IOException) {
            Outcome.Refused("The gauge could not be imported: ${e.message ?: "storage failed"}")
        }
    }

    /** The `.ltgauge` text of one entry, or null when it is gone. */
    fun exportText(id: String): String? = entry(id)?.document?.toString()

    // -- internals -------------------------------------------------------------

    private fun files(): List<File> =
        root.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.sortedBy { it.name }
            ?: emptyList()

    private fun read(file: File): Entry? {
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
        if (!entryFile(base).exists()) return base
        var n = 2
        while (true) {
            val suffix = "-$n"
            val candidate = base.take(64 - suffix.length).trimEnd('-') + suffix
            if (!entryFile(candidate).exists()) return candidate
            n++
        }
    }
}
