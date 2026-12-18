package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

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

    @Test
    fun `delete gauges removes primary and input gauges, placements and leftover references`() {
        val source = manifest(
            channel("rpm", "RPM", 1.0),
            channel("oldMap", "kPa", 0.1),
        )
        val target = manifest(
            channel("rpm", "RPM", 1.0),
            channel("map", "kPa", 0.1),
        )
        val dash = obj(
            """
            {
              "schema_version": 2,
              "name": "Dash",
              "pages": [
                {"id":"main","name":"Main","items":[
                  {"gauge_ref":"gPrimary","layout":{"x":0,"y":0,"w":1,"h":1},"channel_override":"oldMap"},
                  {"gauge_ref":"gInput","layout":{"x":1,"y":0,"w":1,"h":1}},
                  {"gauge_ref":"gFallback","layout":{"x":0,"y":1,"w":1,"h":1},"channel_override":"oldMap","group":"grpSource"},
                  {"gauge_ref":"gFallback","layout":{"x":1,"y":1,"w":1,"h":1},"group":"grpKeep"}
                ]}
              ],
              "groups": [
                {"id":"grpSource","channel":"oldMap","fallbacks":["oldMap"],"warn":100,"crit":110,"members":[]},
                {"id":"grpKeep","channel":"rpm","fallbacks":["oldMap","rpm"],"warn":100,"crit":110,"members":[]}
              ]
            }
            """.trimIndent(),
        )
        val gauges = listOf(
            obj(
                """
                {"schema_version":2,"id":"gPrimary","name":"Primary Gauge","data":{
                  "channel":"oldMap","range":{"min":0,"max":100}}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"gInput","name":"Input Gauge","data":{
                  "channel":"rpm","inputs":{"aux":{"channel":" OLDMAP ","fallbacks":["oldMap"],"range":{"min":0,"max":1}}},
                  "range":{"min":0,"max":100}}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"gFallback","name":"Fallback Gauge","data":{
                  "channel":"rpm","fallbacks":["oldMap","rpm"],
                  "inputs":{"aux":{"channel":"rpm","fallbacks":["oldMap"]}},
                  "range":{"min":0,"max":100}}}
                """.trimIndent(),
            ),
        )
        val plan = DefinitionConversion.plan(source, target, dash, gauges)
        assertEquals(listOf("oldMap"), plan.unmatched.map { it.source })
        val outcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf("oldMap" to DefinitionConversion.ConversionChoice.DeletedGauges),
        )

        assertEquals(1, outcome.gauges.size)
        val keptGauge = outcome.gauges.single().jsonObject
        assertEquals("gFallback", keptGauge["id"]!!.jsonPrimitive.content)
        val keptData = keptGauge["data"]!!.jsonObject
        assertEquals("rpm", keptData["channel"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("rpm"),
            (keptData["fallbacks"] as JsonArray).map { it.jsonPrimitive.content },
        )
        val keptInput = keptData["inputs"]!!.jsonObject["aux"]!!.jsonObject
        assertEquals("rpm", keptInput["channel"]!!.jsonPrimitive.content)
        assertFalse(keptInput.containsKey("fallbacks"))

        val items = (outcome.dash["pages"] as JsonArray)[0].jsonObject["items"] as JsonArray
        assertEquals(2, items.size)
        val firstKept = items[0].jsonObject
        assertEquals("gFallback", firstKept["gauge_ref"]!!.jsonPrimitive.content)
        assertFalse(firstKept.containsKey("channel_override"))
        assertFalse(firstKept.containsKey("group"))
        val secondKept = items[1].jsonObject
        assertEquals("grpKeep", secondKept["group"]!!.jsonPrimitive.content)

        val groups = outcome.dash["groups"] as JsonArray
        assertEquals(1, groups.size)
        val keptGroup = groups[0].jsonObject
        assertEquals("grpKeep", keptGroup["id"]!!.jsonPrimitive.content)
        assertEquals("rpm", keptGroup["channel"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("rpm"),
            (keptGroup["fallbacks"] as JsonArray).map { it.jsonPrimitive.content },
        )

        assertTrue(
            outcome.summary.dropped.isEmpty(),
            "DeletedGauges decisions are not Delete-binding entries",
        )
        assertEquals(listOf("Primary Gauge", "Input Gauge"), outcome.summary.deletedGauges)
        assertTrue(outcome.summary.leftUnmapped.isEmpty())
        assertFalse(outcome.summary.isClean())
    }

    @Test
    fun `delete gauges keeps a fallback-only gauge and removes its fallback references`() {
        val source = manifest(channel("rpm", "RPM", 1.0), channel("oldMap", "kPa", 0.1))
        val target = manifest(channel("rpm", "RPM", 1.0), channel("map", "kPa", 0.1))
        val dash = obj("""{"schema_version":2,"name":"Dash","pages":[]}""")
        val gauges = listOf(
            obj(
                """
                {"schema_version":2,"id":"gFb","name":"Fallback Gauge","data":{
                  "channel":"rpm","fallbacks":["oldMap"],
                  "inputs":{"aux":{"channel":"rpm","fallbacks":["oldMap"]}},
                  "range":{"min":0,"max":100}}}
                """.trimIndent(),
            ),
        )
        val plan = DefinitionConversion.plan(source, target, dash, gauges)
        val outcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf("oldMap" to DefinitionConversion.ConversionChoice.DeletedGauges),
        )

        assertEquals(1, outcome.gauges.size)
        val data = outcome.gauges.single().jsonObject["data"]!!.jsonObject
        assertEquals("rpm", data["channel"]!!.jsonPrimitive.content)
        assertFalse(data.containsKey("fallbacks"))
        assertFalse(data["inputs"]!!.jsonObject["aux"]!!.jsonObject.containsKey("fallbacks"))
        assertTrue(outcome.summary.dropped.isEmpty())
        assertTrue(outcome.summary.deletedGauges.isEmpty())
        assertTrue(
            outcome.summary.isClean(),
            "no deleted gauges and no Delete-binding decisions is clean",
        )

        val usage = DefinitionConversion.usage("oldMap", dash, gauges)
        assertTrue(usage.primaryGaugeNames.isEmpty())
        assertEquals(0, usage.primaryGaugeCount)
        assertEquals(listOf("Fallback Gauge"), usage.gaugeLabels)
        assertEquals(
            listOf(
                DefinitionConversion.ChannelUsage.Binding(
                    gauge = "Fallback Gauge",
                    input = null,
                    role = DefinitionConversion.ChannelUsage.BindingRole.FALLBACK,
                ),
                DefinitionConversion.ChannelUsage.Binding(
                    gauge = "Fallback Gauge",
                    input = "aux",
                    role = DefinitionConversion.ChannelUsage.BindingRole.FALLBACK,
                ),
            ),
            usage.bindings,
        )
    }

    @Test
    fun `delete gauges with no primary binding deletes nothing and strips bindings like delete binding`() {
        val source = manifest(channel("rpm", "RPM", 1.0), channel("oldMap", "kPa", 0.1))
        val target = manifest(channel("rpm", "RPM", 1.0), channel("map", "kPa", 0.1))
        val dash = obj(
            """
            {
              "schema_version": 2,
              "name": "Dash",
              "pages": [{"id":"main","name":"Main","items":[
                {"gauge_ref":"g1","channel_override":"oldMap"}
              ]}],
              "groups": [
                {"id":"grp","channel":"rpm","fallbacks":["oldMap"],"warn":100,"crit":110,"members":[]}
              ]
            }
            """.trimIndent(),
        )
        val gauges = listOf(
            obj(
                """
                {"schema_version":2,"id":"g1","name":"RPM Gauge","data":{
                  "channel":"rpm","fallbacks":["oldMap"],
                  "inputs":{"aux":{"channel":"rpm","fallbacks":["oldMap"]}},
                  "range":{"min":0,"max":100}}}
                """.trimIndent(),
            ),
        )
        val plan = DefinitionConversion.plan(source, target, dash, gauges)
        val outcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf("oldMap" to DefinitionConversion.ConversionChoice.DeletedGauges),
        )
        val skippedOutcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf("oldMap" to DefinitionConversion.ConversionChoice.Skipped),
        )

        assertEquals(1, outcome.gauges.size)
        assertEquals(skippedOutcome.gauges, outcome.gauges)
        assertEquals(skippedOutcome.dash, outcome.dash)
        val data = outcome.gauges.single().jsonObject["data"]!!.jsonObject
        assertFalse(data.containsKey("fallbacks"))
        assertFalse(data["inputs"]!!.jsonObject["aux"]!!.jsonObject.containsKey("fallbacks"))
        val item = (outcome.dash["pages"] as JsonArray)[0].jsonObject["items"]!!
            .let { it as JsonArray }[0].jsonObject
        assertFalse(item.containsKey("channel_override"))
        val group = (outcome.dash["groups"] as JsonArray)[0].jsonObject
        assertFalse(group.containsKey("fallbacks"))
        assertEquals("rpm", group["channel"]!!.jsonPrimitive.content)
        assertTrue(outcome.summary.dropped.isEmpty())
        assertTrue(outcome.summary.deletedGauges.isEmpty())
        assertTrue(outcome.summary.isClean())
    }

    @Test
    fun `mixed choices combine mapping, leaving unmapped, delete binding and delete gauges`() {
        val source = manifest(
            channel("rpm", "RPM", 1.0),
            channel("zzOne", "kPa", 0.1),
            channel("zzTwo", "kPa", 0.1),
            channel("zzThree", "kPa", 0.1),
            channel("zzFour", "kPa", 0.1),
        )
        val target = manifest(
            channel("rpm", "RPM", 1.0),
            channel("map", "kPa", 0.1),
        )
        val dash = obj(
            """
            {
              "schema_version": 2,
              "name": "Dash",
              "pages": [
                {"id":"main","name":"Main","items":[
                  {"gauge_ref":"gDelPrimary"},
                  {"gauge_ref":"gDelInput"},
                  {"gauge_ref":"gMapped","channel_override":"zzOne"},
                  {"gauge_ref":"gFallback","channel_override":"zzFour","group":"grpDeleted"},
                  {"gauge_ref":"gFallback","channel_override":"zzThree","group":"grpMapped"}
                ]}
              ],
              "groups": [
                {"id":"grpMapped","channel":"zzOne","fallbacks":["zzFour","rpm"],"members":[]},
                {"id":"grpSkip","channel":"zzThree","members":[]},
                {"id":"grpDeleted","channel":"zzFour","members":[]}
              ]
            }
            """.trimIndent(),
        )
        val gauges = listOf(
            obj(
                """
                {"schema_version":2,"id":"gMapped","name":"Mapped Gauge","data":{
                  "channel":"zzOne","fallbacks":["rpm"],"range":{"min":0,"max":100}}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"gSkipped","name":"Skipped Gauge","data":{
                  "channel":"zzThree","fallbacks":["zzThree"],
                  "inputs":{"aux":{"channel":"zzThree"}},"range":{"min":0,"max":100}}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"gLeft","name":"Left Gauge","data":{
                  "channel":"zzTwo","fallbacks":["zzTwo"],"range":{"min":0,"max":100}}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"gDelPrimary","name":"Del Primary Gauge","data":{
                  "channel":"zzFour","range":{"min":0,"max":100}}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"gDelInput","name":"Del Input Gauge","data":{
                  "channel":"rpm","inputs":{"aux":{"channel":"zzFour"}},"range":{"min":0,"max":100}}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"gFallback","name":"Fallback Gauge","data":{
                  "channel":"zzOne","fallbacks":["zzFour","rpm"],
                  "inputs":{"aux":{"channel":"rpm","fallbacks":["zzThree","zzFour"]}},
                  "range":{"min":0,"max":100}}}
                """.trimIndent(),
            ),
        )
        val plan = DefinitionConversion.plan(source, target, dash, gauges)
        val outcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf(
                "zzOne" to DefinitionConversion.ConversionChoice.Mapped("map"),
                "zzTwo" to DefinitionConversion.ConversionChoice.LeftUnmapped,
                "zzThree" to DefinitionConversion.ConversionChoice.Skipped,
                "zzFour" to DefinitionConversion.ConversionChoice.DeletedGauges,
            ),
        )

        assertEquals(
            listOf(
                "rpm" to "rpm",
                "zzOne" to "map",
            ),
            outcome.summary.mapped.map { it.source to it.target },
        )
        assertTrue(outcome.summary.mapped.first().automatic)
        assertFalse(outcome.summary.mapped.last().automatic)
        assertEquals(listOf("zzTwo"), outcome.summary.leftUnmapped)
        assertEquals(
            listOf("zzThree"),
            outcome.summary.dropped,
            "dropped lists Delete-binding sources only, not Delete-gauges sources",
        )
        assertEquals(listOf("Del Primary Gauge", "Del Input Gauge"), outcome.summary.deletedGauges)

        assertEquals(
            listOf("gMapped", "gSkipped", "gLeft", "gFallback"),
            outcome.gauges.map { it.jsonObject["id"]!!.jsonPrimitive.content },
        )
        val mappedData = outcome.gauges[0].jsonObject["data"]!!.jsonObject
        assertEquals("map", mappedData["channel"]!!.jsonPrimitive.content)
        val skippedData = outcome.gauges[1].jsonObject["data"]!!.jsonObject
        assertFalse(skippedData.containsKey("channel"))
        assertFalse(skippedData.containsKey("fallbacks"))
        assertFalse(skippedData["inputs"]!!.jsonObject["aux"]!!.jsonObject.containsKey("channel"))
        val leftData = outcome.gauges[2].jsonObject["data"]!!.jsonObject
        assertEquals("zzTwo", leftData["channel"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("zzTwo"),
            (leftData["fallbacks"] as JsonArray).map { it.jsonPrimitive.content },
        )
        val fallbackData = outcome.gauges[3].jsonObject["data"]!!.jsonObject
        assertEquals("map", fallbackData["channel"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("rpm"),
            (fallbackData["fallbacks"] as JsonArray).map { it.jsonPrimitive.content },
        )
        val fallbackInput = fallbackData["inputs"]!!.jsonObject["aux"]!!.jsonObject
        assertEquals("rpm", fallbackInput["channel"]!!.jsonPrimitive.content)
        assertFalse(fallbackInput.containsKey("fallbacks"))

        val groups = outcome.dash["groups"] as JsonArray
        assertEquals(1, groups.size)
        val keptGroup = groups[0].jsonObject
        assertEquals("grpMapped", keptGroup["id"]!!.jsonPrimitive.content)
        assertEquals("map", keptGroup["channel"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("rpm"),
            (keptGroup["fallbacks"] as JsonArray).map { it.jsonPrimitive.content },
        )

        val items = (outcome.dash["pages"] as JsonArray)[0].jsonObject["items"] as JsonArray
        assertEquals(3, items.size)
        val mappedItem = items[0].jsonObject
        assertEquals("gMapped", mappedItem["gauge_ref"]!!.jsonPrimitive.content)
        assertEquals("map", mappedItem["channel_override"]!!.jsonPrimitive.content)
        val strippedItem = items[1].jsonObject
        assertEquals("gFallback", strippedItem["gauge_ref"]!!.jsonPrimitive.content)
        assertFalse(strippedItem.containsKey("channel_override"))
        assertFalse(strippedItem.containsKey("group"))
        val hintKeptItem = items[2].jsonObject
        assertEquals("grpMapped", hintKeptItem["group"]!!.jsonPrimitive.content)
        assertFalse(hintKeptItem.containsKey("channel_override"))
    }

    @Test
    fun `diffFor compares manual targets case-insensitively and returns null when missing or equal`() {
        val source = manifest(
            channel("map", "kPa", 0.1),
            channel("coolant", "C", 1.0, 0.0),
            channel("rpm", "RPM", 1.0),
        )
        val target = manifest(
            channel("MAP", "PSI", 0.1),
            channel("coolant", "C", 0.1, -40.0),
            channel("RPM", "RPM", 1.0),
        )

        val unitsDiff = DefinitionConversion.diffFor(source, target, "map", "map")
        assertNotNull(unitsDiff)
        assertEquals("kPa", unitsDiff!!.sourceUnits)
        assertEquals("PSI", unitsDiff.targetUnits)
        assertTrue(unitsDiff.unitsDiffer)
        assertFalse(unitsDiff.scaleDiffers)

        val scaleDiff = DefinitionConversion.diffFor(source, target, " COOLANT ", "coolant")
        assertNotNull(scaleDiff)
        assertFalse(scaleDiff!!.unitsDiffer)
        assertTrue(scaleDiff.scaleDiffers)
        assertEquals(1.0, scaleDiff.sourceScale)
        assertEquals(0.1, scaleDiff.targetScale)
        assertEquals(0.0, scaleDiff.sourceTranslate)
        assertEquals(-40.0, scaleDiff.targetTranslate)

        assertNull(DefinitionConversion.diffFor(source, target, "rpm", "rpm"))
        assertNull(DefinitionConversion.diffFor(source, target, "missing", "map"))
        assertNull(DefinitionConversion.diffFor(source, target, "map", "missing"))
        assertNull(DefinitionConversion.diffFor(source, target, "  ", "map"))
    }

    @Test
    fun `usage reports distinct affected gauges, groups, override count and primary gauges`() {
        val dash = obj(
            """
            {
              "schema_version": 2,
              "name": "Dash",
              "groups": [
                {"id":"grpA","channel":"oldMap","fallbacks":[]},
                {"id":"grpB","channel":"rpm","fallbacks":["OLDmap"]},
                {"id":"grpC","channel":"rpm"},
                {"id":"grpA","channel":"oldMap"},
                {"channel":"oldMap"}
              ],
              "pages": [
                {"id":"p1","items":[
                  {"channel_override":"oldMap"},
                  {"channel_override":" OLDMAP "},
                  {"channel_override":"rpm"},
                  {"gauge_ref":"g1"}
                ]},
                {"id":"p2","items":[
                  {"channel_override":"oldMap"}
                ]}
              ]
            }
            """.trimIndent(),
        )
        val gauges = listOf(
            obj(
                """
                {"schema_version":2,"id":"g1","name":"Primary One","data":{
                  "channel":"oldMap","range":{"min":0,"max":100}}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"g2","name":"  Input Gauge  ","data":{
                  "channel":"rpm","inputs":{"aux":{"channel":" OLDMAP "}}}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"g3","name":"Fallback Only","data":{
                  "channel":"rpm","fallbacks":["oldMap"]}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"g4","name":"   ","data":{
                  "channel":"rpm","fallbacks":["rpm"],
                  "inputs":{"aux":{"channel":"rpm","fallbacks":["oldmap"]}}}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"g5","name":"Unrelated","data":{
                  "channel":"rpm"}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"g6","name":"Primary One","data":{
                  "channel":"oldMap"}}
                """.trimIndent(),
            ),
        )

        val usage = DefinitionConversion.usage("oldMap", dash, gauges)

        assertEquals(
            listOf("Primary One", "Input Gauge", "Fallback Only", "g4"),
            usage.gaugeLabels,
        )
        assertEquals(listOf("grpA", "grpB"), usage.groupIds)
        assertEquals(3, usage.overrideCount)
        assertEquals(listOf("Primary One", "Input Gauge"), usage.primaryGaugeNames)
        assertEquals(3, usage.primaryGaugeCount, "g1, g2 and duplicate-named g6 are all deleted")
        assertEquals(
            listOf(
                DefinitionConversion.ChannelUsage.Binding(
                    gauge = "Primary One",
                    input = null,
                    role = DefinitionConversion.ChannelUsage.BindingRole.PRIMARY,
                ),
                DefinitionConversion.ChannelUsage.Binding(
                    gauge = "Input Gauge",
                    input = "aux",
                    role = DefinitionConversion.ChannelUsage.BindingRole.PRIMARY,
                ),
                DefinitionConversion.ChannelUsage.Binding(
                    gauge = "Fallback Only",
                    input = null,
                    role = DefinitionConversion.ChannelUsage.BindingRole.FALLBACK,
                ),
                DefinitionConversion.ChannelUsage.Binding(
                    gauge = "g4",
                    input = "aux",
                    role = DefinitionConversion.ChannelUsage.BindingRole.FALLBACK,
                ),
            ),
            usage.bindings,
        )
        assertEquals(
            DefinitionConversion.ChannelUsage(emptyList(), emptyList(), 0, emptyList()),
            DefinitionConversion.usage("missing", dash, gauges),
        )
        assertEquals(
            DefinitionConversion.ChannelUsage(emptyList(), emptyList(), 0, emptyList()),
            DefinitionConversion.usage("  ", dash, gauges),
        )
    }

    @Test
    fun `summary labels deleted gauges in document order and handles missing ids gracefully`() {
        val source = manifest(channel("rpm", "RPM", 1.0), channel("oldMap", "kPa", 0.1))
        val target = manifest(channel("rpm", "RPM", 1.0), channel("map", "kPa", 0.1))
        val dash = obj(
            """
            {
              "schema_version": 2,
              "name": "Dash",
              "pages": [{"id":"main","items":[
                {"gauge_ref":"g1"},
                {"gauge_ref":"id-two"},
                {"gauge_ref":"id-three"},
                {"gauge_ref":"kept-id"},
                {"gauge_ref":"unrelated"},
                {"layout":{"x":0,"y":0,"w":1,"h":1}}
              ]}]
            }
            """.trimIndent(),
        )
        val gauges = listOf(
            obj("""{"schema_version":2,"id":"g1","name":"  Named Gauge  ","data":{"channel":"oldMap"}}"""),
            obj("""{"schema_version":2,"id":"  id-two  ","name":"   ","data":{"channel":"oldMap"}}"""),
            obj("""{"schema_version":2,"id":"id-three","data":{"channel":"oldMap"}}"""),
            obj("""{"schema_version":2,"name":"No Id Gauge","data":{"channel":"oldMap"}}"""),
            obj("""{"schema_version":2,"name":"   ","data":{"channel":"oldMap"}}"""),
            obj("""{"schema_version":2,"id":"kept-id","name":"Kept Gauge","data":{"channel":"rpm"}}"""),
        )
        val plan = DefinitionConversion.plan(source, target, dash, gauges)
        val outcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf("oldMap" to DefinitionConversion.ConversionChoice.DeletedGauges),
        )

        assertEquals(1, outcome.gauges.size)
        assertEquals("kept-id", outcome.gauges.single().jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("Named Gauge", "id-two", "id-three", "No Id Gauge", "Unnamed gauge"),
            outcome.summary.deletedGauges,
        )
        assertTrue(outcome.summary.dropped.isEmpty())
        assertFalse(outcome.summary.isClean())

        val items = (outcome.dash["pages"] as JsonArray)[0].jsonObject["items"] as JsonArray
        assertEquals(3, items.size)
        assertEquals("kept-id", items[0].jsonObject["gauge_ref"]!!.jsonPrimitive.content)
        assertEquals("unrelated", items[1].jsonObject["gauge_ref"]!!.jsonPrimitive.content)
        assertFalse(items[2].jsonObject.containsKey("gauge_ref"))
    }

    @Test
    fun `summary is clean only without left unmapped, dropped or deleted gauges and stays three-arg compatible`() {
        val clean = DefinitionConversion.ConversionSummary(emptyList(), emptyList(), emptyList())
        assertTrue(clean.deletedGauges.isEmpty())
        assertTrue(clean.isClean())
        assertFalse(
            DefinitionConversion.ConversionSummary(emptyList(), listOf("map"), emptyList()).isClean(),
        )
        assertFalse(
            DefinitionConversion.ConversionSummary(emptyList(), emptyList(), listOf("map")).isClean(),
        )
        assertFalse(
            DefinitionConversion.ConversionSummary(
                emptyList(),
                emptyList(),
                emptyList(),
                listOf("Gauge"),
            ).isClean(),
        )
    }

    @Test
    fun `delete binding choice Skipped keeps gauges and strips bindings without deleting documents`() {
        val source = manifest(channel("oldMap", "kPa", 0.1))
        val target = manifest(channel("map", "kPa", 0.1))
        val dash = obj(
            """
            {"schema_version":2,"name":"Dash","pages":[
              {"id":"main","items":[{"gauge_ref":"g1","channel_override":"oldMap"}]}
            ]}
            """.trimIndent(),
        )
        val gauges = listOf(
            gauge("oldMap", """"fallbacks":["oldMap"],"""),
        )
        val plan = DefinitionConversion.plan(source, target, dash, gauges)
        val outcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf("oldMap" to DefinitionConversion.ConversionChoice.Skipped),
        )

        assertEquals(1, outcome.gauges.size)
        val data = outcome.gauges.single().jsonObject["data"]!!.jsonObject
        assertFalse(data.containsKey("channel"))
        assertFalse(data.containsKey("fallbacks"))
        val items = (outcome.dash["pages"] as JsonArray)[0].jsonObject["items"] as JsonArray
        assertEquals(1, items.size)
        assertEquals("g1", items[0].jsonObject["gauge_ref"]!!.jsonPrimitive.content)
        assertFalse(items[0].jsonObject.containsKey("channel_override"))
        assertEquals(listOf("oldMap"), outcome.summary.dropped)
        assertTrue(outcome.summary.deletedGauges.isEmpty())
        assertFalse(outcome.summary.isClean())
    }

    @Test
    fun `delete gauges cleans group members and drops groups left empty with their placement hints`() {
        val source = manifest(channel("rpm", "RPM", 1.0), channel("oldMap", "kPa", 0.1))
        val target = manifest(channel("rpm", "RPM", 1.0), channel("map", "kPa", 0.1))
        val dash = obj(
            """
            {
              "schema_version": 2,
              "name": "Grouped Dash",
              "pages": [
                {"id":"main","name":"Main","items":[
                  {"gauge_ref":"gDel","layout":{"x":0,"y":0,"w":1,"h":1},"group":"grpMixed"},
                  {"gauge_ref":"gKeep","layout":{"x":1,"y":0,"w":1,"h":1},"group":"grpMixed"},
                  {"gauge_ref":"gHint","layout":{"x":0,"y":1,"w":1,"h":1},"group":"grpOnly"}
                ]}
              ],
              "groups": [
                {"id":"grpMixed","channel":"rpm","members":[
                  {"page_id":"main","gauge_ref":"gDel"},
                  {"page_id":"main","gauge_ref":"gKeep"}
                ]},
                {"id":"grpOnly","channel":"rpm","members":[
                  {"page_id":"main","gauge_ref":"gDel"}
                ]}
              ]
            }
            """.trimIndent(),
        )
        val gauges = listOf(
            obj(
                """
                {"schema_version":2,"id":"gDel","name":"Delete Me","data":{
                  "channel":"oldMap","range":{"min":0,"max":100}},
                  "renderer":{"id":"analog-dial"}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"gKeep","name":"Keep Me","data":{
                  "channel":"rpm","range":{"min":0,"max":100}},
                  "renderer":{"id":"analog-dial"}}
                """.trimIndent(),
            ),
            obj(
                """
                {"schema_version":2,"id":"gHint","name":"Hint Gauge","data":{
                  "channel":"rpm","range":{"min":0,"max":100}},
                  "renderer":{"id":"analog-dial"}}
                """.trimIndent(),
            ),
        )
        val plan = DefinitionConversion.plan(source, target, dash, gauges)
        val outcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf("oldMap" to DefinitionConversion.ConversionChoice.DeletedGauges),
        )

        val items = (outcome.dash["pages"] as JsonArray)[0].jsonObject["items"] as JsonArray
        assertEquals(listOf("gKeep", "gHint"), items.map { it.jsonObject["gauge_ref"]!!.jsonPrimitive.content })
        assertEquals("grpMixed", items[0].jsonObject["group"]!!.jsonPrimitive.content)
        assertFalse(
            items[1].jsonObject.containsKey("group"),
            "a dropped group's hint is cleared on surviving placements",
        )

        val groups = outcome.dash["groups"] as JsonArray
        assertEquals(1, groups.size)
        val keptGroup = groups[0].jsonObject
        assertEquals("grpMixed", keptGroup["id"]!!.jsonPrimitive.content)
        val members = keptGroup["members"] as JsonArray
        assertEquals(1, members.size)
        assertEquals("main", members[0].jsonObject["page_id"]!!.jsonPrimitive.content)
        assertEquals("gKeep", members[0].jsonObject["gauge_ref"]!!.jsonPrimitive.content)

        assertTrue(outcome.summary.dropped.isEmpty())
        assertEquals(listOf("Delete Me"), outcome.summary.deletedGauges)

        val check = PastedDashboards.validate(
            buildJsonObject {
                put("kind", "gdash")
                put("format_version", 2)
                put("channels", JsonObject(emptyMap()))
                put("dash", outcome.dash)
                put("gauges", JsonArray(outcome.gauges))
            }.toString(),
        )
        assertTrue(
            check is PastedDashboards.Check.Ok,
            "converted dashboard must remain structurally valid, got $check",
        )
    }

    @Test
    fun `duplicate named gauges count separately while display labels stay non-empty and distinct`() {
        val source = manifest(channel("oldMap", "kPa", 0.1))
        val target = manifest(channel("map", "kPa", 0.1))
        val dash = obj("""{"schema_version":2,"name":"Dash","pages":[]}""")
        val gauges = listOf(
            obj("""{"schema_version":2,"id":"g1","name":"Primary One","data":{"channel":"oldMap"}}"""),
            obj("""{"schema_version":2,"id":"g2","name":"Primary One","data":{"channel":"oldMap"}}"""),
            obj("""{"schema_version":2,"id":"   ","name":"   ","data":{"channel":"oldMap"}}"""),
        )

        val usage = DefinitionConversion.usage("oldMap", dash, gauges)
        assertEquals(listOf("Primary One", "Unnamed gauge"), usage.gaugeLabels)
        assertEquals(listOf("Primary One", "Unnamed gauge"), usage.primaryGaugeNames)
        assertEquals(3, usage.primaryGaugeCount)
        assertEquals(
            listOf(
                DefinitionConversion.ChannelUsage.Binding(
                    "Primary One",
                    input = null,
                    role = DefinitionConversion.ChannelUsage.BindingRole.PRIMARY,
                ),
                DefinitionConversion.ChannelUsage.Binding(
                    "Unnamed gauge",
                    input = null,
                    role = DefinitionConversion.ChannelUsage.BindingRole.PRIMARY,
                ),
            ),
            usage.bindings,
        )

        val plan = DefinitionConversion.plan(source, target, dash, gauges)
        val outcome = DefinitionConversion.apply(
            plan,
            dash,
            gauges,
            mapOf("oldMap" to DefinitionConversion.ConversionChoice.DeletedGauges),
        )
        assertEquals(
            listOf("Primary One", "Primary One", "Unnamed gauge"),
            outcome.summary.deletedGauges,
        )
        assertTrue(outcome.summary.dropped.isEmpty())
    }
}
