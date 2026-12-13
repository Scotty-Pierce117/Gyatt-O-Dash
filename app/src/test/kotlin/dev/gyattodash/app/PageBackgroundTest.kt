package dev.gyattodash.app

import dev.gyattodash.decoder.Backgrounds
import java.io.File
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The Background sheet's document writes, exercised against the same store
 * the sheet calls: the draft it reads back, the one write an Apply makes, and
 * the removal path.
 */
class PageBackgroundTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var library: File

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun newStore(): LibraryStore {
        library = tmp.newFolder("library")
        return LibraryStore(library)
    }

    private fun dash(store: LibraryStore, id: String): JsonObject =
        Json.parseToJsonElement(store.dashJson(id)!!).jsonObject

    private fun png(): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4,
    )

    @Test
    fun `the draft reads the page's colour and no image`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.setPageBackground(entry.id, "page-main", "#123456", null, null)

        val draft = pageBackgroundOf(dash(store, entry.id), "page-main")!!
        assertEquals("Main", draft.pageName)
        assertEquals("#123456", draft.color)
        assertNull(draft.imageId)
        assertFalse(draft.hasImage)
        assertNull(draft.dataUrl())
    }

    @Test
    fun `an apply writes the colour and the imported asset together`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val image = (Backgrounds.prepare(png()) as Backgrounds.Check.Accepted).image

        val text = store.setPageBackground(
            entry.id,
            "page-main",
            "#101820",
            image.id,
            image.toJson(),
        )!!

        val written = Json.parseToJsonElement(text).jsonObject
        val draft = pageBackgroundOf(written, "page-main")!!
        assertEquals("#101820", draft.color)
        assertEquals(image.id, draft.imageId)
        assertTrue(draft.hasImage)
        assertEquals("data:image/png;base64,${image.data}", draft.dataUrl())

        val images = ((written["assets"] as JsonObject)["images"] as JsonArray)
        assertEquals(1, images.size)
        assertEquals(
            Base64.getEncoder().encodeToString(png()),
            (images[0] as JsonObject)["data"]!!.let { (it as kotlinx.serialization.json.JsonPrimitive).content },
        )
    }

    @Test
    fun `removing the image drops the reference and the asset`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val image = (Backgrounds.prepare(png()) as Backgrounds.Check.Accepted).image
        store.setPageBackground(entry.id, "page-main", "#101820", image.id, image.toJson())

        val text = store.clearPageBackgroundImage(entry.id, "page-main")!!
        val draft = pageBackgroundOf(Json.parseToJsonElement(text).jsonObject, "page-main")!!
        assertNull(draft.imageId)
        assertFalse(draft.hasImage)
        assertEquals("the colour survives", "#101820", draft.color)
        assertTrue(
            "the unreferenced asset is pruned",
            ((Json.parseToJsonElement(text).jsonObject["assets"] as JsonObject)["images"] as JsonArray).isEmpty(),
        )
    }

    @Test
    fun `page ids are read in the host's order`() {
        val dash = Json.parseToJsonElement(
            """{"pages":[{"id":"first","name":"One","items":[]},""" +
                """{"id":"second","name":"Two","items":[]}]}""",
        ).jsonObject
        assertEquals("first", pageIdAt(dash, 0))
        assertEquals("second", pageIdAt(dash, 1))
        assertNull(pageIdAt(dash, 2))
    }

    @Test
    fun `a photo is sampled down to the long-edge target before it is decoded`() {
        // A 48 MP sensor (8160x6120) needs a 4x sample to reach 2048 px; a
        // smaller-than-target image is decoded whole.
        assertEquals(4, sampleSizeFor(8160, 6120, MAX_BACKGROUND_EDGE))
        assertEquals(2, sampleSizeFor(3000, 2000, MAX_BACKGROUND_EDGE))
        assertEquals(1, sampleSizeFor(2048, 1536, MAX_BACKGROUND_EDGE))
        assertEquals(1, sampleSizeFor(0, 0, MAX_BACKGROUND_EDGE))
        assertEquals(1, sampleSizeFor(4000, 3000, 0))
    }
}
