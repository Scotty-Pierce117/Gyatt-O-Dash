package dev.gyattodash.app

import dev.gyattodash.decoder.Backgrounds
import dev.gyattodash.decoder.DocumentStore
import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GaugeFamilies
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.Thresholds
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The factory gauge set as it ships (issue #68): the real `.ltgauge` assets in
 * `app/src/main/assets/factory-gauges` are read by the store's own reader,
 * every one parses, validates (thresholds ascend) and adds through the
 * buffered session as one undo step; seeding is idempotent and fill-missing
 * only; read-only refusals surface from the palette and gauge-edit APIs.
 */
class FactoryPaletteStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun importedStore(): Pair<LibraryStore, File> {
        val root = tmp.newFolder("library")
        val store = LibraryStore(root)
        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)
        return store to root
    }

    private fun factorySources(): Map<String, String> {
        val dir = File(System.getProperty("factory.gauges") ?: "src/main/assets/factory-gauges")
        assertTrue("factory gauge asset directory missing: $dir", dir.isDirectory)
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".ltgauge") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue(files.isNotEmpty())
        return files.associate { it.name to it.readText(Charsets.UTF_8) }
    }

    private fun seededStore(): Pair<LibraryStore, File> {
        val (store, root) = importedStore()
        val report = store.seedFactoryGauges(factorySources())
        assertTrue("refused: ${report.refused}", report.refused.isEmpty())
        assertTrue(report.added.isNotEmpty())
        return store to root
    }

    // -- authoring quality: every shipped document through the reader ----------

    @Test
    fun `the shipped factory set is 30 to 40 valid gauges across the curated families`() {
        val sources = factorySources()
        assertTrue("roster is ${sources.size}", sources.size in 30..40)

        val (store, root) = importedStore()
        val report = store.seedFactoryGauges(sources)
        assertTrue("refused: ${report.refused}", report.refused.isEmpty())
        assertEquals(sources.size, report.added.size)
        // Seeding runs on every launch: a second pass adds nothing.
        assertTrue(store.seedFactoryGauges(sources).added.isEmpty())

        val entries = store.factoryPaletteEntries()
        assertEquals(sources.size, entries.size)
        assertTrue(entries.all { it.readOnly })
        assertTrue(store.paletteEntries().all { it.readOnly })
        assertEquals(sources.size, File(root.parentFile, "gauges/factory").listFiles()!!.size)

        // Distinct document ids and entry names.
        val docIds = entries.mapNotNull { GaugeFiles.id(it.document) }
        assertEquals(entries.size, docIds.toSet().size)
        assertEquals(entries.size, entries.map { it.name }.toSet().size)
        // Factory documents use the reserved prefix the placement/read-only
        // machinery recognises.
        assertTrue(docIds.all { it.startsWith(GaugeLibrary.FACTORY_ID_PREFIX) })

        // Every curated renderer family has at least one factory instrument.
        val renderers = entries.mapNotNull { it.rendererId }.toSet()
        assertEquals(GaugeFiles.STARTER_RENDERERS.toSet(), renderers)

        var coolantChecked = false
        for (entry in entries) {
            val doc = entry.document
            val label = "${entry.name} (${entry.id})"
            assertNull(label, GaugeFiles.problem(doc, label))
            assertEquals(label, 2, doc["schema_version"]!!.jsonPrimitive.content.toInt())
            val data = doc["data"]!!.jsonObject
            val range = data["range"]!!.jsonObject
            val min = range["min"]!!.jsonPrimitive.doubleOrNull!!
            val max = range["max"]!!.jsonPrimitive.doubleOrNull!!
            assertTrue("$label range $min..$max", min < max)

            // Thresholds ascend low_crit < low_warn < warn < crit (and are
            // finite); Thresholds.problem mirrors the model validator.
            val thresholds = Thresholds.of(data)
            assertNull("$label thresholds", Thresholds.problem(thresholds))
            for (boundary in Thresholds.BOUNDARIES) {
                val value = thresholds.get(boundary) ?: continue
                assertTrue("$label $boundary $value is outside $min..$max", value in min..max)
            }

            val channel = data["channel"]!!.jsonPrimitive.contentOrNull.orEmpty()
            val fallbacks = (data["fallbacks"] as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                .orEmpty()
            val renderer = entry.rendererId!!
            if (renderer == "label") {
                assertEquals("$label binds nothing", "", channel)
                val text = doc["style"]!!.jsonObject["label"]!!.jsonObject["text"]!!
                    .jsonPrimitive.contentOrNull.orEmpty()
                assertTrue("$label has authored text", text.isNotBlank())
            } else {
                assertTrue("$label has a channel", channel.isNotBlank())
                assertTrue("$label has fallbacks", fallbacks.isNotEmpty())
                assertTrue("$label fallbacks not blank", fallbacks.all { it.isNotBlank() })
            }

            if (renderer == "pictogram") {
                val images = doc["style"]!!.jsonObject["pictogram"]!!.jsonObject["images"]!!
                    .jsonObject
                assertEquals(
                    "$label pictogram states",
                    GaugeEdits.PICTOGRAM_STATES.toSet(),
                    images.keys,
                )
                val assetIds = doc["assets"]!!.jsonObject["images"]!!.jsonArray
                    .map { it.jsonObject["id"]!!.jsonPrimitive.content }
                    .toSet()
                assertEquals("$label pictogram assets", 5, assetIds.size)
                for ((state, idElement) in images) {
                    val id = idElement.jsonPrimitive.content
                    assertTrue("$label missing art $id for $state", id in assetIds)
                }
                for (asset in doc["assets"]!!.jsonObject["images"]!!.jsonArray) {
                    val image = asset.jsonObject
                    val id = image["id"]!!.jsonPrimitive.content
                    assertEquals("$label $id kind", "svg", image["kind"]!!.jsonPrimitive.content)
                    val svg = String(
                        java.util.Base64.getDecoder().decode(image["data"]!!.jsonPrimitive.content),
                        Charsets.UTF_8,
                    )
                    assertNull("$label svg $id", Backgrounds.validateSvg(svg))
                }
            }

            if (entry.name == "Coolant") {
                coolantChecked = true
                // The decision's worked example: low 160 °F, warn 225 °F, crit 250 °F.
                assertEquals(160.0, thresholds.lowWarn)
                assertEquals(225.0, thresholds.warn)
                assertEquals(250.0, thresholds.crit)
                assertEquals("clt", channel)
                assertEquals("°F", data["units"]!!.jsonPrimitive.contentOrNull)
            }
        }
        assertTrue("the coolant example gauge is in the set", coolantChecked)

        // A label and a pictogram both ship.
        assertTrue(entries.any { it.rendererId == "label" })
        assertTrue(entries.any { it.rendererId == "pictogram" })
    }

    @Test
    fun `every factory gauge adds through the session and discard leaves the dash byte-unchanged`() {
        val (store, root) = seededStore()
        val entry = store.entries().single()
        val dashBefore = File(root, "${entry.id}/dash.json").readBytes()
        val gaugeBefore = File(root, "${entry.id}/gauges").listFiles()!!.size

        val error = store.openEditSession(entry.id)
        assertNotNull(error)
        val factoryEntries = store.factoryPaletteEntries()
        assertTrue(factoryEntries.isNotEmpty())
        for (factory in factoryEntries) {
            val added = store.addGaugeToSession(entry.id, "page-main", factory.document)
            assertTrue(
                "${factory.name} was refused: ${(added as? DocumentStore.AddGaugeOutcome.Refused)?.message}",
                added is DocumentStore.AddGaugeOutcome.Added,
            )
            val gaugeId = (added as DocumentStore.AddGaugeOutcome.Added).gaugeId
            val placed = store.gaugeDocument(entry.id, gaugeId)
            assertNotNull("${factory.name} is not in the buffer", placed)
            // The tuned document — thresholds included — travels intact.
            assertEquals(factory.document["data"], placed!!["data"])
            assertEquals(factory.rendererId, GaugeFiles.rendererId(placed))
        }
        assertTrue(store.editSessionState(entry.id)!!.dirty)

        store.discardEditSession(entry.id)
        assertTrue(File(root, "${entry.id}/dash.json").readBytes().contentEquals(dashBefore))
        assertEquals(gaugeBefore, File(root, "${entry.id}/gauges").listFiles()!!.size)
    }

    @Test
    fun `adding a factory gauge is one undo step and its thresholds are intact`() {
        val (store, root) = seededStore()
        val entry = store.entries().single()
        val coolant = store.factoryPaletteEntries().first { it.name == "Coolant" }
        val dashBefore = File(root, "${entry.id}/dash.json").readBytes()
        val gaugeBefore = File(root, "${entry.id}/gauges").listFiles()!!.size
        assertNotNull(store.openEditSession(entry.id))

        val added = store.addGaugeToSession(entry.id, "page-main", coolant.document)
            as DocumentStore.AddGaugeOutcome.Added
        assertTrue(store.editSessionState(entry.id)!!.dirty)
        assertTrue(store.editSessionState(entry.id)!!.canUndo)
        val placed = store.gaugeDocument(entry.id, added.gaugeId)!!
        assertEquals(
            Thresholds.Values(lowWarn = 160.0, warn = 225.0, crit = 250.0),
            Thresholds.of(placed["data"]!!.jsonObject),
        )
        assertTrue(store.isFactoryGauge(added.gaugeId))

        store.undoEditSession(entry.id)
        assertNull(store.gaugeDocument(entry.id, added.gaugeId))
        assertFalse(store.editSessionState(entry.id)!!.canUndo)
        store.redoEditSession(entry.id)
        assertNotNull(store.gaugeDocument(entry.id, added.gaugeId))

        store.discardEditSession(entry.id)
        assertTrue(File(root, "${entry.id}/dash.json").readBytes().contentEquals(dashBefore))
        assertEquals(gaugeBefore, File(root, "${entry.id}/gauges").listFiles()!!.size)
    }

    @Test
    fun `a second placement of one factory gauge is re-minted read-only`() {
        val (store, _) = seededStore()
        val entry = store.entries().single()
        val coolant = store.factoryPaletteEntries().first { it.name == "Coolant" }
        assertNotNull(store.openEditSession(entry.id))

        val first = store.addGaugeToSession(entry.id, "page-main", coolant.document)
            as DocumentStore.AddGaugeOutcome.Added
        val second = store.addGaugeToSession(entry.id, "page-main", coolant.document)
            as DocumentStore.AddGaugeOutcome.Added

        assertTrue(first.gaugeId != second.gaugeId)
        assertTrue(store.isFactoryGauge(first.gaugeId))
        assertTrue(store.isFactoryGauge(second.gaugeId))
        val refused = store.setGaugeRange(entry.id, second.gaugeId, 0.0, 500.0)
        assertTrue(refused is GaugeEdits.Outcome.Refused)
        assertEquals(
            Thresholds.Values(lowWarn = 160.0, warn = 225.0, crit = 250.0),
            Thresholds.of(store.gaugeDocument(entry.id, second.gaugeId)!!["data"]!!.jsonObject),
        )
    }

    // -- read-only refusals ------------------------------------------------------

    @Test
    fun `a factory-placed gauge refuses every gauge edit at the store`() {
        val (store, root) = seededStore()
        val entry = store.entries().single()
        val coolant = store.factoryPaletteEntries().first { it.name == "Coolant" }
        assertNotNull(store.openEditSession(entry.id))
        val added = store.addGaugeToSession(entry.id, "page-main", coolant.document)
            as DocumentStore.AddGaugeOutcome.Added
        val before = store.gaugeDocument(entry.id, added.gaugeId)!!.toString()

        fun assertRefused(outcome: GaugeEdits.Outcome, what: String) {
            assertTrue("$what: expected Refused, got $outcome", outcome is GaugeEdits.Outcome.Refused)
            val message = (outcome as GaugeEdits.Outcome.Refused).message
            assertTrue("$what: $message", message.contains("read-only", ignoreCase = true))
            assertTrue("$what: $message", message.contains("Duplicate", ignoreCase = true))
        }

        assertRefused(store.setGaugeRange(entry.id, added.gaugeId, 0.0, 500.0), "range")
        assertRefused(store.setGaugeUnits(entry.id, added.gaugeId, "K"), "units")
        assertRefused(
            store.setGaugeThresholds(
                entry.id,
                added.gaugeId,
                Thresholds.Values(lowWarn = 100.0, warn = 200.0, crit = 220.0),
                null,
                null,
            ),
            "thresholds",
        )
        assertRefused(
            store.setGaugeStateColour(entry.id, added.gaugeId, "crit", "#00ff00"),
            "state colour",
        )
        assertRefused(
            store.setGaugeTypography(entry.id, added.gaugeId, GaugeEdits.Typography(size = 0.3)),
            "typography",
        )
        assertRefused(
            store.setGaugeLabelTypography(
                entry.id,
                added.gaugeId,
                GaugeEdits.LabelTypography(text = "Renamed"),
            ),
            "label",
        )
        assertRefused(
            store.setGaugePictogramImage(entry.id, added.gaugeId, "normal", null),
            "pictogram",
        )
        // Nothing moved in the buffer or on disk.
        assertEquals(before, store.gaugeDocument(entry.id, added.gaugeId)!!.toString())
        assertFalse(File(root, "${entry.id}/gauges/${added.gaugeId}.json").isFile)
    }

    @Test
    fun `palette read-only refusals surface and Duplicate forks an editable copy`() {
        val (store, _) = seededStore()
        val factory = store.factoryPaletteEntries().first { it.name == "Coolant" }
        val factoryBytes = File(store.gaugePalette.entryFile(factory.id).path).readBytes()

        val renamed = store.renamePaletteGauge(factory.id, "Renamed")
        assertTrue(renamed is GaugeLibrary.Outcome.Refused)
        assertTrue(
            (renamed as GaugeLibrary.Outcome.Refused).message.contains("Duplicate", ignoreCase = true),
        )
        val overwritten = store.saveGaugeToPalette(factory.document, "x", overwrite = factory.id)
        assertTrue(overwritten is GaugeLibrary.Outcome.Refused)
        assertFalse(store.deletePaletteGauge(factory.id))
        assertTrue(File(store.gaugePalette.entryFile(factory.id).path).readBytes().contentEquals(factoryBytes))

        val fork = store.duplicatePaletteGauge(factory.id) as GaugeLibrary.Outcome.Ok
        assertFalse(fork.entry.readOnly)
        assertEquals("Coolant copy", fork.entry.name)
        assertFalse(store.isFactoryGauge(GaugeFiles.id(fork.entry.document)!!))
        assertTrue(store.isFactoryGauge(GaugeFiles.id(factory.document)!!))
        // The fork is editable and its rename lands.
        val forkRenamed = store.renamePaletteGauge(fork.entry.id, "My Coolant")
        assertTrue(forkRenamed is GaugeLibrary.Outcome.Ok)
        assertEquals("My Coolant", (forkRenamed as GaugeLibrary.Outcome.Ok).entry.name)
        // The factory entry still stands, read-only.
        assertTrue(store.isFactoryGauge(GaugeFiles.id(factory.document)!!))
        assertEquals("Coolant", store.gaugePalette.entry(factory.id)!!.name)
    }

    @Test
    fun `the shipped factory set groups into the seven renderer families in curated order`() {
        val (store, _) = seededStore()
        val entries = store.factoryPaletteEntries()
        val sections = GaugeFamilies.sections(entries)

        // All 40 assets appear exactly once across the family sections.
        assertEquals(entries.size, sections.sumOf { it.entries.size })
        assertEquals(entries.map { it.id }.toSet(), sections.flatMap { it.entries }.map { it.id }.toSet())
        // Section order is the curated family declaration order; every family has a gauge.
        assertEquals(GaugeFamilies.SECTION_ORDER, sections.map { it.family })
        // Every row sits in the family of its own renderer id, alphabetically by name.
        for (section in sections) {
            for (entry in section.entries) {
                assertEquals(
                    "${entry.name} (${entry.rendererId})",
                    section.family,
                    GaugeFamilies.familyOfRenderer(entry.rendererId),
                )
            }
            val names = section.entries.map { it.name.lowercase() }
            assertEquals("rows in ${section.family.id} are alphabetical", names.sorted(), names)
        }
        // The shipped roster covers all fourteen renderers.
        assertEquals(
            GaugeFiles.STARTER_RENDERERS.toSet(),
            sections.flatMap { it.entries }.mapNotNull { it.rendererId }.toSet(),
        )
        // The worked-example coolant instruments sit under Bars / Circular dials / Readouts / Pictograms.
        val familyOf = sections.flatMap { s -> s.entries.map { it.name to s.family } }.toMap()
        assertEquals(dev.gyattodash.decoder.GaugeFamily.Bars, familyOf["Coolant"])
        assertEquals(dev.gyattodash.decoder.GaugeFamily.Circular, familyOf["Coolant Dial"])
        assertEquals(dev.gyattodash.decoder.GaugeFamily.Readout, familyOf["Coolant Digital"])
        assertEquals(dev.gyattodash.decoder.GaugeFamily.Pictogram, familyOf["Coolant Pictogram"])
    }

    @Test
    fun `first edit forks a factory placement into Your gauges and switches the session to the copy`() {
        val (store, root) = seededStore()
        val entry = store.entries().single()
        val coolant = store.factoryPaletteEntries().first { it.name == "Coolant" }
        val factoryFile = File(root.parentFile, "gauges/factory/${coolant.id}.json")
        val factoryBytes = factoryFile.readBytes()
        assertNotNull(store.openEditSession(entry.id))
        val added = store.addGaugeToSession(entry.id, "page-main", coolant.document)
            as DocumentStore.AddGaugeOutcome.Added
        assertEquals(GaugeFiles.id(coolant.document), added.gaugeId)
        val oldDoc = store.gaugeDocument(entry.id, added.gaugeId)!!
        // Put the factory placement in a group so the fork's membership rewrite is checked.
        assertTrue(
            store.createGroup(
                entry.id,
                "page-main",
                added.gaugeId,
                "Coolant alarm",
                "clt",
                Thresholds.Values(lowWarn = 160.0, warn = 225.0, crit = 250.0),
                emptyMap(),
                null,
            ) is dev.gyattodash.decoder.GroupEdits.Outcome.Written,
        )

        val fork = store.forkFactoryGauge(entry.id, added.gaugeId)
        assertTrue("fork: $fork", fork is FactoryForkOutcome.Forked)
        fork as FactoryForkOutcome.Forked

        // The copy is a fresh editable user entry in Your gauges.
        assertFalse(fork.entry.readOnly)
        assertEquals("Coolant copy", fork.entry.name)
        assertFalse(store.isFactoryGauge(fork.gaugeId))
        assertEquals(fork.gaugeId, GaugeFiles.id(fork.entry.document))
        assertTrue(store.isFactoryGauge(added.gaugeId))
        assertTrue(store.paletteEntries().any { it.id == fork.entry.id && !it.readOnly })
        // The placement and its group membership now point at the copy.
        assertNull(store.gaugeDocument(entry.id, added.gaugeId))
        val placed = store.gaugeDocument(entry.id, fork.gaugeId)!!
        assertEquals(fork.gaugeId, GaugeFiles.id(placed))
        assertEquals(oldDoc["data"], placed["data"])
        val state = fork.state
        assertTrue(state.dashJson.contains(fork.gaugeId))
        assertTrue(!state.dashJson.contains("\"${added.gaugeId}\""))
        assertEquals(
            "coolant-alarm",
            store.groupSection(entry.id, "page-main", fork.gaugeId)?.group?.id,
        )
        // The fork is editable through the ordinary gauge-edit path.
        val written = store.setGaugeRange(entry.id, fork.gaugeId, 0.0, 300.0)
        assertTrue("edit after fork: $written", written is GaugeEdits.Outcome.Written)

        // Factory file and palette entry are pristine; re-seed changes nothing.
        assertTrue(factoryFile.readBytes().contentEquals(factoryBytes))
        assertTrue(store.isFactoryGauge(GaugeFiles.id(coolant.document)!!))
        val report = store.seedFactoryGauges(factorySources())
        assertTrue(report.added.isEmpty())
        assertTrue(report.refused.isEmpty())
        assertTrue(factoryFile.readBytes().contentEquals(factoryBytes))
    }

    @Test
    fun `a second factory placement re-minted under the prefix forks to the same factory source`() {
        val (store, _) = seededStore()
        val entry = store.entries().single()
        val coolant = store.factoryPaletteEntries().first { it.name == "Coolant" }
        assertNotNull(store.openEditSession(entry.id))
        val first = store.addGaugeToSession(entry.id, "page-main", coolant.document)
            as DocumentStore.AddGaugeOutcome.Added
        val second = store.addGaugeToSession(entry.id, "page-main", coolant.document)
            as DocumentStore.AddGaugeOutcome.Added
        assertTrue(first.gaugeId != second.gaugeId)
        assertTrue(store.isFactoryGauge(second.gaugeId))

        val fork = store.forkFactoryGauge(entry.id, second.gaugeId)
        assertTrue("fork: $fork", fork is FactoryForkOutcome.Forked)
        fork as FactoryForkOutcome.Forked
        assertEquals("Coolant copy", fork.entry.name)
        assertFalse(store.isFactoryGauge(fork.gaugeId))
        // The first factory placement is untouched by the second's fork.
        assertTrue(store.isFactoryGauge(first.gaugeId))
        assertNotNull(store.gaugeDocument(entry.id, first.gaugeId))
        // Both placements still carry their own distinct document.
        assertEquals(GaugeFiles.id(fork.entry.document), fork.gaugeId)
        assertNull(store.gaugeDocument(entry.id, second.gaugeId))
        // The fork's first edit lands on the copy, not on the factory placement.
        assertTrue(
            store.setGaugeUnits(entry.id, fork.gaugeId, "K") is GaugeEdits.Outcome.Written,
        )
    }

    @Test
    fun `seeding again after a fork never touches the factory set or the user copy`() {
        val (store, root) = seededStore()
        val sources = factorySources()
        val factory = store.factoryPaletteEntries().first { it.name == "Coolant" }
        val fork = store.duplicatePaletteGauge(factory.id) as GaugeLibrary.Outcome.Ok
        val forkBytes = store.gaugePalette.entryFile(fork.entry.id).readBytes()
        val factoryBytes = File(store.gaugePalette.entryFile(factory.id).path).readBytes()

        // Remove one factory file to force a re-fill; the pass adds only it.
        val missing = File(root.parentFile, "gauges/factory/${factory.id}.json")
        assertTrue(missing.delete())
        val report = store.seedFactoryGauges(sources)
        assertEquals(listOf(factory.id), report.added)
        assertTrue(report.refused.isEmpty())
        assertTrue(missing.isFile)
        assertTrue(File(store.gaugePalette.entryFile(factory.id).path).readBytes().contentEquals(factoryBytes))
        assertTrue(store.gaugePalette.entryFile(fork.entry.id).readBytes().contentEquals(forkBytes))
        assertEquals("Coolant copy", store.gaugePalette.entry(fork.entry.id)!!.name)
        assertFalse(store.gaugePalette.entry(fork.entry.id)!!.readOnly)
    }
}
