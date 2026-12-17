package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * The definition catalogue and its pure download state machine (Spec #98,
 * Ticket B items 4 and 8): network isolated behind [DefinitionFetcher], with
 * progress, cancellation, signature/checksum verification and no overwrites.
 */
class DefinitionCatalogueTest {

    @TempDir
    lateinit var tmp: File

    private fun newStore(): EcuDefinitionsStore = EcuDefinitionsStore(tmp.resolve("definitions"))

    private fun ini(signature: String, blockSize: Int = 16): String = """
        [MegaTune]
            signature = "$signature"

        [OutputChannels]
            ochBlockSize = $blockSize
            rpm = scalar, U16, 0, "RPM", 1, 0
    """.trimIndent()

    private class FakeFetcher(
        private val behave: (
            url: String,
            onProgress: (Long, Long) -> Unit,
            isCancelled: () -> Boolean,
        ) -> DefinitionFetchResult,
    ) : DefinitionFetcher {
        val urls = ArrayList<String>()

        override fun fetch(
            url: String,
            onProgress: (received: Long, total: Long) -> Unit,
            isCancelled: () -> Boolean,
        ): DefinitionFetchResult {
            urls.add(url)
            return behave(url, onProgress, isCancelled)
        }
    }

    private fun okFetcher(bytes: ByteArray, progress: List<Pair<Long, Long>> = emptyList()): FakeFetcher =
        FakeFetcher { _, onProgress, _ ->
            progress.forEach { (received, total) -> onProgress(received, total) }
            DefinitionFetchResult.Ok(bytes, "https://example.com/x.ini")
        }

    private fun entry(
        key: String = "rusefi",
        family: EcuFamily = EcuFamily.RUSEFI,
        licence: String = DefinitionAcquisition.LICENCE_RUSEFI,
        url: String = "https://example.com/rusefi.ini",
        expectedSignature: String? = null,
        sha256: String? = null,
        revision: Int = 1,
    ): CatalogueEntry = CatalogueEntry(
        key = key,
        family = family,
        title = "Test $family",
        description = "A test catalogue entry.",
        licence = licence,
        kind = CatalogueEntryKind.Download(
            url = url,
            expectedSignature = expectedSignature,
            sha256 = sha256,
            revision = revision,
        ),
    )

    @Test
    fun `the catalogue offers open downloads and proprietary firmware links only`() {
        val entries = DefinitionCatalogue.entries
        val downloads = entries.mapNotNull { entry ->
            (entry.kind as? CatalogueEntryKind.Download)?.let { entry.family to it }
        }
        val links = entries.mapNotNull { entry ->
            (entry.kind as? CatalogueEntryKind.ExternalLink)?.let { entry.family to it }
        }

        assertEquals(
            setOf(EcuFamily.RUSEFI, EcuFamily.FOME, EcuFamily.SPEEDUINO),
            downloads.map { it.first }.toSet(),
        )
        assertEquals(setOf(EcuFamily.MS2, EcuFamily.MS3), links.map { it.first }.toSet())
        for ((family, link) in links) {
            assertTrue(link.url.startsWith("https://www.msextra.com/"), "MS link: ${link.url}")
            val entry = entries.first { it.family == family }
            assertEquals(DefinitionAcquisition.LICENCE_PROPRIETARY, entry.licence)
        }
        for ((family, _) in downloads) {
            val entry = entries.first { it.family == family }
            assertTrue(entry.licence.contains("GPL"), "${entry.licence}")
            assertTrue(entry.licence != DefinitionAcquisition.LICENCE_PROPRIETARY)
        }
        assertTrue(DefinitionCatalogue.MANIFEST_URL.contains("raw.githubusercontent.com"))
        assertTrue(DefinitionCatalogue.MANIFEST_URL.endsWith("/docs/definitions/manifest.json"))
    }

    @Test
    fun `sha256 verification matches a known independent digest`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            DefinitionChecksums.sha256Hex("abc".toByteArray(Charsets.UTF_8)),
        )
    }

    @Test
    fun `a successful download reports progress, verifies and installs provenance`() {
        val store = newStore()
        val bytes = ini("rusEFI master.2026.12.16.proteus_f4.3987388026").toByteArray()
        val sha = DefinitionChecksums.sha256Hex(bytes)
        val states = ArrayList<CatalogueDownloadState>()
        val fetcher = okFetcher(bytes, listOf(25L to 100L, 100L to 100L))

        val result = DefinitionCatalogueDownloader.download(
            entry(
                expectedSignature = "rusEFI master.2026.12.16.proteus_f4.3987388026",
                sha256 = sha,
                url = "https://example.com/rusefi.ini",
            ),
            fetcher = fetcher,
            store = store,
            onState = { states.add(it) },
        )

        assertIs<CatalogueDownloadState.Installed>(result)
        assertFalse(result.alreadyInstalled)
        assertEquals(listOf("https://example.com/rusefi.ini"), fetcher.urls)
        assertIs<CatalogueDownloadState.Downloading>(states.first())
        assertEquals(0L, states.first().let { (it as CatalogueDownloadState.Downloading).received })
        val halfway = states.filterIsInstance<CatalogueDownloadState.Downloading>()
            .first { it.received == 25L }
        assertEquals(0.25f, halfway.fraction)
        assertTrue(states.contains(CatalogueDownloadState.Verifying))
        assertEquals(result, states.last())

        val installed = store.definitions().single()
        assertEquals(result.definitionId, installed.id)
        assertEquals(DefinitionProvenance.DOWNLOADED, installed.provenance)
        assertEquals("https://example.com/rusefi.ini", installed.sourceUrl)
        assertEquals(DefinitionAcquisition.LICENCE_RUSEFI, installed.licence)
        assertEquals(1, installed.revision)
        assertEquals(EcuFamily.RUSEFI, installed.family)
        assertEquals("rusEFI master.2026.12.16.proteus_f4.3987388026", installed.signature)
    }

    @Test
    fun `a download exposes indeterminate progress when length is unknown`() {
        val store = newStore()
        val states = ArrayList<CatalogueDownloadState>()
        val fetcher = okFetcher(
            ini("speeduino 202501").toByteArray(),
            listOf(50L to -1L),
        )

        val result = DefinitionCatalogueDownloader.download(
            entry(
                key = "speeduino",
                family = EcuFamily.SPEEDUINO,
                licence = DefinitionAcquisition.LICENCE_SPEEDUINO,
                url = "https://example.com/speeduino.ini",
            ),
            fetcher = fetcher,
            store = store,
            onState = { states.add(it) },
        )

        assertIs<CatalogueDownloadState.Installed>(result)
        val progress = states.filterIsInstance<CatalogueDownloadState.Downloading>().first { it.received == 50L }
        assertEquals(null, progress.total)
        assertEquals(null, progress.fraction)
        assertEquals("speeduino 202501", store.definitions().single().signature)
    }

    @Test
    fun `a running download can be cancelled before anything is stored`() {
        val store = newStore()
        var cancelled = false
        val states = ArrayList<CatalogueDownloadState>()
        val fetcher = FakeFetcher { _, onProgress, isCancelled ->
            onProgress(30L, 100L)
            if (isCancelled()) {
                DefinitionFetchResult.Cancelled
            } else {
                DefinitionFetchResult.Ok(ini("rusEFI x").toByteArray(), "u")
            }
        }

        val result = DefinitionCatalogueDownloader.download(
            entry(),
            fetcher = fetcher,
            store = store,
            onState = { state ->
                states.add(state)
                if (state is CatalogueDownloadState.Downloading && state.received > 0) {
                    cancelled = true
                }
            },
            isCancelled = { cancelled },
        )

        assertEquals(CatalogueDownloadState.Cancelled, result)
        assertTrue(states.contains(CatalogueDownloadState.Cancelled))
        assertTrue(states.none { it is CatalogueDownloadState.Installed })
        assertTrue(store.definitions().isEmpty())
    }

    @Test
    fun `network, checksum, signature and parse failures are named and store nothing`() {
        val store = newStore()

        val network = DefinitionCatalogueDownloader.download(
            entry(),
            fetcher = FakeFetcher { _, _, _ -> DefinitionFetchResult.Failed("offline: no route") },
            store = store,
        )
        assertIs<CatalogueDownloadState.Failed>(network)
        assertEquals("offline: no route", network.message)

        val goodBytes = ini("rusEFI master.2026.12.16.proteus_f4.3987388026").toByteArray()
        val checksum = DefinitionCatalogueDownloader.download(
            entry(sha256 = "0000"),
            fetcher = okFetcher(goodBytes),
            store = store,
        )
        assertIs<CatalogueDownloadState.Failed>(checksum)
        assertTrue(checksum.message.contains("Checksum", ignoreCase = true), checksum.message)

        val wrongSignature = DefinitionCatalogueDownloader.download(
            entry(expectedSignature = "rusEFI master.2026.12.16.other.1"),
            fetcher = okFetcher(goodBytes),
            store = store,
        )
        assertIs<CatalogueDownloadState.Failed>(wrongSignature)
        assertTrue(wrongSignature.message.contains("Signature mismatch"), wrongSignature.message)

        val wrongFamily = DefinitionCatalogueDownloader.download(
            entry(family = EcuFamily.FOME, licence = DefinitionAcquisition.LICENCE_FOME),
            fetcher = okFetcher(goodBytes),
            store = store,
        )
        assertIs<CatalogueDownloadState.Failed>(wrongFamily)
        assertTrue(wrongFamily.message.contains("Signature mismatch"), wrongFamily.message)

        val broken = DefinitionCatalogueDownloader.download(
            entry(),
            fetcher = okFetcher("[MegaTune]\nsignature = \"x\"\n".toByteArray()),
            store = store,
        )
        assertIs<CatalogueDownloadState.Failed>(broken)
        assertTrue(broken.message.contains("OutputChannels"), broken.message)

        assertTrue(store.definitions().isEmpty())
    }

    @Test
    fun `an already installed signature is reported without overwriting or duplicating`() {
        val store = newStore()
        val bytes = ini("speeduino 202501").toByteArray()
        val first = DefinitionCatalogueDownloader.download(
            entry(
                key = "speeduino",
                family = EcuFamily.SPEEDUINO,
                licence = DefinitionAcquisition.LICENCE_SPEEDUINO,
                url = "https://example.com/speeduino.ini",
            ),
            fetcher = okFetcher(bytes),
            store = store,
        )
        val installed = assertIs<CatalogueDownloadState.Installed>(first)
        assertFalse(installed.alreadyInstalled)
        val before = File(tmp, "definitions/index.json").readText()

        val second = DefinitionCatalogueDownloader.download(
            entry(
                key = "speeduino",
                family = EcuFamily.SPEEDUINO,
                licence = DefinitionAcquisition.LICENCE_SPEEDUINO,
                url = "https://example.com/speeduino.ini",
            ),
            fetcher = okFetcher(bytes),
            store = store,
        )

        val duplicate = assertIs<CatalogueDownloadState.Installed>(second)
        assertTrue(duplicate.alreadyInstalled)
        assertEquals(installed.definitionId, duplicate.definitionId)
        assertEquals(1, store.definitions().size)
        assertEquals(before, File(tmp, "definitions/index.json").readText())
    }

    @Test
    fun `a newer hosted revision coexists as a new revision and replaces nothing`() {
        val store = newStore()
        val bytes = ini("rusEFI master.2026.12.16.proteus_f4.3987388026").toByteArray()
        val first = DefinitionCatalogueDownloader.download(
            entry(url = "https://example.com/r1.ini"),
            fetcher = okFetcher(bytes),
            store = store,
        )
        val rev1 = assertIs<CatalogueDownloadState.Installed>(first).definitionId

        val update = DefinitionCatalogueDownloader.download(
            entry(
                url = "https://example.com/r2.ini",
                expectedSignature = "rusEFI master.2026.12.16.proteus_f4.3987388026",
                revision = 2,
            ),
            fetcher = okFetcher(bytes),
            store = store,
        )

        val installed = assertIs<CatalogueDownloadState.Installed>(update)
        assertFalse(installed.alreadyInstalled)
        assertEquals(2, installed.revision)
        assertTrue(installed.definitionId != rev1)
        val all = store.definitions()
        assertEquals(2, all.size)
        assertEquals(listOf(1, 2), all.map { it.revision }.sorted())
        assertEquals("https://example.com/r1.ini", all.first { it.id == rev1 }.sourceUrl)
        assertEquals("https://example.com/r2.ini", all.first { it.id == installed.definitionId }.sourceUrl)
    }

    @Test
    fun `a link catalogue entry cannot be downloaded as a definition`() {
        val ms3 = DefinitionCatalogue.entries.first { it.family == EcuFamily.MS3 }
        val result = DefinitionCatalogueDownloader.download(
            ms3,
            fetcher = FakeFetcher { _, _, _ -> error("must not touch the network") },
            store = newStore(),
        )
        assertIs<CatalogueDownloadState.Failed>(result)
    }
}
