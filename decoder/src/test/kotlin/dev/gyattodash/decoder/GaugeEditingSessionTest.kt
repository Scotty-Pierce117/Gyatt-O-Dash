package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.io.TempDir

/**
 * The gauge-editing overhaul's pure-JVM session contracts: Copy/Paste/Duplicate,
 * Delete/prune, z-order, attributes, multi-layout actions, placement locks and
 * the alternate-layout ref rewrite on replace.
 */
class GaugeEditingSessionTest {

    @TempDir
    lateinit var tmp: File

    @AfterEach
    fun drainScratchWrites() {
        EditSession.awaitScratchIdle()
    }

    private val id = "format-fixture"
    private val page = "page-main"
    private val tach = "fixture-tach"
    private val boost = "fixture-boost"
    private val trim = "fixture-trim"

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")

    private fun newStore(name: String = "library"): DocumentStore = DocumentStore(File(tmp, name))

    private fun thawed(name: String = "library"): DocumentStore {
        val store = newStore(name)
        store.thaw(Bundle.parse(fixtureFile().readText()), fixtureFile().readBytes(), patchesJson = null)
        return store
    }

    private fun dashObject(store: DocumentStore): JsonObject =
        Json.parseToJsonElement(store.sessionState(id)?.dashJson ?: store.dashFile(id).readText()).jsonObject

    private fun committedDash(store: DocumentStore): JsonObject =
        Json.parseToJsonElement(store.dashFile(id).readText()).jsonObject

    private fun instanceOf(dash: JsonObject, ref: String, pageId: String = page): JsonObject =
        DocumentStore.instanceOf(dash, pageId, ref)!!

    private fun layoutOf(dash: JsonObject, ref: String, pageId: String = page): JsonObject =
        instanceOf(dash, ref, pageId)["layout"]!!.jsonObject

    private fun double(rect: JsonObject, field: String): Double =
        rect[field]!!.jsonPrimitive.doubleOrNull!!

    private fun layoutValues(rect: JsonObject): List<Double> =
        listOf("x", "y", "w", "h").map { double(rect, it) }

    private fun sampleGauge(gaugeId: String, name: String = "Added", channel: String = "boost"): JsonObject = JsonObject(
        mapOf(
            "schema_version" to JsonPrimitive(2),
            "id" to JsonPrimitive(gaugeId),
            "name" to JsonPrimitive(name),
            "data" to JsonObject(
                mapOf(
                    "channel" to JsonPrimitive(channel),
                    "range" to JsonObject(mapOf("min" to JsonPrimitive(0), "max" to JsonPrimitive(100))),
                ),
            ),
            "renderer" to JsonObject(mapOf("id" to JsonPrimitive("digital-readout"))),
        ),
    )

    private fun patchAuto(x: Double = 0.11): String = JsonObject(
        mapOf(
            "pages" to JsonObject(
                mapOf(
                    page to JsonObject(
                        mapOf(
                            tach to JsonObject(
                                mapOf(
                                    "layout" to OrientationLayouts.rectJson(x, 0.1, 0.2, 0.2),
                                    "channel" to JsonPrimitive("fuelTankLevel"),
                                ),
                            ),
                            boost to JsonObject(
                                mapOf("channel" to JsonPrimitive("fuelTankLevel")),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    ).toString()

    private fun replaceCommittedDash(store: DocumentStore, transform: (JsonObject) -> JsonObject) {
        val next = transform(committedDash(store))
        store.dashFile(id).writeText(next.toString())
    }

    // -- copy / duplicate / paste ------------------------------------------------

    @Test
    fun `duplicate mints a fresh independent gauge copy with clean name offset and no group hint`() {
        val store = thawed()
        store.openSession(id)
        store.patchDash(
            id,
            JsonObject(
                mapOf(
                    "pages" to JsonObject(
                        mapOf(
                            page to JsonObject(
                                mapOf(
                                    tach to JsonObject(mapOf("channel" to JsonPrimitive("fuelTankLevel"))),
                                ),
                            ),
                        ),
                    ),
                ),
            ).toString(),
        )
        val group = store.createGroup(
            id, page, tach, "Alarm", "fuelTankLevel",
            Thresholds.Values(warn = 6000.0), emptyMap(), 120.0,
        )
        assertTrue(group is GroupEdits.Outcome.Written)
        val sourceDoc = store.gaugeDocument(id, tach)!!

        val outcome = store.duplicateInstances(id, page, listOf(tach))
        assertTrue(outcome is DocumentStore.CopyInstancesOutcome.Copied, "got $outcome")
        outcome as DocumentStore.CopyInstancesOutcome.Copied
        val copyRef = outcome.refs.single()
        assertNotEquals(tach, copyRef)
        assertTrue(copyRef.length == 26 && copyRef.none { it.isLowerCase() }, "expected a fresh ULID, got $copyRef")

        val copyDoc = store.gaugeDocument(id, copyRef)!!
        assertEquals(copyRef, GaugeFiles.id(copyDoc))
        assertEquals("Tach copy", GaugeFiles.name(copyDoc))
        assertEquals(sourceDoc["schema_version"], copyDoc["schema_version"])
        assertEquals(sourceDoc["data"], copyDoc["data"])
        assertEquals(sourceDoc["renderer"], copyDoc["renderer"])
        assertEquals(sourceDoc["style"], copyDoc["style"])
        assertEquals(sourceDoc["motion"], copyDoc["motion"])
        assertEquals(sourceDoc["assets"], copyDoc["assets"])
        assertEquals(tach, GaugeFiles.id(store.gaugeDocument(id, tach)!!))
        assertEquals("Tach", GaugeFiles.name(store.gaugeDocument(id, tach)!!))

        val dash = dashObject(store)
        val sourceItem = instanceOf(dash, tach)
        val copyItem = instanceOf(dash, copyRef)
        assertEquals("fuelTankLevel", copyItem["channel_override"]!!.jsonPrimitive.content)
        assertNull(copyItem["group"], "copies do not inherit group membership")
        assertEquals("alarm", sourceItem["group"]!!.jsonPrimitive.content)
        assertEquals(sourceItem["z"], copyItem["z"], "the copy keeps the source z and wins ties by item order")
        assertEquals(listOf(0.05, 0.09, 0.4, 0.88), layoutValues(layoutOf(dash, copyRef)))
        // The source item is untouched.
        assertEquals(listOf(0.02, 0.06, 0.4, 0.88), layoutValues(layoutOf(dash, tach)))
        // Group membership still names only the source.
        val groupJson = (dash["groups"] as JsonArray).first().jsonObject
        assertEquals(1, groupJson["members"]!!.jsonArray.size)
        assertEquals(tach, groupJson["members"]!!.jsonArray.first().jsonObject["gauge_ref"]!!.jsonPrimitive.content)
        // Nothing touched on disk before Save.
        assertFalse(store.gaugeFile(id, copyRef).exists())
        assertTrue(outcome.state.dirty)

        // A second duplicate of the same source gets the next free copy name.
        val second = store.duplicateInstances(id, page, listOf(tach)) as DocumentStore.CopyInstancesOutcome.Copied
        val secondRef = second.refs.single()
        assertNotEquals(copyRef, secondRef)
        assertEquals("Tach copy 2", GaugeFiles.name(store.gaugeDocument(id, secondRef)!!))

        assertTrue(store.saveSession(id))
        assertEquals("Tach copy", GaugeFiles.name(store.gaugeDocument(id, copyRef)!!))
        assertTrue(store.gaugeFile(id, copyRef).isFile)
        assertTrue(store.gaugeFile(id, secondRef).isFile)
        assertEquals("Tach", GaugeFiles.name(store.gaugeDocument(id, tach)!!))
    }

    @Test
    fun `duplicating several refs is one undo step and undo restores source untouched`() {
        val store = thawed()
        store.openSession(id)
        val beforeDash = dashObject(store)
        val beforeGauges = store.sessionState(id)!!.gaugesJson.toSet()

        val outcome = store.duplicateInstances(id, page, listOf(tach, boost)) as DocumentStore.CopyInstancesOutcome.Copied
        assertEquals(2, outcome.refs.size)
        assertEquals(2, outcome.state.gaugesJson.size - beforeGauges.size)
        val dashAfter = dashObject(store)
        assertEquals(2, dashAfter["pages"]!!.jsonArray.first().jsonObject["items"]!!.jsonArray.size -
            beforeDash["pages"]!!.jsonArray.first().jsonObject["items"]!!.jsonArray.size)
        assertTrue(beforeGauges.isNotEmpty())

        assertTrue(store.undoSession(id) != null)
        assertEquals(beforeDash, dashObject(store))
        assertEquals(beforeGauges, store.sessionState(id)!!.gaugesJson.toSet())
        assertFalse(store.sessionState(id)!!.dirty)
        assertNull(store.gaugeDocument(id, outcome.refs.first()))
    }

    @Test
    fun `duplicate and paste carry the stored alternate layout rect with the same offset`() {
        val store = thawed()
        // Store an edited alternate layout first.
        store.openSession(id, "portrait")!!
        store.patchDash(
            id,
            JsonObject(
                mapOf(
                    "pages" to JsonObject(
                        mapOf(page to JsonObject(mapOf(tach to JsonObject(mapOf("layout" to OrientationLayouts.rectJson(0.2, 0.2, 0.3, 0.3)))))),
                    ),
                ),
            ).toString(),
        )
        assertTrue(store.saveSession(id))
        store.discardSession(id)
        val storedSourceAlt = store.loadLayouts(id).alternate!!.pages[page]!!.jsonObject[tach]!!.jsonObject

        store.openSession(id, "landscape")!!
        val outcome = store.duplicateInstances(id, page, listOf(tach)) as DocumentStore.CopyInstancesOutcome.Copied
        val ref = outcome.refs.single()
        val bufferDash = dashObject(store)
        assertEquals(listOf(0.05, 0.09, 0.4, 0.88), layoutValues(layoutOf(bufferDash, ref)))
        // Before Save the alternate rect is buffered (not on disk yet).
        val beforeSaveAlt = store.loadLayouts(id)
        assertEquals(0.2, double(beforeSaveAlt.alternate!!.pages[page]!!.jsonObject[tach]!!.jsonObject, "x"), 1e-9)
        assertTrue(store.saveSession(id))
        val savedDash = committedDash(store)
        assertEquals(listOf(0.05, 0.09, 0.4, 0.88), layoutValues(layoutOf(savedDash, ref)))
        val alt = store.loadLayouts(id).alternate!!
        val copyAlt = alt.pages[page]!!.jsonObject[ref]!!.jsonObject
        assertEquals(
            layoutValues(InstanceCopies.offsetLayout(storedSourceAlt)),
            layoutValues(copyAlt),
            "alternate rect offsets from the source alternate rect",
        )
    }

    @Test
    fun `duplicate in the alternate session updates both layouts with the document copy offset`() {
        val store = thawed()
        store.openSession(id, "portrait")!!
        val outcome = store.duplicateInstances(id, page, listOf(tach)) as DocumentStore.CopyInstancesOutcome.Copied
        val ref = outcome.refs.single()
        val rendered = dashObject(store)
        // Active alternate rect: fit-copied source rect then +0.03 offset, grid snapped.
        val fitSource = OrientationLayouts.fitCopyRect(
            OrientationLayouts.rectJson(0.02, 0.06, 0.4, 0.88),
            2.1667,
            1.0 / 2.1667,
        )
        val expectedAlt = InstanceCopies.offsetLayout(fitSource)
        assertEquals(layoutValues(expectedAlt), layoutValues(layoutOf(rendered, ref)))
        assertTrue(store.saveSession(id))
        val savedDoc = committedDash(store)
        // Shared document gets the offset document rect.
        assertEquals(listOf(0.05, 0.09, 0.4, 0.88), layoutValues(layoutOf(savedDoc, ref)))
        val alt = store.loadLayouts(id).alternate!!
        assertEquals(layoutValues(expectedAlt), layoutValues(alt.pages[page]!!.jsonObject[ref]!!.jsonObject))
    }

    @Test
    fun `copy selection snapshots without mutating the buffer and paste mints fresh docs each time`() {
        val store = thawed()
        store.openSession(id)
        val beforeDash = dashObject(store)
        val beforeGauges = store.sessionState(id)!!.gaugesJson.toSet()
        val clipboard = store.copySelection(id, page, listOf(tach))!!
        assertEquals(1, clipboard.size)
        val entry = clipboard.single()
        assertEquals(tach, entry.gaugeRef)
        assertEquals(tach, GaugeFiles.id(entry.gauge))
        assertEquals(beforeDash, dashObject(store))
        assertEquals(beforeGauges, store.sessionState(id)!!.gaugesJson.toSet())
        assertFalse(store.sessionState(id)!!.dirty)
        assertFalse(store.sessionState(id)!!.canUndo)

        val first = store.pasteInstances(id, page, listOf(entry)) as DocumentStore.CopyInstancesOutcome.Copied
        val firstRef = first.refs.single()
        val second = store.pasteInstances(id, page, listOf(entry)) as DocumentStore.CopyInstancesOutcome.Copied
        val secondRef = second.refs.single()
        assertNotEquals(firstRef, secondRef)
        assertNotEquals(tach, firstRef)
        assertNotEquals(tach, secondRef)
        assertEquals("Tach copy", GaugeFiles.name(store.gaugeDocument(id, firstRef)!!))
        assertEquals("Tach copy 2", GaugeFiles.name(store.gaugeDocument(id, secondRef)!!))
        val dash = dashObject(store)
        assertEquals(listOf(0.05, 0.09, 0.4, 0.88), layoutValues(layoutOf(dash, firstRef)))
        assertEquals(listOf(0.05, 0.09, 0.4, 0.88), layoutValues(layoutOf(dash, secondRef)))
        assertNull(instanceOf(dash, firstRef)["group"])
        assertEquals(GaugeFiles.name(store.gaugeDocument(id, tach)!!), "Tach")
        assertTrue(store.undoSession(id) != null)
        assertNull(store.gaugeDocument(id, secondRef))
        assertNotNull(store.gaugeDocument(id, firstRef))
        assertTrue(store.undoSession(id) != null)
        assertNull(store.gaugeDocument(id, firstRef))
        assertEquals(beforeDash, dashObject(store))
    }

    @Test
    fun `paste uses the gauge snapshot taken at copy time even after the source changes`() {
        val store = thawed()
        store.openSession(id)
        val clipboard = store.copySelection(id, page, listOf(tach))!!
        store.setGaugeUnits(id, tach, "kN")
        val pasted = store.pasteInstances(id, page, clipboard) as DocumentStore.CopyInstancesOutcome.Copied
        val ref = pasted.refs.single()
        assertEquals("rpm", store.gaugeDocument(id, ref)!!["data"]!!.jsonObject["units"]!!.jsonPrimitive.content)
        assertEquals("kN", store.gaugeDocument(id, tach)!!["data"]!!.jsonObject["units"]!!.jsonPrimitive.content)
    }

    @Test
    fun `clipboard snapshots the alternate rect at copy time and paste ignores a later source move`() {
        val store = thawed()
        store.openSession(id, "portrait")!!
        val altAtCopy = OrientationLayouts.rectJson(0.21, 0.22, 0.31, 0.32)
        val altAfterCopy = OrientationLayouts.rectJson(0.61, 0.62, 0.21, 0.22)
        assertNotNull(store.applyLayouts(id, page, mapOf(tach to altAtCopy)))

        val clipboard = store.copySelection(id, page, listOf(tach))!!
        assertEquals(altAtCopy, clipboard.single().alternateRect)

        // Move the source's live alternate rect after the copy.
        assertNotNull(store.applyLayouts(id, page, mapOf(tach to altAfterCopy)))

        val pasted = store.pasteInstances(id, page, clipboard) as DocumentStore.CopyInstancesOutcome.Copied
        val ref = pasted.refs.single()
        val rendered = dashObject(store)
        assertEquals(
            layoutValues(InstanceCopies.offsetLayout(altAtCopy)),
            layoutValues(layoutOf(rendered, ref)),
            "copy's active alternate rect offsets the copy-time snapshot, not the moved source",
        )
        assertEquals(
            layoutValues(altAfterCopy),
            layoutValues(layoutOf(rendered, tach)),
            "source alternate rect keeps its later move",
        )
        // The shared document gets the document-layout copy offset, not either alt rect.
        assertTrue(store.saveSession(id))
        val savedDash = committedDash(store)
        assertEquals(listOf(0.05, 0.09, 0.4, 0.88), layoutValues(layoutOf(savedDash, ref)))
        val savedAlt = store.loadLayouts(id).alternate!!.pages[page]!!.jsonObject
        assertEquals(
            layoutValues(InstanceCopies.offsetLayout(altAtCopy)),
            layoutValues(savedAlt[ref]!!.jsonObject),
        )
    }

    @Test
    fun `duplicate snapshots the current live alternate rect and unedited alternate copy has null snapshot`() {
        val store = thawed()
        store.openSession(id, "portrait")!!
        // Before any action the alternate is unedited: copy snapshots null and
        // paste falls back to fitting the document rect.
        val unedited = store.copySelection(id, page, listOf(tach))!!
        assertNull(unedited.single().alternateRect)

        val movedAlt = OrientationLayouts.rectJson(0.41, 0.42, 0.21, 0.22)
        assertNotNull(store.applyLayouts(id, page, mapOf(tach to movedAlt)))
        val duplicated = store.duplicateInstances(id, page, listOf(tach))
            as DocumentStore.CopyInstancesOutcome.Copied
        val ref = duplicated.refs.single()
        val rendered = dashObject(store)
        assertEquals(
            layoutValues(InstanceCopies.offsetLayout(movedAlt)),
            layoutValues(layoutOf(rendered, ref)),
        )
        assertTrue(store.saveSession(id))
        val savedAlt = store.loadLayouts(id).alternate!!.pages[page]!!.jsonObject
        assertEquals(
            layoutValues(InstanceCopies.offsetLayout(movedAlt)),
            layoutValues(savedAlt[ref]!!.jsonObject),
        )
        assertEquals(listOf(0.05, 0.09, 0.4, 0.88), layoutValues(layoutOf(committedDash(store), ref)))
    }

    @Test
    fun `paste refuses empty clipboard and still works with empty refs copy`() {
        val store = thawed()
        store.openSession(id)
        assertEquals(emptyList(), store.copySelection(id, page, emptyList()))
        val outcome = store.pasteInstances(id, page, emptyList())
        assertTrue(outcome is DocumentStore.CopyInstancesOutcome.Refused)
    }

    // -- delete and prune --------------------------------------------------------

    @Test
    fun `delete prunes group membership locks and unreferenced gauge docs in one undo step`() {
        val store = thawed()
        store.openSession(id)
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), 120.0,
                fallbacks = listOf("MAPValue"),
            ) is GroupEdits.Outcome.Written,
        )
        assertTrue(store.joinGroup(id, page, boost, "alarm") is GroupEdits.Outcome.Written)
        assertTrue(store.setLocked(id, page, listOf(tach, boost), true) != null)
        val beforeDeleteDash = dashObject(store)

        val deletion = store.deleteInstances(id, page, listOf(tach))
        assertTrue(deletion is DocumentStore.DeleteInstancesOutcome.Deleted)
        deletion as DocumentStore.DeleteInstancesOutcome.Deleted
        assertEquals(listOf(tach), deletion.refs)
        assertEquals(listOf(tach), deletion.gaugeIds)
        assertFalse("page-main::fixture-tach" in deletion.state.lockedKeys)
        assertTrue("page-main::fixture-boost" in deletion.state.lockedKeys)
        val dash = dashObject(store)
        assertNull(DocumentStore.instanceOf(dash, page, tach))
        assertNotNull(DocumentStore.instanceOf(dash, page, boost))
        val group = (dash["groups"] as JsonArray).single().jsonObject
        assertEquals(listOf(boost), group["members"]!!.jsonArray.map { it.jsonObject["gauge_ref"]!!.jsonPrimitive.content })
        assertNull(store.gaugeDocument(id, tach), "the last reference is removed from the buffer")
        assertNotNull(store.gaugeDocument(id, boost))
        assertTrue(store.gaugeFile(id, tach).isFile, "nothing is deleted before Save")

        // Undo restores the item, group member, lock and gauge document in one step.
        assertTrue(store.undoSession(id) != null)
        assertNotNull(store.gaugeDocument(id, tach))
        assertEquals("alarm", instanceOf(dashObject(store), tach)["group"]!!.jsonPrimitive.content)
        assertTrue("page-main::fixture-tach" in store.sessionState(id)!!.lockedKeys)
        assertEquals(beforeDeleteDash, dashObject(store))

        // Redo, then Save deletes the gauge file and the lock key; undo after Save can restore both.
        assertTrue(store.redoSession(id) != null)
        assertTrue(store.saveSession(id))
        assertFalse(store.gaugeFile(id, tach).isFile)
        assertEquals(setOf("page-main::fixture-boost"), store.loadLocks(id))
        assertTrue(store.undoSession(id) != null)
        assertTrue(store.saveSession(id))
        assertTrue(store.gaugeFile(id, tach).isFile)
        assertEquals(setOf("page-main::fixture-tach", "page-main::fixture-boost"), store.loadLocks(id))
    }

    @Test
    fun `deleting the last members prunes the group and a shared gauge doc survives on another page`() {
        val store = thawed()
        replaceCommittedDash(store) { dash ->
            val pages = dash["pages"]!!.jsonArray
            val pageObj = pages.first().jsonObject
            val items = pageObj["items"]!!.jsonArray
            val boostItem = items.first { it.jsonObject["gauge_ref"]!!.jsonPrimitive.content == boost }.jsonObject
            val pageTwo = JsonObject(
                linkedMapOf(
                    "id" to JsonPrimitive("page-two"),
                    "items" to JsonArray(listOf(boostItem)),
                ),
            )
            JsonObject(dash + ("pages" to JsonArray(pages + pageTwo)))
        }
        store.openSession(id)
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ) is GroupEdits.Outcome.Written,
        )
        val deletion = store.deleteInstances(id, page, listOf(boost)) as DocumentStore.DeleteInstancesOutcome.Deleted
        assertEquals(listOf(boost), deletion.refs)
        assertTrue(deletion.gaugeIds.isEmpty(), "the doc is still placed on another page")
        assertNotNull(store.gaugeDocument(id, boost))
        val dashAfterFirstDelete = dashObject(store)
        assertNotNull(
            DocumentStore.instanceOf(dashAfterFirstDelete, "page-two", boost),
            "dash=$dashAfterFirstDelete",
        )

        // Deleting the last member of the group drops the group entirely.
        val second = store.deleteInstances(id, page, listOf(tach)) as DocumentStore.DeleteInstancesOutcome.Deleted
        assertEquals(listOf(tach), second.gaugeIds)
        val dash = dashObject(store)
        assertNull(dash["groups"])
        assertNull(store.gaugeDocument(id, tach))
        assertNotNull(store.gaugeDocument(id, boost))
    }

    // -- z-order -----------------------------------------------------------------

    @Test
    fun `reorderInstances is one shared-dash action and a no-op keeps history untouched`() {
        val store = thawed()
        store.openSession(id)
        val before = dashObject(store)
        assertTrue(store.canMoveInstances(id, page, listOf(trim), ZOrderCommand.BringForward))
        assertFalse(store.canMoveInstances(id, page, listOf("fixture-wb-fault-lamp"), ZOrderCommand.BringForward))

        val moved = store.reorderInstances(id, page, listOf(trim), ZOrderCommand.BringForward)
        assertNotNull(moved)
        val dash = dashObject(store)
        val items = dash["pages"]!!.jsonArray.first().jsonObject["items"]!!.jsonArray.map { it.jsonObject }
        assertEquals(items.map { it["gauge_ref"]!!.jsonPrimitive.content }, before["pages"]!!.jsonArray.first().jsonObject["items"]!!.jsonArray.map { it.jsonObject["gauge_ref"]!!.jsonPrimitive.content })
        val zs = items.associate { it["gauge_ref"]!!.jsonPrimitive.content to (it["z"] as? JsonPrimitive)?.contentOrNull?.toInt() }
        assertEquals(setOf(0, 1, 2, 3, 4, 5, 6), zs.values.toSet())
        assertTrue(zs.values.all { it != null && it >= 0 })
        // trim moved just above coolant in effective order.
        assertTrue(zs.getValue("fixture-coolant")!! < zs.getValue(trim)!!)
        assertTrue(zs.getValue(trim)!! < zs.getValue("fixture-battery-lamp")!!)

        // A no-op reports null and leaves history alone.
        val depthBefore = store.sessionState(id)!!.serial
        assertNull(store.reorderInstances(id, page, listOf("fixture-wb-fault-lamp"), ZOrderCommand.BringForward))
        assertEquals(depthBefore, store.sessionState(id)!!.serial)

        assertTrue(store.undoSession(id) != null)
        assertEquals(before, dashObject(store))
        assertFalse(store.sessionState(id)!!.dirty)
    }

    // -- attributes --------------------------------------------------------------

    @Test
    fun `pasteGaugeAttributes applies one subset to several docs as one action and skips missing ids`() {
        val store = thawed()
        store.openSession(id)
        val source = store.gaugeDocument(id, tach)!!
        val boostBefore = store.gaugeDocument(id, boost)!!
        val trimBefore = store.gaugeDocument(id, trim)!!

        val pasted = store.pasteGaugeAttributes(
            id,
            listOf(boost, trim, "missing-gauge"),
            source,
            AttributeSubset.Data,
        )!!
        assertEquals(2, pasted.changed)
        assertTrue(pasted.state.canUndo)
        val boostAfter = store.gaugeDocument(id, boost)!!
        assertEquals(source["data"], boostAfter["data"])
        assertEquals(GaugeFiles.id(boostBefore), GaugeFiles.id(boostAfter))
        assertEquals(GaugeFiles.name(boostBefore), GaugeFiles.name(boostAfter))
        assertEquals(boostBefore["renderer"], boostAfter["renderer"])
        assertEquals(source["data"], store.gaugeDocument(id, trim)!!["data"])
        assertEquals(source, store.gaugeDocument(id, tach), "the source is untouched")

        // A second identical paste changes nothing.
        val second = store.pasteGaugeAttributes(id, listOf(boost, trim), source, AttributeSubset.Data)!!
        assertEquals(0, second.changed)
        assertTrue(store.undoSession(id) != null)
        assertEquals(boostBefore["data"], store.gaugeDocument(id, boost)!!["data"])
        assertNull(store.undoSession(id))
    }

    @Test
    fun `pasteGaugeAttributes All and Look keep identity and remove absent source keys`() {
        val store = thawed()
        store.openSession(id)
        val source = JsonObject(
            mapOf(
                "schema_version" to JsonPrimitive(2),
                "id" to JsonPrimitive("source-id"),
                "name" to JsonPrimitive("Source"),
                "data" to JsonObject(mapOf("channel" to JsonPrimitive("map"), "range" to JsonObject(mapOf("min" to JsonPrimitive(0), "max" to JsonPrimitive(10))))),
                "renderer" to JsonObject(mapOf("id" to JsonPrimitive("label"))),
                "motion" to JsonObject(mapOf("preset" to JsonPrimitive("smooth"))),
            ),
        )
        val idBefore = store.gaugeDocument(id, boost)!!
        val pasted = store.pasteGaugeAttributes(id, listOf(boost), source, AttributeSubset.All)!!
        assertEquals(1, pasted.changed)
        val after = store.gaugeDocument(id, boost)!!
        assertEquals(GaugeFiles.id(idBefore), GaugeFiles.id(after))
        assertEquals(GaugeFiles.name(idBefore), GaugeFiles.name(after))
        assertEquals(idBefore["renderer"], after["renderer"])
        assertEquals(source["data"], after["data"])
        assertEquals(source["motion"], after["motion"])
        assertFalse("style" in after)
        assertFalse("assets" in after)
        assertTrue(store.undoSession(id) != null)
        assertEquals(idBefore, store.gaugeDocument(id, boost))
    }

    @Test
    fun `clearInstanceOverrides removes override fields but keeps layout z group and anchor`() {
        val store = thawed()
        replaceCommittedDash(store) { dash ->
            val pages = dash["pages"]!!.jsonArray.map { pageEl ->
                val pageObj = pageEl.jsonObject
                if (pageObj["id"]!!.jsonPrimitive.content != page) return@map pageEl
                val items = pageObj["items"]!!.jsonArray.map { itemEl ->
                    val item = itemEl.jsonObject
                    if (item["gauge_ref"]!!.jsonPrimitive.content != tach) return@map itemEl
                    val stateStyle = JsonObject(
                        mapOf(
                            "warn" to JsonObject(
                                mapOf(
                                    "style" to JsonObject(
                                        mapOf("palette" to JsonObject(mapOf("warn" to JsonPrimitive("#00ff00")))),
                                    ),
                                ),
                            ),
                        ),
                    )
                    JsonObject(
                        item + mapOf(
                            "channel_override" to JsonPrimitive("fuelTankLevel"),
                            "motion_overrides" to JsonObject(mapOf("preset" to JsonPrimitive("smooth"))),
                            "style_overrides" to JsonObject(
                                mapOf("palette" to JsonObject(mapOf("warn" to JsonPrimitive("#ff0000")))),
                            ),
                            "state_style" to stateStyle,
                            "enabled_condition" to JsonPrimitive("rpm > 1000"),
                            "group" to JsonPrimitive("alarm"),
                            "anchor" to JsonPrimitive("center"),
                        ),
                    )
                }
                JsonObject(pageObj + ("items" to JsonArray(items)))
            }
            JsonObject(
                dash + mapOf(
                    "pages" to JsonArray(pages),
                    "groups" to JsonArray(
                        listOf(
                            JsonObject(
                                mapOf(
                                    "id" to JsonPrimitive("alarm"),
                                    "channel" to JsonPrimitive("RPMValue"),
                                    "members" to JsonArray(
                                        listOf(
                                            JsonObject(
                                                mapOf(
                                                    "page_id" to JsonPrimitive(page),
                                                    "gauge_ref" to JsonPrimitive(tach),
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            )
        }
        store.openSession(id)
        val before = instanceOf(dashObject(store), tach)
        assertNotNull(before["channel_override"])
        val cleared = store.clearInstanceOverrides(id, page, tach)
        assertNotNull(cleared)
        val after = instanceOf(dashObject(store), tach)
        for (key in listOf("channel_override", "motion_overrides", "style_overrides", "state_style", "enabled_condition")) {
            assertNull(after[key], "$key must be cleared")
        }
        assertEquals(before["layout"], after["layout"])
        assertEquals(before["z"], after["z"])
        assertEquals(before["group"], after["group"])
        assertEquals(before["anchor"], after["anchor"])
        assertNull(store.clearInstanceOverrides(id, page, tach), "second clear is a no-op")
        assertTrue(store.undoSession(id) != null)
        assertEquals(before, instanceOf(dashObject(store), tach))
    }

    // -- layouts -----------------------------------------------------------------

    @Test
    fun `applyLayouts updates several rects in the document layout as one action`() {
        val store = thawed()
        store.openSession(id)
        store.patchDash(
            id,
            JsonObject(
                mapOf(
                    "pages" to JsonObject(
                        mapOf(page to JsonObject(mapOf(tach to JsonObject(mapOf("channel" to JsonPrimitive("fuelTankLevel")))))),
                    ),
                ),
            ).toString(),
        )
        val before = dashObject(store)
        val rects = mapOf(
            tach to OrientationLayouts.rectJson(0.1, 0.2, 0.3, 0.4),
            boost to OrientationLayouts.rectJson(0.5, 0.6, 0.2, 0.2),
            "unknown" to OrientationLayouts.rectJson(0.0, 0.0, 0.1, 0.1),
        )
        val state = store.applyLayouts(id, page, rects)
        assertNotNull(state)
        val dash = dashObject(store)
        assertEquals(listOf(0.1, 0.2, 0.3, 0.4), layoutValues(layoutOf(dash, tach)))
        assertEquals(listOf(0.5, 0.6, 0.2, 0.2), layoutValues(layoutOf(dash, boost)))
        for (ref in listOf("fixture-trim", "fixture-coolant", "fixture-battery-lamp", "fixture-sd-lamp", "fixture-wb-fault-lamp")) {
            assertEquals(layoutOf(before, ref), layoutOf(dash, ref), "$ref must be untouched")
        }
        assertEquals("fuelTankLevel", instanceOf(dash, tach)["channel_override"]!!.jsonPrimitive.content)
        assertNull(DocumentStore.instanceOf(dash, page, "unknown"))
        assertNull(store.applyLayouts(id, page, rects), "identical rects are a no-op")
        assertTrue(store.undoSession(id) != null)
        assertEquals(before, dashObject(store))
    }

    @Test
    fun `applyLayouts in the alternate layout seeds when unedited and leaves shared dash rects alone`() {
        val store = thawed()
        val originalDash = committedDash(store)
        store.openSession(id, "portrait")
        val rects = mapOf(
            tach to OrientationLayouts.rectJson(0.12, 0.22, 0.32, 0.42),
            boost to OrientationLayouts.rectJson(0.5, 0.5, 0.2, 0.2),
        )
        val state = store.applyLayouts(id, page, rects)
        assertNotNull(state)
        val rendered = dashObject(store)
        assertEquals(listOf(0.12, 0.22, 0.32, 0.42), layoutValues(layoutOf(rendered, tach)))
        assertEquals(listOf(0.5, 0.5, 0.2, 0.2), layoutValues(layoutOf(rendered, boost)))
        assertNull(store.applyLayouts(id, page, rects), "second identical apply is a no-op")
        assertTrue(store.saveSession(id))
        val savedDoc = committedDash(store)
        assertEquals(
            layoutOf(originalDash, tach),
            layoutOf(savedDoc, tach),
            "shared dash document rects stay the document layout's",
        )
        val alt = store.loadLayouts(id).alternate!!
        assertEquals(listOf(0.12, 0.22, 0.32, 0.42), layoutValues(alt.pages[page]!!.jsonObject[tach]!!.jsonObject))
        assertEquals(listOf(0.5, 0.5, 0.2, 0.2), layoutValues(alt.pages[page]!!.jsonObject[boost]!!.jsonObject))
        // Every other instance was fit-copied into the freshly seeded alternate.
        val expectedTrim = OrientationLayouts.fitCopyRect(layoutOf(originalDash, trim), 2.1667, 1.0 / 2.1667)
        assertEquals(layoutValues(expectedTrim), layoutValues(alt.pages[page]!!.jsonObject[trim]!!.jsonObject))
    }

    @Test
    fun `resetInstanceLayout restores only the document layout rect and keeps overrides`() {
        val store = thawed()
        store.openSession(id)
        store.patchDash(id, patchAuto(0.44))
        val before = instanceOf(dashObject(store), tach)
        assertEquals(0.44, double(before["layout"]!!.jsonObject, "x"), 1e-9)
        val state = store.resetInstanceLayout(id, page, tach)
        assertNotNull(state)
        val after = instanceOf(dashObject(store), tach)
        assertEquals(layoutValues(layoutOf(committedDash(store), tach)), layoutValues(after["layout"]!!.jsonObject))
        assertEquals("fuelTankLevel", after["channel_override"]!!.jsonPrimitive.content)
        assertEquals(before["z"], after["z"])
        assertEquals(before["group"], after["group"])
        assertNull(store.resetInstanceLayout(id, page, tach), "already at baseline is a no-op")
        assertTrue(store.undoSession(id) != null)
        assertEquals(before, instanceOf(dashObject(store), tach))
    }

    @Test
    fun `resetInstanceLayout in the alternate layout fit-copies the baseline rect and keeps shared fields`() {
        val store = thawed()
        store.openSession(id, "portrait")
        store.patchDash(
            id,
            JsonObject(
                mapOf(
                    "pages" to JsonObject(
                        mapOf(page to JsonObject(mapOf(tach to JsonObject(mapOf("layout" to OrientationLayouts.rectJson(0.42, 0.3, 0.2, 0.2), "channel" to JsonPrimitive("fuelTankLevel")))))),
                    ),
                ),
            ).toString(),
        )
        val baselineLayout = OrientationLayouts.rectJson(0.02, 0.06, 0.4, 0.88)
        val expected = OrientationLayouts.fitCopyRect(baselineLayout, 2.1667, 1.0 / 2.1667)
        val before = layoutValues(layoutOf(dashObject(store), tach))
        val state = store.resetInstanceLayout(id, page, tach)
        assertNotNull(state)
        val rendered = dashObject(store)
        assertEquals(layoutValues(expected), layoutValues(layoutOf(rendered, tach)))
        assertEquals("fuelTankLevel", instanceOf(rendered, tach)["channel_override"]!!.jsonPrimitive.content)
        assertNull(store.resetInstanceLayout(id, page, tach))
        assertTrue(store.undoSession(id) != null)
        assertEquals(before, layoutValues(layoutOf(dashObject(store), tach)))
    }

    @Test
    fun `resetInstanceLayout without a baseline item is a no-op`() {
        val store = thawed()
        // A phone-authored gauge with no Baseline item.
        store.dashFile(id).writeText(
            JsonObject(committedDash(store) + ("name" to JsonPrimitive("Fixture"))).toString(),
        )
        store.openSession(id)
        val added = store.addGauge(id, page, sampleGauge("added-gauge"), GaugeFiles.centrePlacement())
        assertTrue(added is DocumentStore.AddGaugeOutcome.Added)
        val ref = (added as DocumentStore.AddGaugeOutcome.Added).gaugeId
        assertNull(store.resetInstanceLayout(id, page, ref))
    }

    // -- placement locks ---------------------------------------------------------

    @Test
    fun `locks save load and remove their sidecar file atomically`() {
        val store = thawed()
        assertEquals(emptySet(), store.loadLocks(id))
        assertFalse(store.locksFile(id).exists())
        val key = PlacementLocks.key(page, tach)
        store.saveLocks(id, setOf(key))
        assertTrue(store.locksFile(id).isFile)
        assertEquals(setOf(key), store.loadLocks(id))
        assertEquals(setOf(key), PlacementLocks.decode(store.locksFile(id).readText()))
        store.saveLocks(id, emptySet())
        assertFalse(store.locksFile(id).exists())
    }

    @Test
    fun `a corrupt locks file throws on load and session open`() {
        val store = thawed()
        store.locksFile(id).writeText("{ not a locks file")
        assertFailsWith<DocumentException> { store.loadLocks(id) }
        assertFailsWith<DocumentException> { store.openSession(id) }
    }

    @Test
    fun `lock toggle is undoable saved and discarded without touching committed locks`() {
        val store = thawed()
        val key = PlacementLocks.key(page, tach)
        store.openSession(id)
        assertFalse(store.isInstanceLocked(id, page, tach))

        val locked = store.setLocked(id, page, listOf(tach), true)
        assertNotNull(locked)
        assertEquals(setOf(key), locked.lockedKeys)
        assertTrue(locked.dirty)
        assertTrue(locked.canUndo)
        assertNull(store.setLocked(id, page, listOf(tach), true), "locking again is a no-op")
        assertFalse(store.locksFile(id).exists(), "nothing is written before Save")

        assertTrue(store.undoSession(id) != null)
        assertFalse(store.isInstanceLocked(id, page, tach))
        assertFalse(store.sessionState(id)!!.dirty)
        assertTrue(store.redoSession(id) != null)
        assertTrue(store.isInstanceLocked(id, page, tach))

        assertTrue(store.saveSession(id))
        assertTrue(store.locksFile(id).isFile)
        assertEquals(setOf(key), store.loadLocks(id))
        assertFalse(store.sessionState(id)!!.dirty)

        // Toggling and discarding leaves the committed file as it was.
        assertNotNull(store.setLocked(id, page, listOf(boost), true))
        assertNotNull(store.setLocked(id, page, listOf(tach), false))
        store.discardSession(id)
        assertEquals(setOf(key), store.loadLocks(id))
        assertEquals(setOf(key), store.openSession(id)!!.lockedKeys)
    }

    @Test
    fun `the recovery draft carries placement locks`() {
        val store = thawed()
        store.openSession(id)
        val key = PlacementLocks.key(page, tach)
        assertNotNull(store.setLocked(id, page, listOf(tach), true))
        store.flushScratch(id)
        val draft = Json.parseToJsonElement(store.sessionDraftFile(id).readText()).jsonObject
        assertEquals(
            listOf(key),
            draft["locked_placements"]!!.jsonArray.map { it.jsonPrimitive.content },
        )

        val restarted = DocumentStore(File(tmp, "library"))
        val restored = restarted.openSession(id)!!
        assertTrue(restored.restored)
        assertEquals(setOf(key), restored.lockedKeys)
        assertTrue(restarted.isInstanceLocked(id, page, tach))
        // Discard still leaves the committed locks file absent.
        restarted.discardSession(id)
        assertFalse(restarted.locksFile(id).exists())
    }

    @Test
    fun `reset all prunes locks for placements the baseline no longer carries`() {
        val store = thawed()
        store.openSession(id)
        val added = store.addGauge(id, page, sampleGauge("added-gauge"), GaugeFiles.centrePlacement())
        val addedRef = (added as DocumentStore.AddGaugeOutcome.Added).gaugeId
        assertNotNull(store.setLocked(id, page, listOf(addedRef, boost), true))
        assertTrue(store.resetToBaseline(id))
        val keys = store.sessionState(id)!!.lockedKeys
        assertFalse(PlacementLocks.key(page, addedRef) in keys)
        assertTrue(PlacementLocks.key(page, boost) in keys)
    }

    @Test
    fun `a no-session reset prunes stale lock keys for placements the baseline dropped`() {
        val store = thawed()
        // A phone-authored gauge doc and placement on the committed dash.
        val dash = committedDash(store)
        val pageObj = dash["pages"]!!.jsonArray.first().jsonObject
        val addedItem = JsonObject(
            mapOf(
                "gauge_ref" to JsonPrimitive("added-gauge"),
                "layout" to OrientationLayouts.rectJson(0.1, 0.1, 0.2, 0.2),
                "z" to JsonPrimitive(3),
            ),
        )
        val nextDash = JsonObject(
            dash + ("pages" to JsonArray(listOf(JsonObject(pageObj + ("items" to JsonArray(pageObj["items"]!!.jsonArray + addedItem)))) + dash["pages"]!!.jsonArray.drop(1))),
        )
        store.dashFile(id).writeText(nextDash.toString())
        store.gaugeFile(id, "added-gauge").writeText(sampleGauge("added-gauge").toString())
        store.saveLocks(id, setOf(PlacementLocks.key(page, "added-gauge"), PlacementLocks.key(page, boost)))
        assertTrue(store.resetToBaseline(id))
        assertEquals(setOf(PlacementLocks.key(page, boost)), store.loadLocks(id))
    }

    @Test
    fun `replaceGauge rewrites lock keys and alternate layout rect keys`() {
        val store = thawed()
        // Store an alternate layout with a custom rect for tach.
        store.openSession(id, "portrait")!!
        store.patchDash(
            id,
            JsonObject(
                mapOf(
                    "pages" to JsonObject(
                        mapOf(page to JsonObject(mapOf(tach to JsonObject(mapOf("layout" to OrientationLayouts.rectJson(0.33, 0.44, 0.2, 0.2)))))),
                    ),
                ),
            ).toString(),
        )
        assertTrue(store.saveSession(id))
        store.discardSession(id)
        val storedAltRect = store.loadLayouts(id).alternate!!.pages[page]!!.jsonObject[tach]!!.jsonObject

        store.openSession(id, "landscape")!!
        assertNotNull(store.setLocked(id, page, listOf(tach), true))
        val oldDoc = store.gaugeDocument(id, tach)!!
        val newId = GaugeFiles.newId()
        val replacement = GaugeFiles.withId(oldDoc, newId)
        val outcome = store.replaceGauge(id, tach, replacement)
        assertTrue(outcome is DocumentStore.ReplaceGaugeOutcome.Replaced, "got $outcome")
        assertEquals(setOf(PlacementLocks.key(page, newId)), store.sessionState(id)!!.lockedKeys)
        assertTrue(store.isInstanceLocked(id, page, newId))
        assertFalse(store.isInstanceLocked(id, page, tach))
        // The alternate layout's rect follows the new ref, not dropped on Save.
        assertTrue(store.saveSession(id))
        val altPages = store.loadLayouts(id).alternate!!.pages[page]!!.jsonObject
        assertFalse(tach in altPages)
        assertEquals(layoutValues(storedAltRect), layoutValues(altPages[newId]!!.jsonObject))
        assertEquals(setOf(PlacementLocks.key(page, newId)), store.loadLocks(id))
        // Undo restores the old ref, old alternate key and old lock key.
        assertTrue(store.undoSession(id) != null)
        assertEquals(setOf(PlacementLocks.key(page, tach)), store.sessionState(id)!!.lockedKeys)
        assertTrue(store.isInstanceLocked(id, page, tach))
        assertTrue(store.saveSession(id))
        val restoredAlt = store.loadLayouts(id).alternate!!.pages[page]!!.jsonObject
        assertFalse(newId in restoredAlt)
        assertEquals(layoutValues(storedAltRect), layoutValues(restoredAlt[tach]!!.jsonObject))
    }
}
