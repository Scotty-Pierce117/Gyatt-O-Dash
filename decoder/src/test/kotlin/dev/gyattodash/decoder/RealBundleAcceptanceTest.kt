package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Cross-repo acceptance: a bundle written by LibreTune's real exporter, not the
 * hand-authored format fixture. Proves the two repos' v2 implementations agree.
 *
 * Skipped unless run with `-Dgdash.realBundle=<path-to-a-.gdash>`, because CI
 * has no LibreTune sibling checkout:
 *
 * ```
 * .\gradlew.bat :decoder:test -Dgdash.realBundle=C:\...\z31-nb.gdash
 * ```
 */
class RealBundleAcceptanceTest {

    @Test
    fun `a real LibreTune export parses and validates`() {
        val path = System.getProperty("gdash.realBundle") ?: return
        val file = File(path)
        assertTrue(file.isFile, "gdash.realBundle points nowhere: $path")

        val bundle = Bundle.parse(file.readText())
        Bundles.validateReferences(bundle)
        val summary = Bundles.summary(bundle)

        // The v2 catalogue must survive the real exporter. Its size is
        // INI-specific, so only non-emptiness is pinned here.
        assertTrue(
            bundle.channels.catalogue.isNotEmpty(),
            "the real export carries no channel catalogue",
        )

        // The reference cluster the exporter ships: one page, 24 placements,
        // 24 gauges (z31-nb). If the exporter's shape drifts, this fails here
        // instead of in the car.
        assertEquals(1, summary.pages, "pages: ${summary}")
        assertEquals(24, summary.gauges, "gauges: ${summary}")
        assertEquals(24, summary.instances, "instances: ${summary}")
    }
}
