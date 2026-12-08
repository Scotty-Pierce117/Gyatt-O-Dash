package dev.gyattodash.app

import dev.gyattodash.app.transport.Ms3
import dev.gyattodash.app.transport.Slices
import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.EntrySource
import dev.gyattodash.decoder.RawSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The poll reads only the bytes the dashboard needs, so the slicing has to be
 * right: a missing byte is a channel that reads nonsense, and an extra request
 * is a round trip the gauges feel.
 */
class SlicesTest {

    private fun raw(name: String, offset: Int, type: String = "u16") = ChannelEntry(
        name = name,
        source = EntrySource.raw,
        raw = RawSpec(offset, type),
    )

    @Test
    fun `nearby channels merge into one request`() {
        val slices = Slices.forManifest(
            listOf(raw("a", 18), raw("b", 22), raw("c", 26, "i16")),
        )
        // 18..28 covers all three, and the merge gap is cheaper than a request.
        assertEquals(listOf(18 to 10), slices.map { it.offset to it.count })
    }

    @Test
    fun `distant channels stay separate`() {
        val slices = Slices.forManifest(listOf(raw("a", 6), raw("b", 300)))
        assertEquals(2, slices.size)
        assertEquals(6, slices[0].offset)
        assertEquals(300, slices[1].offset)
    }

    @Test
    fun `a run longer than the count field is split`() {
        // Channels every 8 bytes merge into one long run, which then has to be
        // split because %2c cannot express more than 240.
        val entries = (0..400 step 8).map { raw("c$it", it) }
        val slices = Slices.forManifest(entries)

        assertTrue("expected a split, got ${slices.size}", slices.size >= 2)
        assertTrue(slices.all { it.count <= Slices.MAX_COUNT })
        assertEquals(0, slices.first().offset)
        assertEquals(402, slices.sumOf { it.count })
        // The pieces are contiguous: no byte is fetched twice or skipped.
        assertEquals(0, slices.first().offset)
        assertEquals(402, slices.last().offset + slices.last().count)
    }

    @Test
    fun `expression channels need no bytes`() {
        val expression = ChannelEntry(
            name = "computed",
            source = EntrySource.expression,
            expression = dev.gyattodash.decoder.Expr.Num(1.0),
        )
        val slices = Slices.forManifest(listOf(raw("a", 10), expression))
        assertEquals(1, slices.size)
        assertEquals(10, slices[0].offset)
    }

    @Test
    fun `the request carries offset and count big-endian`() {
        val payload = Ms3.ochPayload(0x1234, 0x0056)
        assertEquals(
            "720007" + "1234" + "0056",
            payload.joinToString("") { "%02x".format(it) },
        )
        // The full-block request is the same builder with 0 and 512.
        assertEquals(
            "72000700000200",
            Ms3.REALTIME_PAYLOAD.joinToString("") { "%02x".format(it) },
        )
    }
}
