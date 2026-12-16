package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** Whole-dashboard extraction precedence (#77): nested gauge objects never win. */
class GaugeExtractionBundleTest {

    @Test
    fun `extracts the outer dashboard bundle rather than nested gauge documents`() {
        val gauge = """
            {
              "schema_version": 2,
              "id": "01J8DASHGAGE00000000000000",
              "name": "Oil Pressure Dial",
              "data": {"channel": "oilPressure", "range": {"min": 0, "max": 120}},
              "renderer": {"id": "analog-dial"}
            }
        """.trimIndent()
        val bundle = """
            {
              "kind": "gdash",
              "format_version": 2,
              "min_reader": 2,
              "dash": {"schema_version": 2, "name": "Track", "pages": []},
              "gauges": [$gauge],
              "channels": {}
            }
        """.trimIndent()
        val reply = "Here is the dashboard:\n```json\n$bundle\n```\nEnjoy."
        val extracted = assertNotNull(GaugeExtraction.extract(reply))
        assertEquals("gdash", extracted.document["kind"]!!.toString().trim('"'))
        assertIs<PastedDashboards.Check.Refused>(PastedDashboards.validate(extracted.text))
    }
}
