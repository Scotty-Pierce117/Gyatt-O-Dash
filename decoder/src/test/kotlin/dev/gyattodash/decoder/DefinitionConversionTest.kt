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
                gauge("preview"),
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
            channel("tempOld", "°C", 1.1),
        )
        val target = manifest(
            channel("rpm", "RPM", 1.65),
            channel("manifoldAbsolutePressure", "kPa", 0.1),
            channel("tempNew", "°C", 1.1),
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
                {"id":"grp","channel":"tempOld","fallbacks":["tempOld"],"warn":100,"crit":110,"members":[]}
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
            gauge("tempOld", """"fallbacks":["tempOld"],"inputs":{"aux":{"channel":"map"}},"""),
        )

        val plan = DefinitionConversion.plan(source, target, dash, gauges)
        val outcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf(
                "map" to DefinitionConversion.ConversionChoice.Mapped("manifoldAbsolutePressure"),
                "tempOld" to DefinitionConversion.ConversionChoice.Skipped,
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

        // Skipped tempOld: the primary binding key is dropped (not written as an
        // empty string), its fallback is removed, and the group is dropped.
        val secondGauge = outcome.gauges[1].jsonObject
        val secondData = secondGauge["data"]!!.jsonObject
        assertFalse(secondData.containsKey("channel"))
        assertFalse(secondData.containsKey("fallbacks"))
        assertFalse(secondGauge.toString().contains("\"channel\":\"\""))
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
        assertEquals(listOf("MANIFOLD"), outcome.summary.leftUnmapped)
        assertEquals(listOf("tempOld"), outcome.summary.dropped)
    }

    @Test
    fun `fallback-only bindings auto-map case-insensitively and rewrite every fallback occurrence`() {
        val source = manifest(channel("rpm"), channel("map", "kPa", 0.1))
        val target = manifest(channel("rpm"), channel("MAP", "kPa", 0.1))
        val dash = obj(
            """
            {
              "schema_version": 2,
              "name": "Dash",
              "groups": [
                {"id":"grp","channel":"rpm","fallbacks":["map"],"warn":100,"crit":110,"members":[]}
              ]
            }
            """.trimIndent(),
        )
        val gauges = listOf(
            gauge(
                "rpm",
                """"fallbacks":["map"],"inputs":{"aux":{"channel":"rpm","fallbacks":["map"],"range":{"min":0,"max":1}}},""",
            ),
        )

        val plan = DefinitionConversion.plan(source, target, dash, gauges)

        assertEquals(
            listOf("rpm", "map"),
            plan.autoMatched.map { it.source },
        )
        val mapMatch = plan.autoMatched.first { it.source == "map" }
        assertEquals(DefinitionConversion.MatchKind.CASE_INSENSITIVE, mapMatch.kind)
        assertTrue(plan.unmatched.isEmpty())

        val outcome = DefinitionConversion.apply(plan, dash, gauges, emptyMap())
        val data = outcome.gauges.single().jsonObject["data"]!!.jsonObject
        assertEquals(
            listOf("MAP"),
            (data["fallbacks"] as kotlinx.serialization.json.JsonArray).map { it.jsonPrimitive.content },
        )
        val input = data["inputs"]!!.jsonObject["aux"]!!.jsonObject
        assertEquals(
            listOf("MAP"),
            (input["fallbacks"] as kotlinx.serialization.json.JsonArray).map { it.jsonPrimitive.content },
        )
        val group = (outcome.dash["groups"] as kotlinx.serialization.json.JsonArray)[0].jsonObject
        assertEquals(
            listOf("MAP"),
            (group["fallbacks"] as kotlinx.serialization.json.JsonArray).map { it.jsonPrimitive.content },
        )
        assertEquals(
            listOf("rpm" to "rpm", "map" to "MAP"),
            outcome.summary.mapped.map { it.source to it.target },
        )
    }

    @Test
    fun `fallback-only aliases are suggested, mapped, left unmapped or skipped by choice`() {
        val source = manifest(channel("rpm"), channel("oldCoolant", "C", 1.1), channel("oldMap", "kPa", 0.1))
        val target = manifest(channel("rpm"), channel("coolant", "C", 1.1), channel("map", "kPa", 0.1))
        val dash = obj("""{"schema_version":2,"name":"Dash","pages":[]}""")
        val gauges = listOf(
            gauge(
                "rpm",
                """"fallbacks":["oldCoolant","oldMap","auxAlias"],"inputs":{"aux":{"channel":"rpm","fallbacks":["oldAlias"]}},""",
            ),
        )

        val plan = DefinitionConversion.plan(source, target, dash, gauges)

        assertEquals(
            listOf("oldCoolant", "oldMap", "auxAlias", "oldAlias"),
            plan.unmatched.map { it.source },
        )
        val coolantRow = plan.unmatched.first { it.source == "oldCoolant" }
        assertEquals("coolant", coolantRow.suggestions.first())
        assertFalse(coolantRow.requiresConfirmation)
        val auxAliasRow = plan.unmatched.first { it.source == "auxAlias" }
        assertNotNull(auxAliasRow.suggestions.firstOrNull())

        // oldCoolant is mapped to coolant, oldMap is skipped, auxAlias is left
        // unmapped (stays as written), oldAlias is mapped through the input's
        // fallback list.
        val outcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf(
                "oldCoolant" to DefinitionConversion.ConversionChoice.Mapped("coolant"),
                "oldMap" to DefinitionConversion.ConversionChoice.Skipped,
                "oldAlias" to DefinitionConversion.ConversionChoice.Mapped("map"),
            ),
        )
        val data = outcome.gauges.single().jsonObject["data"]!!.jsonObject
        assertEquals(
            listOf("coolant", "auxAlias"),
            (data["fallbacks"] as kotlinx.serialization.json.JsonArray).map { it.jsonPrimitive.content },
        )
        val input = data["inputs"]!!.jsonObject["aux"]!!.jsonObject
        assertEquals(
            listOf("map"),
            (input["fallbacks"] as kotlinx.serialization.json.JsonArray).map { it.jsonPrimitive.content },
        )
        assertEquals(
            listOf("oldCoolant" to "coolant", "oldAlias" to "map"),
            outcome.summary.mapped.filterNot { it.automatic }.map { it.source to it.target },
        )
        assertEquals(listOf("auxAlias"), outcome.summary.leftUnmapped)
        assertEquals(listOf("oldMap"), outcome.summary.dropped)
    }

    @Test
    fun `unit or scale differences on a fallback-only match still require confirmation`() {
        val source = manifest(channel("map", "kPa", 0.1), channel("coolant", "C", 1.0))
        val target = manifest(channel("MAP", "PSI", 0.1), channel("coolant", "C", 1.0))
        val dash = obj("""{"schema_version":2,"name":"Dash","pages":[]}""")
        val gauges = listOf(gauge("coolant", """"fallbacks":["map"],"""))

        val plan = DefinitionConversion.plan(source, target, dash, gauges)

        assertEquals(listOf("coolant"), plan.autoMatched.map { it.source })
        val row = plan.unmatched.single()
        assertEquals("map", row.source)
        assertTrue(row.requiresConfirmation)
        assertEquals("MAP", row.flaggedTarget)
        assertEquals("MAP", row.suggestions.first())
        assertTrue(row.diff!!.unitsDiffer)
    }

    @Test
    fun `skipping a primary input binding removes its channel key and writes no empty string`() {
        val source = manifest(channel("map"))
        val target = manifest(channel("rpm"))
        val dash = obj("""{"schema_version":2,"name":"Dash","pages":[]}""")
        val gauges = listOf(
            obj(
                """
                {
                  "schema_version": 2,
                  "id": "g1",
                  "name": "Gauge",
                  "data": {
                    "channel": "map",
                    "inputs": {"aux": {"channel": "map", "range": {"min": 0, "max": 1}}},
                    "range": {"min": 0, "max": 100}
                  }
                }
                """.trimIndent(),
            ),
        )
        val plan = DefinitionConversion.plan(source, target, dash, gauges)
        val outcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf("map" to DefinitionConversion.ConversionChoice.Skipped),
        )

        val data = outcome.gauges.single().jsonObject["data"]!!.jsonObject
        assertFalse(data.containsKey("channel"))
        assertFalse(data["inputs"]!!.jsonObject["aux"]!!.jsonObject.containsKey("channel"))
        assertFalse(outcome.gauges.single().toString().contains("\"channel\":\"\""))
        assertEquals(listOf("map"), outcome.summary.dropped)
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
        assertEquals(listOf("oldRpm", "OLD_RPM"), outcome.summary.leftUnmapped)
        assertEquals(emptyList(), outcome.summary.dropped)
        assertNotNull(plan.unmatched.first().suggestions.firstOrNull())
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
    fun `desktop channel aliases auto-map canonical and ECU-specific names onto target channels`() {
        val source = manifest(
            channel("oilPressure"),
            channel("afr", "AFR", 0.1),
            channel("battery", "v", 0.1),
            channel("clt", "deg C", 1.0),
            channel("manifoldPressure", "kPa", 0.1),
        )
        val target = manifest(
            channel("oil_pressure"),
            channel("afr1", "AFR", 0.1),
            channel("batteryVoltage", "v", 0.1),
            channel("coolant", "deg C", 1.0),
            channel("map", "kPa", 0.1),
        )
        val dash = obj("""{"schema_version":2,"name":"Dash","pages":[]}""")
        val gauges = listOf(
            gauge(
                "oilPressure",
                """"fallbacks":["afr","battery","clt","manifoldPressure"],""",
            ),
        )

        val plan = DefinitionConversion.plan(source, target, dash, gauges)

        assertEquals(
            listOf(
                "oilPressure" to "oil_pressure",
                "afr" to "afr1",
                "battery" to "batteryVoltage",
                "clt" to "coolant",
                "manifoldPressure" to "map",
            ),
            plan.autoMatched.map { it.source to it.target },
        )
        assertTrue(plan.autoMatched.all { it.kind == DefinitionConversion.MatchKind.ALIAS })
        assertTrue(plan.unmatched.isEmpty())

        val outcome = DefinitionConversion.apply(plan, dash, gauges, emptyMap())
        val data = outcome.gauges.single().jsonObject["data"]!!.jsonObject
        assertEquals("oil_pressure", data["channel"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("afr1", "batteryVoltage", "coolant", "map"),
            (data["fallbacks"] as kotlinx.serialization.json.JsonArray).map { it.jsonPrimitive.content },
        )
        assertTrue(outcome.summary.mapped.all { it.automatic })
    }

    @Test
    fun `unresolved channels list bind primaries absent from the target and skip device channels`() {
        val manifest = manifest(channel("rpm"))
        val dash = obj("""{"schema_version":2,"name":"Dash","pages":[]}""")
        val gauges = listOf(
            gauge("rpm"),
            gauge("preview"),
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
