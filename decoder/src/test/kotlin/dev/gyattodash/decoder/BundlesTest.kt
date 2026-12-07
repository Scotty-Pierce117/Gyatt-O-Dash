package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Import-time checks: what the library screen and the importer rely on. */
class BundlesTest {

    private fun fixture(): Bundle {
        val path = File(System.getProperty("gydash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gydash")
        return Bundle.parse(path.readText())
    }

    @Test
    fun `summary describes the fixture`() {
        val summary = Bundles.summary(fixture())
        assertEquals("Format Fixture", summary.name)
        assertEquals(1, summary.pages)
        assertEquals(7, summary.instances)
        assertEquals(7, summary.gauges)
    }

    @Test
    fun `a well-formed bundle passes reference validation`() {
        Bundles.validateReferences(fixture())
    }

    @Test
    fun `a dangling gauge reference is refused by name`() {
        val text = File(System.getProperty("gydash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gydash").readText()
            .replaceFirst("\"fixture-tach\"", "\"fixture-does-not-exist\"")
        val error = assertFailsWith<BundleException> {
            Bundles.validateReferences(Bundle.parse(text))
        }
        assertTrue(error.message!!.contains("fixture-does-not-exist"), error.message!!)
        assertTrue(error.message!!.contains("Main"), "the message should name the page: ${error.message}")
    }

    @Test
    fun `channels are the names the gauges ask for`() {
        val channels = Bundles.channels(fixture())
        assertEquals(
            listOf("RPMValue", "MAPValue", "coolant", "egoCorrectionForVeAnalyze", "sd_present", "wbo0_hasFault", "VBatt"),
            channels,
        )
    }
}
