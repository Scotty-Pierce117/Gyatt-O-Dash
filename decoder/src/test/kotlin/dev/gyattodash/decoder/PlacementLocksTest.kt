package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The phone-side placement-lock sidecar codec. */
class PlacementLocksTest {

    @Test
    fun `empty locks encode to null so the file is removed`() {
        assertNull(PlacementLocks.encode(emptySet()))
    }

    @Test
    fun `encode sorts keys and round trips through decode`() {
        val keys = setOf("page-b::ref-2", "page-a::ref-1")
        val encoded = PlacementLocks.encode(keys)!!
        val root = Json.parseToJsonElement(encoded).jsonObject
        assertEquals("gyatt-placement-locks", root["kind"]!!.jsonPrimitive.content)
        assertEquals(1, root["version"]!!.jsonPrimitive.content.toInt())
        assertEquals(
            listOf("page-a::ref-1", "page-b::ref-2"),
            root["locked"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(keys, PlacementLocks.decode(encoded))
    }

    @Test
    fun `an empty locked array is valid and decodes to the empty set`() {
        val text = """{"kind":"gyatt-placement-locks","version":1,"locked":[]}"""
        assertEquals(emptySet(), PlacementLocks.decode(text))
    }

    @Test
    fun `malformed JSON or wrong shape decodes to null`() {
        assertNull(PlacementLocks.decode("{ not json"))
        assertNull(PlacementLocks.decode("[]"))
        assertNull(PlacementLocks.decode("""{"kind":"other","version":1,"locked":[]}"""))
        assertNull(PlacementLocks.decode("""{"kind":"gyatt-placement-locks","version":2,"locked":[]}"""))
        assertNull(PlacementLocks.decode("""{"kind":"gyatt-placement-locks","version":1,"locked":"x"}"""))
        assertNull(PlacementLocks.decode("""{"kind":"gyatt-placement-locks","version":1,"locked":[1]}"""))
        assertNull(PlacementLocks.decode("""{"kind":"gyatt-placement-locks","version":1,"locked":["no-delimiter"]}"""))
    }

    @Test
    fun `keys round trip page and gauge ref`() {
        val key = PlacementLocks.key("page-main", "fixture-tach")
        assertEquals("page-main::fixture-tach", key)
        assertEquals("page-main", PlacementLocks.pageId(key))
        assertEquals("fixture-tach", PlacementLocks.gaugeRef(key))
    }
}
