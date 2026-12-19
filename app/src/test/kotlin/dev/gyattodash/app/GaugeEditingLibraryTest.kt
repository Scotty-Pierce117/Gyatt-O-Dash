package dev.gyattodash.app

import dev.gyattodash.decoder.DocumentStore
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * App-side gauge-editing wrappers over [LibraryStore]: Duplicate/Paste queue
 * fresh independent copies for Your gauges but write no palette file until the
 * edit session Saves (Discard leaves Your gauges untouched), and the new
 * session actions are exposed cleanly.
 */
class GaugeEditingLibraryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var library: File

    private val page = "page-main"
    private val tach = "fixture-tach"

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun newStore(): LibraryStore {
        library = tmp.newFolder("library")
        return LibraryStore(library)
    }

    @Test
    fun `duplicate and paste buffer palette entries until Save with no shared-id replace breakage`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val sourceDoc = store.gaugeDocument(entry.id, tach)!!
        assertTrue(store.saveGaugeToPalette(sourceDoc, "Tach", null) is dev.gyattodash.decoder.GaugeLibrary.Outcome.Ok)
        assertEquals(1, store.paletteEntries().size)

        assertNotNull(store.openEditSession(entry.id))
        val duplicated = store.duplicateInstances(entry.id, page, listOf(tach))
        assertTrue("got $duplicated", duplicated is DocumentStore.CopyInstancesOutcome.Copied)
        duplicated as DocumentStore.CopyInstancesOutcome.Copied
        assertNull(duplicated.paletteProblem)
        val copyRef = duplicated.refs.single()
        assertEquals("Tach copy", dev.gyattodash.decoder.GaugeFiles.name(store.gaugeDocument(entry.id, copyRef)!!))

        // No palette file is written before Save: Discard must leave Your gauges alone.
        assertEquals(1, store.paletteEntries().size)
        assertNull("the copy is not in Your gauges before Save", store.paletteOriginFor(copyRef))

        assertTrue(store.saveEditSession(entry.id))
        val paletteAfterDuplicate = store.paletteEntries()
        assertEquals(2, paletteAfterDuplicate.size)
        val sourceEntry = store.paletteOriginFor(tach)
        val copyEntry = store.paletteOriginFor(copyRef)
        assertNotNull("source palette entry stays", sourceEntry)
        assertNotNull("the saved copied gauge has its own palette origin", copyEntry)
        assertEquals("Tach", sourceEntry!!.name)
        assertEquals(tach, dev.gyattodash.decoder.GaugeFiles.id(sourceEntry.document))
        assertEquals("Tach copy", copyEntry!!.name)
        assertEquals(copyRef, dev.gyattodash.decoder.GaugeFiles.id(copyEntry.document))
        assertFalse(copyRef == tach)
        assertFalse(copyEntry.id == sourceEntry.id)
        assertFalse("the fresh ULID copy is an editable Your-gauges entry", copyEntry.readOnly)
        // Unique ids mean Save-to-palette Replace resolves to one entry for each.
        assertEquals(sourceEntry.id, store.paletteOriginFor(tach)!!.id)
        assertEquals(copyEntry.id, store.paletteOriginFor(copyRef)!!.id)

        // Pasting the snapshot twice queues two more entries, flushed on Save.
        val clipboard = store.copySelection(entry.id, page, listOf(tach))!!
        val firstPaste = store.pasteInstances(entry.id, page, clipboard) as DocumentStore.CopyInstancesOutcome.Copied
        val secondPaste = store.pasteInstances(entry.id, page, clipboard) as DocumentStore.CopyInstancesOutcome.Copied
        assertNull(firstPaste.paletteProblem)
        assertNull(secondPaste.paletteProblem)
        val pasteRefs = firstPaste.refs + secondPaste.refs
        assertEquals(2, pasteRefs.size)
        assertTrue(pasteRefs.all { it != tach && it != copyRef && it.length == 26 })
        assertEquals(pasteRefs.size, pasteRefs.toSet().size)
        assertEquals(2, store.paletteEntries().size)
        for (ref in pasteRefs) assertNull(store.paletteOriginFor(ref))

        assertTrue(store.saveEditSession(entry.id))
        val paletteAfterPaste = store.paletteEntries()
        assertEquals(4, paletteAfterPaste.size)
        for (ref in pasteRefs) {
            assertNotNull("pasted $ref has a palette origin", store.paletteOriginFor(ref))
            assertFalse(store.paletteOriginFor(ref)!!.readOnly)
        }
        assertEquals("Tach copy 2", store.paletteOriginFor(pasteRefs[0])!!.name)
        assertEquals("Tach copy 3", store.paletteOriginFor(pasteRefs[1])!!.name)
    }

    @Test
    fun `discard undo and delete before Save leave no palette copies behind`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry

        // Discard drops queued copies with the session.
        assertNotNull(store.openEditSession(entry.id))
        val discarded = store.duplicateInstances(entry.id, page, listOf(tach))
            as DocumentStore.CopyInstancesOutcome.Copied
        assertTrue(store.paletteEntries().isEmpty())
        store.discardEditSession(entry.id)
        assertTrue(store.paletteEntries().isEmpty())
        assertNull(store.paletteOriginFor(discarded.refs.single()))

        // Undo before Save drops the undone copy's pending entry too.
        assertNotNull(store.openEditSession(entry.id))
        val undone = store.duplicateInstances(entry.id, page, listOf(tach))
            as DocumentStore.CopyInstancesOutcome.Copied
        assertNotNull(store.undoEditSession(entry.id))
        assertTrue(store.saveEditSession(entry.id))
        assertTrue("undo-before-save copy never reaches Your gauges", store.paletteEntries().isEmpty())
        assertNull(store.paletteOriginFor(undone.refs.single()))

        // Deleting a copy before Save tombstones the doc and skips its palette entry.
        val deleted = store.duplicateInstances(entry.id, page, listOf(tach))
            as DocumentStore.CopyInstancesOutcome.Copied
        val deletedRef = deleted.refs.single()
        assertTrue(store.deleteInstances(entry.id, page, listOf(deletedRef)) is DocumentStore.DeleteInstancesOutcome.Deleted)
        assertTrue(store.saveEditSession(entry.id))
        assertTrue("delete-before-save copy never reaches Your gauges", store.paletteEntries().isEmpty())
        assertNull(store.paletteOriginFor(deletedRef))
    }

    @Test
    fun `deleting a dashboard entry drops its pending palette copies`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        assertNotNull(store.openEditSession(entry.id))
        val duplicated = store.duplicateInstances(entry.id, page, listOf(tach))
            as DocumentStore.CopyInstancesOutcome.Copied
        assertTrue(store.paletteEntries().isEmpty())
        assertTrue(store.deleteForUndo(entry.id) is DeleteResult.Ok)
        assertTrue("entry deletion clears queued palette copies", store.paletteEntries().isEmpty())
        assertNull(store.paletteOriginFor(duplicated.refs.single()))
    }

    @Test
    fun `a copy saved to Your gauges then deleted from the dashboard keeps its palette entry`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        assertNotNull(store.openEditSession(entry.id))
        val duplicated = store.duplicateInstances(entry.id, page, listOf(tach))
            as DocumentStore.CopyInstancesOutcome.Copied
        val copyRef = duplicated.refs.single()
        assertTrue(store.saveEditSession(entry.id))
        assertNotNull(store.paletteOriginFor(copyRef))

        val deleted = store.deleteInstances(entry.id, page, listOf(copyRef))
        assertTrue(deleted is DocumentStore.DeleteInstancesOutcome.Deleted)
        assertNotNull("palette copy survives dashboard delete", store.paletteOriginFor(copyRef))
        assertTrue(store.saveEditSession(entry.id))
        assertNull(store.gaugeDocument(entry.id, copyRef))
        assertNotNull("palette copy still survives after the deleting Save", store.paletteOriginFor(copyRef))
    }

    @Test
    fun `session wrappers cover reorder attributes overrides layout locks and delete`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        assertNotNull(store.openEditSession(entry.id))

        assertTrue(store.canMoveInstances(entry.id, page, listOf("fixture-trim"), dev.gyattodash.decoder.ZOrderCommand.BringForward))
        assertNotNull(store.reorderInstances(entry.id, page, listOf("fixture-trim"), dev.gyattodash.decoder.ZOrderCommand.BringForward))

        val source = store.gaugeDocument(entry.id, "fixture-boost")!!
        val pasted = store.pasteGaugeAttributes(entry.id, listOf("fixture-trim", "missing"), source, dev.gyattodash.decoder.AttributeSubset.Data)
        assertNotNull(pasted)
        assertEquals(1, pasted!!.changed)

        // Put an override on tach then clear it through the wrapper.
        store.patchDash(
            entry.id,
            JsonObject(
                mapOf(
                    "pages" to JsonObject(
                        mapOf(page to JsonObject(mapOf(tach to JsonObject(mapOf("channel" to JsonPrimitive("fuelTankLevel")))))),
                    ),
                ),
            ).toString(),
        )
        assertNotNull(store.clearInstanceOverrides(entry.id, page, tach))

        val rects = mapOf(tach to JsonObject(mapOf("x" to JsonPrimitive(0.1), "y" to JsonPrimitive(0.2), "w" to JsonPrimitive(0.3), "h" to JsonPrimitive(0.4))))
        assertNotNull(store.applyLayouts(entry.id, page, rects))
        assertNotNull(store.resetInstanceLayout(entry.id, page, tach))

        assertNotNull(store.setLocked(entry.id, page, listOf(tach), true))
        assertTrue(store.isInstanceLocked(entry.id, page, tach))
        assertTrue(dev.gyattodash.decoder.PlacementLocks.key(page, tach) in store.editSessionState(entry.id)!!.lockedKeys)

        // Group requires a matching channel; the fixture's tach and boost differ.
        val selected = store.selectionGroupState(entry.id, page, listOf(tach, "fixture-boost"))!!
        assertFalse(selected.canGroup)
        assertNotNull(selected.hint)
        assertTrue(store.groupSelected(entry.id, page, listOf(tach, "fixture-boost"), tach) is DocumentStore.GroupSelectedOutcome.Refused)
        assertNull(store.ungroupSelected(entry.id, page, listOf(tach)))

        val deleted = store.deleteInstances(entry.id, page, listOf(tach))
        assertTrue(deleted is DocumentStore.DeleteInstancesOutcome.Deleted)
        deleted as DocumentStore.DeleteInstancesOutcome.Deleted
        assertEquals(listOf(tach), deleted.refs)
        assertEquals(listOf(tach), deleted.gaugeIds)
        assertFalse(dev.gyattodash.decoder.PlacementLocks.key(page, tach) in deleted.state.lockedKeys)
    }
}
