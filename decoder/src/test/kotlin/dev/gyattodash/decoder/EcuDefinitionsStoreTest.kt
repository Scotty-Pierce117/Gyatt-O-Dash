package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * The definition store (Spec #98, Ticket A item 3) on a real temporary
 * directory: bundled seeding fills only what is missing, imports, downloads
 * and derived definitions coexist, bundled definitions hide rather than
 * delete, imported/derived ones delete, and listing groups family → signature.
 */
class EcuDefinitionsStoreTest {

    @TempDir
    lateinit var tmp: File

    private fun newStore(): EcuDefinitionsStore = EcuDefinitionsStore(tmp.resolve("definitions"))

    private fun ini(
        signature: String,
        blockSize: Int = 16,
        endianness: String = "little",
        body: String = "rpm = scalar, U16, 0, \"RPM\", 1, 0",
    ): String = """
        [MegaTune]
            signature = "$signature"

        [OutputChannels]
            ochBlockSize = $blockSize
            endianness = $endianness
            $body
    """.trimIndent()

    private val fomeIni = ini(
        signature = "rusEFI (FOME) 20260101.board.7",
        blockSize = 32,
        body = "rpm = scalar, U16, 0, \"RPM\", 1, 0\nmap = scalar, U16, 2, \"kPa\", 0.1, 0",
    )

    private val ms3Ini = ini(
        signature = "MS3 Format 0601.16P",
        blockSize = 512,
        endianness = "big",
        body = "rpm = scalar, U16, 0, \"RPM\", 1, 0",
    )

    private val rusefiIni = ini(signature = "rusEFI 2025062409.board.1")
    private val speeduinoIni = ini(signature = "speeduino 202501", blockSize = 139)

    private fun imported(
        store: EcuDefinitionsStore,
        text: String,
        fileName: String? = null,
        family: EcuFamily? = null,
        licence: String? = null,
        revision: Int = 1,
    ): EcuDefinition {
        val result = store.importIni(
            text = text,
            fileName = fileName,
            familyOverride = family,
            licence = licence,
            revision = revision,
        )
        assertTrue(result is EcuDefinitionsStore.InstallResult.Ok, "got $result")
        return (result as EcuDefinitionsStore.InstallResult.Ok).definition
    }

    private fun downloaded(
        store: EcuDefinitionsStore,
        text: String,
        url: String = "https://example.com/definition.ini",
        licence: String = "GPL-3.0-or-later",
        revision: Int = 1,
    ): EcuDefinition {
        val result = store.saveDownloaded(
            bytes = text.toByteArray(Charsets.UTF_8),
            sourceUrl = url,
            licence = licence,
            revision = revision,
        )
        assertTrue(result is EcuDefinitionsStore.InstallResult.Ok, "got $result")
        return (result as EcuDefinitionsStore.InstallResult.Ok).definition
    }

    @Test
    fun `importBytes decodes legacy Latin-1 degree units in an MS3 ini`() {
        val store = newStore()
        val text = ini(
            signature = "MS3 Format 0601.16P",
            blockSize = 512,
            endianness = "big",
            body = "coolant = scalar, S16, 22, \"°F\", 0.1, 0",
        )

        val result = store.importBytes(
            bytes = text.toByteArray(Charsets.ISO_8859_1),
            fileName = "ms3pro.ini",
        )

        assertTrue(result is EcuDefinitionsStore.InstallResult.Ok, "got $result")
        val definition = (result as EcuDefinitionsStore.InstallResult.Ok).definition
        assertEquals("°F", definition.channels.catalogue.single().units)
    }

    @Test
    fun `bundled speeduino seeds once, persists, and never overwrites`() {
        val store = newStore()
        val report = store.seedBundled(mapOf("speeduino.ini" to speeduinoIni))

        assertTrue(report.refused.isEmpty(), "refused: ${report.refused}")
        assertEquals(listOf("bundled-speeduino"), report.added)
        val seeded = store.definitions().single()
        assertEquals("bundled-speeduino", seeded.id)
        assertEquals(EcuFamily.SPEEDUINO, seeded.family)
        assertEquals(DefinitionProvenance.BUNDLED, seeded.provenance)
        assertEquals("GPL-2.0", seeded.licence)
        assertEquals("speeduino 202501", seeded.signature)
        assertEquals("speeduino", seeded.name)
        assertEquals(1, seeded.channelCount)
        assertFalse(seeded.hidden)

        // A fresh store over the same directory reads the persisted index.
        val reopened = newStore()
        assertEquals(listOf(seeded), reopened.definitions())
        assertEquals(seeded, reopened.definition("bundled-speeduino"))

        // Seeding again fills nothing and leaves the entry byte-for-byte equal.
        val before = File(tmp, "definitions/index.json").readText()
        val second = reopened.seedBundled(mapOf("speeduino.ini" to speeduinoIni))
        assertTrue(second.added.isEmpty())
        assertTrue(second.refused.isEmpty())
        assertEquals(listOf(seeded), reopened.definitions())
        assertEquals(before, File(tmp, "definitions/index.json").readText())
    }

    @Test
    fun `seeding skips an import or derivation that already covers the signature`() {
        val store = newStore()
        val importedDef = imported(store, speeduinoIni, fileName = "my-speeduino.ini")
        val derivedManifest = ChannelManifest(
            blockSize = 139,
            entries = listOf(ChannelEntry("rpm", EntrySource.raw, RawSpec(0, "u16"))),
            catalogue = listOf(ChannelEntry("rpm", EntrySource.raw, RawSpec(0, "u16"))),
        )
        val derivedDef = (store.deriveFromManifest(
            signature = "rusEFI (FOME) 20260101.board.7",
            manifest = derivedManifest,
        ) as EcuDefinitionsStore.InstallResult.Ok).definition

        val report = store.seedBundled(
            mapOf(
                "speeduino.ini" to speeduinoIni,
                "fome.ini" to fomeIni,
            ),
        )

        assertTrue(report.added.isEmpty(), "added: ${report.added}")
        assertEquals(listOf(importedDef, derivedDef), store.definitions())
        assertEquals(DefinitionProvenance.IMPORTED, store.definition(importedDef.id)!!.provenance)
        assertEquals(DefinitionProvenance.DERIVED, store.definition(derivedDef.id)!!.provenance)
    }

    @Test
    fun `an import after seeding coexists with the bundled definition`() {
        val store = newStore()
        store.seedBundled(mapOf("speeduino.ini" to speeduinoIni))
        val importedDef = imported(store, speeduinoIni, fileName = "speeduino.ini")

        assertEquals(2, store.definitions().size)
        assertTrue(importedDef.id.startsWith("imported-"))
        assertTrue(importedDef.id != "bundled-speeduino")
        assertEquals(DefinitionProvenance.IMPORTED, importedDef.provenance)
        assertEquals("speeduino", importedDef.name)

        // Seeding again neither replaces nor hides the user's import.
        val report = store.seedBundled(mapOf("speeduino.ini" to speeduinoIni))
        assertTrue(report.added.isEmpty())
        assertEquals(DefinitionProvenance.IMPORTED, store.definition(importedDef.id)!!.provenance)
        assertEquals(2, store.definitions().size)
    }

    @Test
    fun `importing a file detects its family, supports an override, and refuses bad input`() {
        val store = newStore()
        val importedDef = imported(store, ms3Ini, fileName = "ms3.ini", licence = "proprietary")

        assertEquals(EcuFamily.MS3, importedDef.family)
        assertEquals("MS3 Format 0601.16P", importedDef.signature)
        assertEquals("ms3", importedDef.name)
        assertEquals(DefinitionProvenance.IMPORTED, importedDef.provenance)
        assertEquals("proprietary", importedDef.licence)
        assertNull(importedDef.sourceUrl)
        assertEquals(1, importedDef.revision)
        assertEquals(listOf("rpm"), importedDef.channels.catalogue.map { it.name })
        assertEquals(512, importedDef.channels.blockSize)
        assertEquals(ByteOrder.big, importedDef.channels.byteOrder)
        assertEquals(1, importedDef.channelCount)

        // Another revision of the same signature is a second entry, not a replace.
        val revision2Result = store.importBytes(
            ms3Ini.toByteArray(Charsets.UTF_8),
            fileName = "ms3.ini",
            revision = 2,
        )
        assertTrue(revision2Result is EcuDefinitionsStore.InstallResult.Ok)
        val revision2 = (revision2Result as EcuDefinitionsStore.InstallResult.Ok).definition
        assertTrue(revision2.id != importedDef.id)
        assertEquals(listOf(importedDef, revision2), newStore().definitions())

        // Unknown signature needs an explicit family override.
        val unknown = ini(signature = "CustomECU 1.0")
        val refused = store.importIni(unknown, fileName = "custom.ini")
        assertTrue(refused is EcuDefinitionsStore.InstallResult.Refused)
        assertTrue((refused as EcuDefinitionsStore.InstallResult.Refused).message.contains("family"))
        val override = store.importIni(unknown, fileName = "custom.ini", familyOverride = EcuFamily.RUSEFI)
        assertTrue(override is EcuDefinitionsStore.InstallResult.Ok)
        assertEquals(EcuFamily.RUSEFI, (override as EcuDefinitionsStore.InstallResult.Ok).definition.family)

        // A malformed file is refused by the parser's named message.
        val broken = store.importIni("[MegaTune]\nsignature = \"x\"\n", fileName = "broken.ini")
        assertTrue(broken is EcuDefinitionsStore.InstallResult.Refused)
        assertTrue((broken as EcuDefinitionsStore.InstallResult.Refused).message.contains("OutputChannels"))
    }

    @Test
    fun `downloaded bytes keep provenance, url, licence and revision`() {
        val store = newStore()
        val first = downloaded(store, fomeIni, url = "https://example.com/fome-r1.ini", revision = 1)

        assertEquals(EcuFamily.FOME, first.family)
        assertEquals("rusEFI (FOME) 20260101.board.7", first.signature)
        assertEquals(DefinitionProvenance.DOWNLOADED, first.provenance)
        assertEquals("https://example.com/fome-r1.ini", first.sourceUrl)
        assertEquals("GPL-3.0-or-later", first.licence)
        assertEquals(1, first.revision)
        assertTrue(first.id.startsWith("downloaded-fome-"))
        assertEquals(2, first.channelCount)

        val second = downloaded(store, fomeIni, url = "https://example.com/fome-r2.ini", revision = 2)
        assertTrue(second.id != first.id)
        assertEquals(2, second.revision)
        assertEquals(2, store.definitions().size)

        // Blank provenance fields are refused rather than stored blank.
        assertTrue(
            store.saveDownloaded(fomeIni.toByteArray(), "", "GPL-3.0-or-later") is
                EcuDefinitionsStore.InstallResult.Refused,
        )
        assertTrue(
            store.saveDownloaded(fomeIni.toByteArray(), "https://example.com", " ") is
                EcuDefinitionsStore.InstallResult.Refused,
        )
    }

    @Test
    fun `deriving from a dashboard manifest creates a Derived definition`() {
        val store = newStore()
        val manifest = ChannelManifest(
            byteOrder = ByteOrder.little,
            blockSize = 10,
            entries = listOf(
                ChannelEntry("rpm", EntrySource.raw, raw = RawSpec(0, "u16"), units = "RPM"),
            ),
            catalogue = listOf(
                ChannelEntry("rpm", EntrySource.raw, raw = RawSpec(0, "u16"), units = "RPM"),
            ),
        )
        val result = store.deriveFromManifest(signature = "  Dash ECU 1.0  ", manifest = manifest)

        assertTrue(result is EcuDefinitionsStore.InstallResult.Ok)
        val derived = (result as EcuDefinitionsStore.InstallResult.Ok).definition
        assertEquals(EcuFamily.DERIVED, derived.family)
        assertEquals(DefinitionProvenance.DERIVED, derived.provenance)
        assertEquals("Dash ECU 1.0", derived.signature)
        assertEquals("Dash ECU 1.0", derived.name)
        assertEquals(manifest, derived.channels)
        assertEquals(1, derived.channelCount)
        assertEquals(1, derived.revision)
        assertTrue(derived.id.startsWith("derived-"))

        // Deriving twice never replaces the first definition.
        val again = store.deriveFromManifest(signature = "Dash ECU 1.0", manifest = manifest)
        val second = (again as EcuDefinitionsStore.InstallResult.Ok).definition
        assertTrue(second.id != derived.id)
        assertEquals(2, store.definitions().size)

        assertTrue(
            store.deriveFromManifest(signature = " ", manifest = manifest) is
                EcuDefinitionsStore.InstallResult.Refused,
        )
    }

    @Test
    fun `a derived definition is editable while other provenances refuse edits`() {
        val store = newStore()
        val manifest = ChannelManifest(blockSize = 8, entries = emptyList())
        val derived = (store.deriveFromManifest(
            signature = "Dash ECU 1.0",
            manifest = manifest,
            name = "Original name",
        ) as EcuDefinitionsStore.InstallResult.Ok).definition
        val renamed = store.renameDerived(derived.id, "  Track car  ")

        assertTrue(renamed is EcuDefinitionsStore.InstallResult.Ok, "got $renamed")
        val updated = (renamed as EcuDefinitionsStore.InstallResult.Ok).definition
        assertEquals("Track car", updated.name)
        assertEquals(EcuFamily.DERIVED, updated.family)
        assertEquals(DefinitionProvenance.DERIVED, updated.provenance)
        assertEquals("Dash ECU 1.0", updated.signature)
        assertEquals("Track car", newStore().definition(derived.id)!!.name)

        assertTrue(store.renameDerived(derived.id, " ") is EcuDefinitionsStore.InstallResult.Refused)
        assertTrue(store.renameDerived("missing", "Name") is EcuDefinitionsStore.InstallResult.Refused)
        val importedDef = imported(store, ms3Ini, fileName = "ms3.ini")
        assertTrue(store.renameDerived(importedDef.id, "Nope") is EcuDefinitionsStore.InstallResult.Refused)
    }

    @Test
    fun `bundled definitions hide instead of delete and imported or derived ones delete`() {
        val store = newStore()
        store.seedBundled(mapOf("speeduino.ini" to speeduinoIni))
        val importedDef = imported(store, ms3Ini, fileName = "ms3.ini")
        val manifest = ChannelManifest(blockSize = 8, entries = emptyList())
        val derivedDef = (store.deriveFromManifest("Derived Sig", manifest) as EcuDefinitionsStore.InstallResult.Ok).definition

        assertFalse(store.delete("bundled-speeduino"))
        assertTrue(store.hide("bundled-speeduino"))
        assertTrue(store.definition("bundled-speeduino")!!.hidden)
        assertTrue(store.definitions().none { it.id == "bundled-speeduino" })
        assertEquals(2, store.definitions().size)
        assertTrue(store.definitions(includeHidden = true).any { it.id == "bundled-speeduino" && it.hidden })

        // Re-seeding leaves the hidden tombstone alone.
        assertTrue(store.seedBundled(mapOf("speeduino.ini" to speeduinoIni)).added.isEmpty())
        assertTrue(store.definitions().none { it.id == "bundled-speeduino" })
        // Hiding is a bundled-only action.
        assertFalse(store.hide(importedDef.id))
        assertTrue(store.unhide("bundled-speeduino"))
        assertTrue(store.definitions().any { it.id == "bundled-speeduino" })

        assertTrue(store.delete(importedDef.id))
        assertTrue(store.delete(derivedDef.id))
        assertNull(store.definition(importedDef.id))
        assertNull(store.definition(derivedDef.id))
        assertEquals(listOf("bundled-speeduino"), newStore().definitions().map { it.id })
        assertFalse(store.delete("missing"))
    }

    @Test
    fun `listing groups by family then signature with revisions under one signature`() {
        val store = newStore()
        val rus1 = imported(store, rusefiIni, fileName = "rus1.ini", revision = 1)
        val rus2 = imported(store, rusefiIni, fileName = "rus2.ini", revision = 2)
        val fome = downloaded(store, fomeIni)
        val speed = imported(store, speeduinoIni, fileName = "speed.ini")
        val ms2 = imported(store, ini("MS2Extra 3.4.4"), fileName = "ms2.ini")
        val ms3 = imported(store, ms3Ini, fileName = "ms3.ini")
        val derived = (store.deriveFromManifest(
            "Custom Dashed",
            ChannelManifest(blockSize = 8, entries = emptyList()),
        ) as EcuDefinitionsStore.InstallResult.Ok).definition

        val grouped = store.listGrouped()
        assertEquals(
            listOf(
                EcuFamily.RUSEFI,
                EcuFamily.FOME,
                EcuFamily.SPEEDUINO,
                EcuFamily.MS2,
                EcuFamily.MS3,
                EcuFamily.DERIVED,
            ),
            grouped.map { it.family },
        )
        val rusGroup = grouped.first { it.family == EcuFamily.RUSEFI }.signatures.single()
        assertEquals("rusEFI 2025062409.board.1", rusGroup.signature)
        assertEquals(listOf(rus2.id, rus1.id), rusGroup.definitions.map { it.id })
        assertEquals(2, rusGroup.latest.revision)
        assertEquals("MegaSquirt MS3", grouped.first { it.family == EcuFamily.MS3 }.family.label)
        assertEquals(fome.id, grouped.first { it.family == EcuFamily.FOME }.signatures.single().definitions.single().id)
        assertEquals(speed.id, grouped.first { it.family == EcuFamily.SPEEDUINO }.signatures.single().definitions.single().id)
        assertEquals(ms2.id, grouped.first { it.family == EcuFamily.MS2 }.signatures.single().definitions.single().id)
        assertEquals(ms3.id, grouped.first { it.family == EcuFamily.MS3 }.signatures.single().definitions.single().id)
        assertEquals(derived.id, grouped.first { it.family == EcuFamily.DERIVED }.signatures.single().definitions.single().id)

        // Hiding the bundled Speeduino removes it from grouped listings by default.
        assertTrue(store.delete(speed.id))
        assertTrue(store.seedBundled(mapOf("speeduino.ini" to speeduinoIni)).added == listOf("bundled-speeduino"))
        assertTrue(store.definitions().size == 7)
        store.hide("bundled-speeduino")
        assertNull(store.listGrouped().firstOrNull { it.family == EcuFamily.SPEEDUINO })
        val withHidden = store.listGrouped(includeHidden = true)
            .first { it.family == EcuFamily.SPEEDUINO }
            .signatures.single()
            .definitions
        assertEquals(listOf("bundled-speeduino"), withHidden.map { it.id })
        assertNotNull(withHidden.firstOrNull { it.id == "bundled-speeduino" })
    }
}
