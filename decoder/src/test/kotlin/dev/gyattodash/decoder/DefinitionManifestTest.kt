package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The hosted definition manifest schema and its comparison with installed
 * definitions (Spec #98, Ticket A item 6). Fetching is Ticket B; this is only
 * text in, parsed model and "N updates available" out.
 */
class DefinitionManifestTest {

    private fun manifestText(): String = """
        {
          "schema_version": 1,
          "definitions": [
            {
              "family": "rusEFI",
              "signature": "rusEFI master.2026.06.07.proteus_f4.753206531",
              "revision": 3,
              "url": "https://rusefi.com/online/ini/rusefi/master/2026/06/07/proteus_f4/753206531.ini",
              "licence": "GPL-3.0-or-later"
            },
            {
              "family": "Speeduino",
              "signature": "speeduino 202501",
              "revision": 2,
              "url": "https://example.com/speeduino-202501-r2.ini",
              "licence": "GPL-2.0"
            },
            {
              "family": "MegaSquirt MS3",
              "signature": "MS3 Format 0601.16P",
              "revision": 1,
              "url": "https://example.com/ms3.ini",
              "licence": "proprietary"
            }
          ]
        }
    """.trimIndent()

    private fun stored(
        id: String,
        signature: String,
        revision: Int,
        family: EcuFamily = EcuFamily.SPEEDUINO,
    ): EcuDefinition = EcuDefinition(
        id = id,
        family = family,
        name = id,
        signature = signature,
        revision = revision,
        channels = ChannelManifest(blockSize = 8, entries = emptyList()),
    )

    @Test
    fun `a hosted manifest parses its schema and round trips`() {
        val manifest = DefinitionManifest.parse(manifestText())

        assertEquals(1, manifest.schemaVersion)
        assertEquals(3, manifest.definitions.size)
        val first = manifest.definitions[0]
        assertEquals(EcuFamily.RUSEFI, first.family)
        assertEquals("rusEFI master.2026.06.07.proteus_f4.753206531", first.signature)
        assertEquals(3, first.revision)
        assertEquals(
            "https://rusefi.com/online/ini/rusefi/master/2026/06/07/proteus_f4/753206531.ini",
            first.url,
        )
        assertEquals("GPL-3.0-or-later", first.licence)

        assertEquals(manifest, DefinitionManifest.parse(manifest.encode()))
    }

    @Test
    fun `a manifest without schema_version defaults to version 1`() {
        val text = """
            {"definitions":[
              {"family":"FOME","signature":"rusEFI (FOME) 1","revision":1,
               "url":"https://example.com/fome.ini","licence":"GPL-3.0-or-later"}
            ]}
        """.trimIndent()
        val manifest = DefinitionManifest.parse(text)
        assertEquals(1, manifest.schemaVersion)
        assertEquals(EcuFamily.FOME, manifest.definitions.single().family)
    }

    @Test
    fun `malformed or unsupported manifests fail with named errors`() {
        assertFailsWith<DefinitionManifestException> { DefinitionManifest.parse("not json") }
        assertFailsWith<DefinitionManifestException> { DefinitionManifest.parse("{}") }
        assertFailsWith<DefinitionManifestException> {
            DefinitionManifest.parse("""{"schema_version":2,"definitions":[]}""")
        }

        fun bad(entry: String) = assertFailsWith<DefinitionManifestException> {
            DefinitionManifest.parse("""{"schema_version":1,"definitions":[$entry]}""")
        }

        bad("""{"family":"Unknown","signature":"x","revision":1,"url":"u","licence":"l"}""")
        bad("""{"family":"Speeduino","signature":" ","revision":1,"url":"u","licence":"l"}""")
        bad("""{"family":"Speeduino","signature":"x","revision":0,"url":"u","licence":"l"}""")
        bad("""{"family":"Speeduino","signature":"x","revision":1,"url":"","licence":"l"}""")
        bad("""{"family":"Speeduino","signature":"x","revision":1,"url":"u","licence":""}""")
        bad("""{"family":"Speeduino","signature":"x","revision":1,"url":"u"}""")
    }

    @Test
    fun `comparison reports newer revisions and new signatures as updates`() {
        val manifest = DefinitionManifest.parse(manifestText())
        val stored = listOf(
            // rusEFI matches a manifest revision 3 with installed 2 -> update.
            stored("r1", "rusEFI master.2026.06.07.proteus_f4.753206531", revision = 2, family = EcuFamily.RUSEFI),
            // Speeduino already has a newer revision (3 >= 2) -> not an update.
            stored("s3", " speeduino 202501 ", revision = 3),
            // MS3 signature not installed -> new definition is an update.
        )

        val updates = manifest.updatesAvailable(stored)

        assertEquals(listOf("r1", null), updates.map { it.installedDefinitionId })
        assertEquals(
            listOf("rusEFI master.2026.06.07.proteus_f4.753206531", "MS3 Format 0601.16P"),
            updates.map { it.signature },
        )
        assertEquals(listOf(2, null), updates.map { it.installedRevision })
        assertEquals(2, manifest.updateCount(stored))
        assertEquals("2 updates available", manifest.updateLabel(stored))

        val allInstalled = stored + listOf(
            stored("r3", "rusEFI master.2026.06.07.proteus_f4.753206531", 3, EcuFamily.RUSEFI),
            stored("ms3", "ms3 format 0601.16p", 1, EcuFamily.MS3),
        )
        assertEquals(0, manifest.updateCount(allInstalled))
        assertEquals("No updates available", manifest.updateLabel(allInstalled))

        val speedOnly = DefinitionManifest.parse(
            """{"schema_version":1,"definitions":[
              {"family":"Speeduino","signature":"speeduino 202501","revision":2,
               "url":"https://example.com/s.ini","licence":"GPL-2.0"}
            ]}""",
        )
        val one = listOf(stored("old", "speeduino 202501", 1))
        assertEquals(1, speedOnly.updateCount(one))
        assertEquals("1 update available", speedOnly.updateLabel(one))
    }

    @Test
    fun `the hosted manifest shipped in the repo lists only fetchable open families`() {
        val path = System.getProperty("ecudefs.manifest") ?: "../docs/definitions/manifest.json"
        val file = java.io.File(path)
        assertTrue(file.isFile, "hosted manifest missing: ${file.absolutePath}")
        val manifest = DefinitionManifest.parse(file.readText(Charsets.UTF_8))

        assertEquals(1, manifest.schemaVersion)
        assertTrue(manifest.definitions.isNotEmpty())
        assertTrue(
            "the manifest must not list proprietary families: ${manifest.definitions.map { it.family }}",
        ) {
            manifest.definitions.all {
                it.family == EcuFamily.RUSEFI ||
                    it.family == EcuFamily.FOME ||
                    it.family == EcuFamily.SPEEDUINO
            }
        }
        assertTrue(
            manifest.definitions.all { it.url.startsWith("https://") && it.revision > 0 && it.licence.isNotBlank() },
        )
        val pinned = manifest.definitions.first { it.family == EcuFamily.RUSEFI }
        assertEquals(DefinitionCatalogue.RUSEFI_INI_SIGNATURE, pinned.signature)
        assertEquals(DefinitionCatalogue.RUSEFI_INI_URL, pinned.url)
        assertEquals(DefinitionCatalogue.RUSEFI_INI_SHA256, pinned.sha256)
    }
}
