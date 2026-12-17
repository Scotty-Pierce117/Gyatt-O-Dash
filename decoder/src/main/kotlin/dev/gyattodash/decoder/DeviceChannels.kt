/**
 * Channels the phone supplies itself.
 *
 * A bundle may place gauges that ask for a quantity no ECU publishes: the Z31
 * cluster's compass tape and G-meter are the motivating pair. The exporter
 * cannot resolve them, so they are absent from the channel manifest; the
 * viewer fills them from the device and the gauge binds by name, exactly as it
 * would to a decoded channel.
 *
 * The accepted names are the contract between the exporter's unresolved list
 * and this reader (`docs/spec/bundle-v1.md`, "Device channels").
 */
package dev.gyattodash.decoder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

enum class DeviceChannel(vararg val names: String) {
    /** Compass bearing, 0-360°, 0 = north. */
    COMPASS("compassHeading", "heading"),

    /** Acceleration along the screen's horizontal axis, in g. */
    G_FORCE("gForce", "accel", "lateralG"),
    ;

    /** The name this channel publishes under when it has a choice. */
    val primary: String get() = names.first()

    fun matches(name: String): Boolean = names.any { it.equals(name, ignoreCase = true) }

    companion object {
        /** The channel a name refers to, or null when it is an ECU channel. */
        fun of(name: String?): DeviceChannel? {
            if (name == null) return null
            return entries.firstOrNull { it.matches(name) }
        }
    }
}

/**
 * The documented dummy binding for purely static shell/painter gauges
 * (`docs/authoring-skill.md`: bind to `preview` with range `0..1`). An ECU
 * definition never publishes it, and the desktop exporter leaves it unresolved
 * without blocking export; it is not a real channel and must never be reported
 * as an unmapped channel or offered for conversion mapping.
 */
object PreviewChannel {
    const val NAME: String = "preview"

    fun matches(name: String?): Boolean =
        name?.trim()?.equals(NAME, ignoreCase = true) == true
}

private val json = Json { ignoreUnknownKeys = true }

/**
 * The device channels this bundle's gauges ask for.
 *
 * Scans every gauge's primary channel, its fallbacks and its named inputs, so a
 * gauge bound to `gForce` with `accel` as a fallback starts the accelerometer
 * whichever name the dashboard happens to use. An empty set means the dash
 * needs no sensor and the viewer should not wake one.
 */
fun Bundle.deviceChannels(): Set<DeviceChannel> {
    val found = mutableSetOf<DeviceChannel>()
    for (text in gaugesJson) {
        val gauge = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: continue
        val data = gauge["data"] as? JsonObject ?: continue
        DeviceChannel.of((data["channel"] as? JsonPrimitive)?.contentOrNull)?.let { found += it }
        (data["fallbacks"] as? JsonArray)?.forEach { entry ->
            DeviceChannel.of((entry as? JsonPrimitive)?.contentOrNull)?.let { found += it }
        }
        (data["inputs"] as? JsonObject)?.values?.forEach { input ->
            val channel = ((input as? JsonObject)?.get("channel") as? JsonPrimitive)?.contentOrNull
            DeviceChannel.of(channel)?.let { found += it }
        }
    }
    return found
}
