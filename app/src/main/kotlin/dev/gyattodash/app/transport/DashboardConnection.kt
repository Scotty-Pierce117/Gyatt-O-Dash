package dev.gyattodash.app.transport

import dev.gyattodash.app.Diag

import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.ChannelDecoder
import dev.gyattodash.decoder.ChannelOverride
import dev.gyattodash.decoder.ChannelValues
import dev.gyattodash.decoder.effectiveEntries
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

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
        /** Longest gap between successful polls in the last second, in ms. */
        val maxGapMs: Long,
    ) : LinkState

    /** A Live link was lost; the supervisor is retrying, this is the try count. */
    data class Reconnecting(val attempt: Int) : LinkState

    data class Failed(val message: String) : LinkState
}

/**
 * Polls the ECU and decodes frames into named channels.
 *
 * The poll reads **only the bytes the dashboard needs**: the protocol takes an
 * offset and a count, so the Z31 dash's channels cost 44 bytes across four
 * requests instead of the whole 512-byte block. That is 3.8 ms of wire time
 * against 44, which is what makes the gauges feel live rather than sampled.
 *
 * Two request shapes are probed, because which one answers depends on firmware
 * mode rather than on the INI:
 *
 *  - **framed** — `msEnvelope_1.0`, what an ECU in new-comms mode expects;
 *  - **burst** — raw commands, what legacy MegaSquirt firmware expects. It
 *    answers the same offset/count request unframed, and falls back to the bare
 *    `A` byte (whole block) if slices get no answer.
 */
class DashboardConnection(
    /** The byte link the poll drives: USB cable or Bluetooth SPP, same frames. */
    private val link: SerialLink,
    private val bundle: Bundle,
    private val onState: (LinkState) -> Unit,
    private val onValues: (Map<String, Double>) -> Unit,
    private val overrides: List<ChannelOverride> = emptyList(),
    /** The user's pacing target, re-read each cycle; null is unpaced. */
    private val pollRate: PollRate = PollRate(),
) {
    private var bytesRead = 0L
    private var frames = 0L
    private var job: Job? = null

    val isRunning: Boolean get() = job?.isActive == true

    /**
     * When the poll last completed a frame, for the supervisor's silence
     * watchdog. Zero until the first frame arrives.
     */
    @Volatile
    var lastFrameAtMs: Long = 0L
        private set

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Once this link has delivered frames, an I/O failure is a lost
                // link, not a device that never answered: publish nothing and
                // let the supervisor retry with its backoff. A Bluetooth socket
                // dies exactly this way when the puck loses power or range.
                if (e is IOException && frames > 0) {
                    Diag.event("link", "lost after $frames frames: ${e.message}")
                } else {
                    onState(LinkState.Failed(describe(e)))
                }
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
            is SecurityException -> "Android refused ${link.label} access: $detail"
            is IOException -> "The ${link.label} link dropped: $detail"
            is NoClassDefFoundError -> "The ${link.label} driver is missing from this build: $detail"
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
        // The effective bindings, not the authored closure: a phone-side remap
        // changes what must be decoded and polled.
        val entries = bundle.effectiveEntries(overrides)
        val decoder = ChannelDecoder(manifest)
        val statusBytes = if (manifest.hasStatusByte) 1 else 0
        // Remap-aware: the remapped catalogue channel (or expression's raw
        // dependencies) decides which bytes the poll fetches.
        val slices = Slices.forBundle(bundle, overrides)
        val block = ByteArray(manifest.blockSize)
        val readBuffer = ByteArray(8192)

        val device = link.open()
        Diag.event("link", "opened (${link.label}) $device")

        // An MS3 expects to be asked who it is before it will stream.
        val signature = handshake(readBuffer)
        Diag.event(
            "link",
            "handshake signature=${signature ?: "none"} · block=${manifest.blockSize} " +
                "· statusByte=$statusBytes · slices=" +
                (if (slices.isEmpty()) "none" else slices.joinToString(",") { "${it.offset}+${it.count}" }),
        )

        // Drop whatever the handshake left in the pipe.
        val drainUntil = System.currentTimeMillis() + 60
        while (System.currentTimeMillis() < drainUntil) {
            if (link.read(readBuffer, 20) <= 0) break
        }

        var mode = if (signature != null) Mode.Framed else Mode.Burst
        var useSlices = slices.isNotEmpty()
        var modeSince = System.currentTimeMillis()
        var lastFrameAt = modeSince
        var bytes = 0L
        var decodes = 0L
        var decodeError: String? = null
        var sample: ByteArray = ByteArray(0)
        var misses = 0
        var windowStart = System.currentTimeMillis()
        var windowFrames = 0
        var hz = 0.0
        var lastStateAt = 0L
        var frameBytes = 0
        var previousFrameAt = 0L
        var maxGapMs = 0L
        var emptyCycles = 0
        var lastPushAt = 0L

        while (currentCoroutineContext().isActive) {
            val cycleStart = System.currentTimeMillis()
            var complete = false

            if (useSlices) {
                // No zero-fill: a slice that misses keeps its previous bytes, so
                // one dropped reply costs that slice a cycle instead of blanking
                // the dash or aborting the poll.
                var anyOk = false
                for (slice in slices) {
                    if (readSlice(slice, block, mode, statusBytes, readBuffer)) {
                        anyOk = true
                    }
                }
                complete = anyOk
                if (complete) frameBytes = slices.sumOf { it.count }
                emptyCycles = if (anyOk) 0 else emptyCycles + 1
                if (emptyCycles >= 5) {
                    // Nothing is answering the sliced requests at all; this
                    // firmware only speaks whole blocks.
                    useSlices = false
                    modeSince = System.currentTimeMillis()
                    emptyCycles = 0
                }
            }

            if (!useSlices) {
                complete = readFullBlock(mode, statusBytes, readBuffer, block)
                if (complete) frameBytes = manifest.blockSize
            }

            val now = System.currentTimeMillis()
            if (complete) {
                if (previousFrameAt > 0) maxGapMs = maxOf(maxGapMs, now - previousFrameAt)
                previousFrameAt = now
                frames += 1
                windowFrames += 1
                lastFrameAt = now
                lastFrameAtMs = now
                misses = 0
                // Decoding is cheap; pushing 50 times a second into the WebView
                // is not. 40 Hz is already faster than the screen.
                if (now - lastPushAt >= 25) {
                    lastPushAt = now
                    val values = runCatching { decoder.decodeBlock(block, entries) }
                        .onFailure { decodeError = it.message ?: it::class.java.simpleName }
                        .getOrNull()
                    if (values != null) {
                        decodes += 1
                        push(values)
                    }
                }
            } else {
                misses += 1
            }

            // A mode that has gone quiet for 1.5 s hands over to the other one.
            if (now - lastFrameAt > 1_500 && now - modeSince > 1_500) {
                mode = if (mode == Mode.Framed) Mode.Burst else Mode.Framed
                useSlices = slices.isNotEmpty()
                modeSince = now
                lastFrameAt = now
                Diag.event("link", "mode switch -> ${mode.label} slices=$useSlices")
            }

            if (now - windowStart >= 1000) {
                hz = windowFrames * 1000.0 / (now - windowStart)
                Diag.event(
                    "stats",
                    "hz=%.1f frames=%d decodes=%d gap=%dms bytes=%d mode=%s%s"
                        .format(hz, frames, decodes, maxGapMs, bytesRead, mode.label,
                            if (useSlices) " ${slices.size}x" else " full"),
                )
                windowFrames = 0
                windowStart = now
                bytesRead = 0
            }

            if (frames > 0 && now - lastStateAt > 500) {
                lastStateAt = now
                onState(
                    LinkState.Live(
                        device, frames, hz,
                        if (useSlices) "${mode.label} ${slices.size}x" else "${mode.label} full",
                        decodes, signature, frameBytes, maxGapMs,
                    ),
                )
                maxGapMs = 0
            }

            if (misses >= 30) {
                val failure = buildFailure(bytesRead, frames, decodes, decodeError, sample)
                Diag.event("link", "giving up: $failure")
                throw IllegalStateException(failure)
            }

            // The poll rate is the only deliberate pause in the loop; unpaced
            // (null) polls as fast as the wire answers, as it always has.
            val pause = pollPacingDelayMs(pollRate.hz, System.currentTimeMillis() - cycleStart)
            if (pause > 0) delay(pause)
        }
    }

    /**
     * One offset/count request. Framed replies carry a status byte in front of
     * the data; legacy replies are the raw bytes.
     */
    private suspend fun readSlice(
        slice: Slice,
        into: ByteArray,
        mode: Mode,
        statusBytes: Int,
        readBuffer: ByteArray,
    ): Boolean {
        val started = System.currentTimeMillis()
        val payload = Ms3.ochPayload(slice.offset, slice.count)
        link.write(if (mode == Mode.Framed) Ms3.frame(payload) else payload)

        val deadline = System.currentTimeMillis() + 120
        if (mode == Mode.Framed) {
            val parser = Ms3.Parser(expectPayload = slice.count + statusBytes)
            while (System.currentTimeMillis() < deadline) {
                val read = link.read(readBuffer, 8)
                if (read > 0) bytesRead += read
                if (read <= 0) continue
                for (frame in parser.feed(readBuffer, read)) {
                    if (frame.size < statusBytes + slice.count) return false
                    System.arraycopy(frame, statusBytes, into, slice.offset, slice.count)
                    return true
                }
            }
            Diag.event("slice", "miss ${slice.offset}+${slice.count} (${mode.label}) after ${System.currentTimeMillis() - started}ms")
            return false
        }

        var got = 0
        while (System.currentTimeMillis() < deadline && got < slice.count) {
            val read = link.read(readBuffer, 8)
            if (read > 0) bytesRead += read
            if (read <= 0) continue
            val take = minOf(read, slice.count - got)
            System.arraycopy(readBuffer, 0, into, slice.offset + got, take)
            got += take
        }
        if (got < slice.count) {
            Diag.event("slice", "miss ${slice.offset}+${slice.count} (${mode.label}) got $got after ${System.currentTimeMillis() - started}ms")
            return false
        }
        return true
    }

    /** Whole-block fallback: framed OCH, or the bare `A` byte legacy firmware knows. */
    private suspend fun readFullBlock(
        mode: Mode,
        statusBytes: Int,
        readBuffer: ByteArray,
        block: ByteArray,
    ): Boolean {
        val blockSize = block.size
        val deadline = System.currentTimeMillis() + 250
        var collected = 0

        if (mode == Mode.Framed) {
            link.write(Ms3.frame(Ms3.ochPayload(0, blockSize)))
            val parser = Ms3.Parser(expectPayload = blockSize + statusBytes)
            while (System.currentTimeMillis() < deadline) {
                val read = link.read(readBuffer, 8)
                if (read > 0) bytesRead += read
                if (read <= 0) continue
                for (frame in parser.feed(readBuffer, read)) {
                    if (frame.size < statusBytes + blockSize) return false
                    System.arraycopy(frame, statusBytes, block, 0, blockSize)
                    return true
                }
            }
            return false
        }

        link.write(byteArrayOf(0x41)) // 'A'
        while (System.currentTimeMillis() < deadline && collected < blockSize) {
            val read = link.read(readBuffer, 8)
            if (read > 0) bytesRead += read
            if (read <= 0) continue
            val take = minOf(read, blockSize - collected)
            System.arraycopy(readBuffer, 0, block, collected, take)
            collected += take
        }
        return collected == blockSize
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
                "$bytes bytes came back but no complete block. First bytes: $hex"
            decodes == 0L ->
                "$frames blocks arrived but none decoded — $decodeError"
            else ->
                "$frames blocks, $decodes decoded, then it went quiet."
        }
        return "No reply from the ECU. $diagnosis"
    }

    private fun push(values: ChannelValues) {
        val map = values.names()
            .mapNotNull { name -> values.value(name)?.let { name to it } }
            .toMap()
        if (map.isNotEmpty()) onValues(map)
    }

    /**
     * Asks the ECU for its signature: the framed query first (new-comms), then
     * the bare `r` byte this INI's queryCommand starts with (legacy).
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



