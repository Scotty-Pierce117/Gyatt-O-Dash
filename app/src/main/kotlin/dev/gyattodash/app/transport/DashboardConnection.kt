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
    ) : LinkState

    data class Failed(val message: String) : LinkState
}

/**
 * Polls the ECU and decodes frames into named channels.
 *
 * Two request shapes are probed, because which one answers depends on firmware
 * mode rather than on the INI:
 *
 *  - **framed** — `msEnvelope_1.0` request (`r`, can id, `0x07`, offset, count),
 *    which is what an ECU in new-comms mode expects;
 *  - **burst** — the bare `A` byte the INI's second `ochGetCommand` names, with
 *    the block read raw and no status byte, which is what legacy mode expects.
 *
 * The loop alternates if a mode stops answering, and the diagnostics in the
 * failure message say which one got how far — bytes, frames, rejects, decodes.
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
        // Legacy burst replies carry the block with no status byte in front.
        val burstDecoder = ChannelDecoder(manifest.copy(hasStatusByte = false))
        val parser = Ms3.Parser(
            expectPayload = manifest.blockSize + if (manifest.hasStatusByte) 1 else 0,
        )
        val framedRequest = Ms3.frame(Ms3.REALTIME_PAYLOAD)
        val burstRequest = byteArrayOf(0x41) // 'A'

        val device = link.open()
        val readBuffer = ByteArray(8192)

        // The ECU expects to be asked who it is before it will stream: an MS3's
        // queryCommand is `r <canid> 0x0f 00 00 00 0x14`, framed. Skipping it
        // is why the first build got a handful of frames and then silence.
        val signature = handshake(readBuffer)

        // Drop whatever the handshake left in the pipe so the strict parser
        // starts on a frame boundary.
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

        while (currentCoroutineContext().isActive) {
            val outbound = if (mode == Mode.Framed) framedRequest else burstRequest
            link.write(outbound)

            val deadline = System.currentTimeMillis() + 220
            var gotFrame = false

            while (!gotFrame && System.currentTimeMillis() < deadline) {
                val read = link.read(readBuffer, 50)
                if (read <= 0) continue
                bytes += read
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
                            push(values)
                        }
                    }
                } else {
                    burstBuffer += readBuffer.copyOf(read)
                    val blockSize = manifest.blockSize
                    while (burstBuffer.size >= blockSize) {
                        val block = burstBuffer.copyOfRange(0, blockSize)
                        burstBuffer = burstBuffer.copyOfRange(blockSize, burstBuffer.size)
                        gotFrame = true
                        frames += 1
                        windowFrames += 1
                        val values = runCatching { burstDecoder.decodeBlock(block) }
                            .onFailure { decodeError = it.message ?: it::class.java.simpleName }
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
                onState(LinkState.Live(device, frames, hz, mode.label, decodes, signature))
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
                "$frames frames arrived but none decoded — $decodeError"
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

        // Legacy: a bare 'Q' answered with the signature as raw ASCII.
        link.write(byteArrayOf(0x51))
        val legacyDeadline = System.currentTimeMillis() + 1_200
        val raw = ByteArray(0)
        var collected = raw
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
        /** `r <canid> 0x0f 00 00 00 0x14` — the MS3 queryCommand. */
        val QUERY_PAYLOAD = byteArrayOf(0x72, 0x00, 0x0f, 0x00, 0x00, 0x00, 0x14)
    }
}
