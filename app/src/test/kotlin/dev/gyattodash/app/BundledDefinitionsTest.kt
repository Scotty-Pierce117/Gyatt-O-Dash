package dev.gyattodash.app

import dev.gyattodash.decoder.DefinitionProvenance
import dev.gyattodash.decoder.EcuDefinitionsStore
import dev.gyattodash.decoder.EcuFamily
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The shipped Speeduino definition (ADR 0009): the real `.ini` asset in
 * `app/src/main/assets/definitions` parses through the pure parser, installs
 * as the bundled Speeduino definition with its GPL-2.0 provenance, and
 * re-seeding is fill-missing only.
 */
class BundledDefinitionsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun assetSources(): Map<String, String> {
        val dir = File(System.getProperty("ecudefs.assets") ?: "src/main/assets/definitions")
        assertTrue("definition asset directory missing: $dir", dir.isDirectory)
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".ini") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("no bundled definition assets", files.isNotEmpty())
        return files.associate { it.name to it.readText(Charsets.UTF_8) }
    }

    @Test
    fun `the bundled speeduino asset seeds as a GPL-2 bundled definition and reseeds idempotently`() {
        val sources = assetSources()
        assertTrue(sources.containsKey("speeduino.ini"))
        val store = EcuDefinitionsStore(tmp.newFolder("definitions"))

        val report = BundledDefinitions.seed(store, sources)
        assertTrue("refused: ${report.refused}", report.refused.isEmpty())
        assertEquals(listOf("bundled-speeduino"), report.added)

        val def = store.definitions().single()
        assertEquals("bundled-speeduino", def.id)
        assertEquals(EcuFamily.SPEEDUINO, def.family)
        assertEquals(DefinitionProvenance.BUNDLED, def.provenance)
        assertEquals("GPL-2.0", def.licence)
        assertTrue(def.signature.lowercase().startsWith("speeduino"))
        assertTrue("expected a real Speeduino catalogue, got ${def.channelCount}", def.channelCount > 100)
        assertEquals(139, def.channels.blockSize)
        assertTrue(def.channels.catalogue.any { it.name == "rpm" })

        val second = BundledDefinitions.seed(store, sources)
        assertTrue(second.added.isEmpty())
        assertTrue(second.refused.isEmpty())
        assertEquals(1, store.definitions().size)
    }
}
