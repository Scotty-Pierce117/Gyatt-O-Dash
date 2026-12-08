package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which device channels a bundle asks the phone to supply (spec: "Device channels"). */
class DeviceChannelsTest {

    private fun fixture(): Bundle {
        val path = File(System.getProperty("gydash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gydash")
        return Bundle.parse(path.readText())
    }

    private fun bundleWith(gauges: String): Bundle {
        val text = """
            {
              "kind": "gydash",
              "format_version": 1,
              "min_reader": 1,
              "dashboard_id": "device-channels",
              "channels": {
                "block_size": 512,
                "has_status_byte": true,
                "entries": [ { "name": "rpm", "source": "raw", "raw": { "offset": 0, "type": "u16" } } ]
              },
              "gauges": [ $gauges ]
            }
        """.trimIndent()
        return Bundle.parse(text)
    }

    @Test
    fun `the format fixture needs no device channel`() {
        assertEquals(emptySet(), fixture().deviceChannels())
    }

    @Test
    fun `a compass and a G-meter start both`() {
        val bundle = bundleWith(
            """
            { "id": "c", "name": "Compass", "data": { "channel": "compassHeading", "range": { "min": 0, "max": 360 } } },
            { "id": "g", "name": "G-Meter", "data": { "channel": "gForce", "fallbacks": ["accel", "lateralG"], "range": { "min": -1.5, "max": 1.5 } } }
            """.trimIndent(),
        )
        assertEquals(setOf(DeviceChannel.COMPASS, DeviceChannel.G_FORCE), bundle.deviceChannels())
    }

    @Test
    fun `a fallback alone is enough`() {
        val bundle = bundleWith(
            """{ "id": "c", "name": "Compass", "data": { "channel": "gps_course", "fallbacks": ["heading"] } }""",
        )
        assertEquals(setOf(DeviceChannel.COMPASS), bundle.deviceChannels())
    }

    @Test
    fun `a named input starts the sensor too`() {
        val bundle = bundleWith(
            """{ "id": "x", "name": "Slip", "data": { "channel": "rpm", "inputs": { "lat": { "channel": "lateralG", "range": { "min": -1.5, "max": 1.5 } } } } }""",
        )
        assertEquals(setOf(DeviceChannel.G_FORCE), bundle.deviceChannels())
    }

    @Test
    fun `names match case-insensitively`() {
        val bundle = bundleWith(
            """{ "id": "c", "name": "Compass", "data": { "channel": "COMPASSHEADING" } }""",
        )
        assertTrue(bundle.deviceChannels().contains(DeviceChannel.COMPASS))
    }

    @Test
    fun `an ECU channel is not a device channel`() {
        val bundle = bundleWith(
            """{ "id": "r", "name": "Tach", "data": { "channel": "rpm", "fallbacks": ["RPMValue"] } }""",
        )
        assertEquals(emptySet(), bundle.deviceChannels())
    }
}
