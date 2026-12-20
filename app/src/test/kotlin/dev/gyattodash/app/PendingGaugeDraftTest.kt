package dev.gyattodash.app

import androidx.compose.runtime.saveable.SaverScope
import dev.gyattodash.decoder.DocumentStore
import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.PaletteDraft
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
 * Issue #146's Edit with AI return-to-editor and pending-draft contracts:
 * authoring launch/result routing and lineage, preview confirm labels/actions,
 * pending identity/name normalization, Done/Back exit plans, and the
 * palette-transient vs dashboard-edit-session Apply paths (including the
 * factory fork-on-first-edit rule).
 */
class PendingGaugeDraftTest {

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

    private fun importedStore(): LibraryStore {
        val store = LibraryStore(tmp.newFolder("library"))
        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)
        return store
    }

    // -- pending identity, name and exit transitions ---------------------------

    @Test
    fun `normalizing a pending draft preserves the gauge document id and applies the confirmed name`() {
        val original = GaugeFiles.starter("tach")!!
        val originalId = GaugeFiles.id(original)!!
        val revised = GaugeFiles.withName(
            GaugeEdits.withUnits(original, "rpm x1000"),
            "AI Suggested Name",
        )
        val pending = PendingGaugeDrafts.normalize(
            documentJson = revised.toString(),
            gaugeId = originalId,
            name = "  Preview Confirmed  ",
        )
        assertNotNull(pending)
        pending!!
        assertEquals(originalId, pending.gaugeId)
        assertEquals("Preview Confirmed", pending.name)
        val restored = Json.parseToJsonElement(pending.documentJson) as JsonObject
        assertEquals(originalId, GaugeFiles.id(restored))
        assertEquals("Preview Confirmed", GaugeFiles.name(restored))
        assertEquals("rpm x1000", GaugeEdits.facts(restored).units)
        assertEquals("tach", GaugeFiles.rendererId(restored))

        // A blank confirmed name keeps the document's own name.
        val noName = PendingGaugeDrafts.normalize(revised.toString(), originalId, "   ")!!
        assertEquals("AI Suggested Name", noName.name)
        assertNull(PendingGaugeDrafts.normalize("not json", originalId, "Name"))
        assertNull(PendingGaugeDrafts.normalize(revised.toString(), "  ", "Name"))
    }

    @Test
    fun `a returned authoring document becomes a pending draft and can be re-normalized to a fork copy`() {
        val original = GaugeFiles.starter("digital-readout")!!
        val returnedDoc = GaugeFiles.withName(original, "AI Returned")
        val returned = AuthoringEditorReturn(returnedDoc.toString(), "Use This Name")
        val pending = PendingGaugeDrafts.fromAuthoringResult(
            originalGaugeId = GaugeFiles.id(original)!!,
            result = returned,
        )!!
        assertEquals(GaugeFiles.id(original), pending.gaugeId)
        assertEquals("Use This Name", pending.name)
        assertEquals("Use This Name", GaugeFiles.name(Json.parseToJsonElement(pending.documentJson) as JsonObject))

        val forked = PendingGaugeDrafts.renormalizeFor(pending, "fork-copy-id")!!
        assertEquals("fork-copy-id", forked.gaugeId)
        assertEquals("Use This Name", forked.name)
        val forkedDoc = Json.parseToJsonElement(forked.documentJson) as JsonObject
        assertEquals("fork-copy-id", GaugeFiles.id(forkedDoc))
        assertEquals("Use This Name", GaugeFiles.name(forkedDoc))
        assertNull(PendingGaugeDrafts.renormalizeFor(pending, " "))

        // An unreadable or invalid returned document never becomes a pending draft.
        assertNull(PendingGaugeDrafts.fromAuthoringResult(GaugeFiles.id(original)!!, AuthoringEditorReturn("not json")))
        assertNull(
            PendingGaugeDrafts.fromAuthoringResult(
                GaugeFiles.id(original)!!,
                AuthoringEditorReturn("{\"schema_version\":2,\"id\":\"g\",\"name\":\"Broken\"}", "Name"),
            ),
        )
    }

    @Test
    fun `done commits a pending draft then exits while back discards it`() {
        val pending = PendingGaugeDraft("{}", "g1", "Gauge")
        assertEquals(PendingExitPlan.ExitImmediately, pendingExitPlan(null, done = true))
        assertEquals(PendingExitPlan.ExitImmediately, pendingExitPlan(null, done = false))
        assertEquals(PendingExitPlan.ApplyThenExit(pending), pendingExitPlan(pending, done = true))
        assertEquals(PendingExitPlan.DiscardThenExit(pending), pendingExitPlan(pending, done = false))
    }

    // -- authoring return-mode routing, lineage and result contract -----------

    @Test
    fun `return-to-editor confirm reads Use in editor and routes without a palette add`() {
        val normal = AuthoringReturn.previewContract(returnToEditor = false)
        assertEquals("Add to library", normal.confirmLabel)
        assertEquals(AuthoringChat.PREVIEW_ACTION_ADD_TO_LIBRARY, normal.action)

        val returned = AuthoringReturn.previewContract(returnToEditor = true)
        assertEquals("Use in editor", returned.confirmLabel)
        assertEquals("use_in_editor", returned.action)

        assertEquals(
            AuthoringPreviewOutcome.AddToLibrary,
            AuthoringReturn.outcomeFor(
                resultOk = true,
                returnedAction = AuthoringChat.PREVIEW_ACTION_ADD_TO_LIBRARY,
                returnToEditor = false,
            ),
        )
        assertEquals(
            AuthoringPreviewOutcome.UseInEditor,
            AuthoringReturn.outcomeFor(
                resultOk = true,
                returnedAction = AuthoringReturn.USE_IN_EDITOR_ACTION,
                returnToEditor = true,
            ),
        )
        // The two confirm contracts never cross: a mismatched action is a cancel.
        assertEquals(
            AuthoringPreviewOutcome.Cancelled,
            AuthoringReturn.outcomeFor(
                resultOk = true,
                returnedAction = AuthoringReturn.USE_IN_EDITOR_ACTION,
                returnToEditor = false,
            ),
        )
        assertEquals(
            AuthoringPreviewOutcome.Cancelled,
            AuthoringReturn.outcomeFor(
                resultOk = true,
                returnedAction = AuthoringChat.PREVIEW_ACTION_ADD_TO_LIBRARY,
                returnToEditor = true,
            ),
        )
        assertEquals(
            AuthoringPreviewOutcome.Cancelled,
            AuthoringReturn.outcomeFor(
                resultOk = false,
                returnedAction = AuthoringReturn.USE_IN_EDITOR_ACTION,
                returnToEditor = true,
            ),
        )
        assertTrue(AuthoringReturn.cancelledNotice(true).contains("unchanged"))
        assertTrue(AuthoringReturn.cancelledNotice(false).contains("nothing was added"))
        assertEquals(
            "Returned \"Oil Dial\" to the gauge editor.",
            AuthoringReturn.acceptedNotice("Oil Dial", returnToEditor = true),
        )
        assertEquals(
            "Added \"Oil Dial\" to Your gauges.",
            AuthoringReturn.acceptedNotice("Oil Dial", returnToEditor = false),
        )
        val returnPrompt = AuthoringReturn.previewPromptNotice("Oil Dial", returnToEditor = true)
        assertTrue(returnPrompt.contains("Use in editor"))
        assertTrue(returnPrompt.contains("gauge editor"))
        assertFalse(returnPrompt.contains("Add to library"))
        val libraryPrompt = AuthoringReturn.previewPromptNotice("Oil Dial", returnToEditor = false)
        assertTrue(libraryPrompt.contains("Opening the preview —"))
        assertTrue(libraryPrompt.contains("Add to library"))
        assertTrue(libraryPrompt.contains("add it"))
        assertFalse(libraryPrompt.contains("Use in editor"))
        assertFalse(libraryPrompt.contains("Opening the preview -"))
    }

    @Test
    fun `authoring launch parses the return-to-editor flag and result parsing rejects cancels`() {
        val launch = parseAuthoringLaunch(
            conversationId = null,
            targetKindWire = "gauge",
            entryId = null,
            entryName = "Oil Dial",
            currentDesignJson = "{\"schema_version\":2}",
            startNewChat = false,
            returnToEditor = true,
        )
        assertTrue(launch.openChat)
        assertTrue(launch.returnToEditor)
        assertEquals(ConversationTargetKind.GAUGE, launch.target.kind)
        assertNull(launch.target.linkedEntryId)
        assertEquals("Oil Dial", launch.target.linkedName)
        assertEquals("{\"schema_version\":2}", launch.target.currentDesignJson)

        val normal = parseAuthoringLaunch(
            conversationId = null,
            targetKindWire = "gauge",
            entryId = "palette-1",
            entryName = "Saved",
            currentDesignJson = "{}",
            startNewChat = false,
        )
        assertFalse(normal.returnToEditor)
        assertEquals("palette-1", normal.target.linkedEntryId)

        assertNull(AuthoringReturn.parseResult(ok = false, gaugeJson = "{}", chosenName = "Name"))
        assertNull(AuthoringReturn.parseResult(ok = true, gaugeJson = "  ", chosenName = "Name"))
        val result = AuthoringReturn.parseResult(
            ok = true,
            gaugeJson = "{\"name\":\"X\"}",
            chosenName = "  Chosen  ",
        )!!
        assertEquals("{\"name\":\"X\"}", result.gaugeJson)
        assertEquals("Chosen", result.chosenName)
    }

    @Test
    fun `return-mode accept revises the current design without binding a new palette entry`() {
        val initial = ConversationTarget(
            kind = ConversationTargetKind.GAUGE,
            linkedEntryId = null,
            linkedName = "Oil Dial",
            currentDesignJson = "{\"name\":\"Oil Dial\"}",
        )
        val revised = AuthoringLineage.reviseInEditor(
            existing = initial,
            kind = ConversationTargetKind.GAUGE,
            designJson = "{\"name\":\"Oil Dial v2\"}",
            name = "Oil Dial v2",
        )
        assertEquals(ConversationTargetKind.GAUGE, revised.kind)
        assertNull(revised.linkedEntryId)
        assertEquals("Oil Dial v2", revised.linkedName)
        assertEquals("{\"name\":\"Oil Dial v2\"}", revised.currentDesignJson)
        // An existing linked entry id stays as it was; no new entry id is minted.
        val linked = AuthoringLineage.reviseInEditor(
            existing = initial.copy(linkedEntryId = "entry-1"),
            kind = ConversationTargetKind.GAUGE,
            designJson = "{\"name\":\"v2\"}",
        )
        assertEquals("entry-1", linked.linkedEntryId)
        assertEquals("{\"name\":\"v2\"}", linked.currentDesignJson)
    }

    // -- palette transient vs dashboard edit-session apply --------------------

    @Test
    fun `applying a pending draft to the palette transient copy updates only the draft`() {
        val source = GaugeFiles.starter("tach")!!
        val id = GaugeFiles.id(source)!!
        val draft = PaletteDraft.of(source)
        val pending = PendingGaugeDrafts.normalize(
            GaugeFiles.withName(source, "AI Suggested").toString(),
            id,
            "AI Confirmed",
        )!!
        val result = PendingGaugeDrafts.applyToPaletteDraft(draft, pending)
        assertTrue("got $result", result is PaletteDraft.Result.Edited)
        result as PaletteDraft.Result.Edited
        assertFalse(draft.edited)
        assertEquals(source, draft.source)
        assertEquals(source, draft.document)
        assertTrue(result.draft.edited)
        assertEquals(source, result.draft.source)
        assertEquals(id, GaugeFiles.id(result.draft.document))
        assertEquals("AI Confirmed", GaugeFiles.name(result.draft.document))
    }

    @Test
    fun `a factory-origin palette transient pending apply still mints an ordinary user id`() {
        val base = GaugeFiles.starter("tach")!!
        val factoryId = GaugeLibrary.FACTORY_ID_PREFIX + "0000000000000000"
        assertEquals(26, factoryId.length)
        val source = GaugeFiles.withId(base, factoryId)
        val draft = PaletteDraft.of(source)
        val pending = PendingGaugeDrafts.normalize(
            GaugeFiles.withName(source, "Edited Factory").toString(),
            factoryId,
            "Edited Factory",
        )!!
        val result = PendingGaugeDrafts.applyToPaletteDraft(draft, pending)
            as PaletteDraft.Result.Edited
        assertTrue(result.draft.edited)
        assertEquals(source, result.draft.source)
        val newId = GaugeFiles.id(result.draft.document)!!
        assertNotEquals(factoryId, newId)
        assertFalse(newId.startsWith(GaugeLibrary.FACTORY_ID_PREFIX))
        assertEquals("Edited Factory", GaugeFiles.name(result.draft.document))
    }

    @Test
    fun `applying an invalid pending draft to the palette copy is refused and leaves it unchanged`() {
        val source = GaugeFiles.starter("tach")!!
        val draft = PaletteDraft.of(source)
        val invalid = PendingGaugeDrafts.normalize(
            "{\"schema_version\":2,\"id\":\"x\",\"name\":\"Broken\"}",
            GaugeFiles.id(source)!!,
            "Broken",
        )!!
        val result = PendingGaugeDrafts.applyToPaletteDraft(draft, invalid)
        assertTrue("got $result", result is PaletteDraft.Result.Refused)
        assertFalse(draft.edited)
        assertEquals(source, draft.document)
    }

    @Test
    fun `dashboard pending apply commits one buffered undoable action and writes no palette entry`() {
        val store = importedStore()
        val entry = store.entries().single()
        val original = store.gaugeDocument(entry.id, "fixture-tach")!!
        val revised = GaugeEdits.withUnits(
            GaugeFiles.withName(original, "AI Tach"),
            "rpm x1000",
        )
        val pending = PendingGaugeDrafts.normalize(
            revised.toString(),
            "fixture-tach",
            "AI Tach Confirmed",
        )!!
        assertNotNull(store.openEditSession(entry.id))
        val result = applyPendingGaugeDraftToDashboard(
            store,
            entry.id,
            "fixture-tach",
            pending,
        )
        assertTrue("got $result", result is PendingGaugeApplyResult.Applied)
        result as PendingGaugeApplyResult.Applied
        assertEquals("fixture-tach", result.gaugeId)
        assertFalse(result.forked)
        assertTrue(result.state!!.dirty)
        assertTrue(result.state!!.canUndo)
        assertTrue("no palette entry is created by Edit with AI", store.paletteEntries().isEmpty())
        val buffered = store.gaugeDocument(entry.id, "fixture-tach")!!
        assertEquals("fixture-tach", GaugeFiles.id(buffered))
        assertEquals("AI Tach Confirmed", GaugeFiles.name(buffered))
        assertEquals("rpm x1000", GaugeEdits.facts(buffered).units)

        // The apply is exactly one undo step; undoing restores the original buffer.
        assertNotNull(store.undoEditSession(entry.id))
        val restored = store.gaugeDocument(entry.id, "fixture-tach")!!
        assertEquals(GaugeFiles.name(original), GaugeFiles.name(restored))
        assertEquals(GaugeEdits.facts(original).units, GaugeEdits.facts(restored).units)
        val undone = store.editSessionState(entry.id)!!
        assertFalse(undone.dirty)
        assertFalse(undone.canUndo)
    }

    @Test
    fun `a refused dashboard pending apply changes nothing and adds no undo step`() {
        val store = importedStore()
        val entry = store.entries().single()
        val original = store.gaugeDocument(entry.id, "fixture-tach")!!
        assertNotNull(store.openEditSession(entry.id))
        val invalid = PendingGaugeDrafts.normalize(
            "{\"schema_version\":2,\"id\":\"fixture-tach\",\"name\":\"Broken\"}",
            "fixture-tach",
            "Broken",
        )!!
        val result = applyPendingGaugeDraftToDashboard(store, entry.id, "fixture-tach", invalid)
        assertTrue("got $result", result is PendingGaugeApplyResult.Refused)
        assertFalse(store.editSessionState(entry.id)!!.canUndo)
        assertEquals(original, store.gaugeDocument(entry.id, "fixture-tach"))
        assertTrue(store.paletteEntries().isEmpty())
    }

    @Test
    fun `a pending dashboard apply without an open edit session is refused and writes nothing`() {
        val store = importedStore()
        val entry = store.entries().single()
        val original = store.gaugeDocument(entry.id, "fixture-tach")!!
        val pending = PendingGaugeDrafts.normalize(
            GaugeFiles.withName(original, "AI Tach").toString(),
            "fixture-tach",
            "AI Tach",
        )!!
        assertNull(store.editSessionState(entry.id))
        val result = applyPendingGaugeDraftToDashboard(store, entry.id, "fixture-tach", pending)
        assertTrue("got $result", result is PendingGaugeApplyResult.Refused)
        assertTrue(
            (result as PendingGaugeApplyResult.Refused).message.contains("edit surface"),
        )
        // Nothing was written directly to the disk document and no palette entry appeared.
        assertEquals(original, store.gaugeDocument(entry.id, "fixture-tach"))
        assertTrue(store.paletteEntries().isEmpty())

        // The same guard covers a factory placement after its session was closed:
        // no fork/palette copy is created by a sessionless pending apply.
        val factoryStore = LibraryStore(tmp.newFolder("factory-no-session"))
        assertTrue(factoryStore.importText(fixtureText()) is ImportResult.Ok)
        assertTrue(factoryStore.seedFactoryGauges(factorySources()).refused.isEmpty())
        val factoryEntry = factoryStore.entries().single()
        val coolant = factoryStore.factoryPaletteEntries().first { it.name == "Coolant" }
        assertNotNull(factoryStore.openEditSession(factoryEntry.id))
        val added = factoryStore.addGaugeToSession(
            factoryEntry.id,
            "page-main",
            coolant.document,
        ) as DocumentStore.AddGaugeOutcome.Added
        factoryStore.discardEditSession(factoryEntry.id)
        val userCopiesBefore = factoryStore.paletteEntries().count { !it.readOnly }
        val factoryPending = PendingGaugeDrafts.normalize(
            GaugeFiles.withName(coolant.document, "AI Coolant").toString(),
            added.gaugeId,
            "AI Coolant",
        )!!
        val factoryResult = applyPendingGaugeDraftToDashboard(
            factoryStore,
            factoryEntry.id,
            added.gaugeId,
            factoryPending,
        )
        assertTrue("got $factoryResult", factoryResult is PendingGaugeApplyResult.Refused)
        assertEquals(userCopiesBefore, factoryStore.paletteEntries().count { !it.readOnly })
        assertTrue(factoryStore.isFactoryGauge(added.gaugeId))
    }

    @Test
    fun `the palette transient editor session saver round-trips its edited draft without writing a library`() {
        val source = GaugeFiles.withName(GaugeFiles.starter("tach")!!, "Source")
        val draft = PaletteDraft.of(source)
        val edited = (draft.withUnits("rpm") as PaletteDraft.Result.Edited).draft
        val session = PaletteEditSession(
            key = "entry:saved-tach",
            title = "Source",
            draft = edited,
        )
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        val saved = with(PaletteEditSessionSaver) { with(scope) { save(session) } }
        assertNotNull(saved)
        val restored = PaletteEditSessionSaver.restore(saved!!)
        assertNotNull(restored)
        restored!!
        assertEquals("entry:saved-tach", restored.key)
        assertEquals("Source", restored.title)
        assertEquals(source, restored.draft.source)
        assertEquals(edited.document, restored.draft.document)
        assertTrue(restored.draft.edited)
        assertNull(PaletteEditSessionSaver.restore(emptyList<Any>()))
    }

    @Test
    fun `a factory placement forks into an editable copy in the same undoable action and applies the revision there`() {
        val store = LibraryStore(tmp.newFolder("factory-library"))
        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)
        val report = store.seedFactoryGauges(factorySources())
        assertTrue("refused: ${report.refused}", report.refused.isEmpty())
        val entry = store.entries().single()
        val coolant = store.factoryPaletteEntries().first { it.name == "Coolant" }
        assertNotNull(store.openEditSession(entry.id))
        val added = store.addGaugeToSession(entry.id, "page-main", coolant.document)
            as DocumentStore.AddGaugeOutcome.Added
        val factoryId = added.gaugeId
        assertTrue(store.isFactoryGauge(factoryId))
        val factoryCopyCount = store.paletteEntries().count { !it.readOnly }

        val revised = GaugeFiles.withName(coolant.document, "AI Coolant")
        val pending = PendingGaugeDrafts.normalize(
            revised.toString(),
            factoryId,
            "AI Coolant Confirmed",
        )!!
        val serialBeforeApply = store.editSessionState(entry.id)!!.serial
        val result = applyPendingGaugeDraftToDashboard(store, entry.id, factoryId, pending)
        assertEquals(
            "fork plus revision is exactly one edit-session action",
            serialBeforeApply + 1,
            store.editSessionState(entry.id)!!.serial,
        )
        assertTrue("got $result", result is PendingGaugeApplyResult.Applied)
        result as PendingGaugeApplyResult.Applied
        assertTrue(result.forked)
        assertNotEquals(factoryId, result.gaugeId)
        assertFalse(store.isFactoryGauge(result.gaugeId))
        assertTrue(store.isFactoryGauge(factoryId))
        val copy = store.gaugeDocument(entry.id, result.gaugeId)!!
        assertEquals(result.gaugeId, GaugeFiles.id(copy))
        assertEquals("AI Coolant Confirmed", GaugeFiles.name(copy))
        // The factory fork's copy entry is the only new palette entry; Edit with
        // AI created no extra/overwriting entry of its own.
        assertEquals(factoryCopyCount + 1, store.paletteEntries().count { !it.readOnly })
        assertFalse(store.paletteEntries().any { it.name == "AI Coolant Confirmed" })
        assertTrue(store.editSessionState(entry.id)!!.dirty)
        assertTrue(store.editSessionState(entry.id)!!.canUndo)

        // A direct store replace still refuses the factory placement.
        assertTrue(
            store.replaceGaugeDocument(entry.id, factoryId, revised) is GaugeEdits.Outcome.Refused,
        )

        // One undo reverses the whole fork + revision action (the earlier add
        // placement action stays on the history underneath it).
        assertNotNull(store.undoEditSession(entry.id))
        assertNotNull(store.gaugeDocument(entry.id, factoryId))
        assertNull(store.gaugeDocument(entry.id, result.gaugeId))
        assertTrue(store.editSessionState(entry.id)!!.canUndo)
    }
}
