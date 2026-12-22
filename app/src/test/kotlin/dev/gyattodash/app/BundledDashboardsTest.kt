package dev.gyattodash.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The bundled starter dashboard set: the real `.gdash` assets in
 * `app/src/main/assets/bundled-dashboards` import through the ordinary thaw
 * path as editable library entries with a Baseline, and seeding is
 * fill-missing only.
 */
class BundledDashboardsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun assetSources(): Map<String, String> {
        val dir = File(System.getProperty("bundled.dashboards") ?: "src/main/assets/bundled-dashboards")
        assertTrue("bundled dashboard asset directory missing: $dir", dir.isDirectory)
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".gdash") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("no bundled dashboard assets", files.isNotEmpty())
        return files.associate { it.name to it.readText(Charsets.UTF_8) }
    }

    @Test
    fun `the z31_nb bundle seeds as an editable library entry with its baseline`() {
        val sources = assetSources()
        assertTrue(sources.containsKey("z31-nb.gdash"))
        val root = tmp.newFolder("library")
        val store = LibraryStore(root)

        val report = BundledDashboards.seed(store, sources)
        assertTrue("refused: ${report.refused}", report.refused.isEmpty())
        assertEquals(listOf("z31-nb"), report.added)
        assertEquals(1, store.entries().size)

        val entry = store.entry("z31-nb")!!
        assertEquals("Z31_NB", entry.name)
        assertEquals(1, entry.pages)
        assertEquals(24, entry.gauges)
        assertEquals(24, entry.instances)
        assertTrue(store.hasBaseline("z31-nb"))
        assertEquals(24, store.gaugeJsonTexts("z31-nb").size)
        assertNotNull(store.load(entry))
        assertEquals(
            sources["z31-nb.gdash"],
            File(root, "z31-nb.baseline.gdash").readText(Charsets.UTF_8),
        )

        // Every launch seeds again; an existing entry is never duplicated or overwritten.
        val second = BundledDashboards.seed(store, sources)
        assertTrue(second.added.isEmpty())
        assertTrue(second.refused.isEmpty())
        assertEquals(1, store.entries().size)

        // A user's own edit to the seeded dashboard survives re-seeding.
        store.rename("z31-nb", "My Z31")
        val third = BundledDashboards.seed(store, sources)
        assertTrue(third.added.isEmpty())
        assertTrue(third.refused.isEmpty())
        assertEquals("My Z31", store.entry("z31-nb")!!.name)
    }

    @Test
    fun `a damaged bundled asset is refused without blocking the launch or other entries`() {
        val sources = mapOf(
            "broken.gdash" to "{}",
            "z31-nb.gdash" to assetSources().getValue("z31-nb.gdash"),
        )
        val store = LibraryStore(tmp.newFolder("library"))

        val report = BundledDashboards.seed(store, sources)
        assertTrue(report.added.contains("z31-nb"))
        assertTrue(report.refused.containsKey("broken.gdash"))
        assertEquals(1, store.entries().size)
        assertNotNull(store.entry("z31-nb"))
    }
}
