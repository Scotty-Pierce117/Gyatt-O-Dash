package dev.gyattodash.app

import dev.gyattodash.decoder.DocumentStore
import dev.gyattodash.decoder.GaugeEdits
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Interactive gauge-editor writes (B16): the first edit of a factory-placed
 * gauge forks and applies the edit in one buffered undoable action.
 */
class GaugeEditorWriteTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun factorySources(): Map<String, String> {
        val dir = File(System.getProperty("factory.gauges") ?: "src/main/assets/factory-gauges")
        assertTrue("factory gauge asset directory missing: $dir", dir.isDirectory)
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".ltgauge") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue(files.isNotEmpty())
        return files.associate { it.name to it.readText(Charsets.UTF_8) }
    }

    @Test
    fun `first interactive edit on a factory placement forks and edits in one undo action`() {
        val store = LibraryStore(tmp.newFolder("factory-write"))
        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)
        val report = store.seedFactoryGauges(factorySources())
        assertTrue("refused: ${report.refused}", report.refused.isEmpty())
        val entry = store.entries().single()
        val factory = store.factoryPaletteEntries().first { it.name == "AFR Label" }
        assertNotNull(store.openEditSession(entry.id))
        val added = store.addGaugeToSession(entry.id, "page-main", factory.document)
            as DocumentStore.AddGaugeOutcome.Added
        val factoryId = added.gaugeId
        assertTrue(store.isFactoryGauge(factoryId))
        val copiesBefore = store.paletteEntries().count { !it.readOnly }
        val serialBefore = store.editSessionState(entry.id)!!.serial

        val result = runGaugeEditorWriteToDashboard(store, entry.id, factoryId) { target ->
            assertNotEquals(factoryId, target)
            val outcome = store.setGaugeLabelTypography(
                entry.id,
                target,
                GaugeEdits.LabelTypography(text = "AFR2"),
            )
            assertTrue("edit outcome: $outcome", outcome is GaugeEdits.Outcome.Written)
        }

        assertEquals(
            "fork plus edit is exactly one edit-session action",
            serialBefore + 1,
            store.editSessionState(entry.id)!!.serial,
        )
        assertTrue(result.applied)
        assertTrue(result.forked)
        val forkId = result.gaugeId!!
        assertNotEquals(factoryId, forkId)
        assertFalse(store.isFactoryGauge(forkId))
        assertEquals("AFR2", store.gaugeDocument(entry.id, forkId)?.let(GaugeEdits::facts)?.label?.text)
        val dash = store.editSessionState(entry.id)!!.dashJson
        assertTrue(dash.contains(forkId))
        assertFalse(dash.contains("\"$factoryId\""))
        assertEquals(copiesBefore + 1, store.paletteEntries().count { !it.readOnly })

        // One undo reverses both the fork and the edit.
        assertNotNull(store.undoEditSession(entry.id))
        assertNotNull(store.gaugeDocument(entry.id, factoryId))
        assertNull(store.gaugeDocument(entry.id, forkId))
        assertTrue(store.editSessionState(entry.id)!!.dashJson.contains(factoryId))
    }

    @Test
    fun `non-factory interactive edit stays one action without forking`() {
        val store = LibraryStore(tmp.newFolder("user-write"))
        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)
        val entry = store.entries().single()
        assertNotNull(store.openEditSession(entry.id))
        val serialBefore = store.editSessionState(entry.id)!!.serial

        val result = runGaugeEditorWriteToDashboard(store, entry.id, "fixture-tach") { target ->
            assertEquals("fixture-tach", target)
            assertTrue(
                store.setGaugeUnits(entry.id, target, "kN") is GaugeEdits.Outcome.Written,
            )
        }

        assertEquals(serialBefore + 1, store.editSessionState(entry.id)!!.serial)
        assertTrue(result.applied)
        assertFalse(result.forked)
        assertEquals("fixture-tach", result.gaugeId)
        assertEquals("kN", store.gaugeFacts(entry.id, "fixture-tach")?.units)
    }

    @Test
    fun `interactive edit without an open edit session refuses cleanly`() {
        val store = LibraryStore(tmp.newFolder("no-session-write"))
        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)
        val entry = store.entries().single()
        var edited = false

        val result = runGaugeEditorWriteToDashboard(store, entry.id, "fixture-tach") {
            edited = true
        }

        assertFalse(result.applied)
        assertFalse(edited)
        assertNotNull(result.refusal)
        assertTrue(result.refusal!!.contains("edit surface", ignoreCase = true))
    }
}
