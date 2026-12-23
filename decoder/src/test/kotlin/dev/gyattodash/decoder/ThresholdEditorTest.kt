package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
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
 * The gauge editor's threshold, group and state-colour writes (issue #60),
 * at the store boundary.
 *
 * Since issue #62 these run without an edit session, so they pin the commit
 * primitives Save uses; the buffered surface path (one action, undoable, file
 * untouched until Save) is pinned in `EditSessionTest`.
 *
 * The model's ordering rule is pinned first — a refused order writes nothing,
 * because the dash the phone writes must still be one LibreTune opens. The
 * group lifecycle is then exercised as a real thawed entry: create around a
 * placement, join, leave, and the empty-group prune. State colours are pinned
 * on both homes the cascade offers: a member's `state_style` and a standalone
 * gauge's base `style.palette`.
 *
 * The dialogs, the inline group thresholds form and the colour picker are review-
 * verified on the phone (no Compose infrastructure here); the store facts they
 * write are what this file pins.
 */
class ThresholdEditorTest {

    @TempDir
    lateinit var tmp: File

    @AfterEach
    fun drainScratchWrites() {
        EditSession.awaitScratchIdle()
    }

    private val id = "format-fixture"
    private val groupFixtureId = "groups-demo"

    /** The tach: authored 0..8000 rpm, warn 6500, crit 7200. */
    private val tach = "fixture-tach"
    private val boost = "fixture-boost"
    private val coolantDemo = "01J8DASHGRPCDT100000000000"
    private val oilStandalone = "01J8DASHGRPSTD100000000000"

    private fun fixtureFile(name: String): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures").resolve(name)

    private fun newStore(name: String = "format-fixture.gdash"): DocumentStore {
        val store = DocumentStore(tmp.resolve("library"))
        val fixture = fixtureFile(name)
        store.thaw(Bundle.parse(fixture.readText()), fixture.readBytes(), patchesJson = null)
        return store
    }

    private fun written(outcome: GaugeEdits.Outcome): String {
        assertTrue(outcome is GaugeEdits.Outcome.Written, "expected a write, got $outcome")
        return (outcome as GaugeEdits.Outcome.Written).text
    }

    private fun refused(outcome: GaugeEdits.Outcome): String {
        assertTrue(outcome is GaugeEdits.Outcome.Refused, "expected a refusal, got $outcome")
        return (outcome as GaugeEdits.Outcome.Refused).message
    }

    private fun dashWritten(outcome: GroupEdits.Outcome): String {
        assertTrue(outcome is GroupEdits.Outcome.Written, "expected a write, got $outcome")
        return (outcome as GroupEdits.Outcome.Written).text
    }

    private fun dashRefused(outcome: GroupEdits.Outcome): String {
        assertTrue(outcome is GroupEdits.Outcome.Refused, "expected a refusal, got $outcome")
        return (outcome as GroupEdits.Outcome.Refused).message
    }

    private fun groups(store: DocumentStore, entry: String = id): List<JsonObject> =
        (store.dashDocument(entry)?.get("groups") as? JsonArray)
            ?.map { it.jsonObject }
            .orEmpty()

    private fun instance(store: DocumentStore, page: String, ref: String, entry: String = id) =
        DocumentStore.instanceOf(store.dashDocument(entry)!!, page, ref)!!

    private fun dataOf(store: DocumentStore, gauge: String = tach): JsonObject =
        store.gaugeDocument(id, gauge)!!["data"]!!.jsonObject

    private fun zoneOf(store: DocumentStore, gauge: String = tach): JsonObject =
        store.gaugeDocument(id, gauge)!!["motion"]!!.jsonObject["elements"]!!
            .jsonObject["zone"]!!.jsonObject

    /** Rewrites a gauge document's data.channel (and optional fallbacks) in place. */
    private fun setChannel(
        store: DocumentStore,
        ref: String,
        channel: String,
        fallbacks: List<String>? = null,
    ) {
        val file = store.gaugeFile(id, ref)
        val doc = Json.parseToJsonElement(file.readText()).jsonObject
        val data = doc["data"]!!.jsonObject
        val nextData = buildMap {
            putAll(data)
            put("channel", JsonPrimitive(channel))
            if (fallbacks == null) remove("fallbacks")
            else put("fallbacks", JsonArray(fallbacks.map(::JsonPrimitive)))
        }
        file.writeText(JsonObject(doc + ("data" to JsonObject(nextData))).toString())
    }

    private fun instanceFade(inst: JsonObject): Double? =
        inst["motion_overrides"]?.jsonObject
            ?.get("elements")?.jsonObject?.get("zone")?.jsonObject
            ?.get("fade_ms")?.jsonPrimitive?.doubleOrNull

    /** Seeds/clears a placement's shared fade override directly in the committed dash. */
    private fun seedInstanceFade(
        store: DocumentStore,
        ref: String,
        fadeMs: Double?,
        pageId: String = "page-main",
    ) {
        val file = store.dashFile(id)
        val dash = Json.parseToJsonElement(file.readText()).jsonObject
        val pages = (dash["pages"] as JsonArray).map { element ->
            val page = element.jsonObject
            if (page["id"]?.jsonPrimitive?.content != pageId) return@map element
            val items = (page["items"] as JsonArray).map { itemElement ->
                val item = itemElement.jsonObject
                if (item["gauge_ref"]?.jsonPrimitive?.content != ref) return@map itemElement
                val motion = (item["motion_overrides"] as? JsonObject) ?: JsonObject(emptyMap())
                val elements = (motion["elements"] as? JsonObject) ?: JsonObject(emptyMap())
                val zone = (elements["zone"] as? JsonObject) ?: JsonObject(emptyMap())
                val nextZone = if (fadeMs == null) JsonObject(zone - "fade_ms")
                else JsonObject(zone + ("fade_ms" to JsonPrimitive(fadeMs)))
                val nextElements = if (nextZone.isEmpty()) JsonObject(elements - "zone")
                else JsonObject(elements + ("zone" to nextZone))
                val nextMotion = if (nextElements.isEmpty()) JsonObject(motion - "elements")
                else JsonObject(motion + ("elements" to nextElements))
                val nextItem = if (nextMotion.isEmpty()) JsonObject(item - "motion_overrides")
                else JsonObject(item + ("motion_overrides" to nextMotion))
                nextItem
            }
            JsonObject(page + ("items" to JsonArray(items)))
        }
        file.writeText(JsonObject(dash + ("pages" to JsonArray(pages))).toString())
    }

    private fun gaugeSnapshot(): Map<String, String> {
        val dir = File(tmp, "library/$id/gauges")
        return dir.listFiles().orEmpty()
            .filter { it.isFile }
            .associate { it.name to it.readText() }
    }

    // -- per-gauge thresholds ---------------------------------------------------

    @Test
    fun `a threshold edit round-trips through the gauge document`() {
        val store = newStore()
        val values = Thresholds.Values(lowCrit = 500.0, lowWarn = 1200.0, warn = 6000.0, crit = 7000.0)

        written(store.setGaugeThresholds(id, tach, values, jitter = 25.0, fadeMs = 250.0))

        assertEquals(values, store.gaugeFacts(id, tach)?.thresholds)
        assertEquals(25.0, store.gaugeFacts(id, tach)?.zoneJitter)
        assertEquals(250.0, store.gaugeFacts(id, tach)?.zoneFadeMs)
        assertEquals(25.0, zoneOf(store)["jitter"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(250.0, zoneOf(store)["fade_ms"]!!.jsonPrimitive.doubleOrNull)
        // Everything else the gauge says is untouched.
        assertEquals(0.0, dataOf(store)["range"]!!.jsonObject["min"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(8000.0, dataOf(store)["range"]!!.jsonObject["max"]!!.jsonPrimitive.doubleOrNull)
        assertEquals("RPMValue", dataOf(store)["channel"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a dis-ordered threshold set is refused and nothing is written`() {
        val store = newStore()
        val before = store.gaugeFile(id, tach).readText()

        val message = refused(
            store.setGaugeThresholds(
                id,
                tach,
                Thresholds.Values(warn = 7000.0, crit = 6500.0),
                jitter = null,
                fadeMs = null,
            ),
        )

        assertTrue(message.contains("thresholds must ascend"), message)
        assertTrue(message.contains("crit (6500) must be above warn (7000)"), message)
        assertEquals(before, store.gaugeFile(id, tach).readText(), "a refused edit must not write")
        assertEquals(6500.0, store.gaugeFacts(id, tach)?.thresholds?.warn)
        assertEquals(7200.0, store.gaugeFacts(id, tach)?.thresholds?.crit)
    }

    @Test
    fun `equal boundaries and non-finite margins are refused`() {
        val store = newStore()
        val before = store.gaugeFile(id, tach).readText()

        assertTrue(
            refused(
                store.setGaugeThresholds(
                    id,
                    tach,
                    Thresholds.Values(lowWarn = 100.0, warn = 100.0),
                    jitter = null,
                    fadeMs = null,
                ),
            ).contains("must be above"),
        )
        assertTrue(
            refused(
                store.setGaugeThresholds(
                    id,
                    tach,
                    Thresholds.Values(warn = 6000.0),
                    jitter = -1.0,
                    fadeMs = null,
                ),
            ).contains("non-negative"),
        )
        assertTrue(
            refused(
                store.setGaugeThresholds(
                    id,
                    tach,
                    Thresholds.Values(warn = 6000.0),
                    jitter = null,
                    fadeMs = Double.NaN,
                ),
            ).contains("fade"),
        )

        assertEquals(before, store.gaugeFile(id, tach).readText())
    }

    @Test
    fun `an absent boundary is skipped by the ordering rule`() {
        val store = newStore()

        // low_crit absent; low_warn < warn still has to hold.
        written(
            store.setGaugeThresholds(
                id,
                tach,
                Thresholds.Values(lowWarn = 900.0, warn = 6500.0, crit = 7200.0),
                jitter = null,
                fadeMs = null,
            ),
        )

        assertNull(store.gaugeFacts(id, tach)?.thresholds?.lowCrit)
        assertEquals(900.0, store.gaugeFacts(id, tach)?.thresholds?.lowWarn)
        val gauge = store.gaugeDocument(id, tach)!!
        assertEquals(900.0, gauge["data"]!!.jsonObject["low_warn"]!!.jsonPrimitive.doubleOrNull)
    }

    // -- groups -----------------------------------------------------------------

    @Test
    fun `creating a group writes groups, membership and the member fade`() {
        val store = newStore()

        val text = dashWritten(
            store.createGroup(
                id,
                pageId = "page-main",
                gaugeRef = tach,
                name = "Tach Alarm",
                channel = "RPMValue",
                thresholds = Thresholds.Values(
                    lowCrit = 500.0,
                    lowWarn = 1000.0,
                    warn = 6000.0,
                    crit = 7000.0,
                ),
                jitter = mapOf("warn" to 15.0, "crit" to 10.0),
                fadeMs = 180.0,
            ),
        )
        assertEquals(text, store.dashDocument(id).toString())

        val group = groups(store).single()
        assertEquals("tach-alarm", group["id"]!!.jsonPrimitive.content)
        assertEquals("RPMValue", group["channel"]!!.jsonPrimitive.content)
        assertEquals(500.0, group["low_crit"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(7000.0, group["crit"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(15.0, group["jitter"]!!.jsonObject["warn"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(1, group["members"]!!.jsonArray.size)

        val member = instance(store, "page-main", tach)
        assertEquals("tach-alarm", member["group"]!!.jsonPrimitive.contentOrNull)
        assertEquals(
            180.0,
            member["motion_overrides"]!!.jsonObject["elements"]!!.jsonObject["zone"]!!
                .jsonObject["fade_ms"]!!.jsonPrimitive.doubleOrNull,
        )
        assertEquals("tach-alarm", store.groupSection(id, "page-main", tach)?.group?.id)
        // The gauge document keeps its own authored thresholds: the group owns
        // the member's state, not its data.
        assertEquals(6500.0, dataOf(store)["warn"]!!.jsonPrimitive.doubleOrNull)
    }

    @Test
    fun `a group is never created with a bad order, a duplicate name or no channel`() {
        val store = newStore()
        val before = store.dashDocument(id).toString()

        assertTrue(
            dashRefused(
                store.createGroup(
                    id, "page-main", tach, "Alarm", "RPMValue",
                    Thresholds.Values(lowCrit = 3000.0, warn = 2000.0),
                    emptyMap(), null,
                ),
            ).contains("thresholds must ascend"),
        )
        assertTrue(
            dashRefused(
                store.createGroup(
                    id, "page-main", tach, "   ", "RPMValue",
                    Thresholds.Values(warn = 6000.0), emptyMap(), null,
                ),
            ).contains("name"),
        )
        assertTrue(
            dashRefused(
                store.createGroup(
                    id, "page-main", tach, "Alarm", "  ",
                    Thresholds.Values(warn = 6000.0), emptyMap(), null,
                ),
            ).contains("channel"),
        )

        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ),
        )
        assertTrue(
            dashRefused(
                store.createGroup(
                    id, "page-main", boost, "alarm", "MAPValue",
                    Thresholds.Values(warn = 200.0), emptyMap(), null,
                ),
            ).contains("already here"),
        )
        assertEquals(1, groups(store).size)
        assertTrue(before != store.dashDocument(id).toString())
    }

    @Test
    fun `creating a group copies the gauge fallbacks and finite display range`() {
        val store = newStore()
        setChannel(store, tach, "coolant", fallbacks = listOf("clt", "CLT"))
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Coolant Alarm", "coolant",
                Thresholds.Values(warn = 100.0), emptyMap(), 120.0,
            ),
        )

        val group = groups(store).single()
        assertEquals("coolant", group["channel"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("clt", "CLT"),
            group["fallbacks"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(0.0, group["range"]!!.jsonObject["min"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(8000.0, group["range"]!!.jsonObject["max"]!!.jsonPrimitive.doubleOrNull)
        val section = store.groupSection(id, "page-main", tach)!!
        assertEquals(listOf("clt", "CLT"), section.fallbacks)
        assertEquals(listOf("clt", "CLT"), section.group!!.fallbacks)
        assertEquals(GroupEdits.Range(0.0, 8000.0), section.group!!.range)
    }

    @Test
    fun `creating a group accepts a channel compatible through gauge fallbacks`() {
        val store = newStore()
        setChannel(store, tach, "rpm", fallbacks = listOf("RPMValue"))
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "rpmvalue",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ),
        )

        val group = groups(store).single()
        assertEquals("rpmvalue", group["channel"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("RPMValue"),
            group["fallbacks"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun `creating a group refuses a channel incompatible with the gauge binding`() {
        val store = newStore()
        val before = store.dashDocument(id).toString()

        val message = dashRefused(
            store.createGroup(
                id, "page-main", tach, "Alarm", "MAPValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ),
        )

        assertTrue(message.contains("channel", ignoreCase = true), message)
        assertTrue(message.contains("MAPValue") && message.contains("RPMValue"), message)
        assertEquals(before, store.dashDocument(id).toString())
        assertTrue(groups(store).isEmpty())
    }

    @Test
    fun `joining an existing group adds the member and adopts its fade`() {
        val store = newStore()
        setChannel(store, boost, "RPMValue")
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0, crit = 7000.0), emptyMap(), 200.0,
            ),
        )

        dashWritten(store.joinGroup(id, "page-main", boost, "alarm"))

        val group = groups(store).single()
        assertEquals(2, group["members"]!!.jsonArray.size)
        assertEquals("alarm", instance(store, "page-main", boost)["group"]!!.jsonPrimitive.content)
        assertEquals(
            200.0,
            instance(store, "page-main", boost)["motion_overrides"]!!.jsonObject["elements"]!!
                .jsonObject["zone"]!!.jsonObject["fade_ms"]!!.jsonPrimitive.doubleOrNull,
            "a newcomer adopts the group's fade",
        )
        assertEquals(2, store.groupSection(id, "page-main", boost)?.group?.memberCount)
    }

    @Test
    fun `joining a group whose channel differs is refused and keeps the dash unchanged`() {
        val store = newStore()
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), 200.0,
            ),
        )
        val before = store.dashDocument(id).toString()
        val message = dashRefused(store.joinGroup(id, "page-main", boost, "alarm"))
        assertTrue(message.contains("channel", ignoreCase = true), message)
        assertTrue(message.contains("MAPValue") && message.contains("RPMValue"), message)
        assertEquals(before, store.dashDocument(id).toString())
    }

    @Test
    fun `joining accepts a fallback compatible channel`() {
        val store = newStore()
        setChannel(store, boost, "MAPValue", fallbacks = listOf("RPMValue"))
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), 200.0,
            ),
        )
        dashWritten(store.joinGroup(id, "page-main", boost, "alarm"))
        assertEquals(2, groups(store).single()["members"]!!.jsonArray.size)
    }

    @Test
    fun `joining a group with no fade clears a pre-existing placement fade and keeps other motion`() {
        val store = newStore()
        setChannel(store, boost, "RPMValue")
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ),
        )
        seedInstanceFade(store, boost, 250.0)
        store.patchDash(
            id,
            """{"pages":{"page-main":{"fixture-boost":{"motion":{"preset":"smooth"}}}}}""",
        )
        assertEquals(250.0, instanceFade(instance(store, "page-main", boost)))

        dashWritten(store.joinGroup(id, "page-main", boost, "alarm"))

        val motion = instance(store, "page-main", boost)["motion_overrides"]!!.jsonObject
        assertNull(instanceFade(instance(store, "page-main", boost)), "the stale fade must clear")
        assertNull(motion["elements"], "an emptied zone shell is pruned")
        assertEquals("smooth", motion["preset"]!!.jsonPrimitive.content)
    }

    @Test
    fun `joining a group this dashboard does not carry is refused`() {
        val store = newStore()
        val before = store.dashDocument(id).toString()

        assertTrue(
            dashRefused(store.joinGroup(id, "page-main", tach, "nope")).contains("no longer"),
        )
        assertEquals(before, store.dashDocument(id).toString())
    }

    @Test
    fun `joining with a missing gauge file is refused and writes nothing`() {
        val store = newStore()
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ),
        )
        val boostFile = store.gaugeFile(id, boost)
        assertTrue(boostFile.delete(), "fixture boost gauge file should exist before deletion")
        val dashBefore = store.dashFile(id).readText()
        val gaugesBefore = gaugeSnapshot()

        val message = dashRefused(store.joinGroup(id, "page-main", boost, "alarm"))
        assertTrue(message.contains("missing", ignoreCase = true), message)
        assertEquals(dashBefore, store.dashFile(id).readText())
        assertEquals(gaugesBefore, gaugeSnapshot())
        assertFalse(boostFile.exists())
        assertEquals(1, groups(store).single()["members"]!!.jsonArray.size)
    }

    @Test
    fun `joining with a torn gauge file is refused and writes nothing`() {
        val store = newStore()
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ),
        )
        val boostFile = store.gaugeFile(id, boost)
        val torn = """{"id":"$boost","""
        boostFile.writeText(torn)
        val dashBefore = store.dashFile(id).readText()
        val gaugesBefore = gaugeSnapshot()

        val message = dashRefused(store.joinGroup(id, "page-main", boost, "alarm"))
        assertTrue(message.contains("could not be read", ignoreCase = true), message)
        assertEquals(dashBefore, store.dashFile(id).readText())
        assertEquals(gaugesBefore, gaugeSnapshot())
        assertEquals(torn, boostFile.readText())
        assertEquals(1, groups(store).single()["members"]!!.jsonArray.size)
    }

    @Test
    fun `joining a session-buffered missing gauge is refused with the session untouched`() {
        val store = newStore()
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ),
        )
        val boostFile = store.gaugeFile(id, boost)
        assertTrue(boostFile.delete())
        assertNotNull(store.openSession(id))
        val dashBefore = store.dashJson(id)
        val gaugesBefore = gaugeSnapshot()
        val stateBefore = store.sessionState(id)!!

        val message = dashRefused(store.joinGroup(id, "page-main", boost, "alarm"))
        assertTrue(message.contains("missing", ignoreCase = true), message)
        assertEquals(dashBefore, store.dashJson(id))
        assertEquals(gaugesBefore, gaugeSnapshot())
        val stateAfter = store.sessionState(id)!!
        assertFalse(stateAfter.dirty)
        assertFalse(stateAfter.canUndo)
        assertEquals(stateBefore.serial, stateAfter.serial)
        assertFalse(boostFile.exists())
        assertEquals(1, groups(store).single()["members"]!!.jsonArray.size)
    }

    @Test
    fun `leaving clears the shared fade and member state_style while preserving other motion`() {
        val store = newStore()
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), 120.0,
            ),
        )
        dashWritten(
            store.setGroupThresholds(
                id, "alarm", Thresholds.Values(warn = 6000.0), emptyMap(), 200.0,
            ),
        )
        dashWritten(store.setMemberStateColour(id, "page-main", tach, "low_crit", "#abc"))
        store.patchDash(
            id,
            """{"pages":{"page-main":{"fixture-tach":{"motion":{"preset":"racing"}}}}}""",
        )
        assertEquals(200.0, instanceFade(instance(store, "page-main", tach)))
        assertEquals(
            "#abc",
            store.groupSection(id, "page-main", tach)!!.stateColours["low_crit"],
        )

        dashWritten(store.leaveGroup(id, "page-main", tach))

        val member = instance(store, "page-main", tach)
        assertNull(member["group"])
        assertNull(member["state_style"], "member-only state colours clear on leave")
        assertNull(instanceFade(member), "the group's shared fade clears on leave")
        val motion = member["motion_overrides"]!!.jsonObject
        assertEquals("racing", motion["preset"]!!.jsonPrimitive.content, "other motion survives")
        assertNull(motion["elements"], "the emptied fade shell is pruned")
        val section = store.groupSection(id, "page-main", tach)!!
        assertNull(section.group)
        assertTrue(section.stateColours.isEmpty())
        assertEquals(6500.0, dataOf(store)["warn"]!!.jsonPrimitive.doubleOrNull)
    }

    @Test
    fun `leaving removes the member ref and deletes the emptied group`() {
        val store = newStore()
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ),
        )

        dashWritten(store.leaveGroup(id, "page-main", tach))

        assertTrue(groups(store).isEmpty(), "the last member's group must be deleted")
        assertNull(store.dashDocument(id)!!["groups"], "no empty groups array is left behind")
        assertNull(instance(store, "page-main", tach)["group"])
        assertNull(store.groupSection(id, "page-main", tach)?.group)
        // The gauge and its authored thresholds survive; only membership moved.
        assertEquals(6500.0, dataOf(store)["warn"]!!.jsonPrimitive.doubleOrNull)
    }

    @Test
    fun `a group survives until its last member leaves`() {
        val store = newStore()
        setChannel(store, boost, "RPMValue")
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ),
        )
        dashWritten(store.joinGroup(id, "page-main", boost, "alarm"))

        dashWritten(store.leaveGroup(id, "page-main", tach))
        assertEquals(1, groups(store).single()["members"]!!.jsonArray.size)
        assertNull(instance(store, "page-main", tach)["group"])

        dashWritten(store.leaveGroup(id, "page-main", boost))
        assertTrue(groups(store).isEmpty())
    }

    @Test
    fun `changing groups prunes the group the placement left`() {
        val store = newStore()
        setChannel(store, boost, "RPMValue")
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm A", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ),
        )
        dashWritten(
            store.createGroup(
                id, "page-main", boost, "Alarm B", "RPMValue",
                Thresholds.Values(warn = 200.0), emptyMap(), null,
            ),
        )

        dashWritten(store.joinGroup(id, "page-main", tach, "alarm-b"))

        val remaining = groups(store).single()
        assertEquals("alarm-b", remaining["id"]!!.jsonPrimitive.content)
        assertEquals(2, remaining["members"]!!.jsonArray.size)
        assertEquals("alarm-b", instance(store, "page-main", tach)["group"]!!.jsonPrimitive.content)
    }

    @Test
    fun `the group's threshold and fade edit lands on the group and every member`() {
        val store = newStore()
        setChannel(store, boost, "RPMValue")
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0, crit = 7000.0), mapOf("warn" to 20.0), 120.0,
            ),
        )
        dashWritten(store.joinGroup(id, "page-main", boost, "alarm"))

        dashWritten(
            store.setGroupThresholds(
                id,
                "alarm",
                Thresholds.Values(lowCrit = 400.0, warn = 5500.0, crit = 7100.0),
                mapOf("warn" to 30.0, "crit" to 5.0),
                300.0,
            ),
        )

        val group = groups(store).single()
        assertEquals(400.0, group["low_crit"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(5500.0, group["warn"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(30.0, group["jitter"]!!.jsonObject["warn"]!!.jsonPrimitive.doubleOrNull)
        assertNull(group["low_warn"], "a removed boundary leaves no stale field")
        for (ref in listOf(tach, boost)) {
            assertEquals(
                300.0,
                instance(store, "page-main", ref)["motion_overrides"]!!.jsonObject["elements"]!!
                    .jsonObject["zone"]!!.jsonObject["fade_ms"]!!.jsonPrimitive.doubleOrNull,
                "$ref did not take the group fade",
            )
        }
        val section = store.groupSection(id, "page-main", boost)!!
        assertEquals(7100.0, section.group?.thresholds?.crit)
        assertEquals(300.0, section.group?.fadeMs)
    }

    @Test
    fun `picking a motion preset keeps the group's fade and jitter`() {
        val store = newStore()
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), 220.0,
            ),
        )

        store.patchDash(
            id,
            """{"pages":{"page-main":{"fixture-tach":{"motion":{"preset":"racing"}}}}}""",
        )

        val motion = instance(store, "page-main", tach)["motion_overrides"]!!.jsonObject
        assertEquals("racing", motion["preset"]!!.jsonPrimitive.content)
        assertEquals(
            220.0,
            motion["elements"]!!.jsonObject["zone"]!!.jsonObject["fade_ms"]!!
                .jsonPrimitive.doubleOrNull,
            "a preset change must not wipe the group's authored fade",
        )
    }

    @Test
    fun `an emptied group's threshold edit is refused, not resurrected`() {
        val store = newStore()
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), null,
            ),
        )
        dashWritten(store.leaveGroup(id, "page-main", tach))

        assertTrue(
            dashRefused(
                store.setGroupThresholds(
                    id, "alarm", Thresholds.Values(warn = 5000.0), emptyMap(), null,
                ),
            ).contains("no longer"),
        )
    }

    @Test
    fun `the group-carrying fixture's member reports its group and state colours`() {
        val store = newStore("groups-demo.gdash")

        val section = store.groupSection(groupFixtureId, "main", coolantDemo)!!

        assertEquals("coolant", section.group?.id)
        assertEquals(3, section.group?.memberCount)
        assertEquals(230.0, section.group?.thresholds?.warn)
        assertEquals(2.0, section.group?.jitter?.get("low_warn"))
        assertEquals("#38bdf8", section.stateColours["low_warn"])
        assertEquals("#ff2d55", section.stateColours["crit"])
        // The standalone gauge in the same dash is in no group.
        val standalone = store.groupSection(groupFixtureId, "main", oilStandalone)!!
        assertNull(standalone.group)
        assertNull(standalone.dangling)
    }

    @Test
    fun `a dangling membership hint is reported and leave repairs it`() {
        val store = newStore("groups-demo.gdash")
        // A hand-edited document: the hint names the group, its members do not
        // list this placement. The editor must not pretend the gauge is a member.
        val dash = store.dashDocument(groupFixtureId)!!
        val pages = (dash["pages"] as JsonArray).map { element ->
            val page = element.jsonObject
            if (page["id"]?.jsonPrimitive?.content != "main") return@map element
            val items = (page["items"] as JsonArray).map { itemElement ->
                val item = itemElement.jsonObject
                if (item["gauge_ref"]?.jsonPrimitive?.content != oilStandalone) {
                    return@map itemElement
                }
                JsonObject(item + ("group" to JsonPrimitive("coolant")))
            }
            JsonObject(page + ("items" to JsonArray(items)))
        }
        store.dashFile(groupFixtureId).writeText(
            JsonObject(dash + ("pages" to JsonArray(pages))).toString(),
        )

        val section = store.groupSection(groupFixtureId, "main", oilStandalone)!!
        assertNull(section.group)
        assertEquals("coolant", section.dangling)
        assertEquals(3, section.groups.single().memberCount)

        dashWritten(store.leaveGroup(groupFixtureId, "main", oilStandalone))
        assertNull(instance(store, "main", oilStandalone, groupFixtureId)["group"])
        assertEquals(3, groups(store, groupFixtureId).single()["members"]!!.jsonArray.size)
    }

    @Test
    fun `group section reports each member's own placement fade`() {
        val store = newStore()
        setChannel(store, boost, "RPMValue")
        dashWritten(
            store.createGroup(
                id, "page-main", tach, "Alarm", "RPMValue",
                Thresholds.Values(warn = 6000.0), emptyMap(), 120.0,
            ),
        )
        dashWritten(store.joinGroup(id, "page-main", boost, "alarm"))
        seedInstanceFade(store, boost, 350.0)
        assertEquals(120.0, store.groupSection(id, "page-main", tach)!!.group?.fadeMs)
        assertEquals(350.0, store.groupSection(id, "page-main", boost)!!.group?.fadeMs)

        // A member with no placement fade reports null even while its sibling
        // still carries one; the preview derives the gauge's own fade.
        seedInstanceFade(store, tach, null)
        assertNull(store.groupSection(id, "page-main", tach)!!.group?.fadeMs)
        assertEquals(350.0, store.groupSection(id, "page-main", boost)!!.group?.fadeMs)
    }

    @Test
    fun `a standalone placement's stale state_style is ignored by the section`() {
        val store = newStore()
        val dash = store.dashDocument(id)!!
        val pages = (dash["pages"] as JsonArray).map { element ->
            val page = element.jsonObject
            if (page["id"]?.jsonPrimitive?.content != "page-main") return@map element
            val items = (page["items"] as JsonArray).map { itemElement ->
                val item = itemElement.jsonObject
                if (item["gauge_ref"]?.jsonPrimitive?.content != tach) return@map itemElement
                val stale = JsonObject(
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
                )
                JsonObject(item + ("state_style" to stale))
            }
            JsonObject(page + ("items" to JsonArray(items)))
        }
        store.dashFile(id).writeText(JsonObject(dash + ("pages" to JsonArray(pages))).toString())

        val section = store.groupSection(id, "page-main", tach)!!
        assertNull(section.group)
        assertNull(section.dangling)
        assertTrue(section.stateColours.isEmpty(), "standalone placements ignore stale state_style")
    }

    // -- state colours ----------------------------------------------------------

    @Test
    fun `a member's state colour round-trips through its state_style`() {
        val store = newStore("groups-demo.gdash")

        val text = dashWritten(
            store.setMemberStateColour(groupFixtureId, "main", coolantDemo, "warn", "#00ff00"),
        )

        assertEquals(
            "#00ff00",
            store.groupSection(groupFixtureId, "main", coolantDemo)!!.stateColours["warn"],
        )
        assertEquals(text, store.dashDocument(groupFixtureId).toString())
        val instance = instance(store, "main", coolantDemo, groupFixtureId)
        assertEquals(
            "#00ff00",
            instance["state_style"]!!.jsonObject["warn"]!!.jsonObject["style"]!!.jsonObject["palette"]!!
                .jsonObject["warn"]!!.jsonPrimitive.content,
        )
        // The other states are untouched.
        assertEquals(
            "#a78bfa",
            instance["state_style"]!!.jsonObject["low_crit"]!!.jsonObject["style"]!!
                .jsonObject["palette"]!!.jsonObject["low_crit"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `a state colour that is not a CSS colour is refused`() {
        val store = newStore("groups-demo.gdash")
        val before = store.dashDocument(groupFixtureId).toString()

        assertTrue(
            dashRefused(
                store.setMemberStateColour(groupFixtureId, "main", coolantDemo, "warn", "red-ish"),
            ).contains("not a colour"),
        )
        assertTrue(
            dashRefused(
                store.setMemberStateColour(groupFixtureId, "main", coolantDemo, "normal", "#00ff00"),
            ).contains("not a state colour"),
        )
        assertEquals(before, store.dashDocument(groupFixtureId).toString())
    }

    @Test
    fun `a standalone gauge's state colour round-trips through its base palette`() {
        val store = newStore()

        written(store.setGaugeStateColour(id, tach, "crit", "#ff00ff"))

        assertEquals("#ff00ff", store.gaugeFacts(id, tach)?.palette?.get("crit"))
        val style = store.gaugeDocument(id, tach)!!["style"]!!.jsonObject
        assertEquals(
            "#ff00ff",
            style["palette"]!!.jsonObject["crit"]!!.jsonPrimitive.content,
        )

        // Reset to default: null removes the override.
        written(store.setGaugeStateColour(id, tach, "crit", null))
        assertNull(store.gaugeFacts(id, tach)?.palette?.get("crit"))
    }

    @Test
    fun `blanking a state colour removes the override rather than writing an empty one`() {
        val store = newStore("groups-demo.gdash")

        dashWritten(store.setMemberStateColour(groupFixtureId, "main", coolantDemo, "low_warn", null))

        assertNull(store.groupSection(groupFixtureId, "main", coolantDemo)!!.stateColours["low_warn"])
        val stateStyle = instance(store, "main", coolantDemo, groupFixtureId)["state_style"]!!
            .jsonObject
        assertNull(
            (stateStyle["low_warn"] as? JsonObject)
                ?.get("style")?.jsonObject
                ?.get("palette"),
            "the emptied state entry is pruned",
        )
    }

    @Test
    fun `a state colour alpha must be a finite fraction`() {
        for (ok in listOf(
            "rgba(10, 20, 30, 0.5)",
            "rgba(10,20,30,0)",
            "rgba(10,20,30,1)",
            "rgba(10,20,30,.25)",
            "#123",
            "#1234",
            "#123456",
            "#12345678",
            "rgb(0, 255, 10)",
            "transparent",
        )) {
            assertTrue(StateColours.isValid(ok), "rejected valid colour $ok")
        }
        for (bad in listOf(
            "rgba(10,20,30,NaN)",
            "rgba(10,20,30,Infinity)",
            "rgba(10,20,30,-Infinity)",
            "rgba(10,20,30,1e400)",
            "rgba(10,20,30,1e300)",
            "rgba(10,20,30,1.5)",
            "rgba(10,20,30,-0.1)",
            "rgba(10,20,30,0.5f)",
            "rgba(10,20,30,0x1p0)",
            "rgba(1,2,3)",
            "rgb(1,2)",
        )) {
            assertFalse(StateColours.isValid(bad), "accepted invalid colour $bad")
        }
        val store = newStore("groups-demo.gdash")
        val before = store.dashDocument(groupFixtureId).toString()
        assertTrue(
            dashRefused(
                store.setMemberStateColour(
                    groupFixtureId,
                    "main",
                    coolantDemo,
                    "warn",
                    "rgba(10, 20, 30, 1.5)",
                ),
            ).contains("not a colour"),
        )
        assertEquals(before, store.dashDocument(groupFixtureId).toString())
    }

    @Test
    fun `refusal messages render large and small numbers without scientific notation`() {
        assertEquals("6500", Thresholds.number(6500.0))
        assertEquals("0", Thresholds.number(0.0))
        assertEquals("0.25", Thresholds.number(0.25))
        assertEquals("1" + "0".repeat(300), Thresholds.number(1e300))
        assertFalse(Thresholds.number(1e300).contains("E"))
    }

    @Test
    fun `a group edit outcome carries the object and shares untouched subtrees`() {
        val store = newStore("groups-demo.gdash")
        val base = store.dashDocument(groupFixtureId)!!
        val bigAsset = JsonObject(
            mapOf(
                "id" to JsonPrimitive("big-bg"),
                "kind" to JsonPrimitive("png"),
                "data" to JsonPrimitive("A".repeat(2048)),
            ),
        )
        val assets = JsonObject(mapOf("images" to JsonArray(listOf(bigAsset))))
        val dash = JsonObject(base + ("assets" to assets))

        val outcome = GroupEdits.update(
            dash,
            "coolant",
            Thresholds.Values(
                lowCrit = 30.0,
                lowWarn = 150.0,
                warn = 230.0,
                crit = 250.0,
            ),
            mapOf("warn" to 1.5),
            300.0,
        )
        assertTrue(outcome is GroupEdits.Outcome.Written, "expected a write, got $outcome")
        outcome as GroupEdits.Outcome.Written
        // The outcome carries the JsonObject and the untouched asset subtree is
        // the very same object (no serialise + reparse copy in the undo ring).
        assertSame(assets, outcome.dash["assets"])
        assertEquals(outcome.dash.toString(), outcome.text)
    }

    @Test
    fun `a no-op group state colour Apply adds no undo step in a session`() {
        val store = newStore("groups-demo.gdash")
        store.openSession(groupFixtureId)
        val before = store.dashJson(groupFixtureId)

        // Setting the colour the placement already carries rebuilds the JSON
        // object graph but changes nothing the document says.
        dashWritten(
            store.setMemberStateColour(groupFixtureId, "main", coolantDemo, "low_warn", "#38bdf8"),
        )

        val state = store.sessionState(groupFixtureId)!!
        assertFalse(state.canUndo, "a no-op group Apply must not add an undo step")
        assertFalse(state.dirty)
        assertEquals(before, store.dashJson(groupFixtureId))
    }

    // -- the export -------------------------------------------------------------

    @Test
    fun `an authored group and its state colours travel in the export`() {
        val store = newStore("groups-demo.gdash")
        dashWritten(
            store.setMemberStateColour(groupFixtureId, "main", coolantDemo, "warn", "#123456"),
        )

        val exported = Json.parseToJsonElement(store.exportText(groupFixtureId, "test")).jsonObject
        val dash = exported["dash"]!!.jsonObject
        assertEquals(
            "#123456",
            (dash["pages"] as JsonArray).first().jsonObject["items"]!!.jsonArray.first().jsonObject
                ["state_style"]!!.jsonObject["warn"]!!.jsonObject["style"]!!.jsonObject["palette"]!!
                .jsonObject["warn"]!!.jsonPrimitive.content,
        )
        assertNotNull(dash["groups"])
        assertEquals(1, dash["groups"]!!.jsonArray.size)
    }
}
