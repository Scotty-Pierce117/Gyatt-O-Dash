package dev.gyattodash.app

import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.EcuDefinitionsStore
import dev.gyattodash.decoder.EcuFamily
import dev.gyattodash.decoder.EntryDefinitionLink
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Dashboard entries record the definition id + version they were linked to
 * (Spec #98, Ticket A item 5): on import, create, stage and accept, and by
 * signature migration for existing unlinked entries. The entry's frozen
 * snapshot stays exactly as it was.
 */
class DefinitionLinkTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var library: File
    private var storeCounter = 0

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private val fixtureSignature = "rusEFI 2025062409.2025.06.26.epicECU.2089451084"

    private fun newStore(): LibraryStore {
        // Each store owns its sibling definitions root, like a real filesDir.
        val base = tmp.newFolder("store-${storeCounter++}")
        library = File(base, "library").apply { mkdirs() }
        return LibraryStore(library)
    }

    private fun ini(signature: String, revision: Int = 1): String = """
        [MegaTune]
            signature = "$signature"

        [OutputChannels]
            ochBlockSize = 32
            rpm = scalar, U16, 0, "RPM", 1, 0
    """.trimIndent()

    private fun installRusefi(store: LibraryStore, revision: Int): String {
        val result = store.definitions.importIni(
            ini(fixtureSignature),
            fileName = "demo.ini",
            revision = revision,
        )
        assertTrue(result is EcuDefinitionsStore.InstallResult.Ok)
        return (result as EcuDefinitionsStore.InstallResult.Ok).definition.id
    }

    private fun unmatchedFixtureText(): String = fixtureText()
        .replace("\"dashboard_id\": \"format-fixture\"", "\"dashboard_id\": \"unmatched-fixture\"")
        .replace(fixtureSignature, "Unknown ECU 1.0")

    private fun pastedBundle(): String = """
        {
          "kind":"gdash","format_version":2,"min_reader":2,"dashboard_id":"ignored",
          "dash":{
            "schema_version":2,"name":"Pasted Cruiser",
            "pages":[{"id":"main","name":"Main","items":[
              {"gauge_ref":"g1","layout":{"x":0.1,"y":0.1,"w":0.4,"h":0.4}}
            ]}]
          },
          "gauges":[
            {"schema_version":2,"id":"g1","name":"Coolant",
             "data":{"channel":"coolant","range":{"min":0,"max":280}},
             "renderer":{"id":"v-bar"}}
          ],
          "channels":{}
        }
    """.trimIndent()

    @Test
    fun `a fresh import is unlinked until a stored definition matches, then migration links it`() {
        val store = newStore()
        val imported = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val unmatched = (store.importText(unmatchedFixtureText()) as ImportResult.Ok).entry
        assertNull(imported.definitionId)
        assertNull(imported.definitionVersion)
        assertNull(imported.definitionLink)

        val definitionId = installRusefi(store, revision = 2)
        // Installing a definition does not silently rewrite existing entries.
        assertNull(store.entry(imported.id)!!.definitionLink)

        val baselineBefore = library.resolve("${imported.id}.baseline.gdash").readBytes()
        val channelsBefore = Bundle.parse(store.bundleText(imported.id)!!).channels

        assertEquals(1, store.migrateDefinitionLinks())

        val linked = store.entry(imported.id)!!
        assertEquals(definitionId, linked.definitionId)
        assertEquals(2, linked.definitionVersion)
        assertEquals(EntryDefinitionLink(definitionId, 2), linked.definitionLink)
        assertEquals(EntryDefinitionLink(definitionId, 2), store.definitionLink(imported.id))
        // No stored definition matches the second signature: it stays unlinked.
        assertNull(store.entry(unmatched.id)!!.definitionLink)

        // The frozen snapshot and Baseline are untouched by linking/migration.
        assertEquals(
            EntryDefinitionLink(definitionId, 2),
            LibraryStore(library).entry(imported.id)!!.definitionLink,
        )
        assertTrue(library.resolve("${imported.id}.baseline.gdash").readBytes().contentEquals(baselineBefore))
        assertEquals(channelsBefore, Bundle.parse(store.bundleText(imported.id)!!).channels)
        // No definitions changed.
        assertEquals(1, store.definitions.definitions().size)
    }

    @Test
    fun `migration links the newest revision and leaves an ambiguous revision unlinked`() {
        val store = newStore()
        val imported = (store.importText(fixtureText()) as ImportResult.Ok).entry

        installRusefi(store, revision = 1)
        assertEquals(1, store.migrateDefinitionLinks())
        val first = store.entry(imported.id)!!.definitionLink
        assertNotNull(first)
        assertEquals(1, first!!.version)

        // A later revision does not overwrite an existing link on migration.
        val newerId = installRusefi(store, revision = 2)
        assertEquals(0, store.migrateDefinitionLinks())
        assertEquals(first, store.entry(imported.id)!!.definitionLink)
        assertEquals(newerId, store.definitions.definitions().first { it.revision == 2 }.id)

        // A second same-signature, same-revision definition makes matching ambiguous.
        val ambiguousStore = newStore()
        val ambiguousEntry = (ambiguousStore.importText(fixtureText()) as ImportResult.Ok).entry
        installRusefi(ambiguousStore, revision = 2)
        installRusefi(ambiguousStore, revision = 2)
        assertEquals(0, ambiguousStore.migrateDefinitionLinks())
        assertNull(ambiguousStore.entry(ambiguousEntry.id)!!.definitionLink)
    }

    @Test
    fun `import, create, stage and accept all record the matching definition link`() {
        val store = newStore()
        val definitionId = installRusefi(store, revision = 3)

        val imported = (store.importText(fixtureText()) as ImportResult.Ok).entry
        assertEquals(EntryDefinitionLink(definitionId, 3), imported.definitionLink)
        assertEquals(fixtureSignature, imported.signature)

        val created = (store.create("Linked Dash", definitionId) as CreateResult.Ok).entry
        assertEquals(EntryDefinitionLink(definitionId, 3), created.definitionLink)

        val staged = (store.stagePasted(pastedBundle(), definitionId) as StageResult.Ok).staged
        assertEquals(EntryDefinitionLink(definitionId, 3), staged.entry.definitionLink)
        assertEquals(EntryDefinitionLink(definitionId, 3), store.entry(imported.id)!!.definitionLink)

        val accepted = (store.acceptStaged(staged) as AcceptResult.Ok).entry
        assertEquals(EntryDefinitionLink(definitionId, 3), accepted.definitionLink)
        assertEquals(EntryDefinitionLink(definitionId, 3), LibraryStore(library).entry(accepted.id)!!.definitionLink)
    }

    @Test
    fun `a re-import keep-both records the link and an unmatched signature stays unlinked`() {
        val store = newStore()
        val definitionId = installRusefi(store, revision = 1)
        val imported = (store.importText(fixtureText()) as ImportResult.Ok).entry

        val pending = (store.importText(fixtureText()) as ImportResult.NeedsDecision).pending
        val split = (store.resolve(pending, ReimportChoice.KeepBoth) as ImportResult.Ok).entry
        assertEquals("format-fixture-2", split.id)
        assertEquals(EntryDefinitionLink(definitionId, 1), split.definitionLink)

        val unmatched = newStore().importText(unmatchedFixtureText())
        assertTrue(unmatched is ImportResult.Ok)
        assertNull((unmatched as ImportResult.Ok).entry.definitionLink)
    }

    @Test
    fun `a definition derives from a dashboard's stored manifest as family Derived`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val fixtureChannels = Bundle.parse(fixtureText()).channels

        val result = store.deriveDefinition(entry.id)
        assertTrue("got $result", result is EcuDefinitionsStore.InstallResult.Ok)
        val derived = (result as EcuDefinitionsStore.InstallResult.Ok).definition

        assertEquals(EcuFamily.DERIVED, derived.family)
        assertEquals(dev.gyattodash.decoder.DefinitionProvenance.DERIVED, derived.provenance)
        assertEquals(fixtureSignature, derived.signature)
        assertEquals(fixtureSignature, derived.name)
        assertEquals(fixtureChannels, derived.channels)
        assertEquals(fixtureChannels.catalogue.size, derived.channelCount)
        assertTrue(store.definitions.definitions().any { it.id == derived.id })
        // The dashboard's stored manifest is untouched.
        assertEquals(fixtureChannels, Bundle.parse(store.bundleText(entry.id)!!).channels)
    }

    @Test
    fun `deleting a linked definition names the linked dashboards and they keep working`() {
        val store = newStore()
        val definitionId = installRusefi(store, revision = 2)
        val first = (store.importText(fixtureText()) as ImportResult.Ok).entry
        assertEquals(listOf(first.id), store.linkedDashboards(definitionId).map { it.id })

        val snapshotBefore = store.bundleText(first.id)!!
        val channelsBefore = Bundle.parse(snapshotBefore).channels
        assertTrue(store.definitions.delete(definitionId))

        // The definition is gone; the linked dashboard keeps its frozen snapshot
        // and still opens, with only its link left pointing at the deleted id.
        assertNull(store.definitions.definition(definitionId))
        assertEquals(definitionId, store.entry(first.id)!!.definitionId)
        val opened = store.open(first.id)
        assertTrue(opened is OpenResult.Ready)
        val bundle = (opened as OpenResult.Ready).bundle
        assertEquals(channelsBefore, bundle.channels)
        assertEquals(snapshotBefore, store.bundleText(first.id))
    }

    @Test
    fun `the delete warning names linked dashboards and says they keep working`() {
        val store = newStore()
        val definitionId = installRusefi(store, revision = 1)
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val definition = store.definitions.definition(definitionId)!!

        val warning = deleteWarning(definition, store.linkedDashboards(definitionId))
        assertTrue(warning, warning.contains(fixtureSignature))
        assertTrue(warning, warning.contains(entry.name))
        assertTrue(warning, warning.contains("snapshots", ignoreCase = true))
        assertTrue(warning, warning.contains("keep working", ignoreCase = true))

        val unlinked = deleteWarning(definition, emptyList())
        assertTrue(unlinked, !unlinked.contains(entry.name))
    }

    @Test
    fun `an older library index without link fields decodes as unlinked`() {
        val old = """
            {
              "id": "old-dash",
              "name": "Old Dash",
              "importedAt": "2026-01-01T00:00:00Z",
              "pages": 1,
              "gauges": 0,
              "instances": 0
            }
        """.trimIndent()
        val json = Json { ignoreUnknownKeys = true }
        val entry = json.decodeFromString(LibraryEntry.serializer(), old)
        assertNull(entry.definitionId)
        assertNull(entry.definitionVersion)
        assertNull(entry.definitionLink)
        assertEquals("sensor", entry.orientation)
        assertFalse(entry.id.isEmpty())
        assertNull(entry.aspect)
        assertNull(entry.signature)
    }
}
