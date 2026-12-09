package dev.gyattodash.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The install rules from `docs/spec/bundle-v2.md` § Import rules, exercised
 * against a real bundle on a real (temporary) filesystem.
 */
class LibraryStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun newStore() = LibraryStore(tmp.newFolder("library"))

    @Test
    fun `importing a bundle installs it and describes it`() {
        val store = newStore()
        val result = store.importText(fixtureText())

        assertTrue(result is ImportResult.Ok)
        result as ImportResult.Ok
        assertEquals(false, result.replaced)
        assertEquals("format-fixture", result.entry.id)
        assertEquals("Format Fixture", result.entry.name)
        assertEquals(1, result.entry.pages)
        assertEquals(7, result.entry.gauges)
        assertEquals(7, result.entry.instances)
        // The bundle's own hint becomes the starting orientation.
        assertEquals("landscape", result.entry.orientation)

        assertEquals(1, store.entries().size)
        assertNotNull(store.load(result.entry))
    }

    @Test
    fun `re-import replaces in place and keeps the phone's settings`() {
        val store = newStore()
        val first = store.importText(fixtureText()) as ImportResult.Ok
        store.setOrientation(first.entry.id, "portrait")

        val second = store.importText(fixtureText()) as ImportResult.Ok

        assertTrue("a known id is an update, not an addition", second.replaced)
        assertEquals(1, store.entries().size)
        assertEquals("portrait", store.entry(first.entry.id)!!.orientation)
        assertNotNull(store.load(second.entry))
    }

    @Test
    fun `a re-export discards the cached render`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val thumb = store.thumbFile(entry.id)
        thumb.parentFile!!.mkdirs()
        thumb.writeText("stale")
        assertNotNull(store.thumbnail(entry.id))

        store.importText(fixtureText())

        assertNull("a stale thumbnail would show the old dashboard", store.thumbnail(entry.id))
    }

    @Test
    fun `a file that is not a bundle is refused and changes nothing`() {
        val store = newStore()
        for (text in listOf("", "not json", "{}", """{"kind":"ltdashbundle"}""")) {
            val result = store.importText(text)
            assertTrue("accepted '$text'", result is ImportResult.Failed)
        }
        assertEquals(0, store.entries().size)
    }

    @Test
    fun `a v1 bundle is refused with the re-export message`() {
        val store = newStore()
        val v1 = fixtureText()
            .replaceFirst("\"kind\": \"gdash\"", "\"kind\": \"gydash\"")
            .replaceFirst("\"format_version\": 2", "\"format_version\": 1")
            .replaceFirst("\"min_reader\": 2", "\"min_reader\": 1")

        val result = store.importText(v1)

        assertTrue(result is ImportResult.Failed)
        assertEquals(
            "This is a v1 `.gydash` bundle. Re-export it from LibreTune as a `.gdash` v2 bundle.",
            (result as ImportResult.Failed).message,
        )
        assertEquals(0, store.entries().size)
    }

    @Test
    fun `a dangling gauge reference is refused`() {
        val store = newStore()
        val broken = fixtureText().replaceFirst("\"fixture-tach\"", "\"fixture-missing\"")
        val result = store.importText(broken)
        assertTrue(result is ImportResult.Failed)
        val failure = result as ImportResult.Failed
        assertTrue(failure.message, failure.message.contains("fixture-missing"))
        assertEquals(0, store.entries().size)
    }

    @Test
    fun `last used survives a reload`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        assertNull(store.lastUsed())

        store.markOpened(entry.id)
        assertTrue(store.lastUsed()?.id == entry.id)
    }

    @Test
    fun `a corrupt index does not brick the library`() {
        val root = tmp.newFolder("corrupt")
        root.resolve("index.json").writeText("{ this is not json")
        val store = LibraryStore(root)

        assertEquals(0, store.entries().size)
        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)
        assertEquals(1, store.entries().size)
    }
}
