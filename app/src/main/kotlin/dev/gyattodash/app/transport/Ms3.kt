package dev.gyattodash.app.transport

import java.util.zip.CRC32

/**
 * The MS3 realtime exchange, as the firmware actually speaks it.
 *
 * `msEnvelope_1.0`: `size(2) || payload || crc32(4)`, big-endian, where **`size`
 * is the payload length, not the frame length** (total = `size + 6`) and the CRC
 * covers the payload. Verified against the researched request frame: the payload
 * `72 00 07 00 00 02 00` produces CRC `668da0ee`, byte for byte.
 *
 * The request is `r` + CAN id `0x0007` + offset `0x0000` + count `0x0200` (512
 * bytes), which is the whole channel block on an MS3 1.5.x definition.
 */
object Ms3 {

    /** `r 00 07 0000 0200` — payload only; [frame] adds the envelope. */
    val REALTIME_PAYLOAD: ByteArray = ochPayload(0, 512)

    /** `r <canid> 0x07 <offset> <count>` — the INI's ochGetCommand, as bytes. */
    fun ochPayload(offset: Int, count: Int): ByteArray = byteArrayOf(
        0x72, // 'r'
        0x00, 0x07, // can id, read command
        ((offset ushr 8) and 0xFF).toByte(),
        (offset and 0xFF).toByte(),
        ((count ushr 8) and 0xFF).toByte(),
        (count and 0xFF).toByte(),
    )

    /** Envelope the controller: `size(2) || payload || crc32(4)`, big-endian. */
    fun frame(payload: ByteArray): ByteArray {
        val out = ByteArray(2 + payload.size + 4)
        out[0] = ((payload.size ushr 8) and 0xFF).toByte()
        out[1] = (payload.size and 0xFF).toByte()
        payload.copyInto(out, 2)
        val crc = crc32(payload, 0, payload.size)
        val at = 2 + payload.size
        out[at] = ((crc ushr 24) and 0xFF).toByte()
        out[at + 1] = ((crc ushr 16) and 0xFF).toByte()
        out[at + 2] = ((crc ushr 8) and 0xFF).toByte()
        out[at + 3] = (crc and 0xFF).toByte()
        return out
    }

    fun crc32(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size): Long {
        val crc = CRC32()
        crc.update(bytes, offset, length)
        return crc.value
    }

    /**
     * Accumulates bytes and hands back complete, CRC-checked payloads.
     *
     * A serial link starts mid-frame after a re-plug, and a partial read can
     * leave a plausible-looking size at the head of the buffer. Trusting that
     * size stalls the parser (the first attempt did), so it **searches** for the
     * first offset whose size yields a CRC-valid frame, and keeps only as much
     * tail as a partial frame could need.
     */
    class Parser(
        /** Payload length the manifest implies; other sizes are rejected. */
        private val expectPayload: Int? = null,
        private val maxPayload: Int = 4096,
    ) {

        private var buffer = ByteArray(0)

        var frames: Long = 0
            private set
        var rejected: Long = 0
            private set

        private fun plausible(size: Int): Boolean = when {
            size <= 0 || size > maxPayload -> false
            expectPayload != null -> size == expectPayload
            else -> true
        }

        private fun be16(at: Int): Int =
            ((buffer[at].toInt() and 0xFF) shl 8) or (buffer[at + 1].toInt() and 0xFF)

        private fun be32(at: Int): Long =
            ((buffer[at].toLong() and 0xFF) shl 24) or
                ((buffer[at + 1].toLong() and 0xFF) shl 16) or
                ((buffer[at + 2].toLong() and 0xFF) shl 8) or
                (buffer[at + 3].toLong() and 0xFF)

        fun feed(bytes: ByteArray, length: Int): List<ByteArray> {
            if (length <= 0) return emptyList()
            buffer += bytes.copyOf(length)

            val out = ArrayList<ByteArray>(2)
            var consumed = 0

            while (true) {
                var found = -1
                var total = 0
                var i = consumed
                while (i + 2 <= buffer.size) {
                    val size = be16(i)
                    if (plausible(size)) {
                        total = 2 + size + 4
                        if (i + total > buffer.size) {
                            // A candidate that needs more bytes: wait for them.
                            break
                        }
                        if (Ms3.crc32(buffer, i + 2, size) == be32(i + 2 + size)) {
                            found = i
                            break
                        }
                    }
                    i += 1
                }

                if (found < 0) break
                out.add(buffer.copyOfRange(found + 2, found + 2 + be16(found)))
                frames += 1
                consumed = found + total
            }

            // Anything older than the longest possible partial frame is junk.
            // With a known payload size that bound is tight; without one, it is
            // the largest frame we would accept.
            val keep = (expectPayload ?: maxPayload) + 6
            if (buffer.size - consumed > keep) {
                rejected += (buffer.size - consumed - keep).toLong()
                consumed = buffer.size - keep
            }
            if (consumed > 0) {
                buffer = if (consumed >= buffer.size) ByteArray(0) else buffer.copyOfRange(consumed, buffer.size)
            }
            return out
        }

        fun reset() {
            buffer = ByteArray(0)
        }
    }
}
