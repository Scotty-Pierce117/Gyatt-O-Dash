package dev.gyattodash.app.transport

import android.content.Context
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.ChannelDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface LinkState {
    data object Idle : LinkState
    data object Connecting : LinkState
    data class Live(
        val device: String,
        val frames: Long,
        val hz: Double,
        val mode: String,
        val decodes: Long,
        val signature: String?,
        val frameBytes: Int,
    ) : LinkState

    data class Failed(val message: String) : LinkState
}

/**
 * Polls the ECU and decodes frames into named channels.
 *
 * Two request shapes are probed, because which one answers depends on firmware
 * mode rather than on the INI:
 *
 *  - **framed** â€” `msEnvelope_1.0` request (`r`, can id, `0x07`, offset, count),
 *    which is what an ECU in new-comms mode expects;
 *  - **burst** â€” the bare `A` byte the INI's second `ochGetCommand` names, with
 *    the block read raw and no status byte, which is what legacy mode expects.
 *
 * The loop alternates if a mode stops answering, and the diagnostics in the
 * failure message say which one got how far â€” bytes, frames, rejects, decodes.
 * Guessing at a silent wire is how the first three attempts went.
 */
class DashboardConnection(
    private val context: Context,
    private val bundle: Bundle,
    private val onState: (LinkState) -> Unit,
    private val onValues: (Map<String, Double>) -> Unit,
) {
    private val link = UsbSerialLink(context)
    private var job: Job? = null

    val isRunning: Boolean get() = job?.isActive == true

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onState(LinkState.Failed(describe(e)))
            } finally {
                link.close()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        link.close()
        onState(LinkState.Idle)
    }

    private fun describe(e: Throwable): String {
        val detail = e.message?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName
        return when (e) {
            is SecurityException -> "Android refused USB access: $detail"
            is java.io.IOException -> "The USB link dropped: $detail"
            is NoClassDefFoundError -> "The USB serial driver is missing from this build: $detail"
            else -> detail
        }
    }

    private enum class Mode(val label: String) {
        Framed("framed"),
        Burst("burst"),
    }

    private suspend fun run() {
        onState(LinkState.Connecting)

        val manifest = bundle.channels
        val framedDecoder = ChannelDecoder(manifest)
        // A legacy burst reply is the block with no status byte in front; a
        // new-comms reply is a framed payload that carries one. Which one
        // arrives is decided from the bytes, below.
        val burstDecoder = ChannelDecoder(manifest.copy(hasStatusByte = false))
        val expectedFramed = manifest.blockSize + if (manifest.hasStatusByte) 1 else 0
        val parser = Ms3.Parser(expectPayload = expectedFramed)
        val framedRequest = Ms3.frame(Ms3.REALTIME_PAYLOAD)
        val burstRequest = byteArrayOf(0x41) // 'A'

        val device = link.open()
        val readBuffer = ByteArray(8192)

        // An MS3 expects to be asked who it is before it will stream.
        val signature = handshake(readBuffer)

        // Drop whatever the handshake left in the pipe.
        val drainUntil = System.currentTimeMillis() + 60
        while (System.currentTimeMillis() < drainUntil) {
            if (link.read(readBuffer, 20) <= 0) break
        }

        var mode = if (signature != null) Mode.Framed else Mode.Burst
        var modeSince = System.currentTimeMillis()
        var lastFrameAt = modeSince
        var bytes = 0L
        var frames = 0L
        var decodes = 0L
        var decodeError: String? = null
        var sample: ByteArray = ByteArray(0)
        var burstBuffer = ByteArray(0)
        var misses = 0
        var windowStart = System.currentTimeMillis()
        var windowFrames = 0
        var hz = 0.0
        var lastStateAt = 0L
        var frameBytes = 0

        while (currentCoroutineContext().isActive) {
            // Each request is independent: start every cycle empty. Carrying a
            // partial block into the next response is what made values jump -
            // one short read shifted every later block by however many bytes it
            // missed.
            burstBuffer = ByteArray(0)
            parser.reset()

            val outbound = if (mode == Mode.Framed) framedRequest else burstRequest
            link.write(outbound)

            val deadline = System.currentTimeMillis() + 400
            var gotFrame = false
            var lastByteAt = 0L

            while (!gotFrame && System.currentTimeMillis() < deadline) {
                // Short timeouts: a long one is spent waiting even when bytes
                // are already buffered, which is where 3 Hz came from.
                val read = link.read(readBuffer, 10)
                if (read <= 0) continue
                bytes += read
                lastByteAt = System.currentTimeMillis()
                if (sample.isEmpty()) {
                    sample = readBuffer.copyOfRange(0, minOf(read, 32))
                }

                if (mode == Mode.Framed) {
                    for (payload in parser.feed(readBuffer, read)) {
                        gotFrame = true
                        frames += 1
                        windowFrames += 1
                        val values = runCatching { framedDecoder.decodePayload(payload) }
                            .onFailure { decodeError = it.message ?: it::class.java.simpleName }
                            .getOrNull()
                        if (values != null) {
                            decodes += 1
                            frameBytes = payload.size
                            push(values)
                        }
                    }
                } else {
                    burstBuffer += readBuffer.copyOf(read)
                    val blockSize = manifest.blockSize
                    // Decide from the leading size field, not from timing: a
                    // framed reply announces its payload length (block + status)
                    // and is `payload + 6` bytes long; a raw one is exactly the
                    // block. Timing heuristics misfire on FTDI's 16 ms batching.
                    val looksFramed = burstBuffer.size >= 2 &&
                        (((burstBuffer[0].toInt() and 0xFF) shl 8) or
                            (burstBuffer[1].toInt() and 0xFF)) == expectedFramed
                    val needed = if (looksFramed) expectedFramed + 6 else blockSize
                    val quiet = burstBuffer.size >= blockSize &&
                        System.currentTimeMillis() - lastByteAt >= 60
                    if (burstBuffer.size >= needed || quiet) {
                        gotFrame = true
                        frames += 1
                        windowFrames += 1
                        val values = runCatching {
                            val framed = if (looksFramed) {
                                Ms3.Parser(expectPayload = expectedFramed)
                                    .feed(burstBuffer, burstBuffer.size)
                            } else {
                                emptyList()
                            }
                            if (framed.isNotEmpty()) {
                                frameBytes = framed[0].size
                                framedDecoder.decodePayload(framed[0])
                            } else {
                                frameBytes = blockSize
                                burstDecoder.decodeBlock(
                                    burstBuffer.copyOfRange(0, blockSize),
                                )
                            }
                        }.onFailure { decodeError = it.message ?: it::class.java.simpleName }
                            .getOrNull()
                        if (values != null) {
                            decodes += 1
                            push(values)
                        }
                    }
                }
            }

            val now = System.currentTimeMillis()
            if (gotFrame) {
                lastFrameAt = now
                misses = 0
            } else {
                misses += 1
            }

            // A mode that has gone quiet for 1.5 s hands over to the other one.
            if (now - lastFrameAt > 1_500 && now - modeSince > 1_500) {
                mode = if (mode == Mode.Framed) Mode.Burst else Mode.Framed
                modeSince = now
                lastFrameAt = now
                parser.reset()
                burstBuffer = ByteArray(0)
            }

            if (now - windowStart >= 1000) {
                hz = windowFrames * 1000.0 / (now - windowStart)
                windowFrames = 0
                windowStart = now
            }

            if (frames > 0 && now - lastStateAt > 500) {
                lastStateAt = now
                onState(LinkState.Live(device, frames, hz, mode.label, decodes, signature, frameBytes))
            }

            if (misses >= 30) {
                throw IllegalStateException(buildFailure(bytes, frames, decodes, decodeError, sample))
            }
        }
    }

    private fun buildFailure(
        bytes: Long,
        frames: Long,
        decodes: Long,
        decodeError: String?,
        sample: ByteArray,
    ): String {
        val hex = sample.joinToString(" ") { "%02x".format(it) }
        val diagnosis = when {
            bytes == 0L ->
                "The adapter accepted the request but the ECU sent nothing back. Check the " +
                    "ignition is on and no other app holds the port."
            frames == 0L ->
                "$bytes bytes came back but none was a valid frame. First bytes: $hex"
            decodes == 0L ->
                "$frames frames arrived but none decoded â€” $decodeError"
            else ->
                "$frames frames, $decodes decoded, then it went quiet."
        }
        return "No reply from the ECU. $diagnosis"
    }

    private fun push(values: dev.gyattodash.decoder.ChannelValues) {
        val map = values.names()
            .mapNotNull { name -> values.value(name)?.let { name to it } }
            .toMap()
        if (map.isNotEmpty()) onValues(map)
    }

    /**
     * Asks the ECU for its signature.
     *
     * Tries the framed query first (new-comms), then the bare `Q` byte that
     * legacy MegaSquirt firmware answers with 20 raw bytes. A lenient parser is
     * used here on purpose: the reply is not a realtime block, so the strict
     * payload size does not apply.
     */
    private suspend fun handshake(readBuffer: ByteArray): String? {
        val lenient = Ms3.Parser()

        link.write(Ms3.frame(QUERY_PAYLOAD))
        val framedDeadline = System.currentTimeMillis() + 1_200
        while (System.currentTimeMillis() < framedDeadline) {
            val read = link.read(readBuffer, 100)
            if (read <= 0) continue
            for (payload in lenient.feed(readBuffer, read)) {
                asciiOf(payload)?.let { return it }
            }
        }

        // Legacy: the INI's queryCommand starts with 'r', and legacy firmware
        // answers that single byte with the signature as raw ASCII. Sending 'Q'
        // here (the first build did) gets silence, which is why the link fell
        // through to burst without ever identifying the ECU.
        link.write(byteArrayOf(0x72))
        val legacyDeadline = System.currentTimeMillis() + 1_200
        var collected = ByteArray(0)
        while (System.currentTimeMillis() < legacyDeadline) {
            val read = link.read(readBuffer, 100)
            if (read <= 0) continue
            collected += readBuffer.copyOf(read)
            asciiOf(collected)?.let { return it }
        }
        return null
    }

    /** The printable run inside a payload, if it looks like a signature. */
    private fun asciiOf(bytes: ByteArray): String? {
        val text = bytes
            .filter { it.toInt() in 32..126 }
            .toByteArray()
            .decodeToString()
            .trim()
        return text.takeIf { it.length >= 6 && it.any { c -> c.isLetter() } }
    }

    private companion object {
        /** `r <canid> 0x0f 00 00 00 0x14` â€” the MS3 queryCommand. */
        val QUERY_PAYLOAD = byteArrayOf(0x72, 0x00, 0x0f, 0x00, 0x00, 0x00, 0x14)
    }
}

