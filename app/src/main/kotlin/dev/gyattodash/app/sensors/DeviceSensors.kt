/**
 * The phone's own instruments: a compass bearing and a lateral G-meter.
 *
 * Gauges in a bundle may ask for channels no ECU publishes. This class fills
 * them from the device and pushes them into the WebView through
 * `GyattHost.setDeviceValues`, so a gauge binds to them exactly as it binds to a
 * decoded channel.
 *
 * Rules that matter (spec: "Device channels"):
 *  - a device with no such sensor publishes nothing, and the gauge stays
 *    unbound - never a substituted 0;
 *  - an uncalibrated magnetometer publishes no heading, and asks the user to
 *    calibrate once;
 *  - nothing is registered while the dash is not visible.
 */
package dev.gyattodash.app.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import dev.gyattodash.app.Diag
import dev.gyattodash.decoder.DeviceChannel

class DeviceSensors(
    context: Context,
    private val channels: Set<DeviceChannel>,
    /** `Surface.ROTATION_*` of the screen right now; the mount can change. */
    private val displayRotation: () -> Int,
    private val onValues: (Map<String, Double>) -> Unit,
    private val onHint: (String?) -> Unit,
) : SensorEventListener {

    private val manager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    /** Orientation, for both the bearing and the screen axes. */
    private val rotationSensor: Sensor? =
        manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: manager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

    private val linear = manager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val accelerometer = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    /** True when [rotationSensor] knows north; a game rotation vector does not. */
    private val headingCapable: Boolean =
        rotationSensor?.type == Sensor.TYPE_ROTATION_VECTOR

    /** `getRotationMatrixFromVector` writes floats; the maths runs in doubles. */
    private val matrix = FloatArray(9)
    private val matrixD = DoubleArray(9)
    private val gravity = GravityFilter()

    private var accuracy = SensorManager.SENSOR_STATUS_ACCURACY_LOW
    private var lastHeading: Double? = null
    private var lastG: Double? = null
    private var lastAccelAt = 0L
    private var running = false

    private val wantsCompass = DeviceChannel.COMPASS in channels
    private val wantsG = DeviceChannel.G_FORCE in channels

    /** True when at least one requested channel can actually be produced. */
    val available: Boolean
        get() = (wantsCompass && headingCapable && rotationSensor != null) ||
            (wantsG && rotationSensor != null && (linear != null || accelerometer != null))

    fun start() {
        if (running) return
        running = true
        lastAccelAt = 0L

        if (rotationSensor != null && (wantsCompass || wantsG)) {
            manager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_UI)
        }
        val motion = linear ?: accelerometer
        if (wantsG && motion != null) {
            manager.registerListener(this, motion, SensorManager.SENSOR_DELAY_GAME)
        }

        Diag.event(
            "sensors",
            "start compass=${wantsCompass && headingCapable && rotationSensor != null}" +
                " g=${wantsG && motion != null}" +
                " linear=${linear != null}" +
                " rotation=${rotationSensor?.name ?: "none"}",
        )
        if (wantsCompass && (!headingCapable || rotationSensor == null)) {
            Diag.event("sensors", "no compass on this device")
        }
        if (wantsG && (motion == null || rotationSensor == null)) {
            Diag.event("sensors", "no G-meter on this device")
        }
    }

    fun stop() {
        if (!running) return
        running = false
        manager.unregisterListener(this)
        onHint(null)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR ->
                onOrientation(event.values)

            Sensor.TYPE_LINEAR_ACCELERATION ->
                onMotion(toDoubles(event.values), event.timestamp)

            Sensor.TYPE_ACCELEROMETER -> {
                val dt = dtMs(event.timestamp)
                onMotion(gravity.subtract(toDoubles(event.values), dt), event.timestamp)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, newAccuracy: Int) {
        if (sensor.type != rotationSensor?.type) return
        accuracy = newAccuracy
        if (!wantsCompass || !headingCapable) return

        if (newAccuracy < SensorManager.SENSOR_STATUS_ACCURACY_LOW) {
            // Uncalibrated: leave the gauge unbound and ask for a figure eight.
            lastHeading = null
            onHint("Compass: move the phone in a figure eight")
            publish()
        } else {
            onHint(null)
        }
    }

    private fun onOrientation(values: FloatArray) {
        // Fills `matrix` in place; the rotation vector is always 3 or 4 floats.
        SensorManager.getRotationMatrixFromVector(matrix, values)
        if (!wantsCompass || !headingCapable) return
        if (accuracy < SensorManager.SENSOR_STATUS_ACCURACY_LOW) return
        lastHeading = SensorMath.headingDegrees(rotationMatrix(), displayRotation())
        publish()
    }

    private fun onMotion(sample: DoubleArray, timestampNs: Long) {
        if (!wantsG || rotationSensor == null) return
        lastAccelAt = timestampNs
        lastG = SensorMath.lateralG(sample, rotationMatrix(), displayRotation())
        publish()
    }

    /** The current orientation as doubles; the sensor API only writes floats. */
    private fun rotationMatrix(): DoubleArray {
        for (i in 0 until 9) matrixD[i] = matrix[i].toDouble()
        return matrixD
    }

    /** Milliseconds since the previous sample, clamped so a stall cannot skew the filter. */
    private fun dtMs(timestampNs: Long): Double {
        if (lastAccelAt == 0L) return 20.0
        return ((timestampNs - lastAccelAt) / 1_000_000.0).coerceIn(1.0, 100.0)
    }

    private fun toDoubles(values: FloatArray): DoubleArray =
        doubleArrayOf(values[0].toDouble(), values[1].toDouble(), values[2].toDouble())

    private fun publish() {
        val out = mutableMapOf<String, Double>()
        if (wantsCompass && headingCapable) {
            lastHeading?.let { heading -> DeviceChannel.COMPASS.names.forEach { out[it] = heading } }
        }
        if (wantsG) {
            lastG?.let { g -> DeviceChannel.G_FORCE.names.forEach { out[it] = g } }
        }
        if (out.isNotEmpty()) onValues(out)
    }
}
