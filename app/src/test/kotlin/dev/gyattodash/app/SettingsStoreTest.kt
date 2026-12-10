package dev.gyattodash.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals(false, settings.dynamicColor)
        assertEquals(Settings(), settings)
    }

    @Test
    fun `every field survives a round trip`() {
        val root = tmp.newFolder("round-trip")
        val first = SettingsStore(root)
        first.setFrameRate(60)
        first.setPollHz(10)
        first.setDynamicColor(true)

        // A new process: a fresh store reads the same file.
        val reloaded = SettingsStore(root).load()

        assertEquals(60, reloaded.frameRateFps)
        assertEquals(10, reloaded.pollHz)
        assertEquals(true, reloaded.dynamicColor)
    }

    @Test
    fun `a setter keeps the fields it does not touch`() {
        val store = newStore()
        store.save(Settings(frameRateFps = 45, pollHz = 5, dynamicColor = true))

        store.setPollHz(20)

        assertEquals(Settings(frameRateFps = 45, pollHz = 20, dynamicColor = true), store.load())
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
    fun `a corrupt file falls back to the defaults`() {
        val root = tmp.newFolder("corrupt")
        File(root, "settings.json").writeText("{ this is not json")
        val store = SettingsStore(root)

        assertEquals(Settings(), store.load())
        // And the next write heals it.
        store.setDynamicColor(true)
        assertEquals(true, SettingsStore(root).load().dynamicColor)
    }
}
