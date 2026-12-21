package dev.gyattodash.app

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * What the user chose on the settings screen.
 *
 * `null` means "the default", never "zero": the frame rate falls back to the
 * display's own rate and the poll rate to today's unpaced link, so a fresh
 * install behaves exactly as it did before settings existed. Appearance is the
 * exception: a fresh dash shows the system palette, and only an explicit off —
 * or a device too old to offer it — keeps the fixed dark scheme.
 */
@Serializable
data class Settings(
    /** `null` = the display's refresh rate; otherwise 24..that rate. */
    val frameRateFps: Int? = null,
    /** `null` = no artificial pacing; otherwise 1..20 Hz. */
    val pollHz: Int? = null,
    /**
     * Material You colours from the system, on unless turned off; the fixed dark
     * scheme is the fallback (and the only scheme before Android 12).
     */
    val dynamicColor: Boolean = true,
    /**
     * The Bluetooth SPP adapter to open, by the system's own address; `null`
     * means the USB-OTG cable, which auto-connects as it always has.
     */
    val bluetoothAddress: String? = null,
    /** The adapter's name when it was picked, for the chrome's return-to-USB label. */
    val bluetoothName: String? = null,
    /**
     * Adapter addresses whose slower-than-a-cable warning the user has seen.
     * Once per adapter, not once per session: pairing a different puck warns again.
     */
    val bluetoothWarned: List<String> = emptyList(),
    /**
     * The one active ECU definition (Spec #98, Ticket A item 3), by its stable
     * definition id; `null` = no active definition yet. Settings → Definitions
     * (Ticket B) writes it, and authoring/conversion (Ticket C) reads it.
     */
    val activeDefinitionId: String? = null,
    /**
     * Unmapped-channel warnings (Spec #98, Ticket D): the dismissible dashboard
     * banner and palette badges/warnings. On by default; turning it off hides
     * them permanently across restarts.
     */
    val unmappedWarningsEnabled: Boolean = true,
    /**
     * The global Orientation setting (Spec #112, ADR 0010): `sensor` follows
     * the device, `portrait` and `landscape` lock only the opened dashboard
     * viewer. Unknown values fall back to `sensor`.
     */
    val orientation: String = "sensor",
)

/**
 * The settings: one small JSON file beside the library, no framework.
 *
 * Takes a directory rather than a `Context` so the rules below are testable on
 * the JVM; the `Context` constructor is the Android-facing wrapper. Every
 * setter writes immediately — a car app is force-stopped, not closed.
 */
class SettingsStore(private val root: File) {

    constructor(context: Context) : this(context.filesDir)

    private val file = File(root, "settings.json")
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        // Every field is written, even when it equals its current default: a
        // choice must be recorded as a choice. With defaults elided, an "off"
        // under a default of `false` left no trace, and the later flip of that
        // default silently overrode the user (the dynamic-colour incident).
        encodeDefaults = true
    }

    fun load(): Settings {
        val loaded = try {
            if (file.isFile) json.decodeFromString<Settings>(file.readText()) else Settings()
        } catch (e: Exception) {
            // A corrupt settings file must not brick the app: defaults win.
            Settings()
        }
        return loaded.copy(orientation = normalizeOrientationSetting(loaded.orientation))
    }

    fun save(settings: Settings) {
        val clean = settings.copy(
            orientation = normalizeOrientationSetting(settings.orientation),
        )
        root.mkdirs()
        file.writeText(json.encodeToString(Settings.serializer(), clean))
    }

    fun setOrientation(orientation: String) {
        save(load().copy(orientation = normalizeOrientationSetting(orientation)))
    }

    fun setFrameRate(fps: Int?) {
        save(load().copy(frameRateFps = fps))
    }

    fun setPollHz(hz: Int?) {
        save(load().copy(pollHz = hz))
    }

    fun setDynamicColor(on: Boolean) {
        save(load().copy(dynamicColor = on))
    }

    fun setActiveDefinition(id: String?) {
        save(load().copy(activeDefinitionId = id?.trim()?.takeIf { it.isNotEmpty() }))
    }

    fun setUnmappedWarnings(enabled: Boolean) {
        save(load().copy(unmappedWarningsEnabled = enabled))
    }
}
