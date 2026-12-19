package dev.gyattodash.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The settings file, exercised on a real (temporary) filesystem: the defaults a
 * fresh install runs on, and that every field survives a restart.
 */
class SettingsStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newStore() = SettingsStore(tmp.newFolder("settings"))

    @Test
    fun `a fresh install runs on the documented defaults`() {
        val settings = newStore().load()

        assertNull("no cap means the display's own rate", settings.frameRateFps)
        assertNull("no target means the unpaced link", settings.pollHz)
        assertEquals("dynamic colour is on unless turned off", true, settings.dynamicColor)
        assertNull("no adapter means the USB cable", settings.bluetoothAddress)
        assertNull(settings.bluetoothName)
        assertEquals("nothing has warned yet", emptyList<String>(), settings.bluetoothWarned)
        assertEquals("the dashboard follows the sensor until told otherwise", "sensor", settings.orientation)
        assertEquals(Settings(), settings)
    }

    @Test
    fun `the Bluetooth choice and its warning survive a restart`() {
        val root = tmp.newFolder("bluetooth")
        val store = SettingsStore(root)
        store.save(
            Settings(
                bluetoothAddress = "AA:BB:CC:DD:EE:FF",
                bluetoothName = "BT578",
                bluetoothWarned = listOf("AA:BB:CC:DD:EE:FF"),
            ),
        )

        val reloaded = SettingsStore(root).load()

        assertEquals("the adapter choice is the transport choice", "AA:BB:CC:DD:EE:FF", reloaded.bluetoothAddress)
        assertEquals("BT578", reloaded.bluetoothName)
        assertEquals(listOf("AA:BB:CC:DD:EE:FF"), reloaded.bluetoothWarned)
    }

    @Test
    fun `an absent dynamic colour field resolves to on`() {
        // A settings file written before the field existed, or by hand: only
        // the field's absence, not a stored value, means "the default".
        val root = tmp.newFolder("absent")
        File(root, "settings.json").writeText("""{ "pollHz": 10 }""")

        val settings = SettingsStore(root).load()

        assertEquals(10, settings.pollHz)
        assertEquals(true, settings.dynamicColor)
    }

    @Test
    fun `dynamic colour turned off stays off`() {
        val root = tmp.newFolder("off")
        SettingsStore(root).setDynamicColor(false)

        // A new process must not re-apply the default over the user's choice.
        assertEquals(false, SettingsStore(root).load().dynamicColor)
    }

    @Test
    fun `every field survives a round trip`() {
        val root = tmp.newFolder("round-trip")
        val first = SettingsStore(root)
        first.setFrameRate(60)
        first.setPollHz(10)
        first.setDynamicColor(true)
        first.setOrientation("landscape")

        // A new process: a fresh store reads the same file.
        val reloaded = SettingsStore(root).load()

        assertEquals(60, reloaded.frameRateFps)
        assertEquals(10, reloaded.pollHz)
        assertEquals(true, reloaded.dynamicColor)
        assertEquals("landscape", reloaded.orientation)
    }

    @Test
    fun `a setter keeps the fields it does not touch`() {
        val store = newStore()
        store.save(Settings(frameRateFps = 45, pollHz = 5, dynamicColor = true, orientation = "portrait"))

        store.setPollHz(20)

        assertEquals(
            Settings(
                frameRateFps = 45,
                pollHz = 20,
                dynamicColor = true,
                orientation = "portrait",
            ),
            store.load(),
        )
    }

    @Test
    fun `the orientation setting defaults to sensor and survives a restart`() {
        val root = tmp.newFolder("orientation")
        val store = SettingsStore(root)
        assertEquals("sensor", store.load().orientation)

        store.setPollHz(10)
        store.setOrientation("landscape")
        assertEquals("landscape", SettingsStore(root).load().orientation)
        // Choosing an orientation preserves every other setting.
        assertEquals(10, SettingsStore(root).load().pollHz)

        store.setOrientation("portrait")
        assertEquals("portrait", SettingsStore(root).load().orientation)

        store.setOrientation("sensor")
        assertEquals("sensor", SettingsStore(root).load().orientation)
    }

    @Test
    fun `an unknown orientation value falls back to sensor when written`() {
        val root = tmp.newFolder("bad-orientation")
        val store = SettingsStore(root)
        store.setOrientation("landscape")

        store.setOrientation("sideways")

        assertEquals("sensor", SettingsStore(root).load().orientation)
        val text = File(root, "settings.json").readText()
        assertTrue(
            "an invalid choice must be healed on write: $text",
            text.contains("\"orientation\": \"sensor\""),
        )

        // Direct saves are validated too: the app's settings callback uses save.
        store.save(Settings(orientation = "diagonal"))
        assertEquals("sensor", SettingsStore(root).load().orientation)
        val saved = File(root, "settings.json").readText()
        assertTrue(saved, saved.contains("\"orientation\": \"sensor\""))
    }

    @Test
    fun `an older settings file without orientation decodes as sensor`() {
        val root = tmp.newFolder("old-orientation-settings")
        File(root, "settings.json").writeText("""{ "pollHz": 10 }""")
        assertEquals("sensor", SettingsStore(root).load().orientation)
    }

    @Test
    fun `an invalid stored orientation decodes as sensor`() {
        val root = tmp.newFolder("invalid-stored-orientation")
        File(root, "settings.json").writeText(
            """{ "pollHz": 10, "orientation": "sideways" }""",
        )
        val loaded = SettingsStore(root).load()
        assertEquals(10, loaded.pollHz)
        assertEquals("sensor", loaded.orientation)
    }

    @Test
    fun `an explicit sensor choice is written to the file`() {
        // encodeDefaults keeps the explicit choice on disk like every other field.
        val root = tmp.newFolder("explicit-orientation")
        SettingsStore(root).setOrientation("sensor")

        val text = File(root, "settings.json").readText()
        assertTrue(text, text.contains("\"orientation\": \"sensor\""))
    }

    @Test
    fun `null is written as the default rather than zero`() {
        val store = newStore()
        store.save(Settings(frameRateFps = 60, pollHz = 10, dynamicColor = false))

        store.setFrameRate(null)
        store.setPollHz(null)

        val settings = store.load()
        assertNull(settings.frameRateFps)
        assertNull(settings.pollHz)
        assertEquals(false, settings.dynamicColor)
    }

    @Test
    fun `a choice is written to the file even when it equals the default`() {
        // The blind spot the dynamic-colour flip exposed: the tests above only
        // read values back through the same serializer, so an elided default
        // looked identical to a stored choice. The file text is the contract.
        val root = tmp.newFolder("explicit")
        SettingsStore(root).setDynamicColor(false)

        val text = File(root, "settings.json").readText()
        assertTrue(
            "an explicit off must name the field: $text",
            text.contains("\"dynamicColor\""),
        )
        assertTrue("and record the value: $text", text.contains("\"dynamicColor\": false"))
    }

    @Test
    fun `the active definition id defaults to none and survives a restart`() {
        val root = tmp.newFolder("active-definition")
        assertEquals(null, SettingsStore(root).load().activeDefinitionId)

        val store = SettingsStore(root)
        store.setActiveDefinition("bundled-speeduino")
        store.setPollHz(10)

        val reloaded = SettingsStore(root).load()
        assertEquals("bundled-speeduino", reloaded.activeDefinitionId)
        assertEquals(10, reloaded.pollHz)

        // Clearing writes the explicit null choice (encodeDefaults keeps it).
        store.setActiveDefinition(null)
        assertNull(SettingsStore(root).load().activeDefinitionId)
        val text = File(root, "settings.json").readText()
        assertTrue("cleared active id must be written: $text", text.contains("\"activeDefinitionId\": null"))
    }

    @Test
    fun `an older settings file without an active definition decodes as none`() {
        val root = tmp.newFolder("old-settings")
        File(root, "settings.json").writeText("""{ "pollHz": 10 }""")
        assertNull(SettingsStore(root).load().activeDefinitionId)
    }

    @Test
    fun `unmapped warnings are on by default and the permanent off switch survives a restart`() {
        val root = tmp.newFolder("unmapped-warnings")
        assertEquals(true, SettingsStore(root).load().unmappedWarningsEnabled)

        SettingsStore(root).setUnmappedWarnings(false)

        assertEquals(false, SettingsStore(root).load().unmappedWarningsEnabled)
        val text = File(root, "settings.json").readText()
        assertTrue(
            "the permanent off choice must be written: $text",
            text.contains("\"unmappedWarningsEnabled\": false"),
        )
        // Other settings survive the toggle and it can be turned back on.
        SettingsStore(root).setPollHz(5)
        assertEquals(5, SettingsStore(root).load().pollHz)
        assertEquals(false, SettingsStore(root).load().unmappedWarningsEnabled)
        SettingsStore(root).setUnmappedWarnings(true)
        assertEquals(true, SettingsStore(root).load().unmappedWarningsEnabled)
    }

    @Test
    fun `an older settings file without the warnings field decodes it as on`() {
        val root = tmp.newFolder("old-warnings-settings")
        File(root, "settings.json").writeText("""{ "pollHz": 10 }""")
        assertEquals(true, SettingsStore(root).load().unmappedWarningsEnabled)
    }

    @Test
    fun `a corrupt file falls back to the defaults`() {
        val root = tmp.newFolder("corrupt")
        File(root, "settings.json").writeText("{ this is not json")
        val store = SettingsStore(root)

        assertEquals(Settings(), store.load())
        // And the next write heals it.
        store.setDynamicColor(false)
        assertEquals(false, SettingsStore(root).load().dynamicColor)
    }
}
