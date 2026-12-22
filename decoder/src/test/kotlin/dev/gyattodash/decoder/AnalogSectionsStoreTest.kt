package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir

/**
 * Store, transient-draft and copy-attributes seams for the three later analog
 * editor sections (ticket #202): Labels & text, Zones & markers and Needle &
 * indicator. Every edit is one validated, buffered, undoable document write.
 */
class AnalogSectionsStoreTest {

    @TempDir
    lateinit var tmp: File

    @org.junit.jupiter.api.AfterEach
    fun drainScratchWrites() {
        EditSession.awaitScratchIdle()
    }

    private val id = "format-fixture"
    private val tach = "fixture-tach"

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")

    private fun newStore(): DocumentStore {
        val store = DocumentStore(tmp.resolve("library"))
        val fixture = Bundle.parse(fixtureFile().readText())
        store.thaw(fixture, fixtureFile().readBytes(), patchesJson = null)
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

    private fun asset(id: String): JsonObject = JsonObject(
        mapOf(
            "id" to JsonPrimitive(id),
            "kind" to JsonPrimitive("svg"),
            "data" to JsonPrimitive("PHN2Zy8+"),
        ),
    )

    @Test
    fun `zones markers reset and other new section edits are single buffered actions`() {
        val store = newStore()
        store.openSession(id)
        val marker = AnalogEdits.Marker(value = 50.0, label = "Mid", colour = "#ff0000", shape = "dot")
        written(
            store.setGaugeAnalog(
                id,
                tach,
                problem = { g -> AnalogEdits.markersProblem(g, AnalogEdits.facts(g).markers + marker) },
                edit = { AnalogEdits.addMarker(it, marker) },
            ),
        )
        assertEquals(listOf(marker), store.gaugeFacts(id, tach)!!.analog.markers)

        val brand = AnalogEdits.Branding(image = "logo", x = 0.1, y = 0.2, width = 0.3)
        val brandEdit: (JsonObject) -> JsonObject = { g ->
            AnalogEdits.withBranding(AnalogEdits.withBrandingImage(g, asset("logo")), brand)
        }
        written(
            store.setGaugeAnalog(
                id,
                tach,
                problem = { g -> AnalogEdits.brandingProblem(brandEdit(g), brand) },
                edit = brandEdit,
            ),
        )
        assertEquals(brand, store.gaugeFacts(id, tach)!!.analog.branding)

        val needle = AnalogEdits.Needle(shape = "sword", glow = 0.4)
        written(
            store.setGaugeAnalog(
                id,
                tach,
                problem = { g -> AnalogEdits.needleProblem(g, needle) },
                edit = { AnalogEdits.withNeedle(it, needle) },
            ),
        )
        assertEquals(needle, store.gaugeFacts(id, tach)!!.analog.needle)

        // One reset action for Zones & markers, undoable as one step.
        val beforeReset = store.gaugeDocument(id, tach)!!
        written(
            store.setGaugeAnalog(
                id,
                tach,
                problem = { null },
                edit = { AnalogEdits.resetZonesAndMarkers(it) },
            ),
        )
        val afterReset = store.gaugeFacts(id, tach)!!.analog
        assertTrue(afterReset.markers.isEmpty())
        assertEquals(brand, afterReset.branding)
        assertEquals(needle, afterReset.needle)
        store.undoSession(id)
        assertEquals(beforeReset.toString(), store.gaugeDocument(id, tach)!!.toString())
        assertEquals(listOf(marker), store.gaugeFacts(id, tach)!!.analog.markers)

        // A refused marker edit writes nothing and leaves the buffered state alone.
        val snapshot = store.gaugeDocument(id, tach)!!.toString()
        val bad = AnalogEdits.Marker(input = "missing")
        val message = refused(
            store.setGaugeAnalog(
                id,
                tach,
                problem = { g -> AnalogEdits.markersProblem(g, AnalogEdits.facts(g).markers + bad) },
                edit = { AnalogEdits.addMarker(it, bad) },
            ),
        )
        assertTrue(message.contains("style.markers"))
        assertEquals(snapshot, store.gaugeDocument(id, tach)!!.toString())
    }

    @Test
    fun `transient palette draft applies and refuses the new analog sections`() {
        val base = GaugeFiles.starter("tach")!!
        val draft = PaletteDraft.of(base)

        val labels = AnalogEdits.Labels(every = 2, orientation = "tangential", zoneColours = true)
        val withLabels = draft.withAnalogEdit(
            problem = { AnalogEdits.labelsProblem(labels) },
            edit = { AnalogEdits.withLabels(it, labels) },
        ) as PaletteDraft.Result.Edited
        assertEquals(labels, AnalogEdits.facts(withLabels.draft.document).labels)

        val marker = AnalogEdits.Marker(value = 25.0, label = "Quarter")
        val withMarker = withLabels.draft.withAnalogEdit(
            problem = { g -> AnalogEdits.markersProblem(g, AnalogEdits.facts(g).markers + marker) },
            edit = { AnalogEdits.addMarker(it, marker) },
        ) as PaletteDraft.Result.Edited
        assertEquals(listOf(marker), AnalogEdits.facts(withMarker.draft.document).markers)

        val indicator = AnalogEdits.Indicator(type = "segments", segments = AnalogEdits.Segments(count = 12))
        val withIndicator = withMarker.draft.withAnalogEdit(
            problem = { AnalogEdits.indicatorProblem(indicator) },
            edit = { AnalogEdits.withIndicator(it, indicator) },
        ) as PaletteDraft.Result.Edited
        assertEquals(indicator, AnalogEdits.facts(withIndicator.draft.document).indicator)

        val beforeRefusal = withIndicator.draft.document.toString()
        val badZones = AnalogEdits.Zones(width = 0.6)
        val refused = withIndicator.draft.withAnalogEdit(
            problem = { AnalogEdits.zonesProblem(badZones) },
            edit = { AnalogEdits.withZones(it, badZones) },
        ) as PaletteDraft.Result.Refused
        assertTrue(refused.message.contains("style.zones.width"))
        assertEquals(beforeRefusal, withIndicator.draft.document.toString())

        // A factory-origin document still forks its id on a new-section edit.
        val factoryId = GaugeLibrary.FACTORY_ID_PREFIX + "tach"
        val factoryDoc = JsonObject(base + ("id" to JsonPrimitive(factoryId)))
        val factoryDraft = PaletteDraft.of(factoryDoc)
        val edited = factoryDraft.withAnalogEdit(
            problem = { AnalogEdits.needleProblem(it, AnalogEdits.Needle(shape = "blade")) },
            edit = { AnalogEdits.withNeedle(it, AnalogEdits.Needle(shape = "blade")) },
        ) as PaletteDraft.Result.Edited
        val newId = GaugeFiles.id(edited.draft.document)
        assertNotNull(newId)
        assertFalse(newId.startsWith(GaugeLibrary.FACTORY_ID_PREFIX))
        assertEquals("blade", AnalogEdits.facts(edited.draft.document).needle.shape)
    }

    @Test
    fun `copy attributes subsets carry the new analog style and data fields without identity`() {
        val source = JsonObject(
            mapOf(
                "schema_version" to JsonPrimitive(2),
                "id" to JsonPrimitive("source-id"),
                "name" to JsonPrimitive("Source"),
                "data" to JsonObject(
                    mapOf(
                        "channel" to JsonPrimitive("rpm"),
                        "range" to JsonObject(mapOf("min" to JsonPrimitive(0), "max" to JsonPrimitive(100))),
                        "multiplier" to JsonPrimitive(10),
                        "digits" to JsonPrimitive(2),
                        "peak_hold" to JsonPrimitive(true),
                        "min_hold" to JsonPrimitive(true),
                        "inputs" to JsonObject(
                            mapOf("boost" to JsonObject(mapOf("channel" to JsonPrimitive("MAP")))),
                        ),
                    ),
                ),
                "renderer" to JsonObject(mapOf("id" to JsonPrimitive("analog-dial"))),
                "style" to JsonObject(
                    mapOf(
                        "labels" to JsonObject(mapOf("every" to JsonPrimitive(2))),
                        "title" to JsonObject(mapOf("text" to JsonPrimitive("Boost"))),
                        "branding" to JsonObject(mapOf("image" to JsonPrimitive("logo"))),
                        "zones" to JsonObject(mapOf("normal" to JsonPrimitive(true))),
                        "markers" to JsonArray(emptyList()),
                        "telltales" to JsonObject(mapOf("peak" to JsonObject(mapOf("shape" to JsonPrimitive("dot"))))),
                        "needle" to JsonObject(mapOf("shape" to JsonPrimitive("sword"))),
                        "indicator" to JsonObject(mapOf("type" to JsonPrimitive("orbit"))),
                        "palette" to JsonObject(
                            mapOf(
                                "label" to JsonPrimitive("#111111"),
                                "value" to JsonPrimitive("#222222"),
                                "normal" to JsonPrimitive("#00ff00"),
                                "needle" to JsonPrimitive("#333333"),
                                "hub" to JsonPrimitive("#444444"),
                                "glow" to JsonPrimitive("#555555"),
                            ),
                        ),
                    ),
                ),
                "assets" to JsonObject(
                    mapOf("images" to JsonArray(listOf(asset("logo")))),
                ),
            ),
        )
        val target = JsonObject(
            mapOf(
                "schema_version" to JsonPrimitive(2),
                "id" to JsonPrimitive("target-id"),
                "name" to JsonPrimitive("Target"),
                "data" to JsonObject(
                    mapOf(
                        "channel" to JsonPrimitive("rpm"),
                        "range" to JsonObject(mapOf("min" to JsonPrimitive(0), "max" to JsonPrimitive(100))),
                    ),
                ),
                "renderer" to JsonObject(mapOf("id" to JsonPrimitive("analog-dial"))),
                "style" to JsonObject(mapOf("labels" to JsonObject(mapOf("every" to JsonPrimitive(4))))),
            ),
        )

        val look = GaugeAttributes.applyAttributes(target, source, AttributeSubset.Look)
        assertEquals(source["style"], look["style"])
        assertEquals("target-id", look["id"]!!.jsonPrimitive.content)
        assertEquals("Target", look["name"]!!.jsonPrimitive.content)
        assertEquals(target["data"], look["data"])
        assertEquals(source["assets"], look["assets"])

        val data = GaugeAttributes.applyAttributes(target, source, AttributeSubset.Data)
        assertEquals(source["data"], data["data"])
        assertEquals(target["style"], data["style"])
        assertEquals("10", data["data"]!!.jsonObject["multiplier"]!!.jsonPrimitive.content)
        assertNotNull(data["data"]!!.jsonObject["inputs"])

        val all = GaugeAttributes.applyAttributes(target, source, AttributeSubset.All)
        assertEquals(source["style"], all["style"])
        assertEquals(source["data"], all["data"])
        assertEquals("target-id", all["id"]!!.jsonPrimitive.content)
        assertEquals("Target", all["name"]!!.jsonPrimitive.content)
        assertFalse(all.toString().contains("source-id"))
    }
}
