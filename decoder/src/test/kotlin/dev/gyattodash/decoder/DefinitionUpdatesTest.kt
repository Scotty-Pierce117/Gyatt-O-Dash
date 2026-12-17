package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * Manual update checks and the badge state (Spec #98, Ticket B items 5 and 8):
 * a hosted manifest fetched on demand through the network seam, compared with
 * the installed signatures/revisions, and the last-checked snapshot kept for
 * offline viewing.
 */
class DefinitionUpdatesTest {

    @TempDir
    lateinit var tmp: File

    private fun store(): DefinitionUpdateStore = DefinitionUpdateStore(tmp.resolve("definitions"))

    private fun stored(
        id: String,
        signature: String,
        revision: Int = 1,
        family: EcuFamily = DefinitionMatching.detectFamily(signature) ?: EcuFamily.RUSEFI,
    ): EcuDefinition = EcuDefinition(
        id = id,
        family = family,
        name = id,
        signature = signature,
        revision = revision,
        channels = ChannelManifest(blockSize = 8, entries = emptyList()),
    )

    private class FakeFetcher(
        val result: DefinitionFetchResult,
    ) : DefinitionFetcher {
        var calls = 0
        override fun fetch(
            url: String,
            onProgress: (Long, Long) -> Unit,
            isCancelled: () -> Boolean,
        ): DefinitionFetchResult {
            calls++
            return result
        }
    }

    private val manifestJson = """
        {
          "schema_version": 1,
          "definitions": [
            {
              "family": "rusEFI",
              "signature": "rusEFI master.2026.12.16.proteus_f4.3987388026",
              "revision": 2,
              "url": "https://example.com/rusefi-r2.ini",
              "licence": "GPL-3.0-or-later",
              "sha256": "ABCDEF"
            },
            {
              "family": "Speeduino",
              "signature": "speeduino 202501",
              "revision": 1,
              "url": "https://example.com/speeduino.ini",
              "licence": "GPL-2.0"
            },
            {
              "family": "FOME",
              "signature": "rusEFI (FOME) master.2026.12.15.proteus_f4.982284827",
              "revision": 1,
              "url": "https://example.com/fome.ini",
              "licence": "GPL-3.0-or-later"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `a status compares the manifest and marks per-row updates`() {
        val manifest = DefinitionManifest.parse(manifestJson)
        val rusefi = stored("rus1", "rusEFI master.2026.12.16.proteus_f4.3987388026", revision = 1)
        val speeduino = stored("speed1", "speeduino 202501", revision = 1, family = EcuFamily.SPEEDUINO)

        val status = DefinitionUpdates.status(
            manifest,
            lastCheckedAt = "2026-12-17T10:15:00Z",
            stored = listOf(rusefi, speeduino),
        )

        assertEquals(2, status.updates.size)
        assertEquals("2 updates available", status.label)
        assertTrue(status.hasUpdates)
        assertEquals("2026-12-17T10:15:00Z", status.lastCheckedAt)
        val row = DefinitionUpdates.rowUpdate(rusefi, status)
        assertNotNull(row)
        assertEquals(2, row.revision)
        assertEquals("https://example.com/rusefi-r2.ini", row.url)
        assertEquals("abcdef", row.sha256)
        assertEquals(rusefi.id, row.installedDefinitionId)
        // Speeduino is current at revision 1, so it has no row badge; FOME is
        // counted as a new definition with no installed row to badge.
        assertNull(DefinitionUpdates.rowUpdate(speeduino, status))
        assertEquals(
            listOf("rusEFI master.2026.12.16.proteus_f4.3987388026", "rusEFI (FOME) master.2026.12.15.proteus_f4.982284827"),
            status.updates.map { it.signature },
        )
    }

    @Test
    fun `an absent manifest shows no updates and a never-checked label`() {
        val status = DefinitionUpdates.status(null, null, emptyList())
        assertFalse(status.hasUpdates)
        assertEquals("No updates available", status.label)
        assertNull(status.lastCheckedAt)
        assertEquals("Never checked", status.checkedAtLabel)
        assertTrue(DefinitionUpdates.checkedAtLabel("2026-12-17T10:15:00Z").isNotBlank())
        assertTrue(DefinitionUpdates.checkedAtLabel("not a date") == "not a date")
    }

    @Test
    fun `a manual refresh fetches, compares and persists the last-checked snapshot`() {
        val updates = store()
        val rusefi = stored("rus1", "rusEFI master.2026.12.16.proteus_f4.3987388026", revision = 1)
        val fetcher = FakeFetcher(
            DefinitionFetchResult.Ok(manifestJson.toByteArray(Charsets.UTF_8), DefinitionCatalogue.MANIFEST_URL),
        )

        val result = DefinitionUpdates.refresh(
            fetcher = fetcher,
            store = updates,
            stored = listOf(rusefi),
            now = "2026-12-17T12:00:00Z",
        )

        val ok = assertIs<UpdateRefreshResult.Ok>(result)
        assertEquals(1, fetcher.calls)
        assertEquals("3 updates available", ok.status.label)
        assertEquals("2026-12-17T12:00:00Z", ok.status.lastCheckedAt)
        assertNotNull(DefinitionUpdates.rowUpdate(rusefi, ok.status))

        // A fresh store over the same directory reads the persisted snapshot.
        val snapshot = store().load()
        assertNotNull(snapshot)
        assertEquals("2026-12-17T12:00:00Z", snapshot.lastCheckedAt)
        assertEquals(3, snapshot.manifest.definitions.size)
        // Comparison is symmetric with the saved snapshot offline.
        val offline = DefinitionUpdates.status(snapshot.manifest, snapshot.lastCheckedAt, listOf(rusefi))
        assertEquals("3 updates available", offline.label)
        assertEquals("2026-12-17T12:00:00Z", offline.lastCheckedAt)
    }

    @Test
    fun `an offline refresh keeps the previous manifest and last-checked time`() {
        val updates = store()
        val rusefi = stored("rus1", "rusEFI master.2026.12.16.proteus_f4.3987388026", revision = 1)
        val good = DefinitionUpdates.refresh(
            fetcher = FakeFetcher(
                DefinitionFetchResult.Ok(manifestJson.toByteArray(Charsets.UTF_8), DefinitionCatalogue.MANIFEST_URL),
            ),
            store = updates,
            stored = listOf(rusefi),
            now = "2026-12-17T12:00:00Z",
        )
        assertIs<UpdateRefreshResult.Ok>(good)

        val offline = DefinitionUpdates.refresh(
            fetcher = FakeFetcher(DefinitionFetchResult.Failed("offline: no network")),
            store = updates,
            stored = listOf(rusefi),
            now = "2026-12-17T13:00:00Z",
        )

        val failed = assertIs<UpdateRefreshResult.Failed>(offline)
        assertEquals("offline: no network", failed.message)
        assertEquals("2026-12-17T12:00:00Z", failed.status.lastCheckedAt)
        assertEquals("3 updates available", failed.status.label)
        assertNotNull(DefinitionUpdates.rowUpdate(rusefi, failed.status))
        assertEquals("2026-12-17T12:00:00Z", updates.load()!!.lastCheckedAt)
    }

    @Test
    fun `an offline refresh with no previous check reports no last-checked time`() {
        val failed = assertIs<UpdateRefreshResult.Failed>(
            DefinitionUpdates.refresh(
                fetcher = FakeFetcher(DefinitionFetchResult.Failed("offline")),
                store = store(),
                stored = emptyList(),
            ),
        )
        assertNull(failed.status.lastCheckedAt)
        assertEquals("Never checked", failed.status.checkedAtLabel)
        assertEquals("No updates available", failed.status.label)
    }

    @Test
    fun `a malformed manifest is reported and leaves the previous snapshot intact`() {
        val updates = store()
        updates.save(DefinitionManifest.parse(manifestJson), "2026-12-17T12:00:00Z")
        val before = File(tmp, "definitions/updates.json").readText()

        val failed = assertIs<UpdateRefreshResult.Failed>(
            DefinitionUpdates.refresh(
                fetcher = FakeFetcher(
                    DefinitionFetchResult.Ok("not json".toByteArray(), DefinitionCatalogue.MANIFEST_URL),
                ),
                store = updates,
                stored = emptyList(),
                now = "2026-12-17T13:00:00Z",
            ),
        )

        assertTrue(failed.message.contains("not valid JSON"), failed.message)
        assertEquals("2026-12-17T12:00:00Z", failed.status.lastCheckedAt)
        assertEquals(before, File(tmp, "definitions/updates.json").readText())
    }

    @Test
    fun `a hidden bundled definition with a hosted update is restored into the visible list`() {
        val defs = EcuDefinitionsStore(tmp.resolve("definitions"))
        val ini = """
            [MegaTune]
                signature = "speeduino 202501"

            [OutputChannels]
                ochBlockSize = 16
                rpm = scalar, U16, 0, "RPM", 1, 0
        """.trimIndent()
        defs.seedBundled(mapOf("speeduino.ini" to ini))
        val bundled = defs.definitions().single()
        assertTrue(defs.hide(bundled.id))
        assertTrue(defs.definitions().isEmpty())

        val manifestText = """
            {
              "schema_version": 1,
              "definitions": [
                {
                  "family": "Speeduino",
                  "signature": "speeduino 202501",
                  "revision": 2,
                  "url": "https://example.com/speeduino-r2.ini",
                  "licence": "GPL-2.0"
                }
              ]
            }
        """.trimIndent()
        val manifest = DefinitionManifest.parse(manifestText)
        val status = DefinitionUpdates.status(manifest, "now", defs.definitions(includeHidden = true))
        assertNotNull(DefinitionUpdates.rowUpdate(bundled.copy(hidden = false), status))

        val restored = DefinitionUpdates.restoreHidden(status, defs)
        assertEquals(listOf(bundled.id), restored)
        val visible = defs.definitions()
        assertEquals(listOf(bundled.id), visible.map { it.id })
        assertFalse(visible.single().hidden)
        assertNotNull(DefinitionUpdates.rowUpdate(visible.single(), status))
    }

    @Test
    fun `a hidden bundled definition stays hidden without a hosted update`() {
        val defs = EcuDefinitionsStore(tmp.resolve("definitions"))
        val ini = """
            [MegaTune]
                signature = "speeduino 202501"

            [OutputChannels]
                ochBlockSize = 16
                rpm = scalar, U16, 0, "RPM", 1, 0
        """.trimIndent()
        defs.seedBundled(mapOf("speeduino.ini" to ini))
        val bundled = defs.definitions().single()
        assertTrue(defs.hide(bundled.id))

        val manifest = DefinitionManifest.parse(manifestJson)
        val status = DefinitionUpdates.status(manifest, "now", defs.definitions(includeHidden = true))
        assertNull(DefinitionUpdates.rowUpdate(bundled, status))
        assertTrue(DefinitionUpdates.restoreHidden(status, defs).isEmpty())
        assertTrue(defs.definitions().isEmpty())
        assertTrue(defs.definition(bundled.id)!!.hidden)
    }

    @Test
    fun `a corrupt snapshot file loads as absent instead of crashing`() {
        val root = tmp.resolve("definitions").apply { mkdirs() }
        File(root, "updates.json").writeText("{ broken")
        assertNull(DefinitionUpdateStore(root).load())
    }

    @Test
    fun `installing a hosted update adds the newer revision and clears its badge`() {
        val defs = EcuDefinitionsStore(tmp.resolve("definitions"))
        val ini = """
            [MegaTune]
                signature = "rusEFI master.2026.12.16.proteus_f4.3987388026"

            [OutputChannels]
                ochBlockSize = 16
                rpm = scalar, U16, 0, "RPM", 1, 0
        """.trimIndent()
        val first = assertIs<CatalogueDownloadState.Installed>(
            DefinitionDownloads.install(
                sourceUrl = "https://example.com/r1.ini",
                family = EcuFamily.RUSEFI,
                licence = DefinitionAcquisition.LICENCE_RUSEFI,
                revision = 1,
                expectedSignature = null,
                sha256 = null,
                fetcher = FakeFetcher(DefinitionFetchResult.Ok(ini.toByteArray(), "u")),
                store = defs,
            ),
        )
        val manifest = DefinitionManifest.parse(manifestJson)
        val status = DefinitionUpdates.status(manifest, "now", defs.definitions())
        assertEquals(3, status.updates.size)
        assertEquals(first.definitionId, status.updates.first().installedDefinitionId)

        val bytes = ini.toByteArray()
        val installed = assertIs<CatalogueDownloadState.Installed>(
            DefinitionDownloads.install(
                sourceUrl = status.updates.first().url,
                family = EcuFamily.RUSEFI,
                licence = DefinitionAcquisition.LICENCE_RUSEFI,
                revision = status.updates.first().revision,
                expectedSignature = status.updates.first().signature,
                sha256 = DefinitionChecksums.sha256Hex(bytes),
                fetcher = FakeFetcher(DefinitionFetchResult.Ok(bytes, "u")),
                store = defs,
            ),
        )
        assertFalse(installed.alreadyInstalled)
        assertEquals(2, installed.revision)
        val after = DefinitionUpdates.status(manifest, "now", defs.definitions())
        assertEquals(2, after.updates.size) // Speeduino and FOME remain new definitions
        assertNull(after.updates.firstOrNull { it.installedDefinitionId == installed.definitionId })
    }
}
