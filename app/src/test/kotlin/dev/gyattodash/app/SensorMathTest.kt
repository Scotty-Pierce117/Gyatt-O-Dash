package dev.gyattodash.app.sensors

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The compass and G-meter maths, against hand-built rotation matrices.
 *
 * Each matrix is the device's three axes written as world `(east, north, up)`
 * columns, which is exactly what `SensorManager` hands back row-major.
 */
class SensorMathTest {

    private val uprightNorth = doubleArrayOf(
        // device X = east, Y = up, Z = south (screen faces south, so the phone
        // looks north).
        1.0, 0.0, 0.0,
        0.0, 0.0, -1.0,
        0.0, 1.0, 0.0,
    )

    private val landscapeNorth = doubleArrayOf(
        // Rotated 90° CCW: device X = down, Y = east, Z = south.
        0.0, 1.0, 0.0,
        0.0, 0.0, -1.0,
        -1.0, 0.0, 0.0,
    )

    @Test
    fun `bearings wrap into 0-360`() {
        assertEquals(350.0, SensorMath.normalizeDegrees(-10.0), 1e-9)
        assertEquals(0.0, SensorMath.normalizeDegrees(360.0), 1e-9)
        assertEquals(5.0, SensorMath.normalizeDegrees(725.0), 1e-9)
    }

    @Test
    fun `an upright phone reports the way the screen faces`() {
        assertEquals(0.0, SensorMath.headingDegrees(uprightNorth), 1e-6)
    }

    @Test
    fun `a phone turned to face east reads 90`() {
        // Turn the upright phone 90° clockwise: it now looks east.
        val east = doubleArrayOf(
            0.0, 0.0, -1.0,
            -1.0, 0.0, 0.0,
            0.0, 1.0, 0.0,
        )
        assertEquals(90.0, SensorMath.headingDegrees(east), 1e-6)
    }

    @Test
    fun `a landscape phone still reads the way the screen faces`() {
        assertEquals(0.0, SensorMath.headingDegrees(landscapeNorth, SensorMath.ROTATION_90), 1e-6)
    }

    @Test
    fun `a phone lying flat falls back to its top edge`() {
        // Identity: X = east, Y = north, Z = up. The screen normal is vertical,
        // so the top edge (north) is the heading.
        val flat = doubleArrayOf(
            1.0, 0.0, 0.0,
            0.0, 1.0, 0.0,
            0.0, 0.0, 1.0,
        )
        assertEquals(0.0, SensorMath.headingDegrees(flat), 1e-6)
    }

    @Test
    fun `lateral acceleration follows the screen's right axis`() {
        // Portrait, accelerating east, screen right is east.
        val g = SensorMath.lateralG(doubleArrayOf(1.0, 0.0, 0.0), uprightNorth)
        assertEquals(1.0 / SensorMath.GRAVITY, g, 1e-6)
    }

    @Test
    fun `a landscape mount measures along the screen, not the device's long edge`() {
        // Landscape: screen right is device +Y (east); push east.
        val g = SensorMath.lateralG(doubleArrayOf(0.0, 1.0, 0.0), landscapeNorth, SensorMath.ROTATION_90)
        assertEquals(1.0 / SensorMath.GRAVITY, g, 1e-6)
    }

    @Test
    fun `acceleration across the screen is negative`() {
        val g = SensorMath.lateralG(doubleArrayOf(-2.0, 0.0, 0.0), uprightNorth)
        assertEquals(-2.0 / SensorMath.GRAVITY, g, 1e-6)
    }

    @Test
    fun `vertical acceleration does not leak into lateral`() {
        // Device Y is up in the upright frame; the screen's right is horizontal.
        val g = SensorMath.lateralG(doubleArrayOf(0.0, 9.8, 0.0), uprightNorth)
        assertTrue("vertical motion showed as $g g", abs(g) < 1e-9)
    }

    @Test
    fun `the gravity filter primes on the first sample and then tracks motion`() {
        val filter = GravityFilter(tauMs = 100.0)
        val primed = filter.subtract(doubleArrayOf(0.0, 0.0, 9.8), 20.0)
        assertEquals(0.0, primed[2], 1e-9)

        // A 1 m/s² step on X leaks only as much as the gravity estimate moved.
        val first = filter.subtract(doubleArrayOf(1.0, 0.0, 9.8), 20.0)
        assertTrue("first motion sample was ${first[0]}", first[0] in 0.7..1.0)

        repeat(50) { filter.subtract(doubleArrayOf(1.0, 0.0, 9.8), 20.0) }
        val settled = filter.subtract(doubleArrayOf(1.0, 0.0, 9.8), 20.0)
        assertTrue("a steady acceleration was still reported as motion: ${settled[0]}", settled[0] < 0.01)
        assertTrue("vertical drift: ${settled[2]}", abs(settled[2]) < 0.01)
    }
}
