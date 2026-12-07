package dev.gyattodash.app

import dev.gyattodash.app.transport.Ms3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wire layer, pinned against a captured MS3 request frame.
 *
 * A wrong byte here looks exactly like "no ECU" on the bench, so the encoder is
 * checked against the researched frame rather than against itself, and the
 * parser against a realistic 513-byte response (status byte + the 512-byte
 * channel block an MS3 1.5.x definition declares).
 */
class Ms3Test {

    private companion object {
        /** status byte + 512-byte block, which is what the ECU sends back. */
        const val RESPONSE_PAYLOAD = 513
    }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    private fun responsePayload(): ByteArray =
        ByteArray(RESPONSE_PAYLOAD) { (it * 7 and 0xFF).toByte() }.also { it[0] = 0 }

    @Test
    fun `the realtime request matches the captured frame`() {
        // `r 00 07 0000 0200`: size = payload length, CRC-32 over the payload.
        assertEquals(
            "0007" + "72000700000200" + "668da0ee",
            Ms3.frame(Ms3.REALTIME_PAYLOAD).hex(),
        )
    }

    @Test
    fun `a valid response round-trips through the parser`() {
        val payload = responsePayload()
        val frame = Ms3.frame(payload)
        val parser = Ms3.Parser(expectPayload = RESPONSE_PAYLOAD)

        val payloads = parser.feed(frame, frame.size)

        assertEquals(1, payloads.size)
        assertEquals(payload.hex(), payloads[0].hex())
        assertEquals(1, parser.frames)
    }

    @Test
    fun `a frame split across reads is reassembled`() {
        val payload = responsePayload()
        val frame = Ms3.frame(payload)
        val parser = Ms3.Parser(expectPayload = RESPONSE_PAYLOAD)

        val first = parser.feed(frame.copyOfRange(0, 100), 100)
        val second = parser.feed(frame.copyOfRange(100, frame.size), frame.size - 100)

        assertEquals(0, first.size)
        assertEquals(1, second.size)
        assertEquals(payload.hex(), second[0].hex())
    }

    @Test
    fun `the parser resynchronises after garbage`() {
        val payload = responsePayload()
        // A plausible-looking size at the head (0x007F) is exactly the case that
        // stalled the first implementation.
        val junk = byteArrayOf(0xFF.toByte(), 0x00, 0x7F, 0x13)
        val frame = Ms3.frame(payload)
        val whole = junk + frame

        val parser = Ms3.Parser(expectPayload = RESPONSE_PAYLOAD)
        val payloads = parser.feed(whole, whole.size)

        assertEquals(1, payloads.size)
        assertEquals(payload.hex(), payloads[0].hex())
    }

    @Test
    fun `two frames in one read both come out`() {
        val payload = responsePayload()
        val frame = Ms3.frame(payload)
        val two = frame + frame

        val parser = Ms3.Parser(expectPayload = RESPONSE_PAYLOAD)
        val payloads = parser.feed(two, two.size)

        assertEquals(2, payloads.size)
        assertEquals(2, parser.frames)
    }

    @Test
    fun `a corrupted frame is rejected, not delivered`() {
        val frame = Ms3.frame(responsePayload())
        frame[frame.size - 1] = (frame[frame.size - 1].toInt() xor 0xFF).toByte()

        val parser = Ms3.Parser(expectPayload = RESPONSE_PAYLOAD)
        val payloads = parser.feed(frame, frame.size)

        assertTrue("a bad CRC must not produce channel values", payloads.isEmpty())
    }

    @Test
    fun `an absurd size field does not stall the parser`() {
        // More junk than a partial frame could occupy, so the buffer must be
        // trimmed instead of growing for ever waiting for an impossible frame.
        val bad = ByteArray(1200) { 0xFF.toByte() }
        val parser = Ms3.Parser(expectPayload = RESPONSE_PAYLOAD)

        val payloads = parser.feed(bad, bad.size)

        assertTrue(payloads.isEmpty())
        assertTrue(parser.rejected > 0)
    }
}
