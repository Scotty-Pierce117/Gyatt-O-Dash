package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Store-side thumbnail source, invalidation, commit and trash rules (issue #104). */
class LibraryThumbnailStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var library: File

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun newStore(): LibraryStore {
        library = tmp.newFolder("library")
        return LibraryStore(library)
    }

    private fun freshStamp(store: LibraryStore, id: String, fingerprint: String) {
        store.thumbFile(id).parentFile!!.mkdirs()
        store.thumbFile(id).writeBytes("thumb-bytes".toByteArray())
        store.thumbStampFile(id).writeText(ThumbnailRules.stampFor(fingerprint))
    }

    @Test
    fun `thumbnail source follows stored documents and invalidates the cache`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val first = store.thumbnailDocument(entry)
        assertNotNull(first)
        first!!
        assertTrue(first.bundleJson.contains("format-fixture"))
        assertEquals(store.frameAspect(entry), first.aspect, 1e-9)
        assertTrue(first.fingerprint.length == 64)

        freshStamp(store, entry.id, first.fingerprint)
        assertNotNull(store.thumbnail(entry.id))
        assertNotNull(store.thumbnailStamp(entry.id))

        val patched = store.patchDash(
            entry.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""",
        )
        assertNotNull(patched)
        assertNull("a document write drops the cached render", store.thumbnail(entry.id))
        assertNull(store.thumbnailStamp(entry.id))
        val second = store.thumbnailDocument(entry)!!
        assertNotEquals(first.fingerprint, second.fingerprint)

        assertTrue(store.resetToBaseline(entry.id))
        val reset = store.thumbnailDocument(entry)!!
        assertEquals(first.fingerprint, reset.fingerprint)
    }

    @Test
    fun `thumbnail source is null for staged and unreadable entries`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        assertNull(store.thumbnailDocument(entry.copy(id = "staged-preview")))
        assertNull(store.thumbnailDocument(entry.copy(id = "not-in-the-library")))

        library.resolve("${entry.id}/dash.json").writeText("""{"name":"Torn","pages":[""")
        assertNull("a torn document must not render a Baseline thumbnail", store.thumbnailDocument(entry))
    }

    @Test
    fun `commit accepts only the current fingerprint and writes png plus stamp`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val doc = store.thumbnailDocument(entry)!!
        val source = File(tmp.root, "rendered.png").apply { writeBytes("png-data".toByteArray()) }

        assertTrue(store.commitThumbnail(entry.id, doc.fingerprint, source))
        assertEquals("png-data", store.thumbFile(entry.id).readText())
        assertEquals(ThumbnailRules.stampFor(doc.fingerprint), store.thumbnailStamp(entry.id))
        assertNotNull(store.thumbnail(entry.id))

        // Documents move on: the old render must be refused, not stamped fresh.
        store.patchDash(
            entry.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""",
        )
        assertFalse(store.commitThumbnail(entry.id, doc.fingerprint, source))
        assertNull(store.thumbnail(entry.id))
        assertFalse(store.thumbFile(entry.id).exists())

        val current = store.thumbnailDocument(entry)!!
        assertTrue(store.commitThumbnail(entry.id, current.fingerprint, source))
        assertEquals(current.fingerprint, ThumbnailRules.parseStamp(store.thumbnailStamp(entry.id)))
    }

    @Test
    fun `saving an edit session drops the cached render`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val doc = store.thumbnailDocument(entry)!!
        assertNotNull(store.openEditSession(entry.id))
        store.patchDash(
            entry.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""",
        )
        freshStamp(store, entry.id, doc.fingerprint)
        assertTrue(store.saveEditSession(entry.id))
        assertNull(store.thumbnail(entry.id))
        assertNull(store.thumbnailStamp(entry.id))
    }

    @Test
    fun `delete and restore carry the thumbnail and its stamp through trash`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val doc = store.thumbnailDocument(entry)!!
        freshStamp(store, entry.id, doc.fingerprint)
        val stampBefore = store.thumbnailStamp(entry.id)

        val deleted = store.deleteForUndo(entry.id) as DeleteResult.Ok
        assertFalse(store.thumbFile(entry.id).exists())
        assertFalse(store.thumbStampFile(entry.id).exists())
        assertTrue(library.resolve(".trash/${deleted.token}/thumb.png").isFile)
        assertTrue(library.resolve(".trash/${deleted.token}/thumb.stamp").isFile)

        val restored = store.restoreDeleted(deleted.token) as RestoreResult.Ok
        assertEquals(entry.id, restored.entry.id)
        assertTrue(store.thumbFile(entry.id).isFile)
        assertEquals(stampBefore, store.thumbnailStamp(entry.id))
    }

    @Test
    fun `duplicate starts without inheriting the source thumbnail`() {
        val store = newStore()
        val source = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val doc = store.thumbnailDocument(source)!!
        freshStamp(store, source.id, doc.fingerprint)
        val copy = (store.duplicate(source.id) as DuplicateResult.Ok).entry

        assertNull(store.thumbnail(copy.id))
        assertNull(store.thumbnailStamp(copy.id))
        assertNotNull(store.thumbnailDocument(copy))
    }
}
