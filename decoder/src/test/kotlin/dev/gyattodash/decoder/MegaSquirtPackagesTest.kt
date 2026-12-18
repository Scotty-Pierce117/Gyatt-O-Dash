package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The curated, static MegaSquirt firmware-package table (issue #110): every
 * stable release page, model/release filtering, expected `.ini` filenames and
 * connected-signature prefill. No network: pure table lookups.
 */
class MegaSquirtPackagesTest {

    private val ms3Versions = listOf(
        "1.6.2", "1.6.1", "1.6.0", "1.5.2", "1.5.1", "1.5.0", "1.4.1",
        "1.4.0", "1.3.4", "1.2.4", "1.2.0a", "1.1.2", "1.0.2",
    )

    private val ms2Versions = listOf(
        "3.4.4", "3.4.3", "3.4.2", "3.4.1", "3.4.0", "3.3.3", "3.2.5", "3.2.1", "3.1.1",
    )

    private val ms3Urls = listOf(
        "https://www.msextra.com/download/ms3-1-6-2-release-firmware/",
        "https://www.msextra.com/download/ms3-1-6-1-release-firmware/",
        "https://www.msextra.com/download/ms3-1-6-0-release-firmware/",
        "https://www.msextra.com/download/ms3-1-5-2-release-firmware/",
        "https://www.msextra.com/download/ms3-1-5-1-release-firmware/",
        "https://www.msextra.com/download/ms3-1-5-0-release-firmware/",
        "https://www.msextra.com/download/ms3-1-4-1-release-firmware/",
        "https://www.msextra.com/download/ms3-1-4-0-release-firmware/",
        "https://www.msextra.com/download/ms3-1-3-4-release-firmware/",
        "https://www.msextra.com/download/ms3-1-2-4-firmware/",
        "https://www.msextra.com/download/ms3-1-2-0-firmware/",
        "https://www.msextra.com/download/ms3-1-1-2-firmware/",
        "https://www.msextra.com/download/ms3-release-1-0-2-firmware/",
    )

    private val ms2Urls = listOf(
        "https://www.msextra.com/download/ms2-extra-3-4-4-release-firmware/",
        "https://www.msextra.com/download/ms2-extra-3-4-3-release-firmware/",
        "https://www.msextra.com/download/ms2extra-3-4-2-release-firmware/",
        "https://www.msextra.com/download/ms2extra-3-4-1-release-firmware/",
        "https://www.msextra.com/download/ms2extra-3-4-0-release-firmware/",
        "https://www.msextra.com/download/ms2extra-release-3-3-3-firmware/",
        "https://www.msextra.com/download/ms2extra-3-2-5-firmware/",
        "https://www.msextra.com/download/ms2extra-3-2-1-release-firmware/",
        "https://www.msextra.com/download/ms2extra-3-1-1-release-firmware/",
    )

    @Test
    fun `the curated MS3 releases are complete, newest-first and carry official URLs`() {
        val releases = MegaSquirtPackages.releases.filter { it.family == EcuFamily.MS3 }

        assertEquals(ms3Versions.size, releases.size)
        assertEquals(ms3Versions, releases.map { it.version })
        assertEquals(ms3Versions.map { "ms3-$it" }, releases.map { it.key })
        assertEquals(ms3Versions.map { "MS3 $it" }, releases.map { it.label })
        assertEquals(ms3Urls, releases.map { it.pageUrl })
        assertEquals(ms3Urls.size, releases.map { it.pageUrl }.distinct().size)
        assertTrue(releases.all { it.pageUrl.startsWith("https://www.msextra.com/download/") })

        for (release in releases) {
            assertEquals(release.key, MegaSquirtPackages.release(release.key)?.key)
            assertTrue(release.models.isNotEmpty())
            assertTrue(release.models.contains(MegaSquirtModel.MS3))
            assertTrue(release.models.contains(MegaSquirtModel.MS3_PRO))
        }

        val byKey = releases.associateBy { it.key }
        assertEquals("ms3-release-1.6.2.zip", byKey.getValue("ms3-1.6.2").packageName)
        assertEquals("ms3-release-1.5.1.zip", byKey.getValue("ms3-1.5.1").packageName)
        for (release in releases.filter { it.key != "ms3-1.6.2" && it.key != "ms3-1.5.1" }) {
            assertNull(release.packageName, release.key)
        }
        assertEquals(listOf("MS3 Format 0601.16P"), byKey.getValue("ms3-1.6.2").signatures)
        assertEquals(listOf("MS3 Format 0569.00P"), byKey.getValue("ms3-1.5.2").signatures)
        for (release in releases.filter { it.key != "ms3-1.6.2" && it.key != "ms3-1.5.2" }) {
            assertTrue(release.signatures.isEmpty(), release.key)
        }
    }

    @Test
    fun `the curated MS2 releases are complete, newest-first and exclude alpha builds`() {
        val releases = MegaSquirtPackages.releases.filter { it.family == EcuFamily.MS2 }

        assertEquals(ms2Versions.size, releases.size)
        assertEquals(ms2Versions, releases.map { it.version })
        assertEquals(ms2Versions.map { "ms2-$it" }, releases.map { it.key })
        assertEquals(ms2Versions.map { "MS2/Extra $it" }, releases.map { it.label })
        assertEquals(ms2Urls, releases.map { it.pageUrl })
        assertTrue(releases.all { it.pageUrl.startsWith("https://www.msextra.com/download/") })
        assertTrue(releases.all { it.packageName == null })
        assertTrue(releases.all { it.signatures.isEmpty() })
        assertTrue(releases.none { it.label.contains("alpha", ignoreCase = true) })

        for (release in releases) {
            assertEquals(release.key, MegaSquirtPackages.release(release.key)?.key)
            assertEquals(MegaSquirtModel.entries.filter { it.family == EcuFamily.MS2 }.toSet(), release.models.toSet())
        }
    }

    @Test
    fun `the combined release list is newest-first within each family`() {
        val releases = MegaSquirtPackages.releases
        assertEquals(ms3Versions.size + ms2Versions.size, releases.size)
        assertEquals(ms3Versions + ms2Versions, releases.map { it.version })
        assertEquals(releases.size, releases.map { it.key }.distinct().size)

        val allSignatures = releases.flatMap { it.signatures }
        assertEquals(allSignatures.size, allSignatures.map { it.lowercase() }.distinct().size)
        assertNull(MegaSquirtPackages.release(null))
        assertNull(MegaSquirtPackages.release("ms3-9.9.9"))
    }

    @Test
    fun `models are grouped by family and mapped to the curated ids`() {
        assertEquals(
            listOf(
                MegaSquirtModel.MS3,
                MegaSquirtModel.MS3_PRO,
                MegaSquirtModel.MS3_PRO_EVO,
                MegaSquirtModel.MS3_PRO_ULTIMATE,
            ),
            MegaSquirtPackages.modelsFor(EcuFamily.MS3),
        )
        assertEquals(
            listOf(
                MegaSquirtModel.MS2,
                MegaSquirtModel.MICROSQUIRT,
                MegaSquirtModel.MSPNP2,
                MegaSquirtModel.MICROSQUIRT_MODULE,
            ),
            MegaSquirtPackages.modelsFor(EcuFamily.MS2),
        )
        assertTrue(MegaSquirtPackages.modelsFor(EcuFamily.RUSEFI).isEmpty())
        assertTrue(MegaSquirtPackages.modelsFor(EcuFamily.FOME).isEmpty())
        assertTrue(MegaSquirtPackages.modelsFor(EcuFamily.SPEEDUINO).isEmpty())
        assertTrue(MegaSquirtPackages.modelsFor(EcuFamily.DERIVED).isEmpty())
        assertEquals(MegaSquirtModel.entries.toSet(), MegaSquirtPackages.models.toSet())

        for (model in MegaSquirtModel.entries) {
            assertEquals(model.name, model.id)
            assertEquals(model, MegaSquirtModel.fromId(model.id))
        }
        assertNull(MegaSquirtModel.fromId(null))
        assertNull(MegaSquirtModel.fromId(""))
        assertNull(MegaSquirtModel.fromId("NOT_A_MODEL"))
    }

    @Test
    fun `each model expects its curated MegaSquirt ini filenames`() {
        val ms3 = MegaSquirtPackages.release("ms3-1.6.2")!!
        assertEquals(listOf("ms3.ini"), ms3.expectedIniNames(MegaSquirtModel.MS3))
        assertEquals(listOf("ms3pro.ini"), ms3.expectedIniNames(MegaSquirtModel.MS3_PRO))
        assertEquals(listOf("ms3pro-evo.ini"), ms3.expectedIniNames(MegaSquirtModel.MS3_PRO_EVO))
        assertEquals(listOf("ms3pro-ult.ini"), ms3.expectedIniNames(MegaSquirtModel.MS3_PRO_ULTIMATE))
        assertEquals(
            listOf("ms3.ini"),
            MegaSquirtPackages.expectedIniNames("ms3-1.6.2", MegaSquirtModel.MS3),
        )
        assertTrue(MegaSquirtPackages.expectedIniNames("ms3-1.6.2", null).isEmpty())
        assertTrue(MegaSquirtPackages.expectedIniNames(null, MegaSquirtModel.MS3).isEmpty())
        assertTrue(MegaSquirtPackages.expectedIniNames("ms3-1.6.2", MegaSquirtModel.MS2).isEmpty())

        val ms2 = MegaSquirtPackages.release("ms2-3.4.4")!!
        assertEquals(listOf("megasquirt2.ini"), ms2.expectedIniNames(MegaSquirtModel.MS2))
        assertEquals(listOf("microsquirt.ini"), ms2.expectedIniNames(MegaSquirtModel.MICROSQUIRT))
        assertEquals(listOf("mspnp2.ini", "ms2pnp.ini"), ms2.expectedIniNames(MegaSquirtModel.MSPNP2))
        assertEquals(
            listOf("microsquirt-module.ini"),
            ms2.expectedIniNames(MegaSquirtModel.MICROSQUIRT_MODULE),
        )
    }

    @Test
    fun `MS3-Pro Evo and Ultimate are hidden before 1_5_1`() {
        val supportedKeys = listOf("ms3-1.6.2", "ms3-1.6.1", "ms3-1.6.0", "ms3-1.5.2", "ms3-1.5.1")

        assertEquals(supportedKeys, MegaSquirtPackages.releasesFor(MegaSquirtModel.MS3_PRO_EVO).map { it.key })
        assertEquals(supportedKeys, MegaSquirtPackages.releasesFor(MegaSquirtModel.MS3_PRO_ULTIMATE).map { it.key })
        assertFalse(MegaSquirtPackages.releasesFor(MegaSquirtModel.MS3_PRO_EVO).any { it.key == "ms3-1.5.0" })
        assertFalse(MegaSquirtPackages.release("ms3-1.5.0")!!.supports(MegaSquirtModel.MS3_PRO_EVO))
        assertFalse(MegaSquirtPackages.release("ms3-1.5.0")!!.supports(MegaSquirtModel.MS3_PRO_ULTIMATE))
        assertTrue(MegaSquirtPackages.release("ms3-1.5.0")!!.supports(MegaSquirtModel.MS3))
        assertTrue(MegaSquirtPackages.release("ms3-1.5.0")!!.supports(MegaSquirtModel.MS3_PRO))
        assertTrue(MegaSquirtPackages.release("ms3-1.5.1")!!.supports(MegaSquirtModel.MS3_PRO_EVO))
        assertTrue(MegaSquirtPackages.release("ms3-1.5.1")!!.supports(MegaSquirtModel.MS3_PRO_ULTIMATE))

        val ms3Releases = MegaSquirtPackages.releasesFor(MegaSquirtModel.MS3)
        assertEquals(ms3Versions.size, ms3Releases.size)
        assertEquals("ms3-1.0.2", ms3Releases.last().key)
        assertEquals(ms3Versions.size, MegaSquirtPackages.releasesFor(MegaSquirtModel.MS3_PRO).size)
        assertTrue(MegaSquirtPackages.releasesFor(null).isEmpty())

        for (model in MegaSquirtPackages.modelsFor(EcuFamily.MS2)) {
            assertEquals(ms2Versions.size, MegaSquirtPackages.releasesFor(model).size)
            assertTrue(MegaSquirtPackages.releasesFor(model).all { it.family == EcuFamily.MS2 })
        }
    }

    @Test
    fun `every curated release has a URL and non-empty support metadata`() {
        for (release in MegaSquirtPackages.releases) {
            assertTrue(release.pageUrl.startsWith("https://www.msextra.com/"), release.key)
            assertTrue(release.label.isNotBlank(), release.key)
            assertTrue(release.version.isNotBlank(), release.key)
            assertTrue(release.models.isNotEmpty(), release.key)
            for (model in release.models) {
                assertTrue(release.supports(model), "${release.key} / $model")
                assertTrue(release.expectedIniNames(model).isNotEmpty(), "${release.key} / $model")
            }
        }
    }

    @Test
    fun `connected signatures prefill the curated release case and whitespace insensitively`() {
        val latest = MegaSquirtPackages.prefillForConnectedSignature("MS3 Format 0601.16P")
        assertNotNull(latest)
        assertEquals(EcuFamily.MS3, latest.family)
        assertEquals("ms3-1.6.2", latest.release.key)
        assertNull(latest.model)
        assertTrue(latest.expectedIniNames.isEmpty())

        val previous = MegaSquirtPackages.prefillForConnectedSignature("MS3 Format 0569.00P")
        assertNotNull(previous)
        assertEquals(EcuFamily.MS3, previous.family)
        assertEquals("ms3-1.5.2", previous.release.key)
        assertNull(previous.model)
        assertTrue(previous.expectedIniNames.isEmpty())

        val noisy = MegaSquirtPackages.prefillForConnectedSignature("  ms3 format 0601.16p  ")
        assertNotNull(noisy)
        assertEquals("ms3-1.6.2", noisy.release.key)

        val upper = MegaSquirtPackages.prefillForConnectedSignature("MS3 FORMAT 0569.00P")
        assertNotNull(upper)
        assertEquals("ms3-1.5.2", upper.release.key)
    }

    @Test
    fun `a single-model release prefill names the model and expected ini file`() {
        val onlyModel = MegaSquirtRelease(
            key = "custom-1",
            family = EcuFamily.MS3,
            version = "1",
            label = "MS3 1",
            pageUrl = "https://www.msextra.com/download/custom/",
            signatures = listOf("MS3 Format 9999.00P"),
            expectedIniByModel = mapOf(MegaSquirtModel.MS3_PRO to listOf("ms3pro.ini")),
        )
        val prefill = MegaSquirtPackages.prefillForConnectedSignature(
            "MS3 Format 9999.00P",
            table = listOf(onlyModel),
        )
        assertNotNull(prefill)
        assertEquals("custom-1", prefill.release.key)
        assertEquals(MegaSquirtModel.MS3_PRO, prefill.model)
        assertEquals(listOf("ms3pro.ini"), prefill.expectedIniNames)

        val ambiguous = onlyModel.copy(signatures = emptyList())
            .let { release ->
                listOf(
                    release.copy(key = "dup-a", signatures = listOf("MS3 Format 8888.00P")),
                    release.copy(key = "dup-b", signatures = listOf("MS3 Format 8888.00P")),
                )
            }
        assertNull(MegaSquirtPackages.prefillForConnectedSignature("MS3 Format 8888.00P", table = ambiguous))
    }

    @Test
    fun `unknown or blank connected signatures have no prefill`() {
        assertNull(MegaSquirtPackages.prefillForConnectedSignature(null))
        assertNull(MegaSquirtPackages.prefillForConnectedSignature(""))
        assertNull(MegaSquirtPackages.prefillForConnectedSignature("   "))
        assertNull(MegaSquirtPackages.prefillForConnectedSignature("MS3 Format 9999.99P"))
        assertNull(MegaSquirtPackages.prefillForConnectedSignature("MS2Extra 3.4.4"))
        assertNull(MegaSquirtPackages.prefillForConnectedSignature("speeduino 202501"))
    }
}
