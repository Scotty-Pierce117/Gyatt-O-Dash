package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Spec #98 Ticket D pure seams: definition conversion mapping rules, deterministic
 * suggestion ordering, document rewriting, outcome summary and converted-name decisions.
 */
class DefinitionConversionTest {

    private fun channel(
        name: String,
        units: String? = null,
        scale: Double = 1.0,
        translate: Double = 0.0,
    ) = ChannelEntry(
        name = name,
        source = EntrySource.raw,
        raw = RawSpec(offset = 0, type = "u16"),
        scale = scale,
        translate = translate,
        units = units,
    )

    private fun manifest(vararg channels: ChannelEntry) = ChannelManifest(
        blockSize = 32,
        entries = channels.toList(),
        catalogue = channels.toList(),
    )

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun gauge(channel: String, extra: String = ""): JsonObject = obj(
        """
        {
          "schema_version": 2,
          "id": "g1",
          "name": "Gauge",
          "data": {
            "channel": "$channel",
            $extra
            "range": {"min": 0, "max": 100}
          }
        }
        """.trimIndent()
    )

    @Test
    fun `exact then case-insensitive names auto-map and unit or scale changes require confirmation`() {
        val source = manifest(
            channel("rpm", "RPM", 1.0),
            channel("map", "kPa", 0.1),
            channel("coolant", "°C", 1.0),
            channel("batteryVolt", "V", 1.0),
        )
        val target = manifest(
            channel("rpm", "RPM", 1.0),
            channel("MAP", "PSI", 0.1),
            channel("coolant", "°C", 0.5),
            channel("BatteryVolt", "V", 1.0),
        )
        val dash = obj("""{"schema_version":2,"name":"Dash","pages":[]}""")
        val gauges = listOf(
            gauge("rpm"),
            gauge("batteryVolt"),
            gauge("map"),
            gauge("coolant"),
        )

        val plan = DefinitionConversion.plan(source, target, dash, gauges)

        assertEquals(
            listOf("rpm", "batteryVolt"),
            plan.autoMatched.map { it.source },
        )
        assertEquals(
            listOf(DefinitionConversion.MatchKind.EXACT, DefinitionConversion.MatchKind.CASE_INSENSITIVE),
            plan.autoMatched.map { it.kind },
        )
        // The case-insensitive suggestion is offered but flagged for manual confirmation,
        // so neither it nor the scale change is auto-applied.
        assertEquals(listOf("map", "coolant"), plan.unmatched.map { it.source })
        val mapRow = plan.unmatched[0]
        assertTrue(mapRow.requiresConfirmation)
        assertEquals("MAP", mapRow.flaggedTarget)
        assertTrue(mapRow.diff!!.unitsDiffer)
        assertFalse(mapRow.diff!!.scaleDiffers)
        assertEquals("MAP", mapRow.suggestions.first())
        val coolantRow = plan.unmatched[1]
        assertTrue(coolantRow.requiresConfirmation)
        assertEquals("coolant", coolantRow.flaggedTarget)
        assertTrue(coolantRow.diff!!.scaleDiffers)
        assertFalse(coolantRow.diff!!.unitsDiffer)
    }

    @Test
    fun `near matches are ordered deterministically by edit distance then case-insensitive name`() {
        val source = manifest(channel("oilPressur"))
        val target = manifest(
            channel("oilTemperature"),
            channel("OilPressure"),
            channel("oilPressures"),
            channel("oilPress"),
        )
        val plan = DefinitionConversion.plan(
            source,
            target,
            obj("""{"schema_version":2,"name":"Dash","pages":[]}"""),
            listOf(gauge("oilPressur")),
        )

        val row = plan.unmatched.single()
        assertFalse(row.requiresConfirmation)
        assertEquals(
            listOf("OilPressure", "oilPress", "oilPressures", "oilTemperature"),
            row.suggestions,
        )
    }

    @Test
    fun `bound device channels and duplicate spellings are ignored`() {
        val plan = DefinitionConversion.plan(
            manifest(channel("rpm")),
            manifest(channel("rpm")),
            obj("""{"schema_version":2,"name":"Dash","pages":[]}"""),
            listOf(
                gauge("compassHeading"),
                gauge(""),
                gauge("RPM", """"fallbacks":["rpm"], "inputs":{"aux":{"channel":"rpm"}},"""),
            ),
        )
        assertEquals(listOf("RPM"), plan.autoMatched.map { it.source })
        assertTrue(plan.unmatched.isEmpty())
    }

    @Test
    fun `apply maps bindings, keeps left-unmapped bindings as written and drops skipped ones`() {
        val source = manifest(
            channel("rpm", "RPM", 1.65),
            channel("map", "kPa", 0.1),
            channel("coolant", "°C", 1.1),
        )
        val target = manifest(
            channel("rpm", "RPM", 1.65),
            channel("manifoldAbsolutePressure", "kPa", 0.1),
            channel("clt", "°C", 1.1),
        )
        val dash = obj(
            """
            {
              "schema_version": 2,
              "name": "Dash",
              "pages": [
                {"id":"main","name":"Main","items":[
                  {"gauge_ref":"g1","layout":{"x":0,"y":0,"w":1,"h":1},"channel_override":"rpm"}
                ]}
              ],
              "groups": [
                {"id":"grp","channel":"coolant","fallbacks":["clt"],"warn":100,"crit":110,"members":[]}
              ]
            }
            """.trimIndent()
        )
        val gauges = listOf(
            obj(
                """
                {
                  "schema_version": 2,
                  "id": "g1",
                  "name": "Gauge",
                  "data": {
                    "channel": "map",
                    "fallbacks": ["map", "MANIFOLD"],
                    "inputs": {"rpm": {"channel": "rpm", "fallbacks": ["RPM"], "range": {"min":0,"max":8000}}},
                    "range": {"min": 0, "max": 100}
                  }
                }
                """.trimIndent()
            ),
            gauge("coolant", """"fallbacks":["coolant"],"inputs":{"aux":{"channel":"map"}},"""),
        )

        val plan = DefinitionConversion.plan(source, target, dash, gauges)
        val outcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf(
                "map" to DefinitionConversion.ConversionChoice.Mapped("manifoldAbsolutePressure"),
                "coolant" to DefinitionConversion.ConversionChoice.Skipped,
            ),
        )

        // Mapped primary, fallback and input/override references rewrite to the target name.
        val firstGauge = outcome.gauges[0].jsonObject
        val firstData = firstGauge["data"]!!.jsonObject
        assertEquals("manifoldAbsolutePressure", firstData["channel"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("manifoldAbsolutePressure", "MANIFOLD"),
            firstData["fallbacks"]!!.let { array ->
                (array as kotlinx.serialization.json.JsonArray).map { it.jsonPrimitive.content }
            },
        )
        val input = firstData["inputs"]!!.jsonObject["rpm"]!!.jsonObject
        assertEquals("rpm", input["channel"]!!.jsonPrimitive.content)
        val pageItem = (outcome.dash["pages"]!!.let { it as kotlinx.serialization.json.JsonArray })[0]
            .jsonObject["items"]!!.let { it as kotlinx.serialization.json.JsonArray }[0].jsonObject
        assertEquals("rpm", pageItem["channel_override"]!!.jsonPrimitive.content)

        // Skipped coolant: primary becomes unbound, fallbacks removed, and the group is dropped.
        val secondGauge = outcome.gauges[1].jsonObject
        val secondData = secondGauge["data"]!!.jsonObject
        assertEquals("", secondData["channel"]!!.jsonPrimitive.content)
        assertFalse(secondData.containsKey("fallbacks"))
        assertTrue(outcome.dash["groups"].let { it as kotlinx.serialization.json.JsonArray }.isEmpty())

        assertEquals(
            listOf(
                DefinitionConversion.MappedChannel("rpm", "rpm", automatic = true),
                DefinitionConversion.MappedChannel(
                    "map",
                    "manifoldAbsolutePressure",
                    automatic = false,
                ),
            ),
            outcome.summary.mapped,
        )
        assertEquals(emptyList(), outcome.summary.leftUnmapped)
        assertEquals(listOf("coolant"), outcome.summary.dropped)
    }

    @Test
    fun `default decisions leave rows unmapped and keep bindings verbatim`() {
        val source = manifest(channel("oldRpm"))
        val target = manifest(channel("rpm"))
        val dash = obj("""{"schema_version":2,"name":"Dash","pages":[]}""")
        val gauges = listOf(gauge("oldRpm", """"fallbacks":["OLD_RPM"],"""))
        val plan = DefinitionConversion.plan(source, target, dash, gauges)
        val outcome = DefinitionConversion.apply(plan, dash, gauges, emptyMap())

        assertEquals(gauges, outcome.gauges)
        assertEquals(emptyList(), outcome.summary.mapped)
        assertEquals(listOf("oldRpm"), outcome.summary.leftUnmapped)
        assertEquals(emptyList(), outcome.summary.dropped)
        assertNotNull(plan.unmatched.single().suggestions.firstOrNull())
    }

    @Test
    fun `unknown mapped target is treated as left unmapped`() {
        val source = manifest(channel("oldRpm"))
        val target = manifest(channel("rpm"))
        val dash = obj("""{"schema_version":2,"name":"Dash","pages":[]}""")
        val gauges = listOf(gauge("oldRpm"))
        val plan = DefinitionConversion.plan(source, target, dash, gauges)
        val outcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf("oldRpm" to DefinitionConversion.ConversionChoice.Mapped("notInTarget")),
        )
        assertEquals(gauges, outcome.gauges)
        assertEquals(listOf("oldRpm"), outcome.summary.leftUnmapped)
    }

    @Test
    fun `converted name suggests suffix, resolves collisions and honours the name cap`() {
        assertEquals(
            "Cluster (converted)",
            DefinitionConversion.convertedName("Cluster", emptyList()),
        )
        assertEquals(
            "Cluster (converted 2)",
            DefinitionConversion.convertedName("Cluster", listOf("Cluster (converted)")),
        )
        assertEquals(
            "Cluster (converted 3)",
            DefinitionConversion.convertedName(
                "Cluster",
                listOf("cluster (converted)", "Cluster (converted 2)"),
            ),
        )
        val long = "x".repeat(64)
        val capped = DefinitionConversion.convertedName(long, emptyList())
        assertEquals(64, capped.length)
        assertTrue(capped.endsWith(" (converted)"))
        assertEquals("Dashboard (converted)", DefinitionConversion.convertedName("  ", emptyList()))
    }

    @Test
    fun `unresolved channels list bind primaries absent from the target and skip device channels`() {
        val manifest = manifest(channel("rpm"))
        val dash = obj("""{"schema_version":2,"name":"Dash","pages":[]}""")
        val gauges = listOf(
            gauge("rpm"),
            gauge("missing", """"fallbacks":["alsoMissing"],"""),
            gauge("old", """"fallbacks":["rpm"],"""),
            gauge("compassHeading"),
        )
        assertEquals(
            listOf("missing"),
            DefinitionConversion.unresolvedChannels(manifest, dash, gauges),
        )
    }
}
