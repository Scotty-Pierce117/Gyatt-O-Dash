package dev.gyattodash.app

import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.EcuDefinitionsStore
import dev.gyattodash.decoder.EntryDefinitionLink
import dev.gyattodash.decoder.ExportException
import dev.gyattodash.decoder.Exports
import dev.gyattodash.decoder.PastedDashboards
import dev.gyattodash.decoder.UnresolvedBinding
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Whole-dashboard authoring's store lifecycle (issue #73), exercised against a
 * temporary library: stage stays outside the index, accept creates a new
 * phone-authored entry whose export re-bundles against the cloned manifest,
 * discard deletes, and a fresh store sweeps orphaned staging directories.
 */
class DashboardAuthoringStoreTest {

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

    private fun root(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun pastedBundle(
        name: String = "Pasted Cruiser",
        orientation: String? = "portrait",
        aspect: Double? = 1.5,
        gaugeChannel: String = "coolant",
        fallback: String = "missingFallback",
    ): String {
        val orientationField = orientation?.let { ""","orientation":"$it"""" } ?: ""
        val viewport = aspect?.let {
            ""","viewport":{"aspect":$it,"safe_insets":{"top":0,"right":0,"bottom":0,"left":0}}"""
        } ?: ""
        return """
            {
              "kind":"gdash","format_version":2,"min_reader":2,"dashboard_id":"ignored",
              "dash":{
                "schema_version":2,"name":"$name",
                "pages":[{"id":"main","name":"Main","items":[
                  {"gauge_ref":"g1","layout":{"x":0.1,"y":0.1,"w":0.4,"h":0.4}}
                ]}],
                "groups":[{
                  "id":"coolant","channel":"coolant","low_crit":10,"low_warn":20,
                  "warn":90,"crit":110,
                  "members":[{"page_id":"main","gauge_ref":"g1"}]
                }]
              },
              "gauges":[
                {"schema_version":2,"id":"g1","name":"Coolant",
                 "data":{"channel":"$gaugeChannel","fallbacks":["$fallback"],
                 "range":{"min":0,"max":280}},"renderer":{"id":"v-bar"}}
              ],
              "channels":{}
              $orientationField
              $viewport
            }
        """.trimIndent()
    }

    private fun importedSource(store: LibraryStore): LibraryEntry =
        (store.importText(fixtureText()) as ImportResult.Ok).entry

    private fun activeDefinitionId(store: LibraryStore, entry: LibraryEntry): String {
        val result = store.deriveDefinition(entry.id)
        assertTrue("expected a derived definition, got $result", result is EcuDefinitionsStore.InstallResult.Ok)
        return (result as EcuDefinitionsStore.InstallResult.Ok).definition.id
    }

    @Test
    fun `staging writes outside the index and accept indexes a new entry that exports its clone`() {
        val store = newStore()
        val source = importedSource(store)
        val activeId = activeDefinitionId(store, source)
        val sourceFixture = root(fixtureText())
        val sourceChannels = sourceFixture["channels"]!!

        val result = store.stagePasted(pastedBundle(), activeId)
        assertTrue("expected staged, got $result", result is StageResult.Ok)
        val staged = (result as StageResult.Ok).staged
        assertTrue("list of entry ids should not grow before accept", store.entries().map { it.id } == listOf(source.id))

        // Invisible to the library until accepted.
        assertEquals(listOf(source.id), store.entries().map { it.id })
        assertFalse(library.resolve("index.json").let { file ->
            file.isFile && file.readText().contains(staged.stagedId)
        })
        assertTrue(library.resolve(".staging/${staged.stagedId}/dash.json").isFile)
        // The transient entry opens on the dashboard screen read-only.
        val opened = store.open(staged.stagedId)
        assertTrue(opened is OpenResult.Ready)
        assertEquals("Pasted Cruiser", store.dashJson(staged.stagedId)!!.let { root(it).string("name") })
        assertEquals(1.5, store.baselineAspect(staged.entry), 1e-9)

        // Binding warnings are per bind: the primary resolves, so the missing
        // fallback is not a false warning.
        assertTrue("unexpected warnings: ${staged.warnings}", staged.warnings.isEmpty())

        val accepted = store.acceptStaged(staged)
        assertTrue(accepted is AcceptResult.Ok)
        val entry = (accepted as AcceptResult.Ok).entry
        assertEquals("pasted-cruiser", entry.id)
        assertEquals("Pasted Cruiser", entry.name)
        assertEquals(source.signature, entry.signature)
        assertEquals(EntryDefinitionLink(activeId, 1), entry.definitionLink)
        assertFalse(store.hasBaseline(entry.id))
        assertFalse(library.resolve(".staging/${staged.stagedId}").exists())
        assertEquals(listOf(source.id, entry.id).sorted(), store.entries().map { it.id }.sorted())
        assertNotNull(store.load(entry))

        // Export re-bundles the pasted documents against the cloned manifest.
        val exported = Bundle.parse(store.exportText(entry.id).text)
        assertEquals(entry.id, exported.dashboardId)
        assertEquals("portrait", exported.orientation)
        val exportedRoot = root(store.exportText(entry.id).text)
        assertEquals("Pasted Cruiser", exportedRoot["dash"]!!.jsonObject.string("name"))
        assertEquals(1, (exportedRoot["gauges"] as JsonArray).size)
        assertEquals(1.5, exportedRoot["viewport"]!!.jsonObject["aspect"]!!.jsonPrimitive.content.toDouble(), 1e-9)
        assertEquals(source.signature, exportedRoot["source"]!!.jsonObject.string("ini_signature"))
        // The channels block is the active definition's clone (block size/envelope and catalogue).
        assertEquals(sourceChannels.jsonObject["block_size"], exportedRoot["channels"]!!.jsonObject["block_size"])
        assertEquals(sourceChannels.jsonObject["byte_order"], exportedRoot["channels"]!!.jsonObject["byte_order"])
        assertEquals(
            Bundle.parse(fixtureText()).channels.catalogue,
            exported.channels.catalogue,
        )
        assertTrue(
            "the closure carries the pasted gauge's channel",
            exported.channels.entries.any { it.name.equals("coolant", ignoreCase = true) },
        )
        assertEquals(1, exported.gaugesJson.size)
        assertEquals("g1", root(exported.gaugesJson.single()).string("id"))
    }

    @Test
    fun `a bind resolved through its fallback does not warn while a fully unresolved bind warns once by primary`() {
        val store = newStore()
        val source = importedSource(store)
        val activeId = activeDefinitionId(store, source)

        // Primary missing, fallback resolves (coolant is in the active definition).
        val resolved = store.stagePasted(
            pastedBundle(gaugeChannel = "missingPrimary", fallback = "coolant"),
            activeId,
        )
        assertTrue("expected staged, got $resolved", resolved is StageResult.Ok)
        val resolvedStaged = (resolved as StageResult.Ok).staged
        assertTrue(
            "resolved-through-fallback must not warn: ${resolvedStaged.warnings}",
            resolvedStaged.warnings.isEmpty(),
        )

        // Primary and fallback both absent -> one warning naming the primary.
        val unresolved = store.stagePasted(
            pastedBundle(gaugeChannel = "missingPrimary", fallback = "alsoMissing"),
            activeId,
        )
        val unresolvedStaged = (unresolved as StageResult.Ok).staged
        assertEquals(
            listOf(UnresolvedBinding("Coolant", "missingPrimary")),
            unresolvedStaged.warnings,
        )
    }

    @Test
    fun `accept falls back to sensor and the phone frame when the bundle omits orientation and viewport`() {
        val store = newStore()
        val source = importedSource(store)
        val activeId = activeDefinitionId(store, source)
        val staged = (store.stagePasted(
            pastedBundle(orientation = null, aspect = null),
            activeId,
        ) as StageResult.Ok).staged
        assertEquals(2.1666666666666665, store.baselineAspect(staged.entry), 1e-9)

        val accepted = (store.acceptStaged(staged) as AcceptResult.Ok).entry
        val exported = Bundle.parse(store.exportText(accepted.id).text)
        val exportedRoot = root(store.exportText(accepted.id).text)
        assertEquals("sensor", exported.orientation)
        assertNull("no definition supplies a viewport", exportedRoot["viewport"])
        assertEquals(2.1666666666666665, store.frameAspect(accepted), 1e-9)
    }

    @Test
    fun `accept with a name override renames the accepted dashboard and export`() {
        val store = newStore()
        val source = importedSource(store)
        val activeId = activeDefinitionId(store, source)
        val staged = (store.stagePasted(pastedBundle(), activeId) as StageResult.Ok).staged

        val accepted = store.acceptStaged(staged, "  Weekend Dash  ")
        assertTrue("expected accepted, got $accepted", accepted is AcceptResult.Ok)
        val entry = (accepted as AcceptResult.Ok).entry
        assertEquals("weekend-dash", entry.id)
        assertEquals("Weekend Dash", entry.name)
        assertEquals("Weekend Dash", store.dashJson(entry.id)!!.let { root(it).string("name") })
        val exportedRoot = root(store.exportText(entry.id).text)
        assertEquals("Weekend Dash", exportedRoot["dash"]!!.jsonObject.string("name"))

        // An over-long override is refused without consuming the staged copy.
        val second = (store.stagePasted(pastedBundle(), activeId) as StageResult.Ok).staged
        val refused = store.acceptStaged(second, "x".repeat(MAX_DASHBOARD_NAME_LENGTH + 1))
        assertTrue(refused is AcceptResult.Failed)
        assertTrue(library.resolve(".staging/${second.stagedId}").isDirectory)
    }

    @Test
    fun `discard deletes staged files and leaves the library unchanged`() {
        val store = newStore()
        val source = importedSource(store)
        val activeId = activeDefinitionId(store, source)
        val beforeEntries = store.entries()
        val beforeIndex = library.resolve("index.json").readText()
        val staged = (store.stagePasted(pastedBundle(), activeId) as StageResult.Ok).staged
        assertTrue(library.resolve(".staging/${staged.stagedId}").isDirectory)

        assertTrue(store.discardStaged(staged))
        assertFalse(library.resolve(".staging/${staged.stagedId}").exists())
        assertEquals(beforeEntries, store.entries())
        assertEquals(beforeIndex, library.resolve("index.json").readText())
        assertTrue(store.open(staged.stagedId) is OpenResult.Unreadable)
    }

    @Test
    fun `a fresh store sweeps orphaned staging directories after a crash`() {
        val store = newStore()
        val source = importedSource(store)
        val activeId = activeDefinitionId(store, source)
        val staged = (store.stagePasted(pastedBundle(), activeId) as StageResult.Ok).staged
        assertTrue(library.resolve(".staging/${staged.stagedId}").isDirectory)

        val reopened = LibraryStore(library)
        assertFalse(library.resolve(".staging/${staged.stagedId}").exists())
        assertEquals(listOf(source.id), reopened.entries().map { it.id })
    }

    @Test
    fun `staging against a stored definition works with no imported dashboard in the library`() {
        val store = newStore()
        val ini = """
            [MegaTune]
                signature = "rusEFI 2025062409.2025.06.26.epicECU.2089451084"

            [OutputChannels]
                ochBlockSize = 32
                rpm = scalar, U16, 0, "RPM", 1, 0
                coolant = scalar, S16, 2, "deg C", 0.01, 0
        """.trimIndent()
        val installed = store.definitions.importIni(ini, fileName = "demo.ini")
        assertTrue("expected installed definition, got $installed", installed is EcuDefinitionsStore.InstallResult.Ok)
        val definition = (installed as EcuDefinitionsStore.InstallResult.Ok).definition
        assertTrue(store.entries().isEmpty())

        val result = store.stagePasted(
            pastedBundle(gaugeChannel = "coolant", fallback = "missingFallback"),
            definition.id,
        )
        assertTrue("expected staged, got $result", result is StageResult.Ok)
        val staged = (result as StageResult.Ok).staged
        assertEquals(EntryDefinitionLink(definition.id, definition.revision), staged.entry.definitionLink)
        assertEquals(definition.signature, staged.entry.signature)
        assertTrue("resolved through the definition catalogue: ${staged.warnings}", staged.warnings.isEmpty())
        assertTrue("staging is still invisible to the library", store.entries().isEmpty())
    }

    @Test
    fun `no active definition refuses with the add choose prompt and stages nothing`() {
        val empty = newStore()
        val refused = empty.stagePasted(pastedBundle(), null)
        assertTrue(refused is StageResult.Refused)
        assertEquals(
            ActiveDefinition.NONE_MESSAGE,
            (refused as StageResult.Refused).message,
        )
        assertEquals(StageResult.RefusalReason.MissingDefinition, (refused as StageResult.Refused).reason)
        assertEquals(0, empty.entries().size)
        assertFalse(library.resolve(".staging").exists())

        // An imported entry is not a definition: its id cannot be the active id.
        val source = importedSource(empty)
        val second = empty.stagePasted(pastedBundle(), source.id)
        assertTrue(second is StageResult.Refused)
        assertEquals(ActiveDefinition.NONE_MESSAGE, (second as StageResult.Refused).message)
        assertEquals(1, empty.entries().size)
        assertFalse(library.resolve(".staging").exists())
    }

    @Test
    fun `a structural fault names the failing document and stages nothing`() {
        val store = newStore()
        val source = importedSource(store)
        val activeId = activeDefinitionId(store, source)
        val broken = pastedBundle().replace(
            "\"name\":\"Coolant\"",
            "\"name\":\"Coolant\"",
        ).replace(
            "\"schema_version\":2,\"id\":\"g1\"",
            "\"schema_version\":3,\"id\":\"g1\"",
        )
        val refused = store.stagePasted(broken, activeId)
        assertTrue(refused is StageResult.Refused)
        val message = (refused as StageResult.Refused).message
        assertTrue(message, message.contains("Gauge 1 \"Coolant\""))
        assertTrue(message, message.contains("schema_version"))
        assertEquals(StageResult.RefusalReason.Validation, (refused as StageResult.Refused).reason)
        assertEquals(listOf(source.id), store.entries().map { it.id })
        assertFalse(library.resolve(".staging").exists())
    }

    @Test
    fun `a local staging failure is classified as a local failure not a validation refusal`() {
        val store = newStore()
        val source = importedSource(store)
        val activeId = activeDefinitionId(store, source)
        // Block the staging root with a regular file so writing the staged
        // documents fails locally after validation succeeded.
        File(library, ".staging").writeText("not a directory")
        val refused = store.stagePasted(pastedBundle(), activeId)
        assertTrue("expected a refusal, got $refused", refused is StageResult.Refused)
        assertEquals(StageResult.RefusalReason.LocalFailure, (refused as StageResult.Refused).reason)
        assertFalse((refused.message).isBlank())
        assertEquals(listOf(source.id), store.entries().map { it.id })
    }

    @Test
    fun `staged export re-bundles the preview with an optional name override and no staged id`() {
        val store = newStore()
        val source = importedSource(store)
        val activeId = activeDefinitionId(store, source)
        val staged = (store.stagePasted(pastedBundle(), activeId) as StageResult.Ok).staged

        val defaulted = store.exportStagedText(staged.stagedId)
        assertTrue("expected export, got $defaulted", defaulted is StagedExportResult.Ok)
        val defaultText = (defaulted as StagedExportResult.Ok).export.text
        val defaultOut = root(defaultText)
        assertEquals("Pasted Cruiser", defaultOut["dash"]!!.jsonObject.string("name"))
        assertEquals("pasted-cruiser", defaultOut.string("dashboard_id"))
        assertFalse(
            "export leaks the staging id: $defaultText",
            defaultText.contains(staged.stagedId),
        )
        assertEquals(1, (defaultOut["gauges"] as JsonArray).size)
        assertEquals(source.signature, Bundle.parse(defaultText).iniSignature)

        // The preview's editable name override applies to the exported dash and
        // derived dashboard_id without renaming the staged documents on disk.
        val renamed = store.exportStagedText(staged.stagedId, "  Weekend Dash  ")
        assertTrue(renamed is StagedExportResult.Ok)
        val renamedText = (renamed as StagedExportResult.Ok).export.text
        val renamedOut = root(renamedText)
        assertEquals("Weekend Dash", renamedOut["dash"]!!.jsonObject.string("name"))
        assertEquals("weekend-dash", renamedOut.string("dashboard_id"))
        assertFalse(renamedText.contains(staged.stagedId))
        assertEquals(
            "Pasted Cruiser",
            store.dashJson(staged.stagedId)!!.let { root(it).string("name") },
        )
        // The export name is used for the FileProvider share copy, cleaned up
        // when the staged preview is discarded.
        val outcome = store.export(staged.stagedId, "Weekend Dash")
        assertTrue(outcome.file.isFile)
        assertEquals(store.exportFile(staged.stagedId), outcome.file)
        assertEquals("Weekend Dash", root(outcome.file.readText())["dash"]!!.jsonObject.string("name"))

        // Normal library exports are unchanged: id stays the entry's id.
        val normal = store.exportText(source.id)
        assertEquals(source.id, Bundle.parse(normal.text).dashboardId)
        assertTrue(store.export(source.id).file.isFile)

        assertTrue(store.discardStaged(staged))
        assertFalse("discard cleans the temporary export file", outcome.file.exists())
    }

    @Test
    fun `staged export reports unresolved channels and validates name length`() {
        val store = newStore()
        val source = importedSource(store)
        val activeId = activeDefinitionId(store, source)
        val staged = (store.stagePasted(
            pastedBundle(gaugeChannel = "missingPrimary", fallback = "coolant"),
            activeId,
        ) as StageResult.Ok).staged

        val exported = store.exportStagedText(staged.stagedId)
        assertTrue(exported is StagedExportResult.Ok)
        val ok = (exported as StagedExportResult.Ok).export
        assertEquals(
            listOf(Exports.Unresolved("Coolant", "missingPrimary")),
            ok.unresolved,
        )
        val out = root(ok.text)
        val names = (out["channels"]!!.jsonObject["entries"] as JsonArray)
            .map { it.jsonObject.string("name") }
        assertFalse(names.any { it.equals("missingPrimary", ignoreCase = true) })
        assertTrue(names.any { it.equals("coolant", ignoreCase = true) })
        // The gauge document still travels unbound.
        assertTrue(ok.text.contains("missingPrimary"))

        // The 64-character cap matches accept/rename; blank falls back to the
        // staged dashboard's own name.
        val tooLong = "x".repeat(MAX_DASHBOARD_NAME_LENGTH + 1)
        val refused = store.exportStagedText(staged.stagedId, tooLong)
        assertTrue(refused is StagedExportResult.Failed)
        assertEquals(
            "Names are limited to $MAX_DASHBOARD_NAME_LENGTH characters.",
            (refused as StagedExportResult.Failed).message,
        )
        var threw = false
        try {
            store.exportText(staged.stagedId, tooLong)
        } catch (e: ExportException) {
            threw = true
            assertEquals(
                "Names are limited to $MAX_DASHBOARD_NAME_LENGTH characters.",
                e.message,
            )
        }
        assertTrue("exportText must refuse an over-long staged override", threw)

        val max = "n".repeat(MAX_DASHBOARD_NAME_LENGTH)
        val maxed = store.exportStagedText(staged.stagedId, max)
        assertTrue(maxed is StagedExportResult.Ok)
        val maxOut = root((maxed as StagedExportResult.Ok).export.text)
        assertEquals(max, maxOut["dash"]!!.jsonObject.string("name"))
        assertEquals(MAX_DASHBOARD_NAME_LENGTH, maxOut.string("dashboard_id")!!.length)

        val blank = store.exportStagedText(staged.stagedId, "   ")
        assertTrue(blank is StagedExportResult.Ok)
        assertEquals(
            "Pasted Cruiser",
            root((blank as StagedExportResult.Ok).export.text)["dash"]!!.jsonObject.string("name"),
        )
    }

    @Test
    fun `accept cleans any temporary staged export file`() {
        val store = newStore()
        val source = importedSource(store)
        val activeId = activeDefinitionId(store, source)
        val staged = (store.stagePasted(pastedBundle(), activeId) as StageResult.Ok).staged
        val shared = store.export(staged.stagedId)
        assertTrue(shared.file.isFile)

        val accepted = store.acceptStaged(staged)
        assertTrue(accepted is AcceptResult.Ok)
        assertFalse("accept cleans the temporary export file", shared.file.exists())
        assertEquals(
            "Pasted Cruiser",
            root(store.exportText((accepted as AcceptResult.Ok).entry.id).text)
                ["dash"]!!.jsonObject.string("name"),
        )
    }

    @Test
    fun `a fresh store sweeps orphaned staged export copies without touching entry exports`() {
        val store = newStore()
        val source = importedSource(store)
        val activeId = activeDefinitionId(store, source)
        val staged = (store.stagePasted(pastedBundle(), activeId) as StageResult.Ok).staged
        val stagedExport = store.export(staged.stagedId, "Shared Preview").file
        val sourceExport = store.export(source.id).file
        assertTrue(stagedExport.isFile)
        assertTrue(sourceExport.isFile)

        // Crash while the staged preview was alive: store init sweeps the
        // staging directory, so the temporary staged export copy is orphaned
        // and swept too; a real entry's export is never an orphan.
        val restarted = LibraryStore(library)
        assertFalse("orphaned staged export swept", stagedExport.exists())
        assertTrue("entry export kept", sourceExport.isFile)
        assertEquals(listOf(source.id), restarted.entries().map { it.id })
    }

    @Test
    fun `staged entries never leak into a rebuilt index`() {
        val store = newStore()
        val source = importedSource(store)
        val activeId = activeDefinitionId(store, source)
        val staged = (store.stagePasted(pastedBundle(), activeId) as StageResult.Ok).staged
        // Simulate a corrupt index while a staged directory exists: the rebuilt
        // index reads root entries and ignores the staging directory.
        library.resolve("index.json").writeText("{ not json")
        val rebuilt = LibraryStore(library)
        // The fresh store's orphan sweep already removed the staged directory.
        assertFalse(library.resolve(".staging/${staged.stagedId}").exists())
        assertEquals(listOf(source.id), rebuilt.entries().map { it.id })
        assertNull(rebuilt.entry(staged.stagedId))
    }
}
