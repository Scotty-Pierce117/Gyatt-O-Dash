package dev.gyattodash.app

import android.content.pm.ActivityInfo
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pure orientation policy (Spec #112, Ticket A): the global Orientation setting
 * locks only the opened library dashboard viewer; every other visible surface
 * follows the device sensor.
 */
class OrientationPolicyTest {

    private val settings = listOf("sensor", "portrait", "landscape")

    @Test
    fun `the dashboard viewer locks portrait and landscape and follows the sensor otherwise`() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            requestedOrientationFor(OrientationSurface.DashboardViewer, "portrait"),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            requestedOrientationFor(OrientationSurface.DashboardViewer, "landscape"),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            requestedOrientationFor(OrientationSurface.DashboardViewer, "sensor"),
        )
    }

    @Test
    fun `every non-viewer surface follows the sensor for every setting`() {
        val nonViewer = OrientationSurface.entries.filterNot {
            it == OrientationSurface.DashboardViewer
        }
        // Shell tabs, edit mode, settings overlay, definitions overlay,
        // conversion wizard, paste editor, staged previews, preview window and
        // authoring window.
        assertEquals(9, nonViewer.size)
        for (surface in nonViewer) {
            for (setting in settings) {
                assertEquals(
                    "$surface under $setting must follow the sensor",
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                    requestedOrientationFor(surface, setting),
                )
            }
        }
    }

    @Test
    fun `every visibility and setting combination is covered`() {
        for (surface in OrientationSurface.entries) {
            for (setting in settings) {
                val expected = if (surface == OrientationSurface.DashboardViewer) {
                    when (setting) {
                        "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    }
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
                assertEquals(
                    "$surface / $setting",
                    expected,
                    requestedOrientationFor(surface, setting),
                )
            }
        }
    }

    @Test
    fun `an unknown orientation setting falls back to sensor`() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            requestedOrientationFor(OrientationSurface.DashboardViewer, "sideways"),
        )
    }

    @Test
    fun `orientation setting values normalize unknown values to sensor`() {
        for (valid in listOf("sensor", "portrait", "landscape")) {
            assertEquals(valid, normalizeOrientationSetting(valid))
        }
        for (invalid in listOf(null, "", "Sensor", "PORTRAIT", "sideways")) {
            assertEquals("sensor", normalizeOrientationSetting(invalid))
        }
    }

    @Test
    fun `the orientation choice labels and order are the documented ones`() {
        assertEquals(
            listOf("sensor", "portrait", "landscape"),
            ORIENTATION_VALUES,
        )
        assertEquals("Sensor", orientationLabel("sensor"))
        assertEquals("Portrait", orientationLabel("portrait"))
        assertEquals("Landscape", orientationLabel("landscape"))
    }
}
