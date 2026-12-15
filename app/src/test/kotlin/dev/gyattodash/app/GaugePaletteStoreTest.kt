package dev.gyattodash.app

import dev.gyattodash.decoder.DocumentStore
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The app-facing half of the gauge palette (issue #65): the library lives at
 * an app-level `gauges/` directory beside the dashboards root, the store's
 * wrapper reaches it, and Add routes through the buffered session so the dash
 * files stay byte-unchanged until Save.
 */
class GaugePaletteStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun importedStore(): Pair<LibraryStore, File> {
        val root = tmp.newFolder("library")
        val store = LibraryStore(root)
        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)
        return store to root
    }

    @Test
    fun `the palette is a sibling of the dashboards root and survives a reopen`() {
        val (store, root) = importedStore()
        val gauge = GaugeFiles.starter("digital-readout")!!

        val saved = store.saveGaugeToPalette(gauge, "AFR Readout")
        assertTrue(saved is GaugeLibrary.Outcome.Ok)

        // Beside the dashboards, never inside one (an entry scan must not see
        // the palette as documents).
        val paletteRoot = File(root.parentFile, "gauges")
        assertEquals(1, paletteRoot.listFiles()!!.size)
        assertFalse(File(root, "gauges").exists())

        // A fresh store over the same files reads the same palette.
        val reopened = LibraryStore(root)
        assertEquals("AFR Readout", reopened.paletteEntries().single().name)
        assertNotNull(reopened.gaugePalette.entryForGauge(GaugeFiles.id(gauge)!!))
    }

    @Test
    fun `adding through the app store is one undo step and discard drops it`() {
        val (store, root) = importedStore()
        val entry = store.entries().single()
        val dashBefore = File(root, "${entry.id}/dash.json").readBytes()
        val gaugeBefore = File(root, "${entry.id}/gauges").listFiles()!!.size
        assertNotNull(store.openEditSession(entry.id))

        val starter = GaugeFiles.starter("analog-dial")!!
        val added = store.addGaugeToSession(entry.id, "page-main", starter)
            as DocumentStore.AddGaugeOutcome.Added
        assertTrue(store.editSessionState(entry.id)!!.dirty)
        assertTrue(store.editSessionState(entry.id)!!.canUndo)
        // The add is one undo step: one undo removes the document and its
        // instance, and there is nothing earlier to undo.
        store.undoEditSession(entry.id)
        assertFalse(store.editSessionState(entry.id)!!.canUndo)
        store.redoEditSession(entry.id)

        store.discardEditSession(entry.id)
        assertTrue(File(root, "${entry.id}/dash.json").readBytes().contentEquals(dashBefore))
        assertEquals(gaugeBefore, File(root, "${entry.id}/gauges").listFiles()!!.size)
        assertFalse(File(root, "${entry.id}/gauges/${added.gaugeId}.json").isFile)
    }

    @Test
    fun `saving an added gauge writes it and the app-level save flow sees it`() {
        val (store, root) = importedStore()
        val entry = store.entries().single()
        assertNotNull(store.openEditSession(entry.id))
        val starter = GaugeFiles.starter("tach")!!
        val added = store.addGaugeToSession(entry.id, "page-main", starter)
            as DocumentStore.AddGaugeOutcome.Added

        assertTrue(store.saveEditSession(entry.id))
        assertTrue(File(root, "${entry.id}/gauges/${added.gaugeId}.json").isFile)
        assertNotNull(store.gaugeDocument(entry.id, added.gaugeId))
        // Save to palette works on the document the editor sees.
        val document = store.gaugeDocument(entry.id, added.gaugeId)!!
        val saved = store.saveGaugeToPalette(document, "Saved Tach")
        assertTrue(saved is GaugeLibrary.Outcome.Ok)
        assertEquals("saved-tach", (saved as GaugeLibrary.Outcome.Ok).entry.id)
    }
}
