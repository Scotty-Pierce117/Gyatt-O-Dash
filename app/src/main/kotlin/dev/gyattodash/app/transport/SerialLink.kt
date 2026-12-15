package dev.gyattodash.app.transport

/** The baud the MS3Pro expects on every transport: 115200 8N1, no flow. */
const val DEFAULT_BAUD = 115_200

/**
 * One byte link to the ECU.
 *
 * The MS3 exchange above this interface is transport-blind: the poll writes a
 * request and reads the reply, and it does not matter whether a cable or an
 * SPP radio carried it. [UsbSerialLink] is the cable; [SppSerialLink] is the
 * Bluetooth serial profile. Nothing above this seam — the framing, the slices,
 * the pacing, the supervisor, the decoder, the render path — names either.
 *
 * [open] returns the description the chrome shows while Live. A link that is
 * gone throws: [DashboardConnection] maps that to a loss, and the supervisor
 * decides whether to retry.
 */
interface SerialLink {

    /** What a failure calls this transport: "USB" or "Bluetooth". */
    val label: String

    /** Opens the link, returning a human description for the status line. */
    suspend fun open(baud: Int = DEFAULT_BAUD): String

    /**
     * Reads up to `buffer.size` bytes, waiting at most [timeoutMs].
     *
     * @return bytes read, 0 when the wait expired with nothing to read, or a
     *   negative value at end of stream.
     */
    fun read(buffer: ByteArray, timeoutMs: Int): Int

    /** Writes every byte, or throws. */
    fun write(bytes: ByteArray, timeoutMs: Int = 200)

    /** Releases the port/socket. Idempotent. */
    fun close()
}
