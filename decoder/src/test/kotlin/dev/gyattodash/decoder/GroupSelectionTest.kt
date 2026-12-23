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

/**
 * Multi-selection Group/Ungroup and the extended group facts (fallbacks/range)
 * on the decoder contract surface.
 */
class GroupSelectionTest {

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

    /** Makes tach (channel `rpm`, fallbacks `RPMValue`/`rpm_fallback`, thresholds, zone jitter/fade) and boost (`RPMValue`) compatible. */
    private fun configureCompatibleGauges(store: DocumentStore) {
        editGaugeFile(store, tach) { gauge ->
            val data = JsonObject(
                gauge["data"]!!.jsonObject + mapOf<String, kotlinx.serialization.json.JsonElement>(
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
            JsonObject(gauge + mapOf<String, kotlinx.serialization.json.JsonElement>("data" to data, "motion" to motion))
        }
        editGaugeFile(store, boost) { gauge ->
            val data = JsonObject(gauge["data"]!!.jsonObject + mapOf<String, kotlinx.serialization.json.JsonElement>("channel" to JsonPrimitive("RPMValue")))
            JsonObject(gauge + ("data" to data))
        }
    }

    private fun dash(store: DocumentStore): JsonObject =
        Json.parseToJsonElement(store.sessionState(id)!!.dashJson).jsonObject

    private fun groups(store: DocumentStore): List<JsonObject> =
        (dash(store)["groups"] as? JsonArray)?.map { it.jsonObject } ?: emptyList()

    private fun memberRefs(group: JsonObject): List<String> =
        group["members"]!!.jsonArray.map { it.jsonObject["gauge_ref"]!!.jsonPrimitive.content }

    private fun item(store: DocumentStore, ref: String): JsonObject =
        DocumentStore.instanceOf(dash(store), page, ref)!!

    private fun fadeOf(store: DocumentStore, ref: String): Double? =
        item(store, ref)["motion_overrides"]?.jsonObject
            ?.get("elements")?.jsonObject?.get("zone")?.jsonObject
            ?.get("fade_ms")?.jsonPrimitive?.doubleOrNull

    /** Seeds placement motion overrides in the committed dash before a session opens. */
    private fun seedPlacementMotionOnDisk(
        store: DocumentStore,
        ref: String,
        fadeMs: Double?,
        preset: String? = null,
    ) {
        val dashFile = store.dashFile(id)
        val committed = Json.parseToJsonElement(dashFile.readText()).jsonObject
        val pages = (committed["pages"] as JsonArray).map { element ->
            val pageObj = element.jsonObject
            if (pageObj["id"]?.jsonPrimitive?.content != page) return@map element
            val items = (pageObj["items"] as JsonArray).map { itemElement ->
                val item = itemElement.jsonObject
                if (item["gauge_ref"]?.jsonPrimitive?.content != ref) return@map itemElement
                var motion = (item["motion_overrides"] as? JsonObject) ?: JsonObject(emptyMap())
                if (preset != null) motion = JsonObject(motion + ("preset" to JsonPrimitive(preset)))
                if (fadeMs != null) {
                    val elements = (motion["elements"] as? JsonObject) ?: JsonObject(emptyMap())
                    val zone = (elements["zone"] as? JsonObject) ?: JsonObject(emptyMap())
                    val nextZone = JsonObject(zone + ("fade_ms" to JsonPrimitive(fadeMs)))
                    motion = JsonObject(
                        motion + ("elements" to JsonObject(elements + ("zone" to nextZone))),
                    )
                }
                JsonObject(item + ("motion_overrides" to motion))
            }
            JsonObject(pageObj + ("items" to JsonArray(items)))
        }
        dashFile.writeText(JsonObject(committed + ("pages" to JsonArray(pages))).toString())
    }

    // -- channel compatibility ---------------------------------------------------

    @Test
    fun `channel compatibility is case and fallback aware in both directions`() {
        assertTrue(GroupEdits.channelCompatible("Prop1", emptyList(), " prop1 ", emptyList()))
        assertTrue(GroupEdits.channelCompatible("rpm", listOf("RPMValue"), "rpmvalue", emptyList()))
        assertTrue(GroupEdits.channelCompatible("rpmvalue", emptyList(), "rpm", listOf("RPMVALUE")))
        assertTrue(GroupEdits.channelCompatible("rpm", emptyList(), "RPMValue", listOf("rpm")))
        assertFalse(GroupEdits.channelCompatible("rpm", listOf("rpmvalue"), "map", listOf("rpmvalue")))
        assertFalse(GroupEdits.channelCompatible("", emptyList(), "", emptyList()))
        assertFalse(GroupEdits.channelCompatible(null, emptyList(), "rpm", emptyList()))
    }

    @Test
    fun `compatibleGroups filters candidates by effective channel and fallbacks case-insensitively`() {
        fun facts(id: String, channel: String, fallbacks: List<String> = emptyList()) =
            GroupEdits.Facts(
                id = id,
                channel = channel,
                thresholds = Thresholds.Values(warn = 10.0),
                jitter = emptyMap(),
                fadeMs = null,
                members = emptyList(),
                fallbacks = fallbacks,
            )
        val groups = listOf(
            facts("coolant", "Coolant"),
            facts("map", "map"),
            facts("fallback", "CLT"),
            facts("fallback-in", "map", fallbacks = listOf("RPM")),
        )

        assertEquals(
            listOf("coolant", "fallback"),
            GroupEdits.compatibleGroups(groups, "coolant", listOf("clt")).map { it.id },
        )
        assertEquals(
            listOf("fallback-in"),
            GroupEdits.compatibleGroups(groups, "rpm", emptyList()).map { it.id },
        )
        assertTrue(GroupEdits.compatibleGroups(groups, null, emptyList()).isEmpty())
    }

    @Test
    fun `selectionState enables group only when all selected share the anchor channel`() {
        val store = thawed()
        configureCompatibleGauges(store)
        store.openSession(id)

        val compatible = store.selectionGroupState(id, page, listOf(tach, boost))!!
        assertTrue(compatible.canGroup)
        assertFalse(compatible.canUngroup)
        assertNull(compatible.hint)
        assertNull(compatible.anchorGroupId)

        val mismatch = store.selectionGroupState(id, page, listOf(tach, trim))!!
        assertFalse(mismatch.canGroup)
        assertNotNull(mismatch.hint)
        assertTrue(mismatch.hint!!.contains("share", ignoreCase = true) || mismatch.hint.contains("channel", ignoreCase = true))

        val single = store.selectionGroupState(id, page, listOf(tach))!!
        assertFalse(single.canGroup)
        assertFalse(single.canUngroup)
    }

    @Test
    fun `selectionState reports the join target only when the anchor group matches every selected gauge`() {
        val store = thawed()
        configureCompatibleGauges(store)
        store.openSession(id)
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm", "rpm",
                Thresholds.Values(warn = 6000.0), emptyMap(), 120.0,
                fallbacks = listOf("RPMValue"),
            ) is GroupEdits.Outcome.Written,
        )
        val joinable = store.selectionGroupState(id, page, listOf(tach, boost))!!
        assertTrue(joinable.canGroup)
        assertTrue(joinable.canUngroup, "the anchor is in a group")
        assertEquals("alarm", joinable.anchorGroupId)

        // A group without a matching fallback is not a join target, but the
        // selection is still compatible with the anchor gauge so Group creates.
        val store2 = thawed("library2")
        configureCompatibleGauges(store2)
        store2.openSession(id)
        assertTrue(
            store2.createGroup(
                id, page, tach, "Alarm", "rpm",
                Thresholds.Values(warn = 6000.0), emptyMap(), 120.0,
                fallbacks = listOf("unrelated"),
            ) is GroupEdits.Outcome.Written,
        )
        val createOnly = store2.selectionGroupState(id, page, listOf(tach, boost))!!
        assertTrue(createOnly.canGroup)
        assertNull(createOnly.anchorGroupId)
    }

    // -- Group selected ----------------------------------------------------------

    @Test
    fun `groupSelected creates a new group from the anchor gauge binding`() {
        val store = thawed()
        configureCompatibleGauges(store)
        store.openSession(id)
        val outcome = store.groupSelected(id, page, listOf(tach, boost), tach)
        assertTrue(outcome is DocumentStore.GroupSelectedOutcome.Grouped, "got $outcome")
        outcome as DocumentStore.GroupSelectedOutcome.Grouped
        assertEquals("tach", outcome.groupId)
        assertTrue(outcome.state.canUndo)

        val group = groups(store).single()
        assertEquals("tach", group["id"]!!.jsonPrimitive.content)
        assertEquals("rpm", group["channel"]!!.jsonPrimitive.content)
        assertEquals(listOf("RPMValue", "rpm_fallback"), group["fallbacks"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(0.0, group["range"]!!.jsonObject["min"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(8000.0, group["range"]!!.jsonObject["max"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(6500.0, group["warn"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(7200.0, group["crit"]!!.jsonPrimitive.doubleOrNull)
        for (boundary in Thresholds.BOUNDARIES) {
            assertEquals(25.0, group["jitter"]!!.jsonObject[boundary]!!.jsonPrimitive.doubleOrNull, "$boundary jitter")
        }
        assertEquals(listOf(tach, boost), memberRefs(group))
        assertEquals("tach", item(store, tach)["group"]!!.jsonPrimitive.content)
        assertEquals("tach", item(store, boost)["group"]!!.jsonPrimitive.content)
        assertEquals(180.0, fadeOf(store, tach))
        assertEquals(180.0, fadeOf(store, boost))

        // One action: undo removes the group, hints and fades.
        assertTrue(store.undoSession(id) != null)
        assertNull(dash(store)["groups"])
        assertNull(item(store, tach)["group"])
        assertNull(item(store, boost)["group"])
        assertNull(fadeOf(store, boost))
        assertTrue(store.redoSession(id) != null)
        assertEquals("tach", groups(store).single()["id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `groupSelected joins the anchor's matching group and adopts its fade`() {
        val store = thawed()
        configureCompatibleGauges(store)
        store.openSession(id)
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm", "rpm",
                Thresholds.Values(warn = 6000.0), emptyMap(), 120.0,
                fallbacks = listOf("RPMValue"),
            ) is GroupEdits.Outcome.Written,
        )
        val outcome = store.groupSelected(id, page, listOf(tach, boost), tach) as DocumentStore.GroupSelectedOutcome.Grouped
        assertEquals("alarm", outcome.groupId)
        val group = groups(store).single()
        assertEquals("alarm", group["id"]!!.jsonPrimitive.content)
        assertEquals(listOf(tach, boost), memberRefs(group))
        assertEquals("alarm", item(store, boost)["group"]!!.jsonPrimitive.content)
        assertEquals(120.0, fadeOf(store, boost))
    }

    @Test
    fun `groupSelected joining a no-fade group clears a pre-existing placement fade`() {
        val store = thawed()
        configureCompatibleGauges(store)
        // Seed a pre-existing fade override on boost in the committed dash
        // before opening the session (the session snapshots the dash).
        val dashFile = store.dashFile(id)
        val committed = Json.parseToJsonElement(dashFile.readText()).jsonObject
        val seededPages = (committed["pages"] as JsonArray).map { element ->
            val pageObj = element.jsonObject
            if (pageObj["id"]?.jsonPrimitive?.content != page) return@map element
            val items = (pageObj["items"] as JsonArray).map { itemElement ->
                val item = itemElement.jsonObject
                if (item["gauge_ref"]?.jsonPrimitive?.content != boost) return@map itemElement
                val motion = JsonObject(
                    mapOf(
                        "preset" to JsonPrimitive("smooth"),
                        "elements" to JsonObject(
                            mapOf("zone" to JsonObject(mapOf("fade_ms" to JsonPrimitive(250.0)))),
                        ),
                    ),
                )
                JsonObject(item + ("motion_overrides" to motion))
            }
            JsonObject(pageObj + ("items" to JsonArray(items)))
        }
        dashFile.writeText(JsonObject(committed + ("pages" to JsonArray(seededPages))).toString())
        store.openSession(id)
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm", "rpm",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
                fallbacks = listOf("RPMValue"),
            ) is GroupEdits.Outcome.Written,
        )
        assertEquals(250.0, fadeOf(store, boost))

        val outcome = store.groupSelected(id, page, listOf(tach, boost), tach)
        assertTrue(outcome is DocumentStore.GroupSelectedOutcome.Grouped, "got $outcome")
        outcome as DocumentStore.GroupSelectedOutcome.Grouped
        assertEquals("alarm", outcome.groupId)
        assertNull(fadeOf(store, boost), "joining a no-fade group clears the stale fade")
        assertNull(fadeOf(store, tach))
        assertEquals(
            "smooth",
            item(store, boost)["motion_overrides"]!!.jsonObject["preset"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `groupSelected joining a faded group overwrites a different placement fade and keeps other motion`() {
        val store = thawed()
        configureCompatibleGauges(store)
        seedPlacementMotionOnDisk(store, boost, fadeMs = 250.0, preset = "smooth")
        store.openSession(id)
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm", "rpm",
                Thresholds.Values(warn = 6000.0), emptyMap(), 120.0,
                fallbacks = listOf("RPMValue"),
            ) is GroupEdits.Outcome.Written,
        )
        assertEquals(250.0, fadeOf(store, boost))

        val outcome = store.groupSelected(id, page, listOf(tach, boost), tach)
        assertTrue(outcome is DocumentStore.GroupSelectedOutcome.Grouped, "got $outcome")
        outcome as DocumentStore.GroupSelectedOutcome.Grouped
        assertEquals("alarm", outcome.groupId)
        assertEquals(120.0, fadeOf(store, boost), "the group's fade overwrites the stale fade")
        assertEquals(120.0, fadeOf(store, tach))
        assertEquals(
            "smooth",
            item(store, boost)["motion_overrides"]!!.jsonObject["preset"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `groupSelected moves members from prior groups and prunes the emptied group`() {
        val store = thawed()
        configureCompatibleGauges(store)
        store.openSession(id)
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm A", "rpm",
                Thresholds.Values(warn = 6000.0), emptyMap(), 120.0,
                fallbacks = listOf("RPMValue"),
            ) is GroupEdits.Outcome.Written,
        )
        assertTrue(
            store.createGroup(
                id, page, boost, "Alarm B", "RPMValue",
                Thresholds.Values(warn = 200.0), emptyMap(), null,
            ) is GroupEdits.Outcome.Written,
        )
        val outcome = store.groupSelected(id, page, listOf(tach, boost), tach) as DocumentStore.GroupSelectedOutcome.Grouped
        assertEquals("alarm-a", outcome.groupId)
        val remaining = groups(store)
        assertEquals(1, remaining.size, "the emptied source group must be pruned")
        assertEquals("alarm-a", remaining.single()["id"]!!.jsonPrimitive.content)
        assertEquals(listOf(tach, boost), memberRefs(remaining.single()))
        assertEquals("alarm-a", item(store, boost)["group"]!!.jsonPrimitive.content)
        assertEquals(120.0, fadeOf(store, boost))
    }

    @Test
    fun `groupSelected derives a unique group id when the anchor slug is taken`() {
        val store = thawed()
        configureCompatibleGauges(store)
        store.openSession(id)
        assertTrue(
            store.createGroup(
                id, page, coolant, "Tach", "coolant",
                Thresholds.Values(warn = 100.0), emptyMap(), null,
            ) is GroupEdits.Outcome.Written,
        )
        val outcome = store.groupSelected(id, page, listOf(tach, boost), tach) as DocumentStore.GroupSelectedOutcome.Grouped
        assertEquals("tach-2", outcome.groupId)
        assertEquals(setOf("tach", "tach-2"), groups(store).map { it["id"]!!.jsonPrimitive.content }.toSet())
        assertEquals(listOf(tach, boost), memberRefs(groups(store).first { it["id"]!!.jsonPrimitive.content == "tach-2" }))
    }

    @Test
    fun `groupSelected refuses fewer than two gauges and mismatched channels without changing the buffer`() {
        val store = thawed()
        configureCompatibleGauges(store)
        store.openSession(id)
        val before = dash(store)
        val single = store.groupSelected(id, page, listOf(tach), tach)
        assertTrue(single is DocumentStore.GroupSelectedOutcome.Refused)
        val mismatch = store.groupSelected(id, page, listOf(tach, trim), tach)
        assertTrue(mismatch is DocumentStore.GroupSelectedOutcome.Refused)
        assertTrue((mismatch as DocumentStore.GroupSelectedOutcome.Refused).message.contains("channel"))
        val missingAnchor = store.groupSelected(id, page, listOf(tach, boost), trim)
        assertTrue(missingAnchor is DocumentStore.GroupSelectedOutcome.Refused)
        assertEquals(before, dash(store))
        assertFalse(store.sessionState(id)!!.canUndo)
    }

    // -- Ungroup selected --------------------------------------------------------

    @Test
    fun `ungroupSelected clears memberships and hints and prunes emptied groups`() {
        val store = thawed()
        configureCompatibleGauges(store)
        store.openSession(id)
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm", "rpm",
                Thresholds.Values(warn = 6000.0), emptyMap(), 120.0,
                fallbacks = listOf("RPMValue"),
            ) is GroupEdits.Outcome.Written,
        )
        assertTrue(store.joinGroup(id, page, boost, "alarm") is GroupEdits.Outcome.Written)
        assertTrue(
            store.setMemberStateColour(id, page, tach, "low_crit", "#abc") is GroupEdits.Outcome.Written,
        )
        store.patchDash(
            id,
            """{"pages":{"page-main":{"fixture-tach":{"motion":{"preset":"racing"}}}}}""",
        )
        assertNotNull(fadeOf(store, tach))
        val before = dash(store)

        val state = store.ungroupSelected(id, page, listOf(tach, boost))
        assertNotNull(state)
        assertNull(dash(store)["groups"])
        assertNull(item(store, tach)["group"])
        assertNull(item(store, boost)["group"])
        assertNull(fadeOf(store, tach), "the group fade clears when a placement is ungrouped")
        assertNull(fadeOf(store, boost), "the group fade clears when a placement is ungrouped")
        assertNull(item(store, tach)["state_style"], "member state colours clear when ungrouped")
        assertEquals(
            "racing",
            item(store, tach)["motion_overrides"]!!.jsonObject["preset"]!!.jsonPrimitive.content,
            "non-group motion overrides survive ungrouping",
        )
        assertNull(item(store, boost)["motion_overrides"], "emptied fade shell is pruned")
        assertNull(store.ungroupSelected(id, page, listOf(tach, boost)), "second ungroup is a no-op")
        assertTrue(store.undoSession(id) != null)
        assertEquals(before, dash(store))
    }

    @Test
    fun `ungroupSelected leaves a non-grouped placement's own overrides alone`() {
        val store = thawed()
        val dashFile = store.dashFile(id)
        val committed = Json.parseToJsonElement(dashFile.readText()).jsonObject
        val seededPages = (committed["pages"] as JsonArray).map { element ->
            val pageObj = element.jsonObject
            if (pageObj["id"]?.jsonPrimitive?.content != page) return@map element
            val items = (pageObj["items"] as JsonArray).map { itemElement ->
                val item = itemElement.jsonObject
                if (item["gauge_ref"]?.jsonPrimitive?.content != tach) return@map itemElement
                JsonObject(
                    item + mapOf<String, JsonElement>(
                        "state_style" to JsonObject(
                            mapOf(
                                "low_crit" to JsonObject(
                                    mapOf(
                                        "style" to JsonObject(
                                            mapOf(
                                                "palette" to JsonObject(
                                                    mapOf("low_crit" to JsonPrimitive("#abc")),
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                        "motion_overrides" to JsonObject(
                            mapOf(
                                "elements" to JsonObject(
                                    mapOf(
                                        "zone" to JsonObject(
                                            mapOf("fade_ms" to JsonPrimitive(250.0)),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                )
            }
            JsonObject(pageObj + ("items" to JsonArray(items)))
        }
        dashFile.writeText(JsonObject(committed + ("pages" to JsonArray(seededPages))).toString())
        store.openSession(id)
        val before = dash(store)

        assertNull(
            store.ungroupSelected(id, page, listOf(tach)),
            "ungrouping a placement that is not in a group is a no-op",
        )
        assertEquals(before, dash(store))
    }

    @Test
    fun `ungroupSelected clears a dangling group hint's member overrides`() {
        val store = thawed()
        val dashFile = store.dashFile(id)
        val committed = Json.parseToJsonElement(dashFile.readText()).jsonObject
        val seededPages = (committed["pages"] as JsonArray).map { element ->
            val pageObj = element.jsonObject
            if (pageObj["id"]?.jsonPrimitive?.content != page) return@map element
            val items = (pageObj["items"] as JsonArray).map { itemElement ->
                val item = itemElement.jsonObject
                if (item["gauge_ref"]?.jsonPrimitive?.content != tach) return@map itemElement
                JsonObject(
                    item + mapOf<String, JsonElement>(
                        "group" to JsonPrimitive("ghost"),
                        "state_style" to JsonObject(
                            mapOf(
                                "low_crit" to JsonObject(
                                    mapOf(
                                        "style" to JsonObject(
                                            mapOf(
                                                "palette" to JsonObject(
                                                    mapOf("low_crit" to JsonPrimitive("#abc")),
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                        "motion_overrides" to JsonObject(
                            mapOf(
                                "preset" to JsonPrimitive("racing"),
                                "elements" to JsonObject(
                                    mapOf(
                                        "zone" to JsonObject(
                                            mapOf("fade_ms" to JsonPrimitive(250.0)),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                )
            }
            JsonObject(pageObj + ("items" to JsonArray(items)))
        }
        dashFile.writeText(JsonObject(committed + ("pages" to JsonArray(seededPages))).toString())
        store.openSession(id)
        assertEquals("ghost", item(store, tach)["group"]!!.jsonPrimitive.content)

        assertNotNull(store.ungroupSelected(id, page, listOf(tach)))

        val cleared = item(store, tach)
        assertNull(cleared["group"], "the dangling hint clears")
        assertNull(cleared["state_style"], "the dangling member's state colours clear")
        assertNull(fadeOf(store, tach), "the dangling member's fade clears")
        assertEquals(
            "racing",
            cleared["motion_overrides"]!!.jsonObject["preset"]!!.jsonPrimitive.content,
            "other motion overrides survive",
        )
        assertNull(store.ungroupSelected(id, page, listOf(tach)), "second ungroup is a no-op")
    }

    @Test
    fun `ungroupSelected handles members in different groups and keeps non-selected members`() {
        val store = thawed()
        configureCompatibleGauges(store)
        // Make trim compatible with the alarm-a group's rpm channel before
        // opening the session (the session snapshots the gauge documents).
        editGaugeFile(store, trim) { gauge ->
            val data = JsonObject(
                gauge["data"]!!.jsonObject + mapOf<String, JsonElement>(
                    "channel" to JsonPrimitive("rpm"),
                ),
            )
            JsonObject(gauge + ("data" to data))
        }
        store.openSession(id)
        assertTrue(
            store.createGroup(
                id, page, tach, "Alarm A", "rpm",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ) is GroupEdits.Outcome.Written,
        )
        assertTrue(store.joinGroup(id, page, trim, "alarm-a") is GroupEdits.Outcome.Written)
        assertTrue(
            store.createGroup(
                id, page, boost, "Alarm B", "RPMValue",
                Thresholds.Values(warn = 200.0), emptyMap(), null,
            ) is GroupEdits.Outcome.Written,
        )
        val state = store.ungroupSelected(id, page, listOf(tach, boost))
        assertNotNull(state)
        val remaining = groups(store).single()
        assertEquals("alarm-a", remaining["id"]!!.jsonPrimitive.content)
        assertEquals(listOf(trim), memberRefs(remaining))
        assertNull(item(store, tach)["group"])
        assertNull(item(store, boost)["group"])
        assertEquals("alarm-a", item(store, trim)["group"]!!.jsonPrimitive.content)
    }

    // -- fallbacks / range on group facts and writes -----------------------------

    @Test
    fun `group facts expose fallbacks and range and update preserves or rewrites them`() {
        val store = thawed("groups", "groups-demo.gdash")
        val entry = "groups-demo"
        val coolantDemo = "01J8DASHGRPCDT100000000000"
        val facts = store.groupSection(entry, "main", coolantDemo)!!.group!!
        assertEquals(listOf("clt", "CLT"), facts.fallbacks)
        assertEquals(GroupEdits.Range(0.0, 280.0), facts.range)

        val store2 = thawed("library2")
        store2.openSession(id)
        assertTrue(
            store2.createGroup(
                id, page, tach, "Range Group", "rpm",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
                fallbacks = listOf("RPMValue", " rpm_fallback "),
                range = GroupEdits.Range(0.0, 8000.0),
            ) is GroupEdits.Outcome.Written,
        )
        var section = store2.groupSection(id, page, tach)!!.group!!
        assertEquals(listOf("RPMValue", "rpm_fallback"), section.fallbacks)
        assertEquals(GroupEdits.Range(0.0, 8000.0), section.range)

        // Existing update signature preserves fallbacks/range.
        assertTrue(
            store2.setGroupThresholds(
                id, "range-group", Thresholds.Values(warn = 5500.0), emptyMap(), null,
            ) is GroupEdits.Outcome.Written,
        )
        section = store2.groupSection(id, page, tach)!!.group!!
        assertEquals(listOf("RPMValue", "rpm_fallback"), section.fallbacks)
        assertEquals(GroupEdits.Range(0.0, 8000.0), section.range)

        // Passing them rewrites/clears them explicitly.
        assertTrue(
            store2.setGroupThresholds(
                id, "range-group", Thresholds.Values(warn = 5000.0), emptyMap(), null,
                fallbacks = listOf("rpm2"), range = GroupEdits.Range(100.0, 9000.0),
            ) is GroupEdits.Outcome.Written,
        )
        section = store2.groupSection(id, page, tach)!!.group!!
        assertEquals(listOf("rpm2"), section.fallbacks)
        assertEquals(GroupEdits.Range(100.0, 9000.0), section.range)
        assertTrue(
            store2.setGroupThresholds(
                id, "range-group", Thresholds.Values(warn = 5000.0), emptyMap(), null,
                fallbacks = emptyList(), clearRange = true,
            ) is GroupEdits.Outcome.Written,
        )
        section = store2.groupSection(id, page, tach)!!.group!!
        assertEquals(emptyList(), section.fallbacks)
        assertNull(section.range)
    }
}
