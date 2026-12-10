package dev.gyattodash.app

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.BundleException
import dev.gyattodash.decoder.Bundles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant

/** One installed dashboard. Everything the library needs, without rendering. */
@Serializable
data class LibraryEntry(
    val id: String,
    val name: String,
    val importedAt: String,
    val pages: Int,
    val gauges: Int,
    val instances: Int = 0,
    /** `landscape` | `portrait` | `sensor`; starts as the bundle's hint. */
    val orientation: String = "sensor",
    /** `fill` stretches the dash to the screen, `fit` letterboxes it. */
    val scale: String = "fill",
    val signature: String? = null,
)

@Serializable
private data class LibraryIndex(
    val lastUsed: String? = null,
    val entries: List<LibraryEntry> = emptyList(),
)

sealed interface ImportResult {
    data class Ok(val entry: LibraryEntry, val replaced: Boolean) : ImportResult

    data class Failed(val message: String) : ImportResult
}

/**
 * The library: imported bundles on disk plus a small index.
 *
 * Identity is the bundle's `dashboard_id`, so re-importing the same dashboard
 * replaces it in place and keeps the phone's own settings — orientation today,
 * frame rate once the viewer lands.
 *
 * Takes a directory rather than a `Context` so the rules below are testable on
 * the JVM; [LibraryStore] is the Android-facing wrapper.
 */
class LibraryStore(private val root: File) {

    constructor(context: Context) : this(File(context.filesDir, "dashboards"))

    private val indexFile = File(root, "index.json")
    private val thumbDir = File(root, "thumbs")
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    /** Real bundles are hundreds of KB; this is a text file, not a blob store. */
    private val maxBundleBytes = 16L * 1024 * 1024

    fun entries(): List<LibraryEntry> = readIndex().entries.sortedBy { it.name.lowercase() }

    fun lastUsed(): LibraryEntry? {
        val index = readIndex()
        return index.entries.firstOrNull { it.id == index.lastUsed }
    }

    fun entry(id: String): LibraryEntry? = readIndex().entries.firstOrNull { it.id == id }

    fun load(entry: LibraryEntry): Bundle? =
        runCatching { Bundle.parse(bundleFile(entry.id).readText()) }.getOrNull()

    /** The bundle exactly as imported, for the surface that renders it. */
    fun bundleText(id: String): String? =
        bundleFile(id).takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }

    fun markOpened(id: String) {
        writeIndex(readIndex().copy(lastUsed = id))
    }

    fun setOrientation(id: String, orientation: String) {
        val index = readIndex()
        writeIndex(
            index.copy(
                entries = index.entries.map {
                    if (it.id == id) it.copy(orientation = orientation) else it
                },
            ),
        )
    }

    fun setScale(id: String, scale: String) {
        val index = readIndex()
        writeIndex(
            index.copy(
                entries = index.entries.map {
                    if (it.id == id) it.copy(scale = scale) else it
                },
            ),
        )
    }

    /**
     * The phone-side patches for one dashboard. The bundle stays frozen; this
     * sidecar is the only place an edit lives (ADR 0003).
     */
    fun overrides(id: String): Overrides = readOverrides(overridesFile(id))

    fun writeOverrides(id: String, overrides: Overrides) {
        writeOverrides(overridesFile(id), overrides)
    }

    /** Reset all: no patch file at all, so a later read is the empty set. */
    fun clearOverrides(id: String) {
        overridesFile(id).delete()
    }

    fun overridesFile(id: String): File = File(root, "$id.overrides.json")

    /** Where a rendered first page is cached; existence is not implied. */
    fun thumbFile(id: String): File = File(thumbDir, "$id.png")

    /** A rendered thumbnail, if one has been cached (the viewer writes these). */
    fun thumbnail(id: String): File? = thumbFile(id).takeIf { it.isFile }

    /** Read the document the user picked, then install it. */
    fun import(uri: Uri, resolver: ContentResolver): ImportResult {
        val bytes = try {
            resolver.openInputStream(uri)?.use { stream ->
                val buffer = ByteArray(maxBundleBytes.toInt() + 1)
                var read = 0
                while (read < buffer.size) {
                    val n = stream.read(buffer, read, buffer.size - read)
                    if (n < 0) break
                    read += n
                }
                buffer.copyOf(read)
            } ?: return ImportResult.Failed("The file could not be opened.")
        } catch (e: Exception) {
            return ImportResult.Failed("The file could not be read: ${e.message}")
        }
        if (bytes.size > maxBundleBytes) {
            return ImportResult.Failed("That file is larger than 16 MB — not a dashboard bundle.")
        }
        return importText(bytes.decodeToString())
    }

    /** The part worth testing: text in, installed or refused. */
    fun importText(text: String): ImportResult {
        val bundle = try {
            Bundle.parse(text)
        } catch (e: BundleException) {
            return ImportResult.Failed(e.message ?: "That is not a Gyatt-O-Dash bundle.")
        }

        val summary = try {
            Bundles.validateReferences(bundle)
            Bundles.summary(bundle)
        } catch (e: BundleException) {
            return ImportResult.Failed(e.message ?: "The bundle is damaged.")
        }

        root.mkdirs()
        bundleFile(bundle.dashboardId).writeText(text)
        // A re-export invalidates any cached render.
        thumbFile(bundle.dashboardId).delete()
        // Edits follow their gauge_ref, but a ref the new bundle no longer
        // carries has nothing left to patch.
        val sidecar = overridesFile(bundle.dashboardId)
        val existing = readOverrides(sidecar)
        val kept = existing.prunedFor(bundle)
        if (kept != existing) writeOverrides(sidecar, kept)

        val index = readIndex()
        val previous = index.entries.firstOrNull { it.id == bundle.dashboardId }
        val entry = LibraryEntry(
            id = bundle.dashboardId,
            name = summary.name,
            importedAt = Instant.now().toString(),
            pages = summary.pages,
            gauges = summary.gauges,
            instances = summary.instances,
            orientation = previous?.orientation ?: bundle.orientation,
            signature = bundle.iniSignature,
        )
        writeIndex(index.copy(entries = index.entries.filterNot { it.id == entry.id } + entry))
        return ImportResult.Ok(entry, replaced = previous != null)
    }

    private fun bundleFile(id: String) = File(root, "$id.gdash")

    private fun readIndex(): LibraryIndex = try {
        if (indexFile.isFile) {
            val index = json.decodeFromString<LibraryIndex>(indexFile.readText())
            // The bundles are the truth: an entry whose file is gone is dead —
            // a clean-break upgrade renames them away. Treat it as absent so
            // the library opens empty rather than auto-opening into a dead
            // screen; re-importing the same id heals the entry in place.
            index.copy(entries = index.entries.filter { bundleFile(it.id).isFile })
        } else {
            LibraryIndex()
        }
    } catch (e: Exception) {
        // A corrupt index must not brick the app; the bundles are the truth.
        LibraryIndex()
    }

    private fun writeIndex(index: LibraryIndex) {
        root.mkdirs()
        indexFile.writeText(json.encodeToString(LibraryIndex.serializer(), index))
    }
}
