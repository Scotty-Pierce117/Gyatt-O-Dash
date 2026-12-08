/**
 * The sensor maths, kept free of Android types so it runs in a plain JVM test.
 *
 * Two quantities come out of the device: a compass bearing and a lateral
 * acceleration. Both are derived from the rotation matrix `SensorManager`
 * builds from the rotation vector, so the code here takes that matrix and a
 * display rotation and returns numbers in the gauge's units.
 *
 * Conventions (Android's): the rotation matrix maps **device** vectors into the
 * world frame `(east, north, up)`; device `+X` is the screen's right in the
 * natural portrait orientation, `+Y` is up, `+Z` is out of the screen toward
 * the viewer. Display rotations are `Surface.ROTATION_*` values, `0..3`.
 */
package dev.gyattodash.app.sensors

import kotlin.math.abs
import kotlin.math.atan2

object SensorMath {
    const val GRAVITY = 9.80665

    /** `Surface.ROTATION_0`. */
    const val ROTATION_0 = 0

    /** `Surface.ROTATION_90`. */
    const val ROTATION_90 = 1

    /** `Surface.ROTATION_180`. */
    const val ROTATION_180 = 2

    /** `Surface.ROTATION_270`. */
    const val ROTATION_270 = 3

    /** Wrap a bearing into `[0, 360)`. */
    fun normalizeDegrees(degrees: Double): Double {
        val wrapped = degrees % 360.0
        return if (wrapped < 0) wrapped + 360.0 else wrapped
    }

    /**
     * The screen's right axis, expressed in the device's natural frame.
     *
     * These are the canonical `remapCoordinateSystem` axes for each display
     * rotation: the screen's right is the device's `+X` at 0°, `+Y` at 90°,
     * `-X` at 180° and `-Y` at 270°.
     */
    fun screenRight(displayRotation: Int): DoubleArray = when (displayRotation) {
        ROTATION_90 -> doubleArrayOf(0.0, 1.0, 0.0)
        ROTATION_180 -> doubleArrayOf(-1.0, 0.0, 0.0)
        ROTATION_270 -> doubleArrayOf(0.0, -1.0, 0.0)
        else -> doubleArrayOf(1.0, 0.0, 0.0)
    }

    /** The screen's up axis in the device's natural frame. */
    fun screenUp(displayRotation: Int): DoubleArray = when (displayRotation) {
        ROTATION_90 -> doubleArrayOf(-1.0, 0.0, 0.0)
        ROTATION_180 -> doubleArrayOf(0.0, -1.0, 0.0)
        ROTATION_270 -> doubleArrayOf(1.0, 0.0, 0.0)
        else -> doubleArrayOf(0.0, 1.0, 0.0)
    }

    /** Rotate a device-frame vector into the world frame with a row-major matrix. */
    fun world(vector: DoubleArray, rotation: DoubleArray): DoubleArray = doubleArrayOf(
        rotation[0] * vector[0] + rotation[1] * vector[1] + rotation[2] * vector[2],
        rotation[3] * vector[0] + rotation[4] * vector[1] + rotation[5] * vector[2],
        rotation[6] * vector[0] + rotation[7] * vector[1] + rotation[8] * vector[2],
    )

    /**
     * Compass bearing in degrees, 0 = north, 90 = east.
     *
     * The screen's outward normal (`-Z`) is where the phone looks, which is the
     * car's forward direction for a dash-mounted phone. A phone lying flat has
     * no forward, so the screen's top edge is used instead.
     */
    fun headingDegrees(rotation: DoubleArray, displayRotation: Int = ROTATION_0): Double {
        var east = -rotation[2]
        var north = -rotation[5]
        val up = -rotation[8]
        if (abs(up) > 0.9) {
            val u = world(screenUp(displayRotation), rotation)
            east = u[0]
            north = u[1]
        }
        if (abs(east) < 1e-9 && abs(north) < 1e-9) return 0.0
        return normalizeDegrees(Math.toDegrees(atan2(east, north)))
    }

    /**
     * Acceleration along the screen's horizontal axis, in g.
     *
     * Positive is toward the screen's right. Pass **linear** acceleration (or
     * accelerometer minus gravity); gravity left in the sample would show as a
     * constant offset.
     */
    fun lateralG(
        acceleration: DoubleArray,
        rotation: DoubleArray,
        displayRotation: Int = ROTATION_0,
    ): Double {
        val a = world(acceleration, rotation)
        val right = world(screenRight(displayRotation), rotation)
        val along = a[0] * right[0] + a[1] * right[1] + a[2] * right[2]
        return along / GRAVITY
    }
}

/**
 * Removes gravity from an accelerometer stream.
 *
 * Used only when the device has no `TYPE_LINEAR_ACCELERATION`: the gravity
 * vector is a slow low-pass of the sample, and what is left is the motion. The
 * first sample primes the estimate and returns zero, so a resting phone reads
 * 0 g rather than whatever it happened to catch.
 */
class GravityFilter(private val tauMs: Double = 800.0) {
    private val gravity = DoubleArray(3)
    private var primed = false

    fun subtract(sample: DoubleArray, dtMs: Double): DoubleArray {
        if (!primed) {
            for (i in 0..2) gravity[i] = sample[i]
            primed = true
            return DoubleArray(3)
        }
        val alpha = (dtMs / tauMs).coerceIn(0.0, 1.0)
        val out = DoubleArray(3)
        for (i in 0..2) {
            gravity[i] += (sample[i] - gravity[i]) * alpha
            out[i] = sample[i] - gravity[i]
        }
        return out
    }
}
