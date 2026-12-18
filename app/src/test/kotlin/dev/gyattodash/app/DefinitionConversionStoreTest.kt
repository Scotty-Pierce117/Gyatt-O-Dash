package dev.gyattodash.app

import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.DefinitionConversion
import dev.gyattodash.decoder.DocumentStore
import dev.gyattodash.decoder.EcuDefinitionsStore
import dev.gyattodash.decoder.EcuFamily
import dev.gyattodash.decoder.EntryDefinitionLink
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Spec #98 Ticket D conversion at the store seam: planning reads the dashboard
 * snapshot, applying stages a new entry against the active definition's frozen
 * snapshot, suggests and collision-resolves the converted name, and leaves the
 * original entry, its snapshot and its definition link untouched.
 */
class DefinitionConversionStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var library: File

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private val fixtureSignature = "rusEFI 2025062409.2025.06.26.epicECU.2089451084"

    private fun newStore(): LibraryStore {
        library = tmp.newFolder("library")
        return LibraryStore(library)
    }

    private fun ini(signature: String, blockSize: Int, body: String): String = """
        [MegaTune]
            signature = "$signature"

        [OutputChannels]
            ochBlockSize = $blockSize
            endianness = "little"
            $body
    """.trimIndent()

    private fun install(
        store: LibraryStore,
        signature: String,
        blockSize: Int = 64,
        body: String = "rpm = scalar, U16, 0, \"RPM\", 1, 0",
    ): dev.gyattodash.decoder.EcuDefinition {
        val result = store.definitions.importIni(
            ini(signature, blockSize, body),
            fileName = "definition.ini",
        )
        assertTrue("expected install, got $result", result is EcuDefinitionsStore.InstallResult.Ok)
        return (result as EcuDefinitionsStore.InstallResult.Ok).definition
    }

    private fun targetBody(): String = listOf(
        "coolant = scalar, S16, 12, \"deg C\", 0.01, 0",
        "rpmvalue = scalar, U16, 4, \"RPM\", 1, 0",
        "MAPValue = scalar, U16, 30, \"kPa\", 0.02, 0",
        "VETrim = scalar, U16, 40, \"%\", 1, 0",
        "clt = scalar, S16, 44, \"deg C\", 0.1, 0",
    ).joinToString("\n")

    private fun source(store: LibraryStore): Pair<String, ImportResult.Ok> {
        val sourceDef = install(store, fixtureSignature, blockSize = 64)
        val imported = store.importText(fixtureText()) as ImportResult.Ok
        assertEquals(sourceDef.id, imported.entry.definitionId)
        return sourceDef.id to imported
    }

    private fun gaugeData(newEntry: LibraryStore, id: String): Map<String, String?> {
        val bundle = Bundle.parse(newEntry.bundleText(id)!!)
        return bundle.gaugesJson.associate { text ->
            val gauge = Json.parseToJsonElement(text).jsonObject
            val gaugeId = gauge["id"]!!.jsonPrimitive.content
            val data = gauge["data"]!!.jsonObject
            gaugeId to (data["channel"] as? JsonPrimitive)?.contentOrNull
        }
    }

    @Test
    fun `conversion plan auto-maps exact and case-insensitive names, flags scale changes and suggests a name`() {
        val store = newStore()
        val (sourceId, imported) = source(store)
        val target = install(
            store,
            "rusEFI 2026.target.board.1",
            body = targetBody(),
        )

        val result = store.conversionPlan(imported.entry.id, target.id)

        assertTrue("got $result", result is ConversionPlanResult.Ok)
        val ok = result as ConversionPlanResult.Ok
        assertEquals(target, ok.target)
        assertEquals("Format Fixture (converted)", ok.suggestedName)
        assertEquals(
            listOf("coolant", "RPMValue"),
            ok.plan.autoMatched.map { it.source },
        )
        assertEquals(
            listOf(
                DefinitionConversion.MatchKind.EXACT,
                DefinitionConversion.MatchKind.CASE_INSENSITIVE,
            ),
            ok.plan.autoMatched.map { it.kind },
        )
        val mapRow = ok.plan.unmatched.first { it.source == "MAPValue" }
        assertTrue(mapRow.requiresConfirmation)
        assertEquals("MAPValue", mapRow.flaggedTarget)
        assertTrue(mapRow.diff!!.scaleDiffers)
        assertFalse(mapRow.diff!!.unitsDiffer)
        assertTrue(ok.plan.unmatched.any { it.source == "wbo0_hasFault" && !it.requiresConfirmation })

        // Nothing changed by planning: the original still links its own definition.
        assertEquals(sourceId, store.entry(imported.entry.id)!!.definitionId)
    }

    @Test
    fun `apply stages a converted entry against the active snapshot and keeps the original untouched`() {
        val store = newStore()
        val (sourceId, imported) = source(store)
        val target = install(store, "rusEFI 2026.target.board.1", body = targetBody())
        val originalId = imported.entry.id
        val baselineBefore = library.resolve("$originalId.baseline.gdash").readBytes()
        val dashBefore = library.resolve("$originalId/dash.json").readBytes()
        val gaugeFilesBefore = library.resolve("$originalId/gauges").listFiles()!!.sortedBy { it.name }
            .associate { it.name to it.readBytes() }
        val snapshotBefore = Bundle.parse(store.bundleText(originalId)!!).channels

        val result = store.convert(
            originalId,
            target.id,
            mapOf(
                "MAPValue" to DefinitionConversion.ConversionChoice.Mapped("MAPValue"),
                "egoCorrectionForVeAnalyze" to
                    DefinitionConversion.ConversionChoice.Mapped("VETrim"),
                "sd_present" to DefinitionConversion.ConversionChoice.Skipped,
                "wbo0_hasFault" to DefinitionConversion.ConversionChoice.LeftUnmapped,
            ),
        )

        assertTrue("got $result", result is ConvertResult.Ok)
        val ok = result as ConvertResult.Ok
        val converted = ok.entry
        assertEquals("format-fixture-converted", converted.id)
        assertEquals("Format Fixture (converted)", converted.name)
        assertEquals(EntryDefinitionLink(target.id, target.revision), converted.definitionLink)
        assertEquals(target.signature, converted.signature)
        assertTrue(store.entries().any { it.id == converted.id })

        // The converted entry's decode contract is the active definition's frozen clone.
        val convertedBundle = Bundle.parse(store.bundleText(converted.id)!!)
        assertEquals(target.channels, convertedBundle.channels)
        val convertedDash = store.dashJson(converted.id)!!.let { Json.parseToJsonElement(it).jsonObject }
        assertEquals("Format Fixture (converted)", convertedDash["name"]!!.jsonPrimitive.content)
        assertFalse(File(library, "${converted.id}.baseline.gdash").exists())
        assertTrue(File(library, "${converted.id}/channels.json").isFile)
        assertTrue(File(library, "${converted.id}/manifest.json").isFile)

        // Mapped, dropped and left-unmapped bindings land in the gauge documents as chosen.
        val data = gaugeData(store, converted.id)
        assertEquals("coolant", data["fixture-coolant"])
        assertEquals("rpmvalue", data["fixture-tach"])
        assertEquals("MAPValue", data["fixture-boost"])
        assertEquals("VETrim", data["fixture-trim"])
        assertNull(data["fixture-sd-lamp"])
        assertTrue(
            "a skipped primary binding must be dropped, not written as an empty string",
            convertedBundle.gaugesJson.none { it.contains("\"channel\":\"\"") },
        )
        assertEquals("wbo0_hasFault", data["fixture-wb-fault-lamp"])
        assertEquals("VBatt", data["fixture-battery-lamp"])
        // Left-unmapped bindings render unbound against the active definition.
        val unresolved = DefinitionConversion.unresolvedChannels(
            convertedBundle.channels,
            convertedDash,
            convertedBundle.gaugesJson.map { Json.parseToJsonElement(it).jsonObject },
        )
        assertTrue(unresolved.contains("wbo0_hasFault"))
        assertTrue(unresolved.contains("VBatt"))

        val mappedBySource = ok.summary.mapped.associate { it.source to it.target }
        assertEquals("coolant", mappedBySource["coolant"])
        assertEquals("rpmvalue", mappedBySource["RPMValue"])
        assertEquals("MAPValue", mappedBySource["MAPValue"])
        assertEquals("VETrim", mappedBySource["egoCorrectionForVeAnalyze"])
        assertEquals(setOf("wbo0_hasFault", "VBatt"), ok.summary.leftUnmapped.toSet())
        assertEquals(listOf("sd_present"), ok.summary.dropped)

        // The original entry, its snapshot, its files and its link are untouched.
        val original = store.entry(originalId)!!
        assertEquals("Format Fixture", original.name)
        assertEquals(EntryDefinitionLink(sourceId, 1), original.definitionLink)
        assertTrue(library.resolve("$originalId.baseline.gdash").readBytes().contentEquals(baselineBefore))
        assertTrue(library.resolve("$originalId/dash.json").readBytes().contentEquals(dashBefore))
        val gaugeFilesAfter = library.resolve("$originalId/gauges").listFiles()!!.sortedBy { it.name }
            .associate { it.name to it.readBytes() }
        assertEquals(gaugeFilesBefore.keys, gaugeFilesAfter.keys)
        for ((name, bytes) in gaugeFilesBefore) {
            assertTrue(name, bytes.contentEquals(gaugeFilesAfter[name]))
        }
        assertEquals(snapshotBefore, Bundle.parse(store.bundleText(originalId)!!).channels)

        // A second conversion never overwrites the first: the next suggestion is numbered.
        val second = store.convert(originalId, target.id, emptyMap()) as ConvertResult.Ok
        assertEquals("format-fixture-converted-2", second.entry.id)
        assertEquals("Format Fixture (converted 2)", second.entry.name)
        assertEquals("Format Fixture (converted)", store.entry("format-fixture-converted")!!.name)
    }

    @Test
    fun `creating a derived definition from the dashboard warning never changes the active definition`() {
        val store = newStore()
        // No stored definition matches this signature, so the warning offers
        // Create definition from this dashboard.
        val imported = store.importText(fixtureText()) as ImportResult.Ok
        assertNull(imported.entry.definitionId)
        val captured = store.definitions.importIni(
            ini("speeduino 202501", blockSize = 16, body = "rpm = scalar, U16, 0, \"RPM\", 1, 0"),
            fileName = "speeduino.ini",
        ) as EcuDefinitionsStore.InstallResult.Ok
        val active = captured.definition
        val settingsBefore = Settings(activeDefinitionId = active.id)
        assertTrue(
            DefinitionWarnings.canDeriveFromDashboard(
                imported.entry,
                store.definitions.definitions(includeHidden = true),
            ),
        )

        val outcome = DefinitionConversionActions.createDerivedFromDashboard(
            entryId = imported.entry.id,
            store = store,
            settings = settingsBefore,
        )

        assertNotNull(outcome.definition)
        assertEquals(EcuFamily.DERIVED, outcome.definition!!.family)
        assertEquals(fixtureSignature, outcome.definition!!.signature)
        assertEquals(active.id, outcome.settings.activeDefinitionId)
        assertTrue(outcome.message.contains("Created definition"))
        assertTrue(outcome.message.contains("Settings"))
    }

    @Test
    fun `conversion without an active definition refuses with the active-definition prompt`() {
        val store = newStore()
        val (_, imported) = source(store)
        assertTrue(
            store.conversionPlan(imported.entry.id, null) is ConversionPlanResult.Refused,
        )
        val missing = store.conversionPlan(imported.entry.id, "nope")
        assertTrue(missing is ConversionPlanResult.Refused)
        assertTrue((missing as ConversionPlanResult.Refused).message.contains("active ECU definition"))

        val failed = store.convert(imported.entry.id, null, emptyMap())
        assertTrue(failed is ConvertResult.Failed)
        assertNull(store.entry("format-fixture-converted"))
    }

    @Test
    fun `conversion plan carries the live dash and gauge snapshot and reloads after document edits`() {
        val store = newStore()
        val (_, imported) = source(store)
        val target = install(store, "rusEFI 2026.target.board.1", body = targetBody())
        val entryId = imported.entry.id

        val before = store.conversionPlan(entryId, target.id) as ConversionPlanResult.Ok
        assertEquals(
            Json.parseToJsonElement(store.dashJson(entryId)!!).jsonObject,
            before.dash,
        )
        assertEquals(
            store.gaugeJsonTexts(entryId).map { Json.parseToJsonElement(it).jsonObject },
            before.gauges,
        )
        assertEquals(Bundle.parse(store.bundleText(entryId)!!).channels, before.sourceManifest)
        assertEquals(0, DefinitionConversion.usage("zzBrandNew", before.dash, before.gauges).primaryGaugeCount)

        assertNotNull(store.openEditSession(entryId))
        val liveDash = before.dash
        val pageId = (liveDash["pages"] as JsonArray)[0].jsonObject["id"]!!.jsonPrimitive.content
        val extraGauge = Json.parseToJsonElement(
            """
            {"schema_version":2,"id":"extra-gauge","name":"Extra Gauge","data":{
              "channel":"zzBrandNew","range":{"min":0,"max":100}},
              "renderer":{"id":"analog-dial"}}
            """.trimIndent(),
        ).jsonObject
        val added = store.addGaugeToSession(entryId, pageId, extraGauge)
        assertTrue("expected add, got $added", added is DocumentStore.AddGaugeOutcome.Added)
        assertTrue(store.saveEditSession(entryId))

        val after = store.conversionPlan(entryId, target.id) as ConversionPlanResult.Ok
        assertTrue("live plan sees the newly bound unmatched channel", after.plan.unmatched.any { it.source == "zzBrandNew" })
        assertTrue(after.gauges.any { it["id"]?.jsonPrimitive?.content == "extra-gauge" })
        assertEquals(before.gauges.size + 1, after.gauges.size)
        assertEquals(
            Json.parseToJsonElement(store.dashJson(entryId)!!).jsonObject,
            after.dash,
        )
        assertEquals(
            store.gaugeJsonTexts(entryId).map { Json.parseToJsonElement(it).jsonObject },
            after.gauges,
        )

        val liveUsage = DefinitionConversion.usage("zzBrandNew", after.dash, after.gauges)
        assertEquals(1, liveUsage.primaryGaugeCount)
        assertEquals(listOf("Extra Gauge"), liveUsage.primaryGaugeNames)
    }
}
