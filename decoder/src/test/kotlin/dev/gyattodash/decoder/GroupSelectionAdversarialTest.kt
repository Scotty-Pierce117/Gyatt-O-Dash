package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.io.TempDir

/** Adversarial coverage for multi-selection Group/Ungroup and ref rewrites. */
class GroupSelectionAdversarialTest {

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
    private val coolant = "fixture-coolant"

    private fun fixtureFile(name: String): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures").resolve(name)

    private fun thawed(name: String = "library", fixture: String = "format-fixture.gdash"): DocumentStore {
        val store = DocumentStore(File(tmp, name))
        val file = fixtureFile(fixture)
        store.thaw(Bundle.parse(file.readText()), file.readBytes(), patchesJson = null)
        return store
    }

    private fun editGaugeFile(store: DocumentStore, ref: String, transform: (JsonObject) -> JsonObject) {
        val file = store.gaugeFile(id, ref)
        val doc = Json.parseToJsonElement(file.readText()).jsonObject
        file.writeText(transform(doc).toString())
    }

    private fun replaceCommittedDash(store: DocumentStore, transform: (JsonObject) -> JsonObject) {
        val file = store.dashFile(id)
        val dash = Json.parseToJsonElement(file.readText()).jsonObject
        file.writeText(transform(dash).toString())
    }

    /** Makes tach (rpm + fallbacks, thresholds, zone jitter/fade) and boost (RPMValue) compatible. */
    private fun configureCompatibleGauges(store: DocumentStore) {
        editGaugeFile(store, tach) { gauge ->
            val data = JsonObject(
                gauge["data"]!!.jsonObject + mapOf<String, JsonElement>(
                    "channel" to JsonPrimitive("rpm"),
                    "fallbacks" to JsonArray(listOf(JsonPrimitive("RPMValue"), JsonPrimitive("rpm_fallback"))),
                    "range" to JsonObject(mapOf("min" to JsonPrimitive(0), "max" to JsonPrimitive(8000))),
                    "warn" to JsonPrimitive(6500),
                    "crit" to JsonPrimitive(7200),
                ),
            )
            val motion = JsonObject(
                mapOf(
                    "elements" to JsonObject(
                        mapOf(
                            "zone" to JsonObject(
                                mapOf(
                                    "jitter" to JsonPrimitive(25.0),
                                    "fade_ms" to JsonPrimitive(180.0),
                                ),
                            ),
                        ),
                    ),
                ),
            )
            JsonObject(gauge + mapOf<String, JsonElement>("data" to data, "motion" to motion))
        }
        editGaugeFile(store, boost) { gauge ->
            val data = JsonObject(
                gauge["data"]!!.jsonObject + mapOf<String, JsonElement>("channel" to JsonPrimitive("RPMValue")),
            )
            JsonObject(gauge + ("data" to data))
        }
        editGaugeFile(store, coolant) { gauge ->
            val data = JsonObject(
                gauge["data"]!!.jsonObject + mapOf<String, JsonElement>("channel" to JsonPrimitive("rpm")),
            )
            JsonObject(gauge + ("data" to data))
        }
    }

    private fun dash(store: DocumentStore): JsonObject =
        Json.parseToJsonElement(store.sessionState(id)!!.dashJson).jsonObject

    private fun groups(store: DocumentStore): List<JsonObject> =
        (dash(store)["groups"] as? JsonArray)?.map { it.jsonObject } ?: emptyList()

    private fun memberRefs(group: JsonObject): List<String> =
        group["members"]!!.jsonArray.map { it.jsonObject["gauge_ref"]!!.jsonPrimitive.content }

    private fun item(store: DocumentStore, ref: String, pageId: String = page): JsonObject =
        DocumentStore.instanceOf(dash(store), pageId, ref)!!

    private fun fadeOf(store: DocumentStore, ref: String, pageId: String = page): Double? =
        item(store, ref, pageId)["motion_overrides"]?.jsonObject
            ?.get("elements")?.jsonObject?.get("zone")?.jsonObject
            ?.get("fade_ms")?.jsonPrimitive?.doubleOrNull

    @Test
    fun `selection state honors channel overrides and reports grouped and deleted selections coherently`() {
        val store = thawed()
        configureCompatibleGauges(store)
        store.openSession(id)
        // Give trim an instance override that makes it compatible with tach despite its doc channel.
        store.patchDash(
            id,
            JsonObject(
                mapOf(
                    "pages" to JsonObject(
                        mapOf(
                            page to JsonObject(
                                mapOf(trim to JsonObject(mapOf("channel" to JsonPrimitive("RPMValue")))),
                            ),
                        ),
                    ),
                ),
            ).toString(),
        )
        assertEquals("RPMValue", item(store, trim)["channel_override"]!!.jsonPrimitive.content)
        val withOverride = store.selectionGroupState(id, page, listOf(tach, trim))!!
        assertTrue(withOverride.canGroup)
        assertNull(withOverride.hint)

        // Single grouped selection: Ungroup enabled, Group disabled.
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm", "rpm",
                Thresholds.Values(warn = 6000.0), emptyMap(), 120.0,
                fallbacks = listOf("RPMValue"),
            ) is GroupEdits.Outcome.Written,
        )
        val groupedSingle = store.selectionGroupState(id, page, listOf(tach))!!
        assertFalse(groupedSingle.canGroup)
        assertTrue(groupedSingle.canUngroup)
        val groupedPair = store.selectionGroupState(id, page, listOf(tach, boost))!!
        assertTrue(groupedPair.canGroup)
        assertTrue(groupedPair.canUngroup)
        assertEquals("alarm", groupedPair.anchorGroupId)

        // A selection naming a deleted placement is coherent for two refs.
        assertTrue(store.deleteInstances(id, page, listOf(trim)) is DocumentStore.DeleteInstancesOutcome.Deleted)
        val deletedSelection = store.selectionGroupState(id, page, listOf(tach, trim))!!
        assertFalse(deletedSelection.canGroup)
        assertNotNull(deletedSelection.hint)
        assertTrue(deletedSelection.hint!!.contains("no longer", ignoreCase = true))
    }

    @Test
    fun `groupSelected joins anchor group for three gauges moving them out of other groups and keeping occupied groups`() {
        val store = thawed()
        configureCompatibleGauges(store)
        // Make trim's channel compatible with the source group's RPMValue.
        editGaugeFile(store, trim) { gauge ->
            val data = JsonObject(
                gauge["data"]!!.jsonObject + mapOf<String, JsonElement>(
                    "channel" to JsonPrimitive("RPMValue"),
                ),
            )
            JsonObject(gauge + ("data" to data))
        }
        store.openSession(id)
        // Occupied source group: Other owns trim and boost.
        assertTrue(
            store.createGroup(
                id, page, trim, "Other", "RPMValue",
                Thresholds.Values(warn = 100.0), emptyMap(), null,
            ) is GroupEdits.Outcome.Written,
        )
        assertTrue(store.joinGroup(id, page, boost, "other") is GroupEdits.Outcome.Written)
        // Emptied source group: Danger owns coolant then boost.
        assertTrue(
            store.createGroup(
                id, page, coolant, "Danger", "rpm",
                Thresholds.Values(warn = 5000.0), emptyMap(), null,
                fallbacks = listOf("RPMValue"),
            ) is GroupEdits.Outcome.Written,
        )
        assertTrue(store.joinGroup(id, page, boost, "danger") is GroupEdits.Outcome.Written)
        // Anchor group.
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm", "rpm",
                Thresholds.Values(warn = 6000.0), emptyMap(), 150.0,
                fallbacks = listOf("RPMValue"),
            ) is GroupEdits.Outcome.Written,
        )
        val beforeDash = dash(store)
        val beforeTrim = item(store, trim)

        val outcome = store.groupSelected(id, page, listOf(tach, boost, coolant), tach)
        assertTrue(outcome is DocumentStore.GroupSelectedOutcome.Grouped, "got $outcome")
        outcome as DocumentStore.GroupSelectedOutcome.Grouped
        assertEquals("alarm", outcome.groupId)
        val remaining = groups(store)
        assertEquals(listOf("other", "alarm"), remaining.map { it["id"]!!.jsonPrimitive.content })
        val other = remaining.first { it["id"]!!.jsonPrimitive.content == "other" }
        assertEquals(listOf(trim), memberRefs(other))
        assertEquals("other", item(store, trim)["group"]!!.jsonPrimitive.content)
        assertEquals(beforeTrim, item(store, trim), "non-selected member's placement untouched")
        val alarm = remaining.first { it["id"]!!.jsonPrimitive.content == "alarm" }
        assertEquals(listOf(tach, boost, coolant), memberRefs(alarm))
        for (ref in listOf(tach, boost, coolant)) {
            assertEquals("alarm", item(store, ref)["group"]!!.jsonPrimitive.content)
            assertEquals(150.0, fadeOf(store, ref))
        }
        assertNull(fadeOf(store, trim))

        // One undo step restores all group memberships and hints.
        assertTrue(store.undoSession(id) != null)
        assertEquals(beforeDash, dash(store))
    }

    @Test
    fun `groupSelected creates a new group when the anchor's existing group channel mismatches`() {
        val store = thawed()
        configureCompatibleGauges(store)
        // Seed a legacy imported group with a mismatched channel and membership
        // hint (the create path now refuses this).
        val dashFile = store.dashFile(id)
        val committed = Json.parseToJsonElement(dashFile.readText()).jsonObject
        val seededPages = (committed["pages"] as JsonArray).map { element ->
            val pageObj = element.jsonObject
            if (pageObj["id"]?.jsonPrimitive?.content != page) return@map element
            val items = (pageObj["items"] as JsonArray).map { itemElement ->
                val item = itemElement.jsonObject
                if (item["gauge_ref"]?.jsonPrimitive?.content != tach) return@map itemElement
                JsonObject(item + ("group" to JsonPrimitive("legacy")))
            }
            JsonObject(pageObj + ("items" to JsonArray(items)))
        }
        val legacy = JsonObject(
            mapOf(
                "id" to JsonPrimitive("legacy"),
                "channel" to JsonPrimitive("map"),
                "warn" to JsonPrimitive(10),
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
        )
        dashFile.writeText(
            JsonObject(
                committed + mapOf(
                    "pages" to JsonArray(seededPages),
                    "groups" to JsonArray(listOf(legacy)),
                ),
            ).toString(),
        )
        store.openSession(id)
        val beforeDash = dash(store)
        val outcome = store.groupSelected(id, page, listOf(tach, boost), tach)
        assertTrue(outcome is DocumentStore.GroupSelectedOutcome.Grouped, "got $outcome")
        outcome as DocumentStore.GroupSelectedOutcome.Grouped
        assertEquals("tach", outcome.groupId)
        val group = groups(store).single()
        assertEquals("tach", group["id"]!!.jsonPrimitive.content)
        assertEquals("rpm", group["channel"]!!.jsonPrimitive.content)
        assertEquals(listOf(tach, boost), memberRefs(group))
        assertEquals("tach", item(store, tach)["group"]!!.jsonPrimitive.content)
        assertEquals("tach", item(store, boost)["group"]!!.jsonPrimitive.content)
        assertTrue(groups(store).none { it["id"]!!.jsonPrimitive.content == "legacy" }, "emptied legacy group pruned")
        assertTrue(store.undoSession(id) != null)
        assertEquals(beforeDash, dash(store))
    }

    @Test
    fun `groupSelected refuses invalid anchor thresholds leaving the buffer unchanged`() {
        val store = thawed()
        configureCompatibleGauges(store)
        editGaugeFile(store, tach) { gauge ->
            val data = JsonObject(
                gauge["data"]!!.jsonObject + mapOf<String, JsonElement>(
                    "warn" to JsonPrimitive(7000),
                    "crit" to JsonPrimitive(6000),
                ),
            )
            JsonObject(gauge + ("data" to data))
        }
        store.openSession(id)
        val selection = store.selectionGroupState(id, page, listOf(tach, boost))!!
        assertTrue(selection.canGroup, "channel compatibility alone enables the command")
        val before = dash(store)
        val serial = store.sessionState(id)!!.serial
        val outcome = store.groupSelected(id, page, listOf(tach, boost), tach)
        assertTrue(outcome is DocumentStore.GroupSelectedOutcome.Refused)
        assertTrue(
            (outcome as DocumentStore.GroupSelectedOutcome.Refused).message.contains("ascend", ignoreCase = true),
            outcome.message,
        )
        assertEquals(before, dash(store))
        assertEquals(serial, store.sessionState(id)!!.serial)
        assertFalse(store.sessionState(id)!!.dirty)
        assertFalse(store.sessionState(id)!!.canUndo)
    }

    @Test
    fun `replaceGauge rewrites placement group membership locks and alternate rects across pages and undo restores all`() {
        val store = thawed()
        val committed = Json.parseToJsonElement(store.dashFile(id).readText()).jsonObject
        val tachItem = DocumentStore.instanceOf(committed, page, tach)!!
        replaceCommittedDash(store) { dash ->
            val pages = dash["pages"]!!.jsonArray
            val pageTwo = JsonObject(
                linkedMapOf(
                    "id" to JsonPrimitive("page-two"),
                    "items" to JsonArray(listOf(tachItem)),
                ),
            )
            JsonObject(dash + ("pages" to JsonArray(pages + pageTwo)))
        }
        // Store alternate rects for tach on both pages.
        store.openSession(id, "portrait")!!
        assertNotNull(store.applyLayouts(id, page, mapOf(tach to OrientationLayouts.rectJson(0.21, 0.22, 0.3, 0.3))))
        assertNotNull(store.applyLayouts(id, "page-two", mapOf(tach to OrientationLayouts.rectJson(0.41, 0.42, 0.3, 0.3))))
        assertTrue(store.saveSession(id))
        store.discardSession(id)
        val storedAlt = store.loadLayouts(id).alternate!!.pages

        store.openSession(id, "landscape")!!
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ) is GroupEdits.Outcome.Written,
        )
        assertTrue(store.joinGroup(id, "page-two", tach, "alarm") is GroupEdits.Outcome.Written)
        assertNotNull(store.setLocked(id, page, listOf(tach), true))
        assertNotNull(store.setLocked(id, "page-two", listOf(tach), true))

        val oldDoc = store.gaugeDocument(id, tach)!!
        val newId = GaugeFiles.newId()
        val replacement = GaugeFiles.withId(oldDoc, newId)
        val replaced = store.replaceGauge(id, tach, replacement)
        assertTrue(replaced is DocumentStore.ReplaceGaugeOutcome.Replaced, "got $replaced")
        replaced as DocumentStore.ReplaceGaugeOutcome.Replaced
        assertEquals(newId, replaced.gaugeId)
        assertNull(store.gaugeDocument(id, tach))
        assertNotNull(store.gaugeDocument(id, newId))
        val expectedLocks = setOf(PlacementLocks.key(page, newId), PlacementLocks.key("page-two", newId))
        assertEquals(expectedLocks, replaced.state.lockedKeys)
        assertTrue(store.isInstanceLocked(id, page, newId))
        assertTrue(store.isInstanceLocked(id, "page-two", newId))
        val rewrittenDash = dash(store)
        assertNull(DocumentStore.instanceOf(rewrittenDash, page, tach))
        assertNotNull(DocumentStore.instanceOf(rewrittenDash, page, newId))
        assertNotNull(DocumentStore.instanceOf(rewrittenDash, "page-two", newId))
        val group = (rewrittenDash["groups"] as JsonArray).single().jsonObject
        assertEquals(
            listOf(newId, newId),
            group["members"]!!.jsonArray.map { it.jsonObject["gauge_ref"]!!.jsonPrimitive.content },
        )
        assertEquals(
            listOf(page, "page-two"),
            group["members"]!!.jsonArray.map { it.jsonObject["page_id"]!!.jsonPrimitive.content },
            "ref rewrite keeps each member's page id",
        )

        assertTrue(store.saveSession(id))
        val savedAlt = store.loadLayouts(id).alternate!!.pages
        assertFalse(tach in savedAlt[page]!!.jsonObject)
        assertEquals(
            storedAlt[page]!!.jsonObject[tach]!!.jsonObject,
            savedAlt[page]!!.jsonObject[newId]!!.jsonObject,
        )
        assertFalse(tach in savedAlt["page-two"]!!.jsonObject)
        assertEquals(
            storedAlt["page-two"]!!.jsonObject[tach]!!.jsonObject,
            savedAlt["page-two"]!!.jsonObject[newId]!!.jsonObject,
        )
        assertEquals(expectedLocks, store.loadLocks(id))

        // Undo restores old doc ref, group members, locks and alternate keys.
        assertNotNull(store.undoSession(id))
        assertEquals(
            setOf(PlacementLocks.key(page, tach), PlacementLocks.key("page-two", tach)),
            store.sessionState(id)!!.lockedKeys,
        )
        assertNotNull(store.gaugeDocument(id, tach))
        assertNull(store.gaugeDocument(id, newId))
        assertTrue(store.saveSession(id))
        val restoredAlt = store.loadLayouts(id).alternate!!.pages
        assertFalse(newId in restoredAlt[page]!!.jsonObject)
        assertEquals(
            storedAlt[page]!!.jsonObject[tach]!!.jsonObject,
            restoredAlt[page]!!.jsonObject[tach]!!.jsonObject,
        )
        assertFalse(newId in restoredAlt["page-two"]!!.jsonObject)
        assertEquals(
            storedAlt["page-two"]!!.jsonObject[tach]!!.jsonObject,
            restoredAlt["page-two"]!!.jsonObject[tach]!!.jsonObject,
        )
    }
}
