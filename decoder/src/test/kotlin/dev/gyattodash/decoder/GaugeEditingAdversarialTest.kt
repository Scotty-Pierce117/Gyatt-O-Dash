package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.io.TempDir

/**
 * Adversarial edge-case coverage for the gauge-editing overhaul's decoder
 * seams: copy/paste/duplicate, delete/prune, placement locks, attribute paste,
 * recovery drafts and refused/no-op actions.
 */
class GaugeEditingAdversarialTest {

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

    private fun thawed(name: String = "library"): DocumentStore {
        val store = DocumentStore(File(tmp, name))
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

    private fun replaceCommittedDash(store: DocumentStore, transform: (JsonObject) -> JsonObject) {
        store.dashFile(id).writeText(transform(committedDash(store)).toString())
    }

    private fun editGaugeFile(store: DocumentStore, ref: String, transform: (JsonObject) -> JsonObject) {
        val file = store.gaugeFile(id, ref)
        val doc = Json.parseToJsonElement(file.readText()).jsonObject
        file.writeText(transform(doc).toString())
    }

    private fun withSecondPage(dash: JsonObject, items: List<JsonObject> = emptyList()): JsonObject {
        val pages = dash["pages"]!!.jsonArray
        val pageTwo = JsonObject(
            linkedMapOf(
                "id" to JsonPrimitive("page-two"),
                "items" to JsonArray(items),
            ),
        )
        return JsonObject(dash + ("pages" to JsonArray(pages + pageTwo)))
    }

    private fun freshUlid(ref: String) {
        assertEquals(26, ref.length, "expected a 26-char ULID, got $ref")
        assertTrue(
            ref.all { it in "0123456789ABCDEFGHJKMNPQRSTVWXYZ" },
            "expected a Crockford ULID, got $ref",
        )
        assertFalse(ref.startsWith(GaugeLibrary.FACTORY_ID_PREFIX), "copy must not be factory-prefixed: $ref")
    }

    private fun sampleGauge(gaugeId: String, name: String, channel: String): JsonObject = JsonObject(
        linkedMapOf(
            "schema_version" to JsonPrimitive(2),
            "id" to JsonPrimitive(gaugeId),
            "name" to JsonPrimitive(name),
            "data" to JsonObject(
                linkedMapOf(
                    "channel" to JsonPrimitive(channel),
                    "range" to JsonObject(
                        linkedMapOf("min" to JsonPrimitive(0), "max" to JsonPrimitive(100)),
                    ),
                ),
            ),
            "renderer" to JsonObject(mapOf("id" to JsonPrimitive("digital-readout"))),
        ),
    )

    // -- copy / paste / duplicate -------------------------------------------------

    @Test
    fun `repeated paste mints fresh independent docs unique names keeps instance fields drops group and leaves source untouched`() {
        val store = thawed()
        val stateStyle = JsonObject(
            mapOf(
                "warn" to JsonObject(
                    mapOf(
                        "style" to JsonObject(
                            mapOf("palette" to JsonObject(mapOf("warn" to JsonPrimitive("#ff0000")))),
                        ),
                    ),
                ),
            ),
        )
        replaceCommittedDash(store) { dash ->
            val pages = dash["pages"]!!.jsonArray.map { pageEl ->
                val pageObj = pageEl.jsonObject
                if (pageObj["id"]!!.jsonPrimitive.content != page) return@map pageEl
                val items = pageObj["items"]!!.jsonArray.map { itemEl ->
                    val item = itemEl.jsonObject
                    if (item["gauge_ref"]!!.jsonPrimitive.content != tach) return@map itemEl
                    JsonObject(
                        item + mapOf<String, JsonElement>(
                            "channel_override" to JsonPrimitive("fuelTankLevel"),
                            "motion_overrides" to JsonObject(mapOf("preset" to JsonPrimitive("smooth"))),
                            "style_overrides" to JsonObject(
                                mapOf("palette" to JsonObject(mapOf("warn" to JsonPrimitive("#00ff00")))),
                            ),
                            "state_style" to stateStyle,
                            "enabled_condition" to JsonPrimitive("rpm > 1000"),
                            "anchor" to JsonPrimitive("center"),
                            "group" to JsonPrimitive("alarm"),
                        ),
                    )
                }
                JsonObject(pageObj + ("items" to JsonArray(items)))
            }
            val group = JsonObject(
                mapOf(
                    "id" to JsonPrimitive("alarm"),
                    "channel" to JsonPrimitive("RPMValue"),
                    "warn" to JsonPrimitive(6000),
                    "members" to JsonArray(
                        listOf(JsonObject(mapOf("page_id" to JsonPrimitive(page), "gauge_ref" to JsonPrimitive(tach)))),
                    ),
                ),
            )
            JsonObject(dash + ("pages" to JsonArray(pages)) + ("groups" to JsonArray(listOf(group))))
        }
        store.openSession(id)
        val sourceDocBefore = store.gaugeDocument(id, tach)!!
        val dashBefore = dashObject(store)
        val sourceItemBefore = instanceOf(dashBefore, tach)
        val serialBefore = store.sessionState(id)!!.serial
        val clipboard = store.copySelection(id, page, listOf(tach))!!
        assertEquals(1, clipboard.size)
        val entry = clipboard.single()
        assertEquals(tach, entry.gaugeRef)
        assertEquals(page, entry.pageId)
        assertEquals(sourceItemBefore, entry.instance)
        assertEquals(sourceDocBefore, entry.gauge)
        val stateAfterCopy = store.sessionState(id)!!
        assertEquals(serialBefore, stateAfterCopy.serial)
        assertFalse(stateAfterCopy.dirty)
        assertFalse(stateAfterCopy.canUndo)

        val first = store.pasteInstances(id, page, clipboard) as DocumentStore.CopyInstancesOutcome.Copied
        val second = store.pasteInstances(id, page, clipboard) as DocumentStore.CopyInstancesOutcome.Copied
        val firstRef = first.refs.single()
        val secondRef = second.refs.single()
        freshUlid(firstRef)
        freshUlid(secondRef)
        assertNotEquals(tach, firstRef)
        assertNotEquals(firstRef, secondRef)
        assertEquals("Tach copy", GaugeFiles.name(store.gaugeDocument(id, firstRef)!!))
        assertEquals("Tach copy 2", GaugeFiles.name(store.gaugeDocument(id, secondRef)!!))
        assertEquals(firstRef, GaugeFiles.id(store.gaugeDocument(id, firstRef)!!))
        assertEquals(secondRef, GaugeFiles.id(store.gaugeDocument(id, secondRef)!!))
        // Copy documents match the source's non-identity fields.
        for (ref in listOf(firstRef, secondRef)) {
            val copyDoc = store.gaugeDocument(id, ref)!!
            for (key in listOf("schema_version", "data", "renderer", "style", "motion", "assets")) {
                assertEquals(sourceDocBefore[key], copyDoc[key], "$key on $ref")
            }
        }
        // Source document and source placement are untouched.
        assertEquals(sourceDocBefore, store.gaugeDocument(id, tach))
        val dash = dashObject(store)
        assertEquals(sourceItemBefore, instanceOf(dash, tach))
        for (ref in listOf(firstRef, secondRef)) {
            val item = instanceOf(dash, ref)
            assertEquals(ref, item["gauge_ref"]!!.jsonPrimitive.content)
            for (key in listOf(
                "channel_override",
                "motion_overrides",
                "style_overrides",
                "state_style",
                "enabled_condition",
                "anchor",
                "z",
            )) {
                assertEquals(sourceItemBefore[key], item[key], "$key preserved on copy $ref")
            }
            assertNull(item["group"], "copies drop group membership")
            assertEquals(listOf(0.05, 0.09, 0.4, 0.88), layoutValues(layoutOf(dash, ref)))
        }
        val group = (dash["groups"] as JsonArray).single().jsonObject
        assertEquals(
            listOf(tach),
            group["members"]!!.jsonArray.map { it.jsonObject["gauge_ref"]!!.jsonPrimitive.content },
        )

        // Two paste actions => two undo steps, each restoring the previous state.
        assertTrue(store.undoSession(id) != null)
        assertNull(store.gaugeDocument(id, secondRef))
        assertNotNull(store.gaugeDocument(id, firstRef))
        assertNull(DocumentStore.instanceOf(dashObject(store), page, secondRef))
        assertTrue(store.undoSession(id) != null)
        assertNull(store.gaugeDocument(id, firstRef))
        assertEquals(dashBefore, dashObject(store))
        assertEquals(sourceDocBefore, store.gaugeDocument(id, tach))
        assertFalse(store.sessionState(id)!!.dirty)
        // Redo both pastes: fresh docs, names and placements come back without recreating the source.
        assertNotNull(store.redoSession(id))
        assertNotNull(store.gaugeDocument(id, firstRef))
        assertNull(store.gaugeDocument(id, secondRef))
        assertNotNull(store.redoSession(id))
        assertEquals("Tach copy", GaugeFiles.name(store.gaugeDocument(id, firstRef)!!))
        assertEquals("Tach copy 2", GaugeFiles.name(store.gaugeDocument(id, secondRef)!!))
        assertNotNull(DocumentStore.instanceOf(dashObject(store), page, secondRef))
        assertEquals(sourceItemBefore, instanceOf(dashObject(store), tach))
    }

    @Test
    fun `copy names stay unique under the cap and offset placement handles extreme rects`() {
        val taken = mutableSetOf<String>()
        val longBase = "x".repeat(80)
        val names = (1..80).map { InstanceCopies.copyName(longBase, taken).also { name -> taken += name } }
        assertTrue(names.all { it.length <= GaugeFiles.MAX_NAME_LENGTH })
        assertEquals(names.size, names.map { it.lowercase() }.toSet().size)
        assertTrue(names.first().endsWith(" copy"))
        assertTrue(names[1].endsWith(" copy 2"))
        assertEquals(
            "Gauge copy 2",
            InstanceCopies.copyName("   ", setOf("Gauge copy")),
        )

        val oversized = InstanceCopies.offsetLayout(
            JsonObject(
                mapOf(
                    "x" to JsonPrimitive(2.0),
                    "y" to JsonPrimitive(-3.0),
                    "w" to JsonPrimitive(2.5),
                    "h" to JsonPrimitive(0.004),
                ),
            ),
        )
        assertEquals(listOf(0.0, 0.0, 1.0, 0.02), layoutValues(oversized).map { Math.round(it * 1e9) / 1e9 })

        val defaults = InstanceCopies.offsetLayout(JsonObject(emptyMap()))
        assertEquals(listOf(0.03, 0.03, 0.24, 0.24), layoutValues(defaults))

        val edge = InstanceCopies.offsetLayout(OrientationLayouts.rectJson(0.66, 0.88, 0.30, 0.15))
        assertEquals(listOf(0.69, 0.85, 0.30, 0.15), layoutValues(edge))
        for (rect in listOf(oversized, defaults, edge)) {
            val x = double(rect, "x")
            val y = double(rect, "y")
            val w = double(rect, "w")
            val h = double(rect, "h")
            assertTrue(x >= 0.0 && y >= 0.0 && x + w <= 1.0 + 1e-9 && y + h <= 1.0 + 1e-9)
            for (field in listOf("x", "y", "w", "h")) {
                val value = double(rect, field)
                assertEquals(0.0, value * 100.0 - kotlin.math.round(value * 100.0), 1e-6, "$field off grid")
            }
        }
    }

    @Test
    fun `copy selection snapshot is stable for layout and gauge after source edits`() {
        val store = thawed()
        store.openSession(id)
        val originalDoc = store.gaugeDocument(id, tach)!!
        val originalLayout = layoutOf(dashObject(store), tach)
        val clipboard = store.copySelection(id, page, listOf(tach))!!

        assertTrue(store.setGaugeUnits(id, tach, "kN") is GaugeEdits.Outcome.Written)
        assertNotNull(
            store.applyLayouts(id, page, mapOf(tach to OrientationLayouts.rectJson(0.5, 0.5, 0.2, 0.2))),
        )
        val sourceAfter = store.gaugeDocument(id, tach)!!
        assertEquals("kN", sourceAfter["data"]!!.jsonObject["units"]!!.jsonPrimitive.content)
        assertEquals(listOf(0.5, 0.5, 0.2, 0.2), layoutValues(layoutOf(dashObject(store), tach)))

        val pasted = store.pasteInstances(id, page, clipboard) as DocumentStore.CopyInstancesOutcome.Copied
        val ref = pasted.refs.single()
        val pastedDoc = store.gaugeDocument(id, ref)!!
        assertEquals(originalDoc["data"], pastedDoc["data"], "paste uses the copy-time gauge snapshot")
        assertEquals(
            layoutValues(InstanceCopies.offsetLayout(originalLayout)),
            layoutValues(layoutOf(dashObject(store), ref)),
            "paste offsets from the copy-time layout, not the source's later rect",
        )
        assertEquals("kN", store.gaugeDocument(id, tach)!!["data"]!!.jsonObject["units"]!!.jsonPrimitive.content)
        assertEquals(listOf(0.5, 0.5, 0.2, 0.2), layoutValues(layoutOf(dashObject(store), tach)))
    }

    @Test
    fun `copy after moving the alternate source pastes the copied alternate rect snapshot`() {
        val store = thawed()
        store.openSession(id, "portrait")!!
        val first = OrientationLayouts.rectJson(0.12, 0.14, 0.22, 0.24)
        val second = OrientationLayouts.rectJson(0.62, 0.64, 0.22, 0.24)
        assertNotNull(store.applyLayouts(id, page, mapOf(tach to first)))
        val clipboard = store.copySelection(id, page, listOf(tach))!!
        assertEquals(first, clipboard.single().alternateRect)
        assertNotNull(store.applyLayouts(id, page, mapOf(tach to second)))

        val pasted = store.pasteInstances(id, page, clipboard) as DocumentStore.CopyInstancesOutcome.Copied
        val ref = pasted.refs.single()
        val rendered = dashObject(store)
        assertEquals(
            layoutValues(InstanceCopies.offsetLayout(first)),
            layoutValues(layoutOf(rendered, ref)),
        )
        assertEquals(
            layoutValues(second),
            layoutValues(layoutOf(rendered, tach)),
        )
        // An unedited alternate snapshots null rather than reading alt pages later.
        val fresh = thawed()
        fresh.openSession(id, "portrait")!!
        assertNull(fresh.copySelection(id, page, listOf(tach))!!.single().alternateRect)
    }

    @Test
    fun `cross page paste creates copies on the target page and leaves an unedited alternate unseeded`() {
        val store = thawed()
        replaceCommittedDash(store) { dash -> withSecondPage(dash) }
        store.openSession(id)
        assertTrue(store.loadLayouts(id).isEmpty, "alternate starts unedited")
        val sourcePageBefore = dashObject(store)["pages"]!!.jsonArray.first().jsonObject

        val clipboard = store.copySelection(id, page, listOf(boost, tach))!!
        val pasted = store.pasteInstances(id, "page-two", clipboard) as DocumentStore.CopyInstancesOutcome.Copied
        assertEquals(2, pasted.refs.size)
        val (boostCopy, tachCopy) = pasted.refs
        freshUlid(boostCopy)
        freshUlid(tachCopy)
        assertEquals("Manifold copy", GaugeFiles.name(store.gaugeDocument(id, boostCopy)!!))
        assertEquals("Tach copy", GaugeFiles.name(store.gaugeDocument(id, tachCopy)!!))

        val dash = dashObject(store)
        assertEquals(sourcePageBefore, dash["pages"]!!.jsonArray.first().jsonObject, "source page unchanged")
        val pageTwo = dash["pages"]!!.jsonArray.first { it.jsonObject["id"]!!.jsonPrimitive.content == "page-two" }.jsonObject
        val items = pageTwo["items"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf(boostCopy, tachCopy), items.map { it["gauge_ref"]!!.jsonPrimitive.content })
        assertEquals(
            layoutValues(InstanceCopies.offsetLayout(layoutOf(committedDash(store), boost))),
            layoutValues(items[0]["layout"]!!.jsonObject),
        )
        assertEquals(
            layoutValues(InstanceCopies.offsetLayout(layoutOf(committedDash(store), tach))),
            layoutValues(items[1]["layout"]!!.jsonObject),
        )
        assertEquals(instanceOf(committedDash(store), boost)["z"], items[0]["z"])
        assertEquals(instanceOf(committedDash(store), tach)["z"], items[1]["z"])
        assertNull(items[0]["group"])
        assertNull(items[1]["group"])

        assertTrue(store.saveSession(id))
        assertTrue(store.loadLayouts(id).alternate == null, "unedited alternate stays unseeded after Save")
        val savedDash = committedDash(store)
        assertEquals("page-two", savedDash["pages"]!!.jsonArray.last().jsonObject["id"]!!.jsonPrimitive.content)
        assertNotNull(DocumentStore.instanceOf(savedDash, "page-two", boostCopy))
        assertNotNull(DocumentStore.instanceOf(savedDash, "page-two", tachCopy))
        assertTrue(store.gaugeFile(id, boostCopy).isFile)
        assertTrue(store.gaugeFile(id, tachCopy).isFile)
    }

    @Test
    fun `cross page paste with a stored alternate offsets its rect from the source alternate page`() {
        val store = thawed()
        replaceCommittedDash(store) { dash ->
            val boostItem = instanceOf(dash, boost)
            withSecondPage(dash, listOf(boostItem))
        }
        // Establish a stored alternate layout with edited rects on both pages.
        store.openSession(id, "portrait")!!
        assertNotNull(
            store.applyLayouts(id, page, mapOf(tach to OrientationLayouts.rectJson(0.21, 0.22, 0.31, 0.32))),
        )
        assertNotNull(
            store.applyLayouts(
                id,
                "page-two",
                mapOf(boost to OrientationLayouts.rectJson(0.11, 0.12, 0.2, 0.2)),
            ),
        )
        assertTrue(store.saveSession(id))
        store.discardSession(id)
        val storedAlt = store.loadLayouts(id).alternate!!
        val sourceAltRect = storedAlt.pages[page]!!.jsonObject[tach]!!.jsonObject
        val pageTwoExistingAlt = storedAlt.pages["page-two"]!!.jsonObject[boost]!!.jsonObject

        store.openSession(id, "landscape")
        val clipboard = store.copySelection(id, page, listOf(tach))!!
        assertEquals(
            sourceAltRect,
            clipboard.single().alternateRect,
            "the document-layout copy snapshots the stored alternate rect",
        )
        val pasted = store.pasteInstances(id, "page-two", clipboard) as DocumentStore.CopyInstancesOutcome.Copied
        val ref = pasted.refs.single()
        freshUlid(ref)
        assertEquals(listOf(0.05, 0.09, 0.4, 0.88), layoutValues(layoutOf(dashObject(store), ref, "page-two")))
        // Before Save the stored alternate still holds only the old rects.
        assertEquals(
            sourceAltRect,
            store.loadLayouts(id).alternate!!.pages[page]!!.jsonObject[tach]!!.jsonObject,
        )
        assertFalse(ref in store.loadLayouts(id).alternate!!.pages["page-two"]!!.jsonObject)

        assertTrue(store.saveSession(id))
        val savedDash = committedDash(store)
        assertNull(DocumentStore.instanceOf(savedDash, page, ref))
        assertNotNull(DocumentStore.instanceOf(savedDash, "page-two", ref))
        assertEquals(listOf(0.05, 0.09, 0.4, 0.88), layoutValues(layoutOf(savedDash, ref, "page-two")))
        val alt = store.loadLayouts(id).alternate!!
        assertEquals(sourceAltRect, alt.pages[page]!!.jsonObject[tach]!!.jsonObject, "source alternate rect intact")
        assertEquals(
            pageTwoExistingAlt,
            alt.pages["page-two"]!!.jsonObject[boost]!!.jsonObject,
            "target page's existing alternate rect intact",
        )
        val copyPageTwoAlt = alt.pages["page-two"]!!.jsonObject[ref]!!.jsonObject
        assertEquals(
            layoutValues(InstanceCopies.offsetLayout(sourceAltRect)),
            layoutValues(copyPageTwoAlt),
            "copy alternate rect offsets from the source alternate rect",
        )
    }

    @Test
    fun `copies keep the source z with tie order above the source and copies stay unlocked`() {
        val store = thawed()
        store.openSession(id)
        assertNotNull(store.setLocked(id, page, listOf(tach, boost), true))
        val outcome = store.duplicateInstances(id, page, listOf(tach, boost)) as DocumentStore.CopyInstancesOutcome.Copied
        val (tachCopy, boostCopy) = outcome.refs
        assertEquals(2, outcome.refs.size)
        val dash = dashObject(store)
        val sourceTach = instanceOf(dash, tach)
        val sourceBoost = instanceOf(dash, boost)
        val copyTach = instanceOf(dash, tachCopy)
        val copyBoost = instanceOf(dash, boostCopy)
        assertEquals(sourceTach["z"], copyTach["z"])
        assertEquals(sourceBoost["z"], copyBoost["z"])
        assertFalse(store.isInstanceLocked(id, page, tachCopy))
        assertFalse(store.isInstanceLocked(id, page, boostCopy))
        assertTrue(store.isInstanceLocked(id, page, tach))
        assertTrue(store.isInstanceLocked(id, page, boost))
        assertEquals(
            setOf(PlacementLocks.key(page, tach), PlacementLocks.key(page, boost)),
            store.sessionState(id)!!.lockedKeys,
        )
        // Items are appended in selection order; equal-z copies win ties by later index.
        val items = dash["pages"]!!.jsonArray.first().jsonObject["items"]!!.jsonArray.map { it.jsonObject }
        val refs = items.map { it["gauge_ref"]!!.jsonPrimitive.content }
        val effective = ZOrder.effectiveOrder(items).map { it["gauge_ref"]!!.jsonPrimitive.content }
        assertTrue(refs.indexOf(tachCopy) > refs.indexOf(tach))
        assertTrue(refs.indexOf(boostCopy) > refs.indexOf(boost))
        assertTrue(refs.indexOf(tachCopy) < refs.indexOf(boostCopy), "multi-copy order follows the selection order")
        assertTrue(effective.indexOf(tachCopy) > effective.indexOf(tach))
        assertTrue(effective.indexOf(boostCopy) > effective.indexOf(boost))
        assertTrue(effective.indexOf(tachCopy) < effective.indexOf(boostCopy))

        assertTrue(store.saveSession(id))
        assertEquals(setOf(PlacementLocks.key(page, tach), PlacementLocks.key(page, boost)), store.loadLocks(id))
    }

    // -- delete / prune -----------------------------------------------------------

    @Test
    fun `delete prunes alternate rects locks and memberships per page and keeps a shared gauge doc until its last placement goes`() {
        val store = thawed()
        val tachItem = instanceOf(committedDash(store), tach)
        replaceCommittedDash(store) { dash -> withSecondPage(dash, listOf(tachItem)) }
        store.openSession(id, "portrait")
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), 120.0,
            ) is GroupEdits.Outcome.Written,
        )
        assertTrue(store.joinGroup(id, "page-two", tach, "alarm") is GroupEdits.Outcome.Written)
        assertNotNull(store.setLocked(id, page, listOf(tach), true))
        assertNotNull(store.setLocked(id, "page-two", listOf(tach), true))
        assertNotNull(
            store.applyLayouts(id, page, mapOf(tach to OrientationLayouts.rectJson(0.31, 0.32, 0.2, 0.2))),
        )
        assertNotNull(
            store.applyLayouts(id, "page-two", mapOf(tach to OrientationLayouts.rectJson(0.41, 0.42, 0.2, 0.2))),
        )

        val first = store.deleteInstances(id, page, listOf(tach)) as DocumentStore.DeleteInstancesOutcome.Deleted
        assertEquals(listOf(tach), first.refs)
        assertTrue(first.gaugeIds.isEmpty(), "the doc is still placed on page-two")
        assertEquals(setOf(PlacementLocks.key("page-two", tach)), first.state.lockedKeys)
        assertNotNull(store.gaugeDocument(id, tach))
        val afterFirst = dashObject(store)
        assertNull(DocumentStore.instanceOf(afterFirst, page, tach))
        assertNotNull(DocumentStore.instanceOf(afterFirst, "page-two", tach))
        val group = (dashObject(store)["groups"] as JsonArray).single().jsonObject
        assertEquals(
            listOf("page-two"),
            group["members"]!!.jsonArray.map { it.jsonObject["page_id"]!!.jsonPrimitive.content },
        )
        assertEquals("alarm", instanceOf(dashObject(store), tach, "page-two")["group"]!!.jsonPrimitive.content)
        // Selecting the deleted placement alongside a live one reports it coherently.
        val selection = store.selectionGroupState(id, page, listOf(tach, boost))!!
        assertFalse(selection.canGroup)
        assertNotNull(selection.hint)
        assertTrue(selection.hint!!.contains("no longer", ignoreCase = true))
        // Save persists the pruning on both pages.
        assertTrue(store.saveSession(id))
        assertTrue(store.gaugeFile(id, tach).isFile, "shared gauge document file survives")
        val altAfterFirst = store.loadLayouts(id).alternate!!.pages
        assertTrue(page in altAfterFirst, "page still carries its other placements")
        assertNull(altAfterFirst[page]!!.jsonObject[tach], "deleted placement's alternate rect pruned")
        assertNotNull(altAfterFirst["page-two"]!!.jsonObject[tach])
        assertEquals(setOf(PlacementLocks.key("page-two", tach)), store.loadLocks(id))

        val second = store.deleteInstances(id, "page-two", listOf(tach)) as DocumentStore.DeleteInstancesOutcome.Deleted
        assertEquals(listOf(tach), second.gaugeIds)
        assertNull(store.gaugeDocument(id, tach))
        assertNull(dashObject(store)["groups"])
        assertTrue(second.state.lockedKeys.isEmpty())
        assertTrue(store.saveSession(id))
        assertFalse(store.gaugeFile(id, tach).isFile)
        assertFalse(store.locksFile(id).exists())
        val altAfterSecond = store.loadLayouts(id).alternate!!.pages
        assertFalse("page-two" in altAfterSecond, "emptied page-two dropped from the alternate layout")
        assertTrue(page in altAfterSecond, "page-main still carries its other placements")

        // Undo restores the last delete (placement, group, lock, gauge doc), one step.
        assertNotNull(store.undoSession(id))
        assertNotNull(store.gaugeDocument(id, tach))
        assertNotNull(DocumentStore.instanceOf(dashObject(store), "page-two", tach))
        assertEquals("alarm", store.groupSection(id, "page-two", tach)?.group?.id)
        assertEquals(setOf(PlacementLocks.key("page-two", tach)), store.sessionState(id)!!.lockedKeys)
    }

    @Test
    fun `multi delete is one undo step restoring groups locks gauges and alternate rects`() {
        val store = thawed()
        store.openSession(id, "portrait")
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), 120.0,
                fallbacks = listOf("MAPValue"),
            ) is GroupEdits.Outcome.Written,
        )
        assertTrue(store.joinGroup(id, page, boost, "alarm") is GroupEdits.Outcome.Written)
        assertNotNull(store.setLocked(id, page, listOf(tach, boost), true))
        assertNotNull(
            store.applyLayouts(
                id,
                page,
                mapOf(
                    tach to OrientationLayouts.rectJson(0.31, 0.32, 0.2, 0.2),
                    boost to OrientationLayouts.rectJson(0.41, 0.42, 0.2, 0.2),
                ),
            ),
        )
        val beforeDash = dashObject(store)
        val beforeLocked = store.sessionState(id)!!.lockedKeys
        val beforeGauges = store.sessionState(id)!!.gaugesJson.toSet()
        val serialBefore = store.sessionState(id)!!.serial

        val deleted = store.deleteInstances(id, page, listOf(tach, boost)) as DocumentStore.DeleteInstancesOutcome.Deleted
        assertEquals(listOf(tach, boost), deleted.refs)
        assertEquals(listOf(tach, boost), deleted.gaugeIds)
        assertEquals(serialBefore + 1, deleted.state.serial)
        assertNull(dashObject(store)["groups"])
        assertTrue(deleted.state.lockedKeys.isEmpty())
        assertNull(store.gaugeDocument(id, tach))
        assertNull(store.gaugeDocument(id, boost))

        assertNotNull(store.undoSession(id))
        assertEquals(beforeDash, dashObject(store))
        assertEquals(beforeLocked, store.sessionState(id)!!.lockedKeys)
        assertEquals(beforeGauges, store.sessionState(id)!!.gaugesJson.toSet())
        assertNotNull(store.gaugeDocument(id, tach))
        assertNotNull(store.gaugeDocument(id, boost))
        val group = (dashObject(store)["groups"] as JsonArray).single().jsonObject
        assertEquals(
            listOf(tach, boost),
            group["members"]!!.jsonArray.map { it.jsonObject["gauge_ref"]!!.jsonPrimitive.content },
        )
    }

    @Test
    fun `decoder delete of unknown refs is a no-op leaving history and recompose unchanged`() {
        val store = thawed()
        store.openSession(id)
        val beforeDash = dashObject(store)
        val beforeSerial = store.sessionState(id)!!.serial
        val refs = store.deleteInstances(id, page, listOf("missing", "")) as DocumentStore.DeleteInstancesOutcome.Deleted
        assertTrue(refs.refs.isEmpty())
        assertTrue(refs.gaugeIds.isEmpty())
        assertTrue(store.deleteInstances(id, page, emptyList()) is DocumentStore.DeleteInstancesOutcome.Deleted)
        val state = store.sessionState(id)!!
        assertEquals(beforeDash, dashObject(store))
        assertEquals(beforeSerial, state.serial)
        assertFalse(state.dirty)
        assertFalse(state.canUndo)
        assertFalse(store.sessionDraftFile(id).exists())
    }

    @Test
    fun `undo save redo save deletes a restored gauge file again`() {
        val store = thawed()
        store.openSession(id)
        val deleted = store.deleteInstances(id, page, listOf(tach)) as DocumentStore.DeleteInstancesOutcome.Deleted
        assertEquals(listOf(tach), deleted.gaugeIds)
        assertTrue(store.saveSession(id))
        assertFalse(store.gaugeFile(id, tach).isFile)

        assertNotNull(store.undoSession(id))
        assertNotNull(store.gaugeDocument(id, tach))
        assertTrue(store.saveSession(id))
        assertTrue(store.gaugeFile(id, tach).isFile, "undo + save restores the gauge file")

        assertNotNull(store.redoSession(id))
        assertNull(store.gaugeDocument(id, tach))
        assertTrue(store.saveSession(id))
        assertFalse(
            store.gaugeFile(id, tach).isFile,
            "redo of the original delete must remove the restored gauge file",
        )
        assertNull(DocumentStore.instanceOf(committedDash(store), page, tach))
        val reopened = DocumentStore(File(tmp, "library"))
        assertFalse(reopened.gaugeFile(id, tach).isFile)
        assertNotNull(reopened.openSession(id))
        assertNull(reopened.gaugeDocument(id, tach))
        reopened.discardSession(id)
    }

    // -- attributes ---------------------------------------------------------------

    @Test
    fun `attribute subsets replace only gauge document parts leaving placement overrides and identity intact`() {
        val store = thawed()
        replaceCommittedDash(store) { dash ->
            val pages = dash["pages"]!!.jsonArray.map { pageEl ->
                val pageObj = pageEl.jsonObject
                if (pageObj["id"]!!.jsonPrimitive.content != page) return@map pageEl
                val items = pageObj["items"]!!.jsonArray.map { itemEl ->
                    val item = itemEl.jsonObject
                    if (item["gauge_ref"]!!.jsonPrimitive.content != boost) return@map itemEl
                    JsonObject(
                        item + mapOf(
                            "channel_override" to JsonPrimitive("fuelTankLevel"),
                            "motion_overrides" to JsonObject(mapOf("preset" to JsonPrimitive("smooth"))),
                            "style_overrides" to JsonObject(
                                mapOf("palette" to JsonObject(mapOf("warn" to JsonPrimitive("#00ff00")))),
                            ),
                            "state_style" to JsonObject(
                                mapOf(
                                    "warn" to JsonObject(
                                        mapOf(
                                            "style" to JsonObject(
                                                mapOf("palette" to JsonObject(mapOf("warn" to JsonPrimitive("#0000ff")))),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                            "enabled_condition" to JsonPrimitive("rpm > 1000"),
                            "anchor" to JsonPrimitive("center"),
                        ),
                    )
                }
                JsonObject(pageObj + ("items" to JsonArray(items)))
            }
            JsonObject(dash + ("pages" to JsonArray(pages)))
        }
        store.openSession(id)
        val boostBefore = store.gaugeDocument(id, boost)!!
        val trimBefore = store.gaugeDocument(id, trim)!!
        val boostItemBefore = instanceOf(dashObject(store), boost)
        val trimItemBefore = instanceOf(dashObject(store), trim)
        val source = JsonObject(
            mapOf(
                "schema_version" to JsonPrimitive(2),
                "id" to JsonPrimitive("source-id"),
                "name" to JsonPrimitive("Source name"),
                "data" to JsonObject(
                    mapOf(
                        "channel" to JsonPrimitive("map"),
                        "range" to JsonObject(mapOf("min" to JsonPrimitive(0), "max" to JsonPrimitive(10))),
                        "warn" to JsonPrimitive(5),
                    ),
                ),
                "renderer" to JsonObject(mapOf("id" to JsonPrimitive("label"))),
                "style" to JsonObject(mapOf("palette" to JsonObject(mapOf("warn" to JsonPrimitive("#ff0000"))))),
                "motion" to JsonObject(mapOf("preset" to JsonPrimitive("smooth"))),
                "assets" to JsonObject(mapOf("images" to JsonArray(emptyList()))),
            ),
        )

        val look = store.pasteGaugeAttributes(id, listOf(boost, trim, "missing"), source, AttributeSubset.Look)!!
        assertEquals(2, look.changed)
        assertTrue(look.state.canUndo)
        for (ref in listOf(boost, trim)) {
            val before = if (ref == boost) boostBefore else trimBefore
            val after = store.gaugeDocument(id, ref)!!
            assertEquals(source["style"], after["style"])
            assertEquals(source["assets"], after["assets"])
            assertEquals(before["data"], after["data"])
            assertEquals(before["motion"], after["motion"])
            assertEquals(GaugeFiles.id(before), GaugeFiles.id(after))
            assertEquals(GaugeFiles.name(before), GaugeFiles.name(after))
            assertEquals(before["renderer"], after["renderer"])
            assertEquals(before["schema_version"], after["schema_version"])
        }
        assertEquals(boostItemBefore, instanceOf(dashObject(store), boost), "placement overrides/layout untouched")
        assertEquals(trimItemBefore, instanceOf(dashObject(store), trim))
        assertNull(GaugeFiles.problem(store.gaugeDocument(id, boost)!!, "boost"))
        assertNull(GaugeFiles.problem(store.gaugeDocument(id, trim)!!, "trim"))

        val motion = store.pasteGaugeAttributes(id, listOf(boost), source, AttributeSubset.Motion)!!
        assertEquals(1, motion.changed)
        assertEquals(source["motion"], store.gaugeDocument(id, boost)!!["motion"])
        assertEquals(source["style"], store.gaugeDocument(id, boost)!!["style"])
        assertEquals(boostBefore["data"], store.gaugeDocument(id, boost)!!["data"])

        // Identical paste changes nothing and records no step.
        val serialBefore = store.sessionState(id)!!.serial
        val again = store.pasteGaugeAttributes(id, listOf(boost), source, AttributeSubset.Motion)!!
        assertEquals(0, again.changed)
        assertEquals(serialBefore, store.sessionState(id)!!.serial)

        // Missing targets only: no change, no history.
        val missing = store.pasteGaugeAttributes(id, listOf("missing"), source, AttributeSubset.All)!!
        assertEquals(0, missing.changed)
        assertEquals(serialBefore, store.sessionState(id)!!.serial)

        // One undo per changed paste: undoes Motion, then Look.
        assertNotNull(store.undoSession(id))
        assertEquals(boostBefore["motion"], store.gaugeDocument(id, boost)!!["motion"])
        assertEquals(source["style"], store.gaugeDocument(id, boost)!!["style"])
        assertNotNull(store.undoSession(id))
        assertEquals(boostBefore, store.gaugeDocument(id, boost))
        assertEquals(trimBefore, store.gaugeDocument(id, trim))
        assertNull(store.undoSession(id))
    }

    @Test
    fun `source attribute snapshot stays stable after the source gauge changes`() {
        val store = thawed()
        store.openSession(id)
        val snapshot = store.gaugeDocument(id, tach)!!
        assertTrue(store.setGaugeUnits(id, tach, "kN") is GaugeEdits.Outcome.Written)
        val pasted = store.pasteGaugeAttributes(id, listOf(boost), snapshot, AttributeSubset.Data)!!
        assertEquals(1, pasted.changed)
        val boostDoc = store.gaugeDocument(id, boost)!!
        assertEquals(snapshot["data"], boostDoc["data"])
        assertEquals(
            "rpm",
            boostDoc["data"]!!.jsonObject["units"]!!.jsonPrimitive.content,
            "snapshot keeps the copy-time source units, not the later kN edit",
        )
        assertEquals(
            "kN",
            store.gaugeDocument(id, tach)!!["data"]!!.jsonObject["units"]!!.jsonPrimitive.content,
        )
        val current = store.gaugeDocument(id, tach)!!
        assertEquals(1, store.pasteGaugeAttributes(id, listOf(trim), current, AttributeSubset.Data)!!.changed)
        assertEquals(
            "kN",
            store.gaugeDocument(id, trim)!!["data"]!!.jsonObject["units"]!!.jsonPrimitive.content,
        )
    }

    // -- placement locks ----------------------------------------------------------

    @Test
    fun `lock sidecar encode is deterministic and strict malformed payloads decode null`() {
        val a = PlacementLocks.encode(linkedSetOf("page-b::ref-2", "page-a::ref-1", "page-a::ref-1"))!!
        val b = PlacementLocks.encode(linkedSetOf("page-a::ref-1", "page-b::ref-2"))!!
        assertEquals(a, b)
        assertEquals(setOf("page-a::ref-1", "page-b::ref-2"), PlacementLocks.decode(a))
        assertEquals(
            setOf("page-a::ref-1", "page-b::ref-2"),
            PlacementLocks.decode("""{"kind":"gyatt-placement-locks","version":1,"locked":["page-a::ref-1","page-a::ref-1","page-b::ref-2"]}"""),
        )
        val corrupt = listOf(
            """{"kind":"gyatt-placement-locks","version":1}""",
            """{"kind":"gyatt-placement-locks","version":1,"locked":null}""",
            """{"kind":"gyatt-placement-locks","version":1,"locked":[{"key":"p::r"}]}""",
            """{"kind":"gyatt-placement-locks","version":1,"locked":[true]}""",
            """{"kind":"gyatt-placement-locks","version":1,"locked":[""]}""",
            """{"kind":"gyatt-placement-locks","version":1,"locked":["::ref"]}""",
            """{"kind":"gyatt-placement-locks","version":1,"locked":["page::"]}""",
            """{"kind":"gyatt-placement-locks","version":1,"locked":["page::   "]}""",
            """{"kind":"gyatt-placement-locks","version":"1","locked":[]}""",
        )
        for (text in corrupt) {
            assertNull(PlacementLocks.decode(text), "should reject $text")
        }
    }

    @Test
    fun `unlocking the last lock removes the sidecar and lock edits undo redo save and reopen`() {
        val store = thawed()
        store.openSession(id)
        val key = PlacementLocks.key(page, tach)
        assertNotNull(store.setLocked(id, page, listOf(tach), true))
        assertTrue(store.sessionState(id)!!.dirty)
        assertTrue(store.saveSession(id))
        assertTrue(store.locksFile(id).isFile)
        assertEquals(setOf(key), store.loadLocks(id))
        assertFalse(store.sessionState(id)!!.dirty)

        // Undo the lock after Save: dirty again, then save deletes the sidecar.
        assertNotNull(store.undoSession(id))
        assertFalse(store.isInstanceLocked(id, page, tach))
        assertTrue(store.sessionState(id)!!.dirty)
        assertTrue(store.saveSession(id))
        assertFalse(store.locksFile(id).exists())
        assertTrue(store.loadLocks(id).isEmpty())
        assertFalse(store.sessionState(id)!!.dirty)

        // Redo restores the lock; save writes the sidecar back with only that key.
        assertNotNull(store.redoSession(id))
        assertTrue(store.isInstanceLocked(id, page, tach))
        assertTrue(store.saveSession(id))
        assertTrue(store.locksFile(id).isFile)
        assertEquals(setOf(key), store.loadLocks(id))

        // Unlock and discard: committed lock sidecar stays as last saved.
        assertNotNull(store.setLocked(id, page, listOf(tach), false))
        assertTrue(store.sessionState(id)!!.dirty)
        store.discardSession(id)
        assertEquals(setOf(key), store.loadLocks(id))
        assertFalse(store.sessionDraftFile(id).exists())
    }

    // -- recovery drafts ----------------------------------------------------------

    @Test
    fun `recovery draft round trips new gauge copy tombstones locks and alternate layout edits`() {
        val store = thawed()
        store.openSession(id, "portrait")!!
        val deleted = store.deleteInstances(id, page, listOf(boost)) as DocumentStore.DeleteInstancesOutcome.Deleted
        assertEquals(listOf(boost), deleted.gaugeIds)
        val duplicated = store.duplicateInstances(id, page, listOf(tach)) as DocumentStore.CopyInstancesOutcome.Copied
        val copyRef = duplicated.refs.single()
        freshUlid(copyRef)
        val lockKey = PlacementLocks.key(page, tach)
        assertNotNull(store.setLocked(id, page, listOf(tach), true))
        assertNotNull(
            store.applyLayouts(id, page, mapOf(tach to OrientationLayouts.rectJson(0.31, 0.32, 0.2, 0.25))),
        )
        store.flushScratch(id)

        val draft = Json.parseToJsonElement(store.sessionDraftFile(id).readText()).jsonObject
        assertEquals(listOf(boost), draft["removed_gauges"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf(lockKey), draft["locked_placements"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("portrait", draft["layout_orientation"]!!.jsonPrimitive.content)
        val draftAlt = draft["alternate"]!!.jsonObject
        assertEquals("portrait", draftAlt["orientation"]!!.jsonPrimitive.content)
        assertEquals(
            listOf(0.31, 0.32, 0.2, 0.25),
            layoutValues(draftAlt["pages"]!!.jsonObject[page]!!.jsonObject[tach]!!.jsonObject),
        )
        val draftGaugeIds = draft["gauges"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertTrue(copyRef in draftGaugeIds)
        assertFalse(boost in draftGaugeIds)
        assertTrue(draftGaugeIds.size == store.sessionState(id)!!.gaugesJson.size)

        val before = store.sessionState(id)!!
        val beforeDash = Json.parseToJsonElement(before.dashJson).jsonObject
        val beforeDocs = before.gaugesJson.map { Json.parseToJsonElement(it).jsonObject }
            .associateBy { GaugeFiles.id(it)!! }

        val restarted = DocumentStore(File(tmp, "library"))
        val restored = restarted.openSession(id)!!
        assertTrue(restored.restored)
        assertEquals("Unsaved edits restored.", restored.note)
        assertEquals("portrait", restored.layoutOrientation)
        assertFalse(restored.isDocumentLayout)
        assertTrue(restored.dirty)
        assertFalse(restored.canUndo, "history is not restored from the draft")
        assertEquals(before.lockedKeys, restored.lockedKeys)
        assertEquals(beforeDash, Json.parseToJsonElement(restored.dashJson).jsonObject)
        val restoredDocs = restored.gaugesJson.map { Json.parseToJsonElement(it).jsonObject }
            .associateBy { GaugeFiles.id(it)!! }
        assertEquals(beforeDocs, restoredDocs)
        assertEquals(listOf(0.31, 0.32, 0.2, 0.25), layoutValues(layoutOf(Json.parseToJsonElement(restored.dashJson).jsonObject, tach)))
        assertNotNull(restarted.gaugeDocument(id, copyRef))
        assertNull(restarted.gaugeDocument(id, boost), "tombstoned gauge is absent from the restored buffer")
        assertTrue(restarted.gaugeFile(id, boost).isFile, "nothing was deleted before Save")
        assertFalse(restarted.gaugeFile(id, copyRef).isFile, "new copy is not on disk before Save")

        assertTrue(restarted.saveSession(id))
        assertFalse(restarted.sessionDraftFile(id).exists())
        assertFalse(restarted.gaugeFile(id, boost).isFile)
        assertTrue(restarted.gaugeFile(id, copyRef).isFile)
        assertEquals(setOf(lockKey), restarted.loadLocks(id))
        val committed = committedDash(restarted)
        assertNull(DocumentStore.instanceOf(committed, page, boost))
        assertNotNull(DocumentStore.instanceOf(committed, page, copyRef))
        val savedAlt = restarted.loadLayouts(id).alternate!!.pages[page]!!.jsonObject
        assertEquals(listOf(0.31, 0.32, 0.2, 0.25), layoutValues(savedAlt[tach]!!.jsonObject))
        assertNotNull(savedAlt[copyRef])
    }

    // -- refused / no-op actions --------------------------------------------------

    @Test
    fun `refused and no-op session actions leave buffer history and scratch untouched`() {
        val store = thawed()
        store.openSession(id)
        val stateBefore = store.sessionState(id)!!
        val dashBefore = dashObject(store)
        val gaugesBefore = stateBefore.gaugesJson.toSet()
        val source = store.gaugeDocument(id, tach)!!
        val clipboard = store.copySelection(id, page, listOf(tach))!!
        val draftBefore = store.sessionDraftFile(id).exists()
        assertFalse(draftBefore)

        assertTrue(store.pasteInstances(id, "no-such-page", clipboard) is DocumentStore.CopyInstancesOutcome.Refused)
        assertTrue(store.pasteInstances(id, page, emptyList()) is DocumentStore.CopyInstancesOutcome.Refused)
        assertTrue(store.duplicateInstances(id, page, listOf("missing")) is DocumentStore.CopyInstancesOutcome.Refused)
        assertTrue(store.duplicateInstances(id, page, emptyList()) is DocumentStore.CopyInstancesOutcome.Refused)
        assertTrue(store.groupSelected(id, page, listOf(tach, boost), tach) is DocumentStore.GroupSelectedOutcome.Refused)
        assertNull(store.ungroupSelected(id, page, listOf(tach)))
        val deleted = store.deleteInstances(id, page, listOf("missing")) as DocumentStore.DeleteInstancesOutcome.Deleted
        assertTrue(deleted.refs.isEmpty())
        assertNull(store.reorderInstances(id, page, listOf(tach), ZOrderCommand.SendBackward))
        assertFalse(store.canMoveInstances(id, page, listOf(tach), ZOrderCommand.SendBackward))
        assertNull(store.reorderInstances(id, page, listOf("missing"), ZOrderCommand.BringToFront))
        val attrs = store.pasteGaugeAttributes(id, listOf("missing"), source, AttributeSubset.All)!!
        assertEquals(0, attrs.changed)
        assertNull(store.clearInstanceOverrides(id, page, tach))
        assertNull(store.applyLayouts(id, page, mapOf("missing" to OrientationLayouts.rectJson(0.1, 0.1, 0.1, 0.1))))
        assertNull(store.resetInstanceLayout(id, page, tach))
        assertNull(store.setLocked(id, page, listOf("missing"), true))
        assertNull(store.setLocked(id, page, listOf(tach), false))

        val stateAfter = store.sessionState(id)!!
        assertEquals(dashBefore, dashObject(store))
        assertEquals(gaugesBefore, stateAfter.gaugesJson.toSet())
        assertEquals(stateBefore.serial, stateAfter.serial)
        assertEquals(stateBefore.lockedKeys, stateAfter.lockedKeys)
        assertFalse(stateAfter.dirty)
        assertFalse(stateAfter.canUndo)
        assertFalse(stateAfter.canRedo)
        assertFalse(store.sessionDraftFile(id).exists(), "no-op actions must not write a recovery draft")
    }

    @Test
    fun `resetting a placement with no baseline item in an unedited alternate layout is a no-op`() {
        val store = thawed()
        val addedId = "phone-added-gauge"
        replaceCommittedDash(store) { dash ->
            val pages = dash["pages"]!!.jsonArray.map { pageEl ->
                val pageObj = pageEl.jsonObject
                if (pageObj["id"]!!.jsonPrimitive.content != page) return@map pageEl
                val item = JsonObject(
                    mapOf(
                        "gauge_ref" to JsonPrimitive(addedId),
                        "layout" to OrientationLayouts.rectJson(0.2, 0.2, 0.2, 0.2),
                        "z" to JsonPrimitive(3),
                    ),
                )
                JsonObject(
                    pageObj + ("items" to JsonArray(pageObj["items"]!!.jsonArray + item)),
                )
            }
            JsonObject(dash + ("pages" to JsonArray(pages)))
        }
        val starter = GaugeFiles.withId(GaugeFiles.starter("digital-readout")!!, addedId)
        store.gaugeFile(id, addedId).writeText(starter.toString())
        store.openSession(id, "portrait")
        val before = store.sessionState(id)!!
        assertFalse(before.dirty)
        assertFalse(before.canUndo)
        val beforeDash = dashObject(store)

        assertFalse(store.canResetInstance(id, page, addedId))
        store.resetInstance(id, page, addedId)
        val after = store.sessionState(id)!!
        assertEquals(beforeDash, dashObject(store))
        assertEquals(before.serial, after.serial)
        assertFalse(after.dirty)
        assertFalse(after.canUndo)
        assertFalse(store.sessionDraftFile(id).exists())
    }
}
