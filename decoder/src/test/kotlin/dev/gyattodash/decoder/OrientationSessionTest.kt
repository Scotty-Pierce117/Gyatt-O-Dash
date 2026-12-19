package dev.gyattodash.decoder

import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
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
 * Per-orientation edit sessions and durable layout storage (Spec #112, Ticket B
 * / issue #114): document vs alternate layout ownership, first-edit fit-copy
 * seeding, separate sessions with their own history, per-orientation reset,
 * dual placement and the recovery draft carrying the edited orientation layout.
 */
class OrientationSessionTest {

    @TempDir
    lateinit var tmp: File

    private val id = "format-fixture"

    /** The fixture's recorded viewport aspect and its reciprocal alternate default. */
    private val baseline = 2.1667
    private val alternateAspect = 1.0 / baseline

    @AfterEach
    fun drainScratchWrites() {
        EditSession.awaitScratchIdle()
    }

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")

    private fun newStore(name: String = "library"): DocumentStore =
        DocumentStore(File(tmp, name))

    private fun thawed(name: String = "library"): DocumentStore {
        val store = newStore(name)
        val bundle = Bundle.parse(fixtureFile().readText())
        store.thaw(bundle, fixtureFile().readBytes(), patchesJson = null)
        return store
    }

    private fun near(expected: Double, actual: Double, tolerance: Double = 1e-5) {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "expected $expected but was $actual",
        )
    }

    private fun dashObject(store: DocumentStore, id: String = this.id): JsonObject =
        Json.parseToJsonElement(store.dashFile(id).readText()).jsonObject

    private fun layoutOf(dash: JsonObject, ref: String = "fixture-tach"): JsonObject =
        DocumentStore.instanceOf(dash, "page-main", ref)!!["layout"]!!.jsonObject

    private fun number(rect: JsonObject, field: String): Double =
        rect[field]!!.jsonPrimitive.doubleOrNull!!

    private fun patch(x: Double = 0.42): String = JsonObject(
        mapOf(
            "pages" to JsonObject(
                mapOf(
                    "page-main" to JsonObject(
                        mapOf(
                            "fixture-tach" to JsonObject(
                                mapOf(
                                    "layout" to OrientationLayouts.rectJson(x, 0.1, 0.2, 0.2),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    ).toString()

    private fun channelPatch(): String = JsonObject(
        mapOf(
            "pages" to JsonObject(
                mapOf(
                    "page-main" to JsonObject(
                        mapOf(
                            "fixture-tach" to JsonObject(
                                mapOf("channel" to JsonPrimitive("fuelTankLevel")),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    ).toString()

    private fun sampleGauge(gaugeId: String): JsonObject = JsonObject(
        mapOf(
            "schema_version" to JsonPrimitive(2),
            "id" to JsonPrimitive(gaugeId),
            "name" to JsonPrimitive("Added"),
            "data" to JsonObject(
                mapOf(
                    "channel" to JsonPrimitive("boost"),
                    "range" to JsonObject(
                        mapOf("min" to JsonPrimitive(0), "max" to JsonPrimitive(100)),
                    ),
                ),
            ),
            "renderer" to JsonObject(mapOf("id" to JsonPrimitive("digital-readout"))),
        ),
    )

    private fun assertRectsNear(expected: JsonObject, actual: JsonObject) {
        for (field in listOf("x", "y", "w", "h")) {
            near(number(expected, field), number(actual, field), 1e-6)
        }
    }

    // -- unedited alternate and first-edit seed ---------------------------------

    @Test
    fun `the unedited alternate orientation opens in today's fit view`() {
        val store = thawed()
        val original = dashObject(store)
        val state = store.openSession(id, "portrait")!!

        assertEquals(OrientationLayouts.PORTRAIT, state.layoutOrientation)
        assertFalse(state.isDocumentLayout)
        assertFalse(state.dirty)
        assertFalse(state.canUndo)
        assertFalse(state.layoutDiffersFromBaseline)
        // Fit view: the document frame aspect is what the host maps today.
        near(baseline, state.frameAspect, 1e-9)
        near(alternateAspect, state.frameAspectDefault, 1e-9)
        assertNull(state.frameAspectOverride)
        assertEquals(original, Json.parseToJsonElement(state.dashJson).jsonObject)
        assertEquals(OrientationLayouts.LANDSCAPE, store.documentOrientation(id))
        assertEquals(OrientationLayouts.PORTRAIT, store.alternateOrientation(id))
    }

    @Test
    fun `the first layout edit in the alternate orientation seeds the reciprocal frame and fit-copies every rect`() {
        val store = thawed()
        val original = dashObject(store)
        val originalBytes = store.dashFile(id).readBytes()
        store.openSession(id, "portrait")!!

        val written = store.patchDash(id, patch(0.42))!!

        val state = store.sessionState(id)!!
        assertTrue(state.dirty)
        assertTrue(state.layoutDiffersFromBaseline)
        assertFalse(state.isDocumentLayout)
        near(alternateAspect, state.frameAspect, 1e-9)
        near(alternateAspect, state.frameAspectDefault, 1e-9)
        assertNull(state.frameAspectOverride)

        val render = Json.parseToJsonElement(written).jsonObject
        val originalPage = original["pages"]!!.jsonArray.first().jsonObject
        val originalItems = originalPage["items"]!!.jsonArray.map { it.jsonObject }
        val renderItems = render["pages"]!!.jsonArray.first().jsonObject["items"]!!.jsonArray
            .map { it.jsonObject }
        for (item in originalItems) {
            val ref = item["gauge_ref"]!!.jsonPrimitive.content
            val rendered = renderItems.first { it["gauge_ref"]!!.jsonPrimitive.content == ref }
            val sourceRect = if (ref == "fixture-tach") {
                OrientationLayouts.rectJson(0.42, 0.1, 0.2, 0.2)
            } else {
                item["layout"]!!.jsonObject
            }
            val expected = OrientationLayouts.fitCopyRect(sourceRect, baseline, alternateAspect)
            assertRectsNear(expected, rendered["layout"]!!.jsonObject)
        }

        // Nothing on disk moves before Save: the document layout is untouched.
        assertTrue(store.dashFile(id).readBytes().contentEquals(originalBytes))
        assertFalse(store.layoutsFile(id).exists())

        assertTrue(store.saveSession(id))
        assertTrue(store.dashFile(id).readBytes().contentEquals(originalBytes))
        val stored = store.loadLayouts(id)
        assertNull(stored.documentFrameAspect)
        val alternate = assertNotNull(stored.alternate)
        assertEquals(OrientationLayouts.PORTRAIT, alternate.orientation)
        assertNull(alternate.frameAspect)
        val savedTach = alternate.pages["page-main"]!!.jsonObject["fixture-tach"]!!.jsonObject
        assertRectsNear(
            OrientationLayouts.fitCopyRect(
                OrientationLayouts.rectJson(0.42, 0.1, 0.2, 0.2),
                baseline,
                alternateAspect,
            ),
            savedTach,
        )

        // Viewing the alternate orientation now shows the stored layout; the
        // document orientation still shows the untouched document layout.
        val portrait = store.resolvedLayout(id, "portrait")!!
        assertTrue(portrait.edited)
        near(alternateAspect, portrait.frameAspect, 1e-9)
        val forest = store.resolvedLayout(id, "landscape")!!
        assertTrue(forest.isDocumentLayout)
        near(baseline, forest.frameAspect, 1e-9)
        near(number(layoutOf(original), "x"), number(layoutOf(forest.dash), "x"), 1e-9)

        // The export carries only the document layout and the Baseline hint.
        val exported = store.exportText(id, "test")
        val root = Json.parseToJsonElement(exported).jsonObject
        assertEquals("landscape", root["orientation"]!!.jsonPrimitive.content)
        val exportedDash = root["dash"]!!.jsonObject
        near(
            number(layoutOf(original), "x"),
            number(layoutOf(exportedDash), "x"),
            1e-9,
        )
        assertFalse(exported.contains("orientation-layouts"))
        near(
            number(layoutOf(original), "x"),
            number(layoutOf(exportedDash), "x"),
            1e-9,
        )
    }

    @Test
    fun `shared edits in an alternate session render through the alternate rects and save only the shared change`() {
        val store = thawed()
        val original = dashObject(store)
        store.openSession(id, "portrait")!!

        store.patchDash(id, channelPatch())

        val state = store.sessionState(id)!!
        assertTrue(state.dirty)
        near(alternateAspect, state.frameAspect, 1e-9)
        val render = Json.parseToJsonElement(state.dashJson).jsonObject
        val renderTach = DocumentStore.instanceOf(render, "page-main", "fixture-tach")!!
        assertEquals("fuelTankLevel", renderTach["channel_override"]!!.jsonPrimitive.content)
        assertRectsNear(
            OrientationLayouts.fitCopyRect(
                layoutOf(original),
                baseline,
                alternateAspect,
            ),
            renderTach["layout"]!!.jsonObject,
        )
        // The shared document is not written before Save.
        assertEquals(original, dashObject(store))
        assertFalse(store.layoutsFile(id).exists())

        assertTrue(store.saveSession(id))

        val savedDash = dashObject(store)
        val savedTach = DocumentStore.instanceOf(savedDash, "page-main", "fixture-tach")!!
        assertEquals("fuelTankLevel", savedTach["channel_override"]!!.jsonPrimitive.content)
        // The document layout's own rect is unchanged by the alternate edit.
        assertRectsNear(layoutOf(original), savedTach["layout"]!!.jsonObject)
        // The alternate layout seeded from the shared edit is durable.
        val alternate = assertNotNull(store.loadLayouts(id).alternate)
        assertNotNull(alternate.pages["page-main"]!!.jsonObject["fixture-tach"])

        // Export carries the shared override and the document layout only.
        val exported = store.exportText(id, "test")
        assertTrue(exported.contains("fuelTankLevel"))
        val exportedDash = Json.parseToJsonElement(exported).jsonObject["dash"]!!.jsonObject
        assertRectsNear(layoutOf(original), layoutOf(exportedDash))
        assertFalse(exported.contains("orientation-layouts"))
    }

    // -- frame aspects ----------------------------------------------------------

    @Test
    fun `the alternate frame aspect override seeds the layout and resets to the reciprocal default`() {
        val store = thawed()
        val original = dashObject(store)

        store.setOrientationFrameAspect(id, "portrait", 0.75)

        val stored = store.loadLayouts(id)
        assertNull(stored.documentFrameAspect)
        val alternate = assertNotNull(stored.alternate)
        assertEquals(OrientationLayouts.PORTRAIT, alternate.orientation)
        near(0.75, alternate.frameAspect!!, 1e-9)
        assertRectsNear(
            OrientationLayouts.fitCopyRect(layoutOf(original), baseline, alternateAspect),
            alternate.pages["page-main"]!!.jsonObject["fixture-tach"]!!.jsonObject,
        )
        val portrait = store.resolvedLayout(id, "portrait")!!
        near(0.75, portrait.frameAspect, 1e-9)
        near(alternateAspect, portrait.frameAspectDefault, 1e-9)
        near(0.75, portrait.frameAspectOverride!!, 1e-9)

        // Clear -> reciprocal default, stored rects stay.
        store.setOrientationFrameAspect(id, "portrait", null)
        val cleared = store.loadLayouts(id).alternate!!
        assertNull(cleared.frameAspect)
        assertNotNull(cleared.pages["page-main"]!!.jsonObject["fixture-tach"])
        val defaulted = store.resolvedLayout(id, "portrait")!!
        near(alternateAspect, defaulted.frameAspect, 1e-9)
        assertNull(defaulted.frameAspectOverride)
    }

    @Test
    fun `clearing an unedited alternate override is a no-op and invalid values are ignored`() {
        val store = thawed()
        store.setOrientationFrameAspect(id, "portrait", null)
        assertFalse(store.layoutsFile(id).exists())
        for (bad in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            store.setOrientationFrameAspect(id, "portrait", bad)
            assertFalse(store.layoutsFile(id).exists(), "$bad must not be stored")
            store.setOrientationFrameAspect(id, "landscape", bad)
            assertFalse(store.layoutsFile(id).exists(), "$bad must not be stored")
        }
    }

    @Test
    fun `the document frame aspect override is durable and resets to the baseline default`() {
        val store = thawed()
        store.setOrientationFrameAspect(id, "landscape", 16.0 / 9.0)
        val stored = store.loadLayouts(id)
        near(16.0 / 9.0, stored.documentFrameAspect!!, 1e-9)
        assertNull(stored.alternate)
        val resolved = store.resolvedLayout(id, "landscape")!!
        near(16.0 / 9.0, resolved.frameAspect, 1e-9)
        near(baseline, resolved.frameAspectDefault, 1e-9)
        near(16.0 / 9.0, resolved.frameAspectOverride!!, 1e-9)
        // The unedited alternate fit view follows the document effective aspect.
        val portrait = store.resolvedLayout(id, "portrait")!!
        assertFalse(portrait.edited)
        near(16.0 / 9.0, portrait.frameAspect, 1e-9)

        store.setOrientationFrameAspect(id, "landscape", null)
        assertTrue(store.loadLayouts(id).isEmpty)
        assertFalse(store.layoutsFile(id).exists())
        near(baseline, store.resolvedLayout(id, "landscape")!!.frameAspect, 1e-9)
    }

    // -- reset scope ------------------------------------------------------------

    @Test
    fun `reset in the alternate session restores the fit-copy seed and clears its override`() {
        val store = thawed()
        val original = dashObject(store)
        store.openSession(id, "portrait")!!
        store.setOrientationFrameAspect(id, "portrait", 0.75)
        store.discardSession(id)

        store.openSession(id, "portrait")!!
        store.patchDash(id, patch(0.42))
        store.patchDash(id, channelPatch())
        val beforeReset = store.sessionState(id)!!.dashJson
        assertTrue(store.sessionState(id)!!.canReset)
        assertTrue(store.resetToBaseline(id))

        val state = store.sessionState(id)!!
        assertTrue(state.dirty)
        assertFalse(state.layoutDiffersFromBaseline)
        assertFalse(state.canReset)
        assertNull(state.frameAspectOverride)
        // Back to the reciprocal frame default, with every rect fit-copied from
        // the document layout (the same state first-edit seeding produces).
        near(alternateAspect, state.frameAspect, 1e-9)
        near(alternateAspect, state.frameAspectDefault, 1e-9)
        val render = Json.parseToJsonElement(state.dashJson).jsonObject
        // The shared channel edit survives; the edited alternate rect does not.
        assertEquals(
            "fuelTankLevel",
            DocumentStore.instanceOf(render, "page-main", "fixture-tach")!!
                ["channel_override"]!!.jsonPrimitive.content,
        )
        assertRectsNear(
            OrientationLayouts.fitCopyRect(layoutOf(original), baseline, alternateAspect),
            layoutOf(render),
        )

        // Undo restores the alternate layout and the frame override, as one step.
        assertNotNull(store.undoSession(id))
        assertEquals(beforeReset, store.sessionState(id)!!.dashJson)
        near(0.75, store.sessionState(id)!!.frameAspect, 1e-9)
        assertNotNull(store.redoSession(id))

        assertTrue(store.saveSession(id))
        val savedLayouts = store.loadLayouts(id)
        assertNull(savedLayouts.documentFrameAspect)
        val alternate = assertNotNull(savedLayouts.alternate)
        assertNull(alternate.frameAspect)
        assertRectsNear(
            OrientationLayouts.fitCopyRect(layoutOf(original), baseline, alternateAspect),
            alternate.pages["page-main"]!!.jsonObject["fixture-tach"]!!.jsonObject,
        )
        // The shared edit committed; the document layout is untouched.
        val saved = dashObject(store)
        assertEquals(
            "fuelTankLevel",
            DocumentStore.instanceOf(saved, "page-main", "fixture-tach")!!
                ["channel_override"]!!.jsonPrimitive.content,
        )
        assertRectsNear(layoutOf(original), layoutOf(saved))
        val portrait = store.resolvedLayout(id, "portrait")!!
        assertTrue(portrait.edited)
        near(alternateAspect, portrait.frameAspect, 1e-9)
        assertNull(portrait.frameAspectOverride)
    }

    @Test
    fun `alternate reset leaves the document layout and its override untouched and persists the seed`() {
        val store = thawed()
        store.setOrientationFrameAspect(id, "landscape", 1.25)
        store.setOrientationFrameAspect(id, "portrait", 0.75)
        store.openSession(id, "landscape")!!
        store.patchDash(id, patch(0.55))
        assertTrue(store.saveSession(id))
        store.discardSession(id)
        val documentLayout = layoutOf(dashObject(store))

        store.openSession(id, "portrait")!!
        store.patchDash(id, patch(0.42))
        val beforeReset = store.sessionState(id)!!.dashJson
        assertTrue(store.resetToBaseline(id))

        val state = store.sessionState(id)!!
        assertNull(state.frameAspectOverride)
        near(alternateAspect, state.frameAspect, 1e-9)
        assertFalse(state.layoutDiffersFromBaseline)
        assertRectsNear(
            OrientationLayouts.fitCopyRect(documentLayout, 1.25, alternateAspect),
            layoutOf(Json.parseToJsonElement(state.dashJson).jsonObject),
        )
        // The document layout and its frame override are untouched.
        near(1.25, store.resolvedLayout(id, "landscape")!!.frameAspect, 1e-9)
        assertRectsNear(documentLayout, layoutOf(dashObject(store)))

        // Undo restores the edited alternate and its override.
        assertNotNull(store.undoSession(id))
        assertEquals(beforeReset, store.sessionState(id)!!.dashJson)
        near(0.75, store.sessionState(id)!!.frameAspect, 1e-9)
        assertNotNull(store.redoSession(id))

        assertTrue(store.saveSession(id))
        val savedLayouts = store.loadLayouts(id)
        near(1.25, savedLayouts.documentFrameAspect!!, 1e-9)
        val alternate = assertNotNull(savedLayouts.alternate)
        assertNull(alternate.frameAspect)
        assertRectsNear(
            OrientationLayouts.fitCopyRect(documentLayout, 1.25, alternateAspect),
            alternate.pages["page-main"]!!.jsonObject["fixture-tach"]!!.jsonObject,
        )
        val portrait = store.resolvedLayout(id, "portrait")!!
        near(alternateAspect, portrait.frameAspect, 1e-9)
        assertNull(portrait.frameAspectOverride)
    }

    @Test
    fun `alternate reset works on a phone-authored entry with no baseline`() {
        val store = newStore()
        val fixture = Bundle.parse(fixtureFile().readText())
        val definition = EcuDefinition(
            id = "bundled-demo",
            family = EcuFamily.RUSEFI,
            name = "demo",
            signature = fixture.iniSignature!!,
            revision = 1,
            provenance = DefinitionProvenance.BUNDLED,
            channels = fixture.channels,
            channelCount = fixture.channels.catalogue.size,
        )
        val authored = store.createAuthored("Phone Dash", definition)
        val authoredId = authored.id
        assertNull(store.baselineDash(authoredId))
        store.setOrientationFrameAspect(authoredId, "portrait", 0.75)

        val opened = store.openSession(authoredId, "portrait")!!
        assertFalse(opened.isDocumentLayout)
        assertTrue(opened.canReset)
        assertTrue(store.resetToBaseline(authoredId))

        val state = store.sessionState(authoredId)!!
        assertNull(state.frameAspectOverride)
        near(OrientationLayouts.reciprocal(Frames.LANDSCAPE), state.frameAspect, 1e-9)
        assertFalse(state.layoutDiffersFromBaseline)
        assertFalse(state.canReset)
        assertTrue(store.saveSession(authoredId))
        val savedLayouts = store.loadLayouts(authoredId)
        assertNull(savedLayouts.documentFrameAspect)
        val alternate = assertNotNull(savedLayouts.alternate)
        assertNull(alternate.frameAspect)

        // The document layout still has no Baseline to reset to.
        store.discardSession(authoredId)
        val document = store.openSession(authoredId, "landscape")!!
        assertTrue(document.isDocumentLayout)
        assertFalse(document.canReset)
        assertFalse(store.resetToBaseline(authoredId))
    }

    @Test
    fun `a legacy index document override reaches the session and is migrated on save then cleared by reset`() {
        val store = thawed()
        assertFalse(store.layoutsFile(id).exists())
        val state = store.openSession(id, "landscape", legacyDocumentFrameAspect = 1.25)!!
        near(1.25, state.frameAspect, 1e-9)
        near(1.25, state.frameAspectOverride!!, 1e-9)
        assertFalse(state.dirty)

        store.patchDash(id, channelPatch())
        assertTrue(store.saveSession(id))
        val migrated = store.loadLayouts(id)
        near(1.25, migrated.documentFrameAspect!!, 1e-9)
        assertTrue(store.layoutsFile(id).isFile)

        assertTrue(store.resetToBaseline(id))
        assertNull(store.sessionState(id)!!.frameAspectOverride)
        assertTrue(store.saveSession(id))
        assertTrue(store.loadLayouts(id).isEmpty)
        assertFalse(store.layoutsFile(id).isFile)

        // A durable layout-file override takes precedence over the legacy index value.
        val other = thawed("other")
        other.setOrientationFrameAspect(id, "landscape", 1.5)
        val current = other.openSession(id, "landscape", legacyDocumentFrameAspect = 1.25)!!
        near(1.5, current.frameAspect, 1e-9)
        near(1.5, current.frameAspectOverride!!, 1e-9)
    }

    @Test
    fun `reset in the document session clears its layout and override but leaves the alternate stored`() {
        val store = thawed()
        val original = dashObject(store)
        store.setOrientationFrameAspect(id, "landscape", 1.0)
        store.setOrientationFrameAspect(id, "portrait", 0.75)
        // First edit the alternate so its rects are stored and distinct.
        store.openSession(id, "portrait")!!
        store.patchDash(id, patch(0.42))
        assertTrue(store.saveSession(id))
        store.discardSession(id)
        val storedAlternate = store.loadLayouts(id).alternate!!

        store.openSession(id, "landscape")!!
        store.patchDash(id, patch(0.55))
        assertTrue(store.sessionState(id)!!.dirty)
        assertTrue(store.resetToBaseline(id))

        val state = store.sessionState(id)!!
        assertTrue(state.dirty)
        near(baseline, state.frameAspect, 1e-9)
        assertNull(state.frameAspectOverride)
        assertRectsNear(layoutOf(original), layoutOf(Json.parseToJsonElement(state.dashJson).jsonObject))
        // The alternate stays in the buffer and on disk.
        near(0.75, store.loadLayouts(id).alternate!!.frameAspect!!, 1e-9)
        assertTrue(store.saveSession(id))
        val savedLayouts = store.loadLayouts(id)
        assertNull(savedLayouts.documentFrameAspect)
        val alternate = assertNotNull(savedLayouts.alternate)
        near(0.75, alternate.frameAspect!!, 1e-9)
        assertEquals(storedAlternate.pages, alternate.pages)
        val portrait = store.resolvedLayout(id, "portrait")!!
        assertTrue(portrait.edited)
        assertRectsNear(
            OrientationLayouts.rectJson(0.42, 0.1, 0.2, 0.2),
            DocumentStore.instanceOf(portrait.dash, "page-main", "fixture-tach")!!["layout"]!!.jsonObject,
        )
    }

    // -- separate sessions ------------------------------------------------------

    @Test
    fun `each orientation has its own session with its own history and switching is guarded while dirty`() {
        val store = thawed()
        val doc = store.openSession(id, "landscape")!!
        assertTrue(doc.isDocumentLayout)
        store.patchDash(id, patch(0.42))
        assertTrue(store.sessionState(id)!!.canUndo)

        // A dirty session cannot be abandoned by asking for the other layout.
        assertFailsWith<DocumentException> { store.openSession(id, "portrait") }

        assertTrue(store.saveSession(id))
        assertFalse(store.sessionState(id)!!.dirty)
        // Once clean, opening the other orientation closes it and starts fresh.
        val alternate = store.openSession(id, "portrait")!!
        assertEquals(OrientationLayouts.PORTRAIT, alternate.layoutOrientation)
        assertFalse(alternate.isDocumentLayout)
        assertFalse(alternate.dirty)
        assertFalse(alternate.canUndo)
        assertFalse(alternate.canRedo)
        // The new session starts from the committed state (saved doc edit).
        val render = Json.parseToJsonElement(alternate.dashJson).jsonObject
        assertRectsNear(layoutOf(originalAfter(store)), layoutOf(render))

        store.patchDash(id, channelPatch())
        assertTrue(store.sessionState(id)!!.dirty)
        assertTrue(store.sessionState(id)!!.canUndo)
        assertFailsWith<DocumentException> { store.openSession(id, "landscape") }

        store.discardSession(id)
        val reopened = store.openSession(id, "landscape")!!
        assertEquals(OrientationLayouts.LANDSCAPE, reopened.layoutOrientation)
        assertTrue(reopened.isDocumentLayout)
        assertFalse(reopened.dirty)
        assertFalse(reopened.canUndo)
        // The discarded alternate edit never reached the document.
        assertEquals(null, DocumentStore.instanceOf(dashObject(store), "page-main", "fixture-tach")!!["channel_override"])
    }

    private fun originalAfter(store: DocumentStore): JsonObject = dashObject(store)

    // -- placement --------------------------------------------------------------

    @Test
    fun `place in the document session adds a centred rect to a stored alternate too`() {
        val store = thawed()
        // Store an alternate layout first.
        store.openSession(id, "portrait")!!
        store.patchDash(id, patch(0.42))
        assertTrue(store.saveSession(id))
        store.discardSession(id)
        val storedBefore = store.loadLayouts(id).alternate!!

        store.openSession(id, "landscape")!!
        val custom = GaugeFiles.Placement(0.1, 0.2, 0.2, 0.2)
        val added = store.addGauge(id, "page-main", sampleGauge("added-gauge"), custom)
        assertTrue(added is DocumentStore.AddGaugeOutcome.Added)
        val gaugeId = (added as DocumentStore.AddGaugeOutcome.Added).gaugeId
        assertEquals("added-gauge", gaugeId)

        val render = Json.parseToJsonElement(store.sessionState(id)!!.dashJson).jsonObject
        assertEquals(
            custom.toJson(),
            DocumentStore.instanceOf(render, "page-main", gaugeId)!!["layout"],
        )
        assertTrue(store.saveSession(id))
        val savedDoc = dashObject(store)
        assertEquals(
            custom.toJson(),
            DocumentStore.instanceOf(savedDoc, "page-main", gaugeId)!!["layout"],
        )
        // The already-stored alternate got a frame-centre, grid-snapped rect.
        val alternate = store.loadLayouts(id).alternate!!
        val altRect = alternate.pages["page-main"]!!.jsonObject[gaugeId]!!.jsonObject
        assertRectsNear(GaugeFiles.centrePlacement().toJson(), altRect)
        // Existing alternate rects are untouched.
        assertEquals(storedBefore.pages["page-main"]!!.jsonObject["fixture-tach"], alternate.pages["page-main"]!!.jsonObject["fixture-tach"])
    }

    @Test
    fun `place in the document session keeps an unedited alternate unedited`() {
        val store = thawed()
        store.openSession(id, "landscape")!!
        val added = store.addGauge(id, "page-main", sampleGauge("added-gauge"), GaugeFiles.centrePlacement())
        assertTrue(added is DocumentStore.AddGaugeOutcome.Added)
        assertTrue(store.saveSession(id))
        assertFalse(store.layoutsFile(id).exists())
        assertFalse(store.resolvedLayout(id, "portrait")!!.edited)
    }

    @Test
    fun `place in the alternate session seeds existing rects and centres the new gauge in both layouts`() {
        val store = thawed()
        val original = dashObject(store)
        store.openSession(id, "portrait")!!
        val custom = GaugeFiles.Placement(0.3, 0.4, 0.2, 0.2)
        val added = store.addGauge(id, "page-main", sampleGauge("added-gauge"), custom)
        val gaugeId = (added as DocumentStore.AddGaugeOutcome.Added).gaugeId

        val state = store.sessionState(id)!!
        near(alternateAspect, state.frameAspect, 1e-9)
        val render = Json.parseToJsonElement(state.dashJson).jsonObject
        // The new instance sits at the edited layout's placement.
        assertEquals(
            custom.toJson(),
            DocumentStore.instanceOf(render, "page-main", gaugeId)!!["layout"],
        )
        // Existing instances were fit-copied from the document frame.
        assertRectsNear(
            OrientationLayouts.fitCopyRect(layoutOf(original), baseline, alternateAspect),
            DocumentStore.instanceOf(render, "page-main", "fixture-tach")!!["layout"]!!.jsonObject,
        )

        assertTrue(store.saveSession(id))
        // Shared document: the new placement is the centred other-layout rect
        // and the existing document rects are unchanged.
        val savedDoc = dashObject(store)
        assertRectsNear(layoutOf(original), layoutOf(savedDoc))
        assertRectsNear(
            GaugeFiles.centrePlacement().toJson(),
            DocumentStore.instanceOf(savedDoc, "page-main", gaugeId)!!["layout"]!!.jsonObject,
        )
        val alternate = store.loadLayouts(id).alternate!!
        assertRectsNear(
            custom.toJson(),
            alternate.pages["page-main"]!!.jsonObject[gaugeId]!!.jsonObject,
        )
        assertRectsNear(
            OrientationLayouts.fitCopyRect(layoutOf(original), baseline, alternateAspect),
            alternate.pages["page-main"]!!.jsonObject["fixture-tach"]!!.jsonObject,
        )
    }

    @Test
    fun `undoing a place in an unedited alternate returns it to the unedited state`() {
        val store = thawed()
        store.openSession(id, "portrait")!!
        assertTrue(
            store.addGauge(id, "page-main", sampleGauge("added-gauge"), GaugeFiles.centrePlacement())
                is DocumentStore.AddGaugeOutcome.Added,
        )
        assertTrue(store.sessionState(id)!!.layoutDiffersFromBaseline)
        assertNotNull(store.undoSession(id))
        val state = store.sessionState(id)!!
        assertFalse(state.dirty)
        assertFalse(state.layoutDiffersFromBaseline)
        near(baseline, state.frameAspect, 1e-9)
        assertTrue(store.saveSession(id))
        assertFalse(store.layoutsFile(id).exists())
    }

    // -- recovery draft ---------------------------------------------------------

    @Test
    fun `the recovery draft restores the alternate layout session and its edited orientation`() {
        val store = thawed()
        val originalBytes = store.dashFile(id).readBytes()
        store.openSession(id, "portrait")!!
        store.patchDash(id, patch(0.42))
        val drafted = store.sessionState(id)!!.dashJson
        store.flushScratch(id)
        assertTrue(store.sessionDraftFile(id).isFile)
        val scratch = Json.parseToJsonElement(store.sessionDraftFile(id).readText()).jsonObject
        assertEquals("portrait", scratch["layout_orientation"]!!.jsonPrimitive.content)

        val restarted = DocumentStore(File(tmp, "library"))
        // Even if the window now asks for the other orientation, the draft's
        // orientation layout is what is restored.
        val restored = restarted.openSession(id, "landscape")!!
        assertTrue(restored.restored)
        assertTrue(restored.dirty)
        assertEquals(OrientationLayouts.PORTRAIT, restored.layoutOrientation)
        assertFalse(restored.isDocumentLayout)
        near(alternateAspect, restored.frameAspect, 1e-9)
        assertEquals(drafted, restored.dashJson)

        assertTrue(restarted.saveSession(id))
        assertTrue(restarted.dashFile(id).readBytes().contentEquals(originalBytes))
        assertNotNull(restarted.loadLayouts(id).alternate)
        assertFalse(restarted.sessionDraftFile(id).exists())
    }

    @Test
    fun `a recovery draft restores the document override cleared by reset`() {
        val store = thawed()
        store.setOrientationFrameAspect(id, "landscape", 1.0)
        store.openSession(id, "landscape")!!
        store.patchDash(id, patch(0.42))
        assertTrue(store.resetToBaseline(id))
        val stateAfterReset = store.sessionState(id)!!
        near(baseline, stateAfterReset.frameAspect, 1e-9)
        assertNull(stateAfterReset.frameAspectOverride)
        store.flushScratch(id)

        val restarted = DocumentStore(File(tmp, "library"))
        val restored = restarted.openSession(id, "landscape")!!
        assertTrue(restored.restored)
        assertTrue(restored.dirty)
        assertTrue(restored.isDocumentLayout)
        near(baseline, restored.frameAspect, 1e-9)
        assertNull(restored.frameAspectOverride)
        assertTrue(restarted.saveSession(id))
        assertNull(restarted.loadLayouts(id).documentFrameAspect)
    }

    @Test
    fun `a torn layout file refuses the edit session instead of losing the alternate layout`() {
        val store = thawed()
        store.setOrientationFrameAspect(id, "portrait", 0.75)
        store.layoutsFile(id).writeText("{ not a layout file")
        assertFailsWith<DocumentException> { store.openSession(id, "portrait") }
    }

    // -- duplicate, re-import and fresh thaw -----------------------------------

    @Test
    fun `duplicate copies the layout file and re-import treats the alternate as an edit`() {
        val store = thawed()
        store.setOrientationFrameAspect(id, "landscape", 1.25)
        store.setOrientationFrameAspect(id, "portrait", 0.75)
        val before = store.loadLayouts(id)
        assertNotNull(before.alternate)

        store.duplicate(id, "copy-id", "Copy")
        assertEquals(before, store.loadLayouts("copy-id"))

        // KeepEdits (new baseline) leaves the layout file alone.
        store.reimportNewBaseline(id, fixtureFile().readText())
        assertEquals(before, store.loadLayouts(id))

        // KeepBoth's new entry starts without a layout file.
        val installed = store.reimportKeepBoth(id, fixtureFile().readText())
        assertTrue(installed.id != id)
        assertTrue(store.loadLayouts(installed.id).isEmpty)

        // Adopt drops the alternate layout but keeps the document override.
        store.reimportAdopt(id, fixtureFile().readText())
        val adopted = store.loadLayouts(id)
        near(1.25, adopted.documentFrameAspect!!, 1e-9)
        assertNull(adopted.alternate)
    }

    @Test
    fun `a fresh thaw clears stale phone-side layouts`() {
        val store = thawed()
        store.setOrientationFrameAspect(id, "portrait", 0.75)
        assertTrue(store.layoutsFile(id).isFile)
        val bundle = Bundle.parse(fixtureFile().readText())
        store.thaw(bundle, fixtureFile().readBytes(), patchesJson = null)
        assertFalse(store.layoutsFile(id).exists())
    }
}
