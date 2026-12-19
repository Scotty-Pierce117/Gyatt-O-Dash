package dev.gyattodash.app

import dev.gyattodash.decoder.AttributeSubset
import dev.gyattodash.decoder.DocumentStore
import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.ZOrderCommand
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** App-store adversarial coverage for factory copies, palette failure handling and palette survival on delete. */
class GaugeEditingLibraryAdversarialTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val page = "page-main"
    private val tach = "fixture-tach"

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

    private fun importedStore(): Pair<LibraryStore, File> {
        val root = tmp.newFolder("library")
        val store = LibraryStore(root)
        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)
        return store to root
    }

    private fun seededStore(): Pair<LibraryStore, File> {
        val (store, root) = importedStore()
        val report = store.seedFactoryGauges(factorySources())
        assertTrue("refused: ${report.refused}", report.refused.isEmpty())
        return store to root
    }

    private fun freshUlid(ref: String) {
        assertEquals(26, ref.length)
        assertTrue(ref.all { it in "0123456789ABCDEFGHJKMNPQRSTVWXYZ" })
        assertFalse(ref.startsWith(GaugeLibrary.FACTORY_ID_PREFIX))
    }

    @Test
    fun `factory gauge duplicate and repeated paste create editable non-factory ULID palette entries and dashboard docs`() {
        val (store, root) = seededStore()
        val entry = store.entries().single()
        val coolant = store.factoryPaletteEntries().first { it.name == "Coolant" }
        val factoryFile = File(root.parentFile, "gauges/factory/${coolant.id}.json")
        val factoryBytes = factoryFile.readBytes()
        val factoryDocId = GaugeFiles.id(coolant.document)!!
        assertTrue(store.isFactoryGauge(factoryDocId))
        assertNotNull(store.openEditSession(entry.id))
        val added = store.addGaugeToSession(entry.id, page, coolant.document)
            as DocumentStore.AddGaugeOutcome.Added
        assertEquals(factoryDocId, added.gaugeId)
        assertTrue(store.isFactoryGauge(added.gaugeId))

        val duplicated = store.duplicateInstances(entry.id, page, listOf(added.gaugeId))
        assertTrue("got $duplicated", duplicated is DocumentStore.CopyInstancesOutcome.Copied)
        duplicated as DocumentStore.CopyInstancesOutcome.Copied
        assertNull(duplicated.paletteProblem)
        val copyRef = duplicated.refs.single()
        freshUlid(copyRef)
        assertNotEquals(added.gaugeId, copyRef)
        assertFalse(store.isFactoryGauge(copyRef))
        val copyDoc = store.gaugeDocument(entry.id, copyRef)!!
        assertEquals(copyRef, GaugeFiles.id(copyDoc))
        assertEquals("Coolant copy", GaugeFiles.name(copyDoc))
        assertNull("no palette entry before Save", store.paletteOriginFor(copyRef))
        // The factory palette entry and the factory placement remain pristine.
        assertTrue(store.isFactoryGauge(factoryDocId))
        assertEquals("Coolant", store.paletteOriginFor(factoryDocId)!!.name)
        assertTrue(factoryFile.readBytes().contentEquals(factoryBytes))
        assertTrue(store.factoryPaletteEntries().all { it.readOnly })
        assertTrue(store.saveEditSession(entry.id))
        val copyOrigin = store.paletteOriginFor(copyRef)
        assertNotNull("the saved duplicated factory gauge has a palette entry", copyOrigin)
        assertFalse(copyOrigin!!.readOnly)
        assertEquals("Coolant copy", copyOrigin.name)
        assertEquals(copyRef, GaugeFiles.id(copyOrigin.document))

        // Repeated pastes of the copied factory snapshot each queue fresh editable palette + dash docs.
        val clipboard = store.copySelection(entry.id, page, listOf(added.gaugeId))!!
        val firstPaste = store.pasteInstances(entry.id, page, clipboard) as DocumentStore.CopyInstancesOutcome.Copied
        val secondPaste = store.pasteInstances(entry.id, page, clipboard) as DocumentStore.CopyInstancesOutcome.Copied
        assertNull(firstPaste.paletteProblem)
        assertNull(secondPaste.paletteProblem)
        val pasteRefs = firstPaste.refs + secondPaste.refs
        assertEquals(2, pasteRefs.size)
        assertTrue(pasteRefs.toSet().size == 2)
        for (ref in pasteRefs) {
            freshUlid(ref)
            assertFalse(store.isFactoryGauge(ref))
            assertNull("pasted $ref is not in Your gauges before Save", store.paletteOriginFor(ref))
        }
        assertTrue(store.saveEditSession(entry.id))
        for (ref in pasteRefs) {
            val origin = store.paletteOriginFor(ref)
            assertNotNull("pasted $ref has an editable palette origin", origin)
            assertFalse(origin!!.readOnly)
            assertEquals(ref, GaugeFiles.id(origin.document))
        }
        for (ref in pasteRefs) {
            // Editable through the store path that refuses factory placements.
            assertTrue(
                "pasted factory copy $ref must be editable",
                store.setGaugeUnits(entry.id, ref, "K") is GaugeEdits.Outcome.Written,
            )
        }
        assertEquals("Coolant copy 2", store.paletteOriginFor(pasteRefs[0])!!.name)
        assertEquals("Coolant copy 3", store.paletteOriginFor(pasteRefs[1])!!.name)
        // Factory file still pristine after all palette writes.
        assertTrue(factoryFile.readBytes().contentEquals(factoryBytes))
        assertTrue(store.seedFactoryGauges(factorySources()).added.isEmpty())
    }

    @Test
    fun `delete prunes the dashboard gauge doc while a saved palette copy stays`() {
        val (store, root) = importedStore()
        val entry = store.entries().single()
        assertNotNull(store.openEditSession(entry.id))
        val duplicated = store.duplicateInstances(entry.id, page, listOf(tach))
            as DocumentStore.CopyInstancesOutcome.Copied
        val copyRef = duplicated.refs.single()
        assertNull("copy is not in Your gauges before Save", store.paletteOriginFor(copyRef))
        assertTrue(store.saveEditSession(entry.id))
        assertNotNull(store.paletteOriginFor(copyRef))
        val deleted = store.deleteInstances(entry.id, page, listOf(copyRef))
        assertTrue(deleted is DocumentStore.DeleteInstancesOutcome.Deleted)
        deleted as DocumentStore.DeleteInstancesOutcome.Deleted
        assertEquals(listOf(copyRef), deleted.gaugeIds)
        assertNull(store.gaugeDocument(entry.id, copyRef))
        assertNotNull("palette copy survives dashboard delete", store.paletteOriginFor(copyRef))
        assertTrue(store.saveEditSession(entry.id))
        assertFalse(File(root, "${entry.id}/gauges/$copyRef.json").isFile)
        assertNotNull(store.paletteOriginFor(copyRef))
    }

    @Test
    fun `pasting attributes onto a factory placement skips it while a non-factory target still updates`() {
        val (store, _) = seededStore()
        val entry = store.entries().single()
        val coolant = store.factoryPaletteEntries().first { it.name == "Coolant" }
        assertNotNull(store.openEditSession(entry.id))
        val factoryAdded = store.addGaugeToSession(entry.id, page, coolant.document)
            as DocumentStore.AddGaugeOutcome.Added
        val factoryRef = factoryAdded.gaugeId
        assertTrue(store.isFactoryGauge(factoryRef))
        val factoryDocBefore = store.gaugeDocument(entry.id, factoryRef)!!
        val fixtureDoc = store.gaugeDocument(entry.id, tach)!!
        val fixtureBefore = fixtureDoc.toString()

        val onlyFactory = store.pasteGaugeAttributes(
            entry.id, listOf(factoryRef), fixtureDoc, AttributeSubset.Data,
        )!!
        assertEquals(0, onlyFactory.changed)
        assertEquals(factoryDocBefore, store.gaugeDocument(entry.id, factoryRef))

        val mixed = store.pasteGaugeAttributes(
            entry.id, listOf(factoryRef, tach), fixtureDoc, AttributeSubset.Look,
        )!!
        assertEquals("pasting onto itself changes nothing", 0, mixed.changed)
        assertEquals(factoryDocBefore, store.gaugeDocument(entry.id, factoryRef))
        assertEquals(fixtureBefore, store.gaugeDocument(entry.id, tach)!!.toString())
        // Even a genuinely different source document leaves the factory placement untouched.
        val other = JsonObject(
            fixtureDoc + mapOf(
                "data" to JsonObject(fixtureDoc["data"]!!.jsonObject + ("units" to JsonPrimitive("changed"))),
            ),
        )
        val changed = store.pasteGaugeAttributes(
            entry.id, listOf(factoryRef), other, AttributeSubset.Data,
        )!!
        assertEquals(0, changed.changed)
        assertEquals(factoryDocBefore, store.gaugeDocument(entry.id, factoryRef))
    }

    @Test
    fun `an invalid source makes palette registration report a problem while the session copy stands`() {
        val (store, root) = importedStore()
        val entry = store.entries().single()
        // Make tach fail GaugeFiles.problem (out-of-order thresholds) while still loading in the session.
        val gaugeFile = File(root, "${entry.id}/gauges/$tach.json")
        val doc = Json.parseToJsonElement(gaugeFile.readText()).jsonObject
        val data = JsonObject(
            doc["data"]!!.jsonObject + mapOf(
                "warn" to JsonPrimitive(7000),
                "crit" to JsonPrimitive(6000),
            ),
        )
        gaugeFile.writeText(JsonObject(doc + ("data" to data)).toString())
        assertNotNull(GaugeFiles.problem(JsonObject(doc + ("data" to data)), "fixture"))
        assertNotNull(store.openEditSession(entry.id))
        val beforePalette = store.paletteEntries().size

        val duplicated = store.duplicateInstances(entry.id, page, listOf(tach))
        assertTrue("got $duplicated", duplicated is DocumentStore.CopyInstancesOutcome.Copied)
        duplicated as DocumentStore.CopyInstancesOutcome.Copied
        val ref = duplicated.refs.single()
        assertFalse("a palette refusal is reported", duplicated.paletteProblem.isNullOrBlank())
        assertTrue(
            "message names the gauge problem: ${duplicated.paletteProblem}",
            duplicated.paletteProblem!!.contains("threshold", ignoreCase = true) ||
                duplicated.paletteProblem!!.contains("not a gauge", ignoreCase = true),
        )
        // The buffered dashboard copy still exists and can be undone; the invalid
        // copy was never queued, so Save leaves the palette unchanged too.
        assertNotNull(store.gaugeDocument(entry.id, ref))
        assertNotNull(DocumentStore.instanceOf(
            Json.parseToJsonElement(store.editSessionState(entry.id)!!.dashJson).jsonObject,
            page,
            ref,
        ))
        assertEquals(beforePalette, store.paletteEntries().size)
        assertNull(store.paletteOriginFor(ref))
        assertNotNull(store.undoEditSession(entry.id))
        assertNull(store.gaugeDocument(entry.id, ref))
    }
}
