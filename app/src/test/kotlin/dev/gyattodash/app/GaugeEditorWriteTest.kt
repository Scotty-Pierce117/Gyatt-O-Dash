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
            outcome is GaugeEdits.Outcome.Written
        }

        assertEquals(
            "fork plus edit is exactly one edit-session action",
            serialBefore + 1,
            store.editSessionState(entry.id)!!.serial,
        )
        assertTrue(result.applied)
        assertTrue(result.forked)
        assertEquals(GaugeEditorWriteOutcome.APPLIED, result.outcome)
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
            val outcome = store.setGaugeUnits(entry.id, target, "kN")
            assertTrue(outcome is GaugeEdits.Outcome.Written)
            outcome is GaugeEdits.Outcome.Written
        }

        assertEquals(serialBefore + 1, store.editSessionState(entry.id)!!.serial)
        assertTrue(result.applied)
        assertFalse(result.forked)
        assertEquals(GaugeEditorWriteOutcome.APPLIED, result.outcome)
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
            true
        }

        assertFalse(result.applied)
        assertFalse(edited)
        assertNotNull(result.refusal)
        assertEquals(GaugeEditorWriteOutcome.REFUSED, result.outcome)
        assertTrue(result.refusal!!.contains("edit surface", ignoreCase = true))
    }

    @Test
    fun `refused first interactive edit on a factory placement rolls back the fork`() {
        val store = LibraryStore(tmp.newFolder("factory-refusal"))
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
        val dashBefore = store.editSessionState(entry.id)!!.dashJson
        var attemptedTarget: String? = null
        var refusalMessage: String? = null

        val result = runGaugeEditorWriteToDashboard(store, entry.id, factoryId) { target ->
            attemptedTarget = target
            val outcome = store.setGaugeLabelTypography(
                entry.id,
                target,
                GaugeEdits.LabelTypography(text = "   "),
            )
            refusalMessage = (outcome as? GaugeEdits.Outcome.Refused)?.message
            outcome is GaugeEdits.Outcome.Written
        }

        assertFalse(result.applied)
        assertFalse(result.forked)
        assertEquals(factoryId, result.gaugeId)
        assertNotNull(refusalMessage)
        assertTrue(
            refusalMessage!!,
            refusalMessage!!.contains("text", ignoreCase = true),
        )
        val target = attemptedTarget!!
        assertNotEquals(factoryId, target)
        val state = store.editSessionState(entry.id)!!
        assertEquals(
            "a refused edit records no undo step",
            serialBefore,
            state.serial,
        )
        assertEquals(
            "the placement still names the factory gauge",
            dashBefore,
            state.dashJson,
        )
        assertNotNull(store.gaugeDocument(entry.id, factoryId))
        assertNull("the fork's gauge document is gone", store.gaugeDocument(entry.id, target))
        assertEquals(
            "the fork's palette copy is removed again",
            copiesBefore,
            store.paletteEntries().count { !it.readOnly },
        )
    }

    private data class FactoryOpen(
        val store: LibraryStore,
        val entryId: String,
        val factoryId: String,
        val copiesBefore: Int,
        val serialBefore: Long,
        val dashBefore: String,
    )

    private fun openFactory(folder: String): FactoryOpen {
        val store = LibraryStore(tmp.newFolder(folder))
        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)
        val report = store.seedFactoryGauges(factorySources())
        assertTrue("refused: ${report.refused}", report.refused.isEmpty())
        val entry = store.entries().single()
        val factory = store.factoryPaletteEntries().first { it.name == "AFR Label" }
        assertNotNull(store.openEditSession(entry.id))
        val added = store.addGaugeToSession(entry.id, "page-main", factory.document)
            as DocumentStore.AddGaugeOutcome.Added
        return FactoryOpen(
            store = store,
            entryId = entry.id,
            factoryId = added.gaugeId,
            copiesBefore = store.paletteEntries().count { !it.readOnly },
            serialBefore = store.editSessionState(entry.id)!!.serial,
            dashBefore = store.editSessionState(entry.id)!!.dashJson,
        )
    }

    private fun assertNoFork(fixture: FactoryOpen, result: GaugeEditorWriteResult, target: String) {
        assertNotEquals(fixture.factoryId, target)
        assertFalse(result.applied)
        assertFalse(result.forked)
        assertEquals(fixture.factoryId, result.gaugeId)
        val state = fixture.store.editSessionState(fixture.entryId)!!
        assertEquals("no undo step is recorded", fixture.serialBefore, state.serial)
        assertEquals("the placement still names the factory gauge", fixture.dashBefore, state.dashJson)
        assertNotNull(fixture.store.gaugeDocument(fixture.entryId, fixture.factoryId))
        assertNull(
            "the fork's gauge document is gone",
            fixture.store.gaugeDocument(fixture.entryId, target),
        )
        assertEquals(
            "the fork's palette copy is removed again",
            fixture.copiesBefore,
            fixture.store.paletteEntries().count { !it.readOnly },
        )
    }

    @Test
    fun `no-op first interactive edit on a factory placement does not fork or toast`() {
        val fixture = openFactory("factory-noop")
        var attemptedTarget: String? = null

        val result = runGaugeEditorWriteToDashboard(
            fixture.store,
            fixture.entryId,
            fixture.factoryId,
        ) { target ->
            attemptedTarget = target
            true
        }

        assertNoFork(fixture, result, attemptedTarget!!)
        assertEquals(GaugeEditorWriteOutcome.UNCHANGED, result.outcome)
    }

    @Test
    fun `store write reporting Written without a document change does not fork a factory gauge`() {
        val fixture = openFactory("factory-written-noop")
        var attemptedTarget: String? = null

        val result = runGaugeEditorWriteToDashboard(
            fixture.store,
            fixture.entryId,
            fixture.factoryId,
        ) { target ->
            attemptedTarget = target
            val outcome = fixture.store.setGaugeAnalog(
                fixture.entryId,
                target,
                problem = { null },
                edit = { it },
            )
            outcome is GaugeEdits.Outcome.Written
        }

        assertNoFork(fixture, result, attemptedTarget!!)
        assertEquals(GaugeEditorWriteOutcome.UNCHANGED, result.outcome)
    }

    @Test
    fun `same channel pick reports unchanged and still closes the picker`() {
        val store = LibraryStore(tmp.newFolder("same-channel-pick"))
        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)
        val entry = store.entries().single()
        assertNotNull(store.openEditSession(entry.id))
        val sameChannelPatch =
            """{"pages":{"page-main":{"fixture-tach":{"channel":"RPMValue"}}}}"""
        // Set the placement override to the gauge's current channel once;
        // picking that same channel again leaves the session unchanged.
        assertTrue(store.patchDash(entry.id, sameChannelPatch) != null)
        val serialBefore = store.editSessionState(entry.id)!!.serial

        val result = runGaugeEditorWriteToDashboard(
            store,
            entry.id,
            "fixture-tach",
        ) { target ->
            assertEquals("fixture-tach", target)
            store.patchDash(entry.id, sameChannelPatch) != null
        }

        assertFalse(result.applied)
        assertFalse(result.forked)
        assertEquals(GaugeEditorWriteOutcome.UNCHANGED, result.outcome)
        assertEquals(serialBefore, store.editSessionState(entry.id)!!.serial)
        assertTrue(channelPickerClosesOn(result.outcome))
        assertTrue(channelPickerClosesOn(GaugeEditorWriteOutcome.APPLIED))
        assertFalse(channelPickerClosesOn(GaugeEditorWriteOutcome.REFUSED))
    }
}
