package dev.gyattodash.app

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.EcuDefinitionsStore
import dev.gyattodash.decoder.EntryDefinitionLink
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The install rules from `docs/spec/bundle-v2.md` § Import rules, exercised
 * against a real bundle on a real (temporary) filesystem. Since ADR 0004 an
 * import thaws: the documents are the library's storage and the imported
 * bytes are the entry's Baseline.
 */
class LibraryStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** Where the store under test actually lives, set by [newStore]. */
    private lateinit var library: File

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun newStore(): LibraryStore {
        library = tmp.newFolder("library")
        return LibraryStore(library)
    }

    /** Installs a definition derived from [entryId]'s manifest and returns its id. */
    private fun activeDefinitionFor(store: LibraryStore, entryId: String): String {
        val result = store.deriveDefinition(entryId)
        assertTrue("expected a derived definition, got $result", result is EcuDefinitionsStore.InstallResult.Ok)
        return (result as EcuDefinitionsStore.InstallResult.Ok).definition.id
    }

    @Test
    fun `importing a bundle installs it and describes it`() {
        val store = newStore()
        val result = store.importText(fixtureText())

        assertTrue(result is ImportResult.Ok)
        result as ImportResult.Ok
        assertEquals(false, result.replaced)
        assertEquals("format-fixture", result.entry.id)
        assertEquals("Format Fixture", result.entry.name)
        assertEquals(1, result.entry.pages)
        assertEquals(7, result.entry.gauges)
        assertEquals(7, result.entry.instances)
        // Recorded orientation stays a bundle/source fact, not an entry lock.
        assertEquals("landscape", Bundle.parse(store.bundleText(result.entry.id)!!).orientation)

        assertEquals(1, store.entries().size)
        assertNotNull(store.load(result.entry))

        // The import thawed: documents under the entry, the imported bytes
        // untouched as the Baseline, and no legacy pair left behind.
        assertTrue(library.resolve("format-fixture/dash.json").isFile)
        assertEquals(7, library.resolve("format-fixture/gauges").listFiles()!!.size)
        assertTrue(
            library.resolve("format-fixture.baseline.gdash").readBytes()
                .contentEquals(fixtureText().toByteArray(Charsets.UTF_8)),
        )
        assertFalse(library.resolve("format-fixture.gdash").exists())
        assertFalse(library.resolve("format-fixture.overrides.json").exists())
    }

    @Test
    fun `the entry exposes the bundle's page frame aspect`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry

        // ADR 0005: the frame is a per-entry fact the app queries at load.
        assertEquals(2.1667, store.frameAspect(entry), 1e-9)
        // A fresh install has no override: matching the Baseline is the default.
        assertNull(entry.aspect)
        assertEquals(store.frameAspect(entry), store.baselineAspect(entry), 1e-9)
    }

    @Test
    fun `the frame aspect override is stored, resolved and cleared`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry

        store.setAspect(entry.id, 16.0 / 9.0)
        val overridden = store.entry(entry.id)!!
        assertEquals(16.0 / 9.0, overridden.aspect!!, 1e-9)
        // The override is what the host is handed…
        assertEquals(16.0 / 9.0, store.frameAspect(overridden), 1e-9)
        // …while the Baseline still records the authored shape.
        assertEquals(2.1667, store.baselineAspect(overridden), 1e-9)
        // Phone-side metadata only: the export re-bundles the Baseline's own
        // viewport, not the override (ADR 0005 keeps storage unchanged).
        assertEquals(
            2.1667,
            Json.parseToJsonElement(store.exportText(entry.id).text)
                .jsonObject["viewport"]!!.jsonObject["aspect"]!!.jsonPrimitive.content.toDouble(),
            1e-9,
        )

        // It persists: a fresh store over the same library reads it back.
        assertEquals(16.0 / 9.0, LibraryStore(library).entry(entry.id)!!.aspect!!, 1e-9)

        // "Match Baseline" clears it and the derivation returns.
        store.setAspect(entry.id, null)
        val cleared = store.entry(entry.id)!!
        assertNull(cleared.aspect)
        assertEquals(2.1667, store.frameAspect(cleared), 1e-9)
    }

    @Test
    fun `an aspect that cannot describe a frame is refused, not stored`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry

        for (bad in listOf(0.0, -2.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            store.setAspect(entry.id, 1.0)
            store.setAspect(entry.id, bad)
            assertNull("$bad is not a frame aspect", store.entry(entry.id)!!.aspect)
            assertEquals(2.1667, store.frameAspect(store.entry(entry.id)!!), 1e-9)
        }
    }

    @Test
    fun `a re-import prompts and the default keeps the phone's edits`() {
        val store = newStore()
        val first = store.importText(fixtureText()) as ImportResult.Ok
        store.patchDash(
            first.entry.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""",
        )

        val prompt = store.importText(fixtureText())
        assertTrue("a known id must ask, not replace", prompt is ImportResult.NeedsDecision)
        val pending = (prompt as ImportResult.NeedsDecision).pending
        assertEquals("format-fixture", pending.id)
        assertNotNull(pending.existing)

        val resolved = store.resolve(pending, ReimportChoice.KeepEdits) as ImportResult.Ok

        assertTrue("a known id is an update, not an addition", resolved.replaced)
        assertEquals(1, store.entries().size)
        assertTrue("the edit stands under the default", store.dashJson(first.entry.id)!!.contains("fuelTankLevel"))
        assertNotNull(store.load(resolved.entry))
    }

    @Test
    fun `a re-import prompt installs nothing until a choice is made`() {
        val store = newStore()
        val first = store.importText(fixtureText()) as ImportResult.Ok
        store.patchDash(
            first.entry.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""",
        )
        val dashBefore = library.resolve("format-fixture/dash.json").readBytes()
        val baselineBefore = library.resolve("format-fixture.baseline.gdash").readBytes()

        val prompt = store.importText(fixtureText())
        assertTrue(prompt is ImportResult.NeedsDecision)

        // Dismissing the dialog is the UI doing nothing; the store's state is
        // already untouched, including the index.
        assertEquals(1, store.entries().size)
        assertTrue(library.resolve("format-fixture/dash.json").readBytes().contentEquals(dashBefore))
        assertTrue(
            library.resolve("format-fixture.baseline.gdash").readBytes().contentEquals(baselineBefore),
        )
    }

    @Test
    fun `a fresh id imports without a prompt`() {
        val store = newStore()

        val result = store.importText(fixtureText())

        assertTrue("a new dashboard is not a decision", result is ImportResult.Ok)
        assertEquals(false, (result as ImportResult.Ok).replaced)
    }

    @Test
    fun `adopt replaces the documents and the baseline`() {
        val store = newStore()
        val first = store.importText(fixtureText()) as ImportResult.Ok
        store.patchDash(
            first.entry.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""",
        )
        val newer = reworkedText()

        val pending = (store.importText(newer) as ImportResult.NeedsDecision).pending
        val resolved = store.resolve(pending, ReimportChoice.Adopt) as ImportResult.Ok

        assertTrue(resolved.replaced)
        assertEquals(1, store.entries().size)
        // The edit is the thing adoption discards.
        assertFalse(store.dashJson(first.entry.id)!!.contains("fuelTankLevel"))
        assertTrue(store.dashJson(first.entry.id)!!.contains("Re-exported Fixture"))
        assertTrue(
            library.resolve("format-fixture.baseline.gdash").readBytes()
                .contentEquals(newer.toByteArray(Charsets.UTF_8)),
        )
    }

    @Test
    fun `keep both adds a separate entry and leaves the original alone`() {
        val store = newStore()
        val first = store.importText(fixtureText()) as ImportResult.Ok
        store.patchDash(
            first.entry.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""",
        )

        val pending = (store.importText(reworkedText()) as ImportResult.NeedsDecision).pending
        val resolved = store.resolve(pending, ReimportChoice.KeepBoth) as ImportResult.Ok

        assertEquals(false, resolved.replaced)
        assertEquals("format-fixture-2", resolved.entry.id)
        assertEquals(2, store.entries().size)
        // The original keeps its edits.
        assertTrue(store.dashJson(first.entry.id)!!.contains("fuelTankLevel"))
        // The new entry stands on the new bundle, with no inherited settings.
        assertTrue(store.dashJson(resolved.entry.id)!!.contains("Re-exported Fixture"))
        assertEquals("landscape", Bundle.parse(store.bundleText(resolved.entry.id)!!).orientation)
        assertNotNull(store.load(store.entry(first.entry.id)!!))
        assertNotNull(store.load(store.entry(resolved.entry.id)!!))
    }

    @Test
    fun `an old per-entry orientation value in the index is ignored`() {
        val store = newStore()
        val imported = (store.importText(noViewportText("landscape")) as ImportResult.Ok).entry
        // A library written before the Orientation setting carried a phone-side
        // per-entry lock. It is stale metadata now: recorded orientation comes
        // from the Baseline/source facts and no migration rewrites the index.
        val index = library.resolve("index.json")
        val root = Json.parseToJsonElement(index.readText()).jsonObject
        val entries = (root["entries"] as JsonArray).map { element ->
            val obj = element.jsonObject
            if (obj["id"]?.jsonPrimitive?.contentOrNull == imported.id) {
                JsonObject(obj + ("orientation" to JsonPrimitive("portrait")))
            } else {
                element
            }
        }
        index.writeText(JsonObject(root + ("entries" to JsonArray(entries))).toString())

        val reread = LibraryStore(library)
        val entry = reread.entry(imported.id)!!
        // The recorded orientation is the Baseline fact; the stale lock is ignored.
        assertEquals("landscape", reread.recordedOrientation(entry))
        // The stale per-entry lock must not shape the recorded-orientation fallback.
        assertEquals(19.5 / 9.0, reread.baselineAspect(entry), 1e-9)
        // Export keeps writing the Baseline's own hint, not the stale value.
        assertEquals("landscape", Bundle.parse(reread.exportText(entry.id).text).orientation)
    }

    @Test
    fun `recorded orientation comes from the Baseline or cloned manifest facts`() {
        val store = newStore()
        val imported = (store.importText(fixtureText()) as ImportResult.Ok).entry
        assertEquals("landscape", store.recordedOrientation(imported))

        val portrait = (store.importText(noViewportText("portrait").replace(
            "\"format-fixture\"",
            "\"portrait-dash\"",
        )) as ImportResult.Ok).entry
        assertEquals("portrait", store.recordedOrientation(portrait))

        val definitionId = activeDefinitionFor(store, imported.id)
        val created = (store.create("Phone Dash", definitionId) as CreateResult.Ok).entry
        assertEquals("sensor", store.recordedOrientation(created))
    }

    @Test
    fun `the aspect override survives a re-import and a split starts clear`() {
        val store = newStore()
        val first = store.importText(fixtureText()) as ImportResult.Ok
        store.setAspect(first.entry.id, 1.0)

        // The prompt already carries the phone's settings…
        val pending = (store.importText(reworkedText()) as ImportResult.NeedsDecision).pending
        assertEquals(1.0, pending.existing!!.aspect!!, 1e-9)

        // …the default keeps them…
        val kept = store.resolve(pending, ReimportChoice.KeepEdits) as ImportResult.Ok
        assertEquals(1.0, store.entry(kept.entry.id)!!.aspect!!, 1e-9)
        assertEquals(1.0, store.frameAspect(store.entry(kept.entry.id)!!), 1e-9)

        // …adopting keeps them too (the documents are what it replaces)…
        val again = (store.importText(fixtureText()) as ImportResult.NeedsDecision).pending
        val adopted = store.resolve(again, ReimportChoice.Adopt) as ImportResult.Ok
        assertEquals(1.0, store.entry(adopted.entry.id)!!.aspect!!, 1e-9)

        // …and a split is a new entry on the new bundle: no inherited override.
        val both = (store.importText(reworkedText()) as ImportResult.NeedsDecision).pending
        val split = store.resolve(both, ReimportChoice.KeepBoth) as ImportResult.Ok
        assertNull(store.entry(split.entry.id)!!.aspect)
        assertEquals(1.0, store.entry(first.entry.id)!!.aspect!!, 1e-9)
    }

    @Test
    fun `a re-export discards the cached render`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val thumb = store.thumbFile(entry.id)
        thumb.parentFile!!.mkdirs()
        thumb.writeText("stale")
        assertNotNull(store.thumbnail(entry.id))

        val pending = (store.importText(fixtureText()) as ImportResult.NeedsDecision).pending
        store.resolve(pending, ReimportChoice.KeepEdits)

        assertNull("a stale thumbnail would show the old dashboard", store.thumbnail(entry.id))
    }

    @Test
    fun `a file that is not a bundle is refused and changes nothing`() {
        val store = newStore()
        for (text in listOf("", "not json", "{}", """{"kind":"ltdashbundle"}""")) {
            val result = store.importText(text)
            assertTrue("accepted '$text'", result is ImportResult.Failed)
        }
        assertEquals(0, store.entries().size)
    }

    @Test
    fun `a v1 bundle is refused with the re-export message`() {
        val store = newStore()
        val v1 = fixtureText()
            .replaceFirst("\"kind\": \"gdash\"", "\"kind\": \"gydash\"")
            .replaceFirst("\"format_version\": 2", "\"format_version\": 1")
            .replaceFirst("\"min_reader\": 2", "\"min_reader\": 1")

        val result = store.importText(v1)

        assertTrue(result is ImportResult.Failed)
        assertEquals(
            "This is a v1 `.gydash` bundle. Re-export it from LibreTune as a `.gdash` v2 bundle.",
            (result as ImportResult.Failed).message,
        )
        assertEquals(0, store.entries().size)
    }

    @Test
    fun `a dangling gauge reference is refused`() {
        val store = newStore()
        val broken = fixtureText().replaceFirst("\"fixture-tach\"", "\"fixture-missing\"")
        val result = store.importText(broken)
        assertTrue(result is ImportResult.Failed)
        val failure = result as ImportResult.Failed
        assertTrue(failure.message, failure.message.contains("fixture-missing"))
        assertEquals(0, store.entries().size)
    }

    @Test
    fun `creating a from-scratch dashboard clones the active definition channels and starts empty`() {
        val store = newStore()
        val donor = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val definitionId = activeDefinitionFor(store, donor.id)

        val result = store.create("Phone Dash", definitionId)
        assertTrue(result is CreateResult.Ok)
        val entry = (result as CreateResult.Ok).entry

        assertEquals("phone-dash", entry.id)
        assertEquals("Phone Dash", entry.name)
        // One empty page, no gauges, no instances.
        assertEquals(1, entry.pages)
        assertEquals(0, entry.gauges)
        assertEquals(0, entry.instances)
        // A definition carries no dashboard hint; a fresh entry's manifest starts sensor.
        assertEquals("sensor", Bundle.parse(store.bundleText(entry.id)!!).orientation)
        assertEquals(donor.signature, entry.signature)
        // The entry records the active definition link it cloned.
        assertEquals(EntryDefinitionLink(definitionId, 1), entry.definitionLink)

        // ADR 0004: no Baseline; the clone is the decode contract.
        assertFalse(store.hasBaseline(entry.id))
        assertFalse(library.resolve("phone-dash.baseline.gdash").exists())
        assertTrue(library.resolve("phone-dash/dash.json").isFile)
        assertTrue(library.resolve("phone-dash/channels.json").isFile)
        assertEquals(0, library.resolve("phone-dash/gauges").listFiles()!!.size)

        assertEquals(2, store.entries().size)
        assertNotNull(store.load(entry))
        assertTrue(store.bundleText(entry.id)!!.contains("\"channels\""))
    }

    @Test
    fun `a created dashboard exports and imports cleanly into a fresh library`() {
        val store = newStore()
        val donor = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val definitionId = activeDefinitionFor(store, donor.id)
        val created = (store.create("Phone Dash", definitionId) as CreateResult.Ok).entry

        val file = store.export(created.id).file
        val bundle = Bundle.parse(file.readText())
        assertEquals("phone-dash", bundle.dashboardId)
        // An empty authored dash is a valid bundle with an empty closure.
        assertEquals(0, bundle.gaugesJson.size)
        assertEquals(0, bundle.channels.entries.size)

        val fresh = LibraryStore(tmp.newFolder("fresh"))
        val reimported = fresh.importText(file.readText())
        assertTrue(reimported is ImportResult.Ok)
        val entry = (reimported as ImportResult.Ok).entry
        assertEquals("phone-dash", entry.id)
        assertEquals(1, entry.pages)
        assertEquals(0, entry.gauges)
        assertTrue("an imported copy gains a Baseline", fresh.hasBaseline(entry.id))
        assertNotNull(fresh.load(entry))
    }

    @Test
    fun `creating refuses a blank name and requires an active definition`() {
        val store = newStore()
        val donor = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val definitionId = activeDefinitionFor(store, donor.id)
        assertTrue(store.create("   ", definitionId) is CreateResult.Failed)

        assertTrue(store.create("First", definitionId) is CreateResult.Ok)
        val refused = store.create("Second", null)
        assertTrue(refused is CreateResult.Failed)
        assertEquals(ActiveDefinition.NONE_MESSAGE, (refused as CreateResult.Failed).message)
        // An entry id is not a definition id: a stale/missing active id refuses too.
        val wrong = store.create("Second", donor.id)
        assertTrue(wrong is CreateResult.Failed)
        assertEquals(ActiveDefinition.NONE_MESSAGE, (wrong as CreateResult.Failed).message)
        assertEquals(2, store.entries().size)
    }

    @Test
    fun `creating clones a stored definition with no imported dashboard in the library`() {
        val store = newStore()
        val ini = """
            [MegaTune]
                signature = "rusEFI 2025062409.2025.06.26.epicECU.2089451084"

            [OutputChannels]
                ochBlockSize = 32
                rpm = scalar, U16, 0, "RPM", 1, 0
        """.trimIndent()
        val installed = store.definitions.importIni(ini, fileName = "demo.ini")
        assertTrue("expected installed definition, got $installed", installed is EcuDefinitionsStore.InstallResult.Ok)
        val definition = (installed as EcuDefinitionsStore.InstallResult.Ok).definition
        assertTrue(store.entries().isEmpty())

        val result = store.create("Phone Dash", definition.id)
        assertTrue("expected created, got $result", result is CreateResult.Ok)
        val entry = (result as CreateResult.Ok).entry
        assertEquals(definition.signature, entry.signature)
        assertEquals(EntryDefinitionLink(definition.id, definition.revision), entry.definitionLink)
        assertEquals(listOf(entry.id), store.entries().map { it.id })
        assertNotNull(store.load(entry))
    }

    @Test
    fun `creating with no active definition refuses and writes nothing`() {
        val store = newStore()
        val refused = store.create("Phone Dash", null)
        assertTrue(refused is CreateResult.Failed)
        assertEquals(ActiveDefinition.NONE_MESSAGE, (refused as CreateResult.Failed).message)
        assertTrue(store.entries().isEmpty())
        assertFalse(library.resolve("phone-dash").exists())
    }

    @Test
    fun `the last-used mark survives a reload`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        assertNull("a fresh library remembers nothing", store.lastUsed())

        store.markOpened(entry.id)
        assertEquals(entry.id, store.lastUsed()?.id)

        // The mark lives in the index, not in memory: the next launch reads it
        // back. It is read-only bookkeeping — the app opens on the library
        // whatever it says (issue #46).
        assertEquals(entry.id, LibraryStore(library).lastUsed()?.id)
    }

    @Test
    fun `opening another dashboard moves the last-used mark`() {
        val store = newStore()
        val donor = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val definitionId = activeDefinitionFor(store, donor.id)
        val created = (store.create("Phone Dash", definitionId) as CreateResult.Ok).entry

        store.markOpened(donor.id)
        assertEquals(donor.id, store.lastUsed()?.id)

        store.markOpened(created.id)
        assertEquals(created.id, store.lastUsed()?.id)
        // The mark moved; it was not duplicated, and a fresh reader agrees.
        assertEquals(created.id, LibraryStore(library).lastUsed()?.id)
    }

    @Test
    fun `a corrupt index does not brick the library`() {
        val root = tmp.newFolder("corrupt")
        root.resolve("index.json").writeText("{ this is not json")
        val store = LibraryStore(root)

        assertEquals(0, store.entries().size)
        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)
        assertEquals(1, store.entries().size)
    }

    @Test
    fun `a corrupt index is rebuilt from the documents, not opened empty`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.setAspect(entry.id, 1.0)
        store.markOpened(entry.id)
        // A torn write, or the disk's last gasp: the index is gone, the
        // documents are not.
        library.resolve("index.json").writeText("""{"entries":[{"id":"format-fixture","name":""")

        val reopened = LibraryStore(library)
        val recovered = reopened.entries().single()

        // Every fact the documents carry is back; the entry is not lost.
        assertEquals(entry.id, recovered.id)
        assertEquals("Format Fixture", recovered.name)
        assertEquals(7, recovered.gauges)
        assertEquals(7, recovered.instances)
        // The phone-owned frame-aspect override is durable entry data in the
        // layout file (Spec #112), so an index rebuild keeps it; the recorded
        // frame still comes back from the Baseline.
        assertEquals(2.1667, reopened.baselineAspect(recovered), 1e-9)
        assertEquals(1.0, recovered.aspect!!, 1e-9)
        assertEquals(1.0, reopened.frameAspect(recovered), 1e-9)
        // The rebuilt index was written back, so the library is whole again.
        assertTrue(library.resolve("index.json").readText().contains("\"format-fixture\""))
        assertNotNull(reopened.load(recovered))
    }

    @Test
    fun `a legacy library with no index is visible after the migration`() {
        val root = tmp.newFolder("legacy-no-index")
        root.resolve("format-fixture.gdash").writeText(fixtureText())
        val store = LibraryStore(root)

        assertEquals("format-fixture", store.entries().single().id)
        assertEquals(listOf("format-fixture"), store.migrate().migrated)

        // The documents are the truth: the migrated entry is listed even
        // though no index.json has ever existed.
        val entry = store.entries().single()
        assertEquals("format-fixture", entry.id)
        assertEquals("Format Fixture", entry.name)
        assertEquals(7, entry.gauges)
        assertEquals("landscape", Bundle.parse(store.bundleText(entry.id)!!).orientation)
        assertNotNull(store.load(entry))
        // Opening records the last-used mark, which writes the index.
        store.markOpened(entry.id)
        assertEquals(entry.id, LibraryStore(root).lastUsed()?.id)
    }

    @Test
    fun `an entry with an unreadable document is listed and refuses to open`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        library.resolve("${entry.id}/dash.json").writeText("""{"name":"Torn","pages":[""")

        // The library must not hide the entry: it still exists, and re-import
        // is the repair.
        assertEquals(listOf(entry.id), store.entries().map { it.id })
        val opened = store.open(entry.id)
        assertTrue("a torn document must not render its Baseline", opened is OpenResult.Unreadable)
        val failure = opened as OpenResult.Unreadable
        assertTrue(failure.message, failure.message.contains("could not be read"))
    }

    @Test
    fun `an interrupted thaw is repaired instead of prompted`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        // An import that died mid-thaw: one gauge document is empty, another
        // never landed.
        library.resolve("${entry.id}/gauges/fixture-tach.json").writeText("")
        library.resolve("${entry.id}/gauges/fixture-boost.json").delete()

        val again = store.importText(fixtureText())

        // A document set that can never render is not "keep my edits": the
        // fresh thaw path repairs it from the bundle the user picked.
        assertTrue("a torn document set is not a decision", again is ImportResult.Ok)
        again as ImportResult.Ok
        assertTrue(again.replaced)
        assertEquals(7, library.resolve("${entry.id}/gauges").listFiles()!!.size)
        assertTrue(store.open(entry.id) is OpenResult.Ready)
    }

    @Test
    fun `an entry whose documents are gone is treated as absent`() {
        val root = tmp.newFolder("gone")
        val store = LibraryStore(root)
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.markOpened(entry.id)
        assertTrue(store.lastUsed()?.id == entry.id)

        // A clean-break upgrade in one act: the documents disappear while
        // the index still lists the entry as last-used.
        assertTrue(root.resolve("${entry.id}/dash.json").delete())

        assertEquals(0, store.entries().size)
        assertNull("last-used must not auto-open into a dead screen", store.lastUsed())

        // Re-importing the id heals the entry in place.
        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)
        assertEquals(1, store.entries().size)
        assertNotNull(store.load(store.entry(entry.id)!!))
    }

    @Test
    fun `a migrated library is adopted at migrate`() {
        val root = tmp.newFolder("legacy")
        // The frozen-bundle era on disk: a bundle plus its sidecar, no index.
        root.resolve("format-fixture.gdash").writeText(fixtureText())
        root.resolve("format-fixture.overrides.json").writeText(
            """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""",
        )
        val store = LibraryStore(root)

        val report = store.migrate()

        assertEquals(listOf("format-fixture"), report.migrated)
        // The patches are in the document now; the legacy files are gone.
        assertFalse(root.resolve("format-fixture.gdash").exists())
        assertFalse(root.resolve("format-fixture.overrides.json").exists())
        val dash = store.dashJson("format-fixture")!!
        assertTrue(dash.contains("\"channel_override\""))
        assertTrue(dash.contains("fuelTankLevel"))
        // The entry survives in the index and renders from the documents; a
        // re-import now asks first (ADR 0004).
        val prompt = store.importText(fixtureText())
        assertTrue(prompt is ImportResult.NeedsDecision)
        store.resolve((prompt as ImportResult.NeedsDecision).pending, ReimportChoice.KeepEdits)
        assertEquals(1, store.entries().size)
        assertNotNull(store.load(store.entry("format-fixture")!!))
    }

    @Test
    fun `a re-import lets the documents stand and swaps the baseline`() {
        val store = newStore()
        val first = store.importText(fixtureText()) as ImportResult.Ok
        store.patchDash(
            first.entry.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""",
        )
        val baseline = library.resolve("format-fixture.baseline.gdash")
        val newer = reworkedText()

        val pending = (store.importText(newer) as ImportResult.NeedsDecision).pending
        assertTrue(store.resolve(pending, ReimportChoice.KeepEdits) is ImportResult.Ok)

        // The edit survives: the documents stand; only the Baseline moved.
        assertTrue(store.dashJson(first.entry.id)!!.contains("fuelTankLevel"))
        assertTrue(
            baseline.readBytes().contentEquals(newer.toByteArray(Charsets.UTF_8)),
        )
    }

    @Test
    fun `export writes the re-bundled documents and the edit travels`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.patchDash(
            entry.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""",
        )

        val file = store.export(entry.id).file

        assertTrue(file.isFile)
        assertEquals("format-fixture.gdash", file.name)
        val bundle = Bundle.parse(file.readText())
        assertEquals("format-fixture", bundle.dashboardId)
        // The remap's catalogue entry is in the recomputed closure.
        assertTrue(bundle.channels.entries.any { it.name == "fuelTankLevel" })
        assertTrue(bundle.channels.entries.none { it.name == "RPMValue" })
        // The exporter is this app at this build's version.
        assertTrue(file.readText().contains("\"app\":\"Gyatt-O-Dash\""))
        assertTrue(file.readText().contains("\"version\":\"${BuildConfig.VERSION_NAME}\""))
    }

    @Test
    fun `an unresolvable override exports and is named in the report`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        // The z31-nb bug in miniature: an instance remapped to a channel the
        // INI does not publish. It must land, not refuse the export.
        store.patchDash(
            entry.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"preview"}}}}""",
        )

        val outcome = store.export(entry.id)

        assertTrue(outcome.file.isFile)
        val bundle = Bundle.parse(outcome.file.readText())
        assertTrue(
            "entries: ${bundle.channels.entries.map { it.name }}",
            bundle.channels.entries.none { it.name.equals("preview", ignoreCase = true) },
        )
        assertEquals(listOf("preview"), outcome.unresolved.map { it.channel })
        // The instance still travels, so the gauge renders unbound on the phone.
        assertTrue(outcome.file.readText().contains("\"preview\""))
    }

    @Test
    fun `the save flow takes the export text and writes no intermediate file`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.patchDash(
            entry.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"preview"}}}}""",
        )

        // Issue #56: Export streams this text into the document the user picked,
        // so producing it must not leave a copy under dashboards/exports/.
        val exported = store.exportText(entry.id)

        assertEquals(entry.id, Bundle.parse(exported.text).dashboardId)
        assertEquals(listOf("preview"), exported.unresolved.map { it.channel })
        assertFalse(store.exportFile(entry.id).exists())
    }

    // -- share and rename (issue #57) -------------------------------------------

    @Test
    fun `the share route writes the export file where the FileProvider can reach it`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.patchDash(
            entry.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"preview"}}}}""",
        )

        // Issue #57: Share sends the store's own copy — the concrete file
        // #56's save path deliberately does not write — and its suggested name
        // is the dashboard id, exactly as the picker's default is.
        val shared = store.export(entry.id)

        assertTrue(shared.file.isFile)
        assertEquals(library.resolve("exports/${entry.id}.gdash"), shared.file)
        assertEquals("${entry.id}.gdash", shared.file.name)
        // #55 unchanged: the file lands and the binding it could not resolve is
        // named, not fatal; the gauge still travels.
        assertEquals(listOf("preview"), shared.unresolved.map { it.channel })
        val bundle = Bundle.parse(shared.file.readText())
        assertEquals(entry.id, bundle.dashboardId)
        assertTrue(bundle.channels.entries.none { it.name.equals("preview", ignoreCase = true) })
        assertTrue(shared.file.readText().contains("\"preview\""))
        // The save route and the share route land the same bundle, so they
        // report the same skips.
        assertEquals(store.exportText(entry.id).unresolved, shared.unresolved)
        // Writing the share copy does not disturb the entry's documents.
        assertNotNull(store.load(entry))
    }

    @Test
    fun `renaming writes the document first and the index follows`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry

        val result = store.rename(entry.id, "  Highway Dash  ")

        assertTrue(result is RenameResult.Ok)
        val renamed = (result as RenameResult.Ok).entry
        assertEquals("Highway Dash", renamed.name)
        // Identity is the bundle's dashboard_id and does not move with the
        // name: the documents stay where they are.
        assertEquals(entry.id, renamed.id)
        // Everything else on the record survives — counts, phone settings,
        // signature, import stamp.
        assertEquals(entry.pages, renamed.pages)
        assertEquals(entry.gauges, renamed.gauges)
        assertEquals(entry.instances, renamed.instances)
        assertEquals(entry.signature, renamed.signature)
        assertEquals(entry.importedAt, renamed.importedAt)

        // The dash document is the source of truth...
        val dash = Json.parseToJsonElement(
            library.resolve("${entry.id}/dash.json").readText(),
        ).jsonObject
        assertEquals("Highway Dash", dash["name"]!!.jsonPrimitive.content)
        // ...and a fresh reader takes the name from the index the rename just
        // wrote, not from this store's memory.
        assertEquals("Highway Dash", LibraryStore(library).entry(entry.id)!!.name)
        // The Baseline is what was imported; a rename does not rewrite it.
        assertTrue(
            library.resolve("${entry.id}.baseline.gdash").readText()
                .contains("\"Format Fixture\""),
        )
    }

    @Test
    fun `the export carries the new name`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.rename(entry.id, "Highway Dash")

        val exported = Bundle.parse(store.export(entry.id).file.readText())

        val dash = Json.parseToJsonElement(exported.dashJson!!).jsonObject
        assertEquals("Highway Dash", dash["name"]!!.jsonPrimitive.content)
        // The name is metadata; identity is still the bundle's id, so a desktop
        // import lands in place rather than as a new dashboard.
        assertEquals(entry.id, exported.dashboardId)
    }

    @Test
    fun `a blank or over-long rename is refused and nothing is written`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val dashBefore = library.resolve("${entry.id}/dash.json").readText()
        val indexBefore = library.resolve("index.json").readText()

        for (refused in listOf("", "   ", "n".repeat(MAX_DASHBOARD_NAME_LENGTH + 1))) {
            assertTrue(
                "accepted ${refused.length} characters",
                store.rename(entry.id, refused) is RenameResult.Failed,
            )
        }

        assertEquals("a refused rename must not touch the document",
            dashBefore, library.resolve("${entry.id}/dash.json").readText())
        assertEquals("a refused rename must not touch the index",
            indexBefore, library.resolve("index.json").readText())
        assertEquals(entry.name, store.entry(entry.id)!!.name)
        // The cap is a limit, not an error: the maximum is accepted.
        assertTrue(
            store.rename(entry.id, "n".repeat(MAX_DASHBOARD_NAME_LENGTH)) is RenameResult.Ok,
        )
    }

    @Test
    fun `the library re-sorts by name after a rename, from-scratch entries included`() {
        val store = newStore()
        val imported = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val definitionId = activeDefinitionFor(store, imported.id)
        val created = (store.create("Zeppelin", definitionId) as CreateResult.Ok).entry
        assertEquals(
            listOf("Format Fixture", "Zeppelin"),
            store.entries().map { it.name },
        )

        // A from-scratch entry renames identically: its dash document carries
        // the authored name, and that is what is rewritten.
        val result = store.rename(created.id, "Aardvark")
        assertEquals("Aardvark", (result as RenameResult.Ok).entry.name)
        val dash = Json.parseToJsonElement(
            library.resolve("${created.id}/dash.json").readText(),
        ).jsonObject
        assertEquals("Aardvark", dash["name"]!!.jsonPrimitive.content)

        // The library sorts by name, so the rename is also a re-order.
        assertEquals(
            listOf("Aardvark", "Format Fixture"),
            store.entries().map { it.name },
        )
        // And the renamed entry's export carries the name it was given.
        val exported = Bundle.parse(store.exportText(created.id).text)
        val exportedDash = Json.parseToJsonElement(exported.dashJson!!).jsonObject
        assertEquals("Aardvark", exportedDash["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a rename whose index write fails still reports that the document wrote`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry

        // Make the index write fail while leaving the index readable-as-rebuilt:
        // replace index.json with a non-empty directory so the atomic replace
        // cannot land.
        val index = library.resolve("index.json")
        index.delete()
        index.mkdirs()
        File(index, "blocker").writeText("in the way")

        val result = store.rename(entry.id, "Highway Dash")

        assertTrue("expected an honest failure, got $result", result is RenameResult.Failed)
        val message = (result as RenameResult.Failed).message
        assertTrue(message, message.contains("document was renamed"))
        assertTrue(message, message.contains("Highway Dash"))
        assertTrue(message, message.contains("index"))
        // The document really did rename; the error must not claim otherwise.
        val dash = Json.parseToJsonElement(
            library.resolve("${entry.id}/dash.json").readText(),
        ).jsonObject
        assertEquals("Highway Dash", dash["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun `concurrent index writers never drop each other's updates`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val definitionId = activeDefinitionFor(store, entry.id)
        val second = (store.create("Second", definitionId) as CreateResult.Ok).entry

        val workers = 3
        val iterations = 80
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(workers)
        val tasks = listOf(
            Runnable {
                start.await()
                repeat(iterations) { store.setAspect(entry.id, 1.5) }
            },
            Runnable {
                start.await()
                repeat(iterations) { store.setAspect(second.id, 2.0) }
            },
            Runnable {
                start.await()
                repeat(iterations) { store.markOpened(second.id) }
            },
        )
        tasks.forEach { pool.submit(it) }
        start.countDown()
        pool.shutdown()
        assertTrue("concurrent writers did not finish", pool.awaitTermination(30, TimeUnit.SECONDS))

        val reread = LibraryStore(library)
        val first = reread.entry(entry.id)!!
        assertEquals(1.5, first.aspect!!, 1e-9)
        assertEquals(second.id, reread.lastUsed()?.id)
        assertEquals(2.0, reread.entry(second.id)!!.aspect!!, 1e-9)
        assertEquals("Second", reread.entry(second.id)!!.name)
    }

    @Test
    fun `a no-session reset preserves the renamed document name`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.rename(entry.id, "Highway Dash")
        store.patchDash(
            entry.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""",
        )
        val baseline = Json.parseToJsonElement(
            library.resolve("${entry.id}.baseline.gdash").readText(),
        ).jsonObject["dash"]!!.jsonObject

        assertTrue(store.resetToBaseline(entry.id))

        val dash = Json.parseToJsonElement(
            library.resolve("${entry.id}/dash.json").readText(),
        ).jsonObject
        assertEquals("Highway Dash", dash["name"]!!.jsonPrimitive.content)
        // Everything else came from the Baseline (the remap is gone).
        assertEquals(
            baseline["pages"].toString(),
            dash["pages"].toString(),
        )
    }

    // -- always fit / index compatibility (issue #84) ---------------------------

    @Test
    fun `an old index carrying a scale key still loads and new entries omit it`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val index = library.resolve("index.json")
        val before = index.readText()
        assertFalse(before.contains("\"scale\""))
        assertFalse("no per-entry orientation lock is written: $before", before.contains("\"orientation\""))

        // The pre-overhaul index wrote the retired Fill/Fit switch per entry.
        val legacy = before.replaceFirst(
            "\"instances\": 7",
            "\"instances\": 7,\n            \"scale\": \"fit\"",
        )
        assertTrue("the index format changed; update this fixture", legacy != before)
        index.writeText(legacy)

        val reread = LibraryStore(library)
        val loaded = reread.entry(entry.id)
        assertNotNull(loaded)
        assertEquals(entry.name, loaded!!.name)
        assertNotNull(reread.load(loaded))
    }

    // -- duplicate (issue #84) --------------------------------------------------

    @Test
    fun `duplicate copies live documents and the re-identified baseline independently`() {
        val store = newStore()
        val source = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.setAspect(source.id, 1.5)

        val result = store.duplicate(source.id)
        assertTrue("expected a copy, got $result", result is DuplicateResult.Ok)
        val copy = (result as DuplicateResult.Ok).entry

        assertEquals(2, store.entries().size)
        assertNotEquals(source.id, copy.id)
        assertEquals("Format Fixture copy", copy.name)
        assertEquals(1.5, copy.aspect!!, 1e-9)
        assertEquals(7, copy.gauges)

        val sourceDash = Json.parseToJsonElement(
            library.resolve("${source.id}/dash.json").readText(),
        ).jsonObject
        val copyDash = Json.parseToJsonElement(
            library.resolve("${copy.id}/dash.json").readText(),
        ).jsonObject
        assertEquals("Format Fixture", sourceDash["name"]!!.jsonPrimitive.content)
        assertEquals("Format Fixture copy", copyDash["name"]!!.jsonPrimitive.content)
        assertEquals("everything else in the dash is copied", sourceDash - "name", copyDash - "name")

        // Gauge documents are byte-for-byte copies, in the new entry's folder.
        val sourceGauges = library.resolve("${source.id}/gauges").listFiles()!!.sortedBy { it.name }
        val copyGauges = library.resolve("${copy.id}/gauges").listFiles()!!.sortedBy { it.name }
        assertEquals(sourceGauges.map { it.name }, copyGauges.map { it.name })
        sourceGauges.zip(copyGauges).forEach { (from, to) ->
            assertTrue("gauge ${from.name}", from.readBytes().contentEquals(to.readBytes()))
        }

        // The Baseline lands under the new id and its dashboard_id maps to it;
        // the source Baseline stays byte-untouched.
        val sourceBaseline = Json.parseToJsonElement(
            library.resolve("${source.id}.baseline.gdash").readText(),
        ).jsonObject
        val copyBaseline = Json.parseToJsonElement(
            library.resolve("${copy.id}.baseline.gdash").readText(),
        ).jsonObject
        assertEquals(source.id, sourceBaseline["dashboard_id"]!!.jsonPrimitive.content)
        assertEquals(copy.id, copyBaseline["dashboard_id"]!!.jsonPrimitive.content)
        assertEquals(
            "the Baseline is copied with only its identity remapped",
            sourceBaseline - "dashboard_id",
            copyBaseline - "dashboard_id",
        )
        assertEquals(copy.id, Bundle.parse(store.exportText(copy.id).text).dashboardId)

        // Editing one entry never reaches the other.
        store.patchDash(
            source.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""",
        )
        assertTrue(store.dashJson(source.id)!!.contains("fuelTankLevel"))
        assertFalse(store.dashJson(copy.id)!!.contains("fuelTankLevel"))
        store.patchDash(
            copy.id,
            """{"pages":{"page-main":{"fixture-tach":{"channel":"preview"}}}}""",
        )
        assertFalse(store.dashJson(source.id)!!.contains("\"preview\""))
        assertTrue(store.dashJson(copy.id)!!.contains("\"preview\""))

        // Reset on the copy works against its own Baseline and keeps its name.
        assertTrue(store.resetToBaseline(copy.id))
        val reset = Json.parseToJsonElement(store.dashJson(copy.id)!!).jsonObject
        assertEquals("Format Fixture copy", reset["name"]!!.jsonPrimitive.content)
        assertFalse(store.dashJson(copy.id)!!.contains("\"preview\""))
    }

    @Test
    fun `duplicate of an authored entry clones channels and manifest with no baseline`() {
        val store = newStore()
        val donor = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val definitionId = activeDefinitionFor(store, donor.id)
        val created = (store.create("Phone Dash", definitionId) as CreateResult.Ok).entry

        val result = store.duplicate(created.id)
        assertTrue("expected a copy, got $result", result is DuplicateResult.Ok)
        val copy = (result as DuplicateResult.Ok).entry

        assertNotEquals(created.id, copy.id)
        assertEquals("Phone Dash copy", copy.name)
        assertEquals(1, copy.pages)
        assertEquals(0, copy.gauges)
        assertFalse(store.hasBaseline(copy.id))
        assertFalse(library.resolve("${copy.id}.baseline.gdash").exists())
        assertTrue(
            library.resolve("${copy.id}/channels.json").readBytes()
                .contentEquals(library.resolve("${created.id}/channels.json").readBytes()),
        )
        assertTrue(
            library.resolve("${copy.id}/manifest.json").readBytes()
                .contentEquals(library.resolve("${created.id}/manifest.json").readBytes()),
        )
        assertEquals(0, library.resolve("${copy.id}/gauges").listFiles()!!.size)
        assertNotNull(store.load(copy))
        assertEquals(copy.id, Bundle.parse(store.exportText(copy.id).text).dashboardId)

        // Independent entries: renaming the copy leaves the source name alone.
        assertTrue(store.rename(copy.id, "Weekend Dash") is RenameResult.Ok)
        assertEquals("Phone Dash", store.entry(created.id)!!.name)
        assertEquals("Weekend Dash", store.entry(copy.id)!!.name)
    }

    @Test
    fun `duplicate collision naming and name cap are safe`() {
        val store = newStore()
        val source = (store.importText(fixtureText()) as ImportResult.Ok).entry

        val first = (store.duplicate(source.id) as DuplicateResult.Ok).entry
        val second = (store.duplicate(source.id) as DuplicateResult.Ok).entry
        assertEquals("Format Fixture copy", first.name)
        assertEquals("Format Fixture copy 2", second.name)
        assertNotEquals(first.id, second.id)
        assertEquals(3, store.entries().size)

        // A maximum-length name stays inside the cap when copied.
        val longName = "n".repeat(MAX_DASHBOARD_NAME_LENGTH)
        assertTrue(store.rename(source.id, longName) is RenameResult.Ok)
        val longCopy = (store.duplicate(source.id) as DuplicateResult.Ok).entry
        assertTrue(longCopy.name.length <= MAX_DASHBOARD_NAME_LENGTH)
        assertTrue(longCopy.name.endsWith(" copy"))
        assertTrue(longCopy.name.trim().isNotEmpty())
    }

    @Test
    fun `duplicating a missing dashboard fails by name`() {
        val store = newStore()
        val refused = store.duplicate("not-here")
        assertTrue(refused is DuplicateResult.Failed)
        assertTrue((refused as DuplicateResult.Failed).message.contains("not in the library"))
    }

    // -- delete with undo (issue #84) -------------------------------------------

    @Test
    fun `delete moves every live file to trash and restore returns the same entry and bytes`() {
        val store = newStore()
        val source = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.setAspect(source.id, 1.5)
        store.markOpened(source.id)
        val dashBefore = library.resolve("${source.id}/dash.json").readBytes()
        val baselineBefore = library.resolve("${source.id}.baseline.gdash").readBytes()
        val gaugesBefore = library.resolve("${source.id}/gauges").listFiles()!!
            .associate { it.name to it.readBytes() }
        val thumb = store.thumbFile(source.id)
        thumb.parentFile!!.mkdirs()
        thumb.writeBytes("thumb-bytes".toByteArray())
        val export = store.export(source.id).file
        assertTrue(export.isFile)

        val deleted = store.deleteForUndo(source.id)
        assertTrue("expected deleted, got $deleted", deleted is DeleteResult.Ok)
        val token = (deleted as DeleteResult.Ok).token

        assertEquals(0, store.entries().size)
        assertNull(store.entry(source.id))
        assertNull(store.lastUsed())
        assertFalse(library.resolve(source.id).exists())
        assertFalse(library.resolve("${source.id}.baseline.gdash").exists())
        assertFalse(library.resolve("${source.id}.gdash").exists())
        assertFalse(library.resolve("${source.id}.overrides.json").exists())
        assertFalse(thumb.exists())
        assertFalse(export.exists())
        assertFalse(library.resolve("index.json").readText().contains("\"${source.id}\""))
        assertTrue(library.resolve(".trash/$token").isDirectory)

        val restoredResult = store.restoreDeleted(token)
        assertTrue("expected restored, got $restoredResult", restoredResult is RestoreResult.Ok)
        val restored = (restoredResult as RestoreResult.Ok).entry
        assertEquals(source.id, restored.id)
        assertEquals(source.name, restored.name)
        assertEquals(1.5, restored.aspect!!, 1e-9)
        assertEquals(source.importedAt, restored.importedAt)
        assertEquals(listOf(source.id), store.entries().map { it.id })
        assertEquals(source.id, store.lastUsed()?.id)
        assertTrue(dashBefore.contentEquals(library.resolve("${source.id}/dash.json").readBytes()))
        assertTrue(
            baselineBefore.contentEquals(
                library.resolve("${source.id}.baseline.gdash").readBytes(),
            ),
        )
        val gaugesAfter = library.resolve("${source.id}/gauges").listFiles()!!
            .associate { it.name to it.readBytes() }
        assertEquals(gaugesBefore.keys, gaugesAfter.keys)
        gaugesBefore.forEach { (name, bytes) ->
            assertTrue(name, bytes.contentEquals(gaugesAfter[name]))
        }
        assertTrue(thumb.readBytes().contentEquals("thumb-bytes".toByteArray()))
        assertNotNull(store.load(restored))
        assertFalse(library.resolve(".trash/$token").exists())

        // An already restored or unknown token fails cleanly.
        assertTrue(store.restoreDeleted(token) is RestoreResult.Failed)
        assertTrue(store.restoreDeleted("not-a-token") is RestoreResult.Failed)
        assertTrue(store.restoreDeleted("../escape") is RestoreResult.Failed)
    }

    @Test
    fun `delete and restore of an authored entry keeps its cloned channels and manifest`() {
        val store = newStore()
        val donor = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val definitionId = activeDefinitionFor(store, donor.id)
        val created = (store.create("Phone Dash", definitionId) as CreateResult.Ok).entry
        val channelsBefore = library.resolve("${created.id}/channels.json").readBytes()
        val manifestBefore = library.resolve("${created.id}/manifest.json").readBytes()

        val token = (store.deleteForUndo(created.id) as DeleteResult.Ok).token
        assertFalse(library.resolve(created.id).exists())
        assertEquals(1, store.entries().size)

        val restored = store.restoreDeleted(token)
        assertTrue("expected restored, got $restored", restored is RestoreResult.Ok)
        assertEquals(created.id, (restored as RestoreResult.Ok).entry.id)
        assertTrue(
            channelsBefore.contentEquals(library.resolve("${created.id}/channels.json").readBytes()),
        )
        assertTrue(
            manifestBefore.contentEquals(library.resolve("${created.id}/manifest.json").readBytes()),
        )
        assertNotNull(store.load(restored.entry))
        assertEquals(2, store.entries().size)
    }

    @Test
    fun `restore refuses to overwrite a new dashboard with the same id`() {
        val store = newStore()
        val source = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val token = (store.deleteForUndo(source.id) as DeleteResult.Ok).token

        // Deleting removes the documents, so the same bundle imports freshly.
        val reimported = store.importText(fixtureText())
        assertTrue(reimported is ImportResult.Ok)
        val newDash = library.resolve("${source.id}/dash.json").readBytes()

        val refused = store.restoreDeleted(token)
        assertTrue("expected refusal, got $refused", refused is RestoreResult.Failed)
        assertTrue((refused as RestoreResult.Failed).message.contains("already"))
        assertTrue(
            "the newer dashboard's document must not be overwritten",
            newDash.contentEquals(library.resolve("${source.id}/dash.json").readBytes()),
        )
        assertEquals(1, store.entries().size)
        assertTrue("the deleted copy stays recoverable in trash", library.resolve(".trash/$token").isDirectory)
    }

    @Test
    fun `stale trash from a committed delete is swept on store init`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val token = (store.deleteForUndo(entry.id) as DeleteResult.Ok).token
        assertTrue(library.resolve(".trash/$token").isDirectory)

        val reopened = LibraryStore(library)
        assertEquals(0, reopened.entries().size)
        assertFalse(library.resolve(".trash/$token").exists())
        assertTrue(reopened.restoreDeleted(token) is RestoreResult.Failed)
    }

    @Test
    fun `crash sweeps can be deferred from init to sweepAtLaunch`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val token = (store.deleteForUndo(entry.id) as DeleteResult.Ok).token
        assertTrue(library.resolve(".trash/$token").isDirectory)

        // MainActivity constructs the store off the main thread's sweeps and
        // runs sweepAtLaunch in prepareLibrary before any read (issue #107).
        val deferred = LibraryStore(library, sweepOnInit = false)
        assertTrue(library.resolve(".trash/$token").isDirectory)
        deferred.sweepAtLaunch()
        assertFalse(library.resolve(".trash/$token").exists())
        assertEquals(0, deferred.entries().size)
        // Idempotent if the launch preparation runs again.
        deferred.sweepAtLaunch()
        assertEquals(0, deferred.entries().size)
    }

    @Test
    fun `an interrupted delete is restored from trash on store init`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val indexBefore = library.resolve("index.json").readText()
        val dashBefore = library.resolve("${entry.id}/dash.json").readBytes()

        val token = (store.deleteForUndo(entry.id) as DeleteResult.Ok).token
        // Simulate a crash after the files moved but before the index write
        // landed: the index still lists the entry while its files are trashed.
        library.resolve("index.json").writeText(indexBefore)

        val reopened = LibraryStore(library)
        assertEquals(listOf(entry.id), reopened.entries().map { it.id })
        assertTrue(library.resolve("${entry.id}/dash.json").isFile)
        assertTrue(library.resolve("${entry.id}.baseline.gdash").isFile)
        assertTrue(dashBefore.contentEquals(library.resolve("${entry.id}/dash.json").readBytes()))
        assertFalse(library.resolve(".trash/$token").exists())
        assertNotNull(reopened.load(reopened.entry(entry.id)!!))
    }

    @Test
    fun `deleting a missing dashboard fails by name`() {
        val store = newStore()
        val refused = store.deleteForUndo("not-here")
        assertTrue(refused is DeleteResult.Failed)
        assertTrue((refused as DeleteResult.Failed).message.contains("not in the library"))
    }

    /** The fixture with its viewport removed and its recorded orientation set. */
    private fun noViewportText(orientation: String): String {
        val root = Json.parseToJsonElement(fixtureText()).jsonObject
        val fields = root.toMutableMap()
        fields.remove("viewport")
        fields["orientation"] = JsonPrimitive(orientation)
        return JsonObject(fields).toString()
    }

    /**
     * A later export of the same dashboard: renamed, so the tests can tell the
     * old documents from the new bundle's. Keeps every field the reader needs.
     */
    private fun reworkedText(): String {
        val root = Json.parseToJsonElement(fixtureText()).jsonObject
        val dash = root.getValue("dash").jsonObject
        val gauges = (root["gauges"] as JsonArray).map { element ->
            val gauge = element.jsonObject
            if (gauge["id"]?.jsonPrimitive?.contentOrNull != "fixture-tach") {
                element
            } else {
                JsonObject(gauge + ("name" to JsonPrimitive("Re-exported tach")))
            }
        }
        return JsonObject(
            buildMap {
                putAll(root)
                put("dash", JsonObject(dash + ("name" to JsonPrimitive("Re-exported Fixture"))))
                put("gauges", JsonArray(gauges))
            },
        ).toString()
    }
}
