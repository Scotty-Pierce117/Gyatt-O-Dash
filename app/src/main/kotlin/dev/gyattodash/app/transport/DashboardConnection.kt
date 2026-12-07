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
    data class Live(val device: String, val frames: Long, val hz: Double) : LinkState
    data class Failed(val message: String) : LinkState
}

/**
 * Polls the ECU and decodes frames into named channels.
 *
 * The loop is request/response at the block's own pace: one request, then read
 * until a frame lands or 200 ms passes. At 115200 a 512-byte block takes ~45 ms,
 * so this settles around 20 Hz without a timer fighting the wire.
 *
 * The link is exclusive — the MS3 manual is explicit that a second client causes
 * errors — so a run of empty polls is reported rather than retried for ever.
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
        if (isRunning) return
        job = scope.launch(Dispatchers.IO) {
            try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // This is the coroutine boundary: an exception that escapes it
                // reaches the default handler and kills the process. Plugging
                // the cable in used to do exactly that, because `open()` can
                // throw for a dozen ordinary reasons (permission refused, no
                // driver, device held by another app, unplugged mid-open).
                onState(LinkState.Failed(describe(e)))
            } finally {
                link.close()
            }
        }
    }

    /** A failure the user can act on, not a stack-trace class name. */
    private fun describe(e: Throwable): String {
        val detail = e.message?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName
        return when (e) {
            is SecurityException -> "Android refused USB access: $detail"
            is java.io.IOException -> "The USB link dropped: $detail"
            is NoClassDefFoundError -> "The USB serial driver is missing from this build: $detail"
            else -> detail
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        link.close()
        onState(LinkState.Idle)
    }

    private suspend fun run() {
        onState(LinkState.Connecting)
        val decoder = ChannelDecoder(bundle.channels)
        val parser = Ms3.Parser(
            expectPayload = bundle.channels.blockSize +
                if (bundle.channels.hasStatusByte) 1 else 0,
        )
        val request = Ms3.frame(Ms3.REALTIME_PAYLOAD)
        val readBuffer = ByteArray(4096)

        val device = link.open()

        var frames = 0L
        var misses = 0
        var windowStart = System.currentTimeMillis()
        var windowFrames = 0
        var hz = 0.0
        var lastStateAt = 0L

        while (currentCoroutineContext().isActive) {
            link.write(request)
            val deadline = System.currentTimeMillis() + 200
            var gotFrame = false

            while (!gotFrame && System.currentTimeMillis() < deadline) {
                val read = link.read(readBuffer, 60)
                if (read <= 0) continue
                for (payload in parser.feed(readBuffer, read)) {
                    gotFrame = true
                    frames += 1
                    windowFrames += 1
                    val values = runCatching { decoder.decodePayload(payload) }.getOrNull()
                        ?: continue
                    val map = values.names()
                        .mapNotNull { name -> values.value(name)?.let { name to it } }
                        .toMap()
                    if (map.isNotEmpty()) onValues(map)
                }
            }

            val now = System.currentTimeMillis()
            if (now - windowStart >= 1000) {
                hz = windowFrames * 1000.0 / (now - windowStart)
                windowFrames = 0
                windowStart = now
            }

            // 20 Hz state churn would recompose the bar for no reason.
            if (frames > 0 && now - lastStateAt > 500) {
                lastStateAt = now
                onState(LinkState.Live(device, frames, hz))
            }

            if (gotFrame) {
                misses = 0
            } else {
                misses += 1
                if (misses >= 20) {
                    throw IllegalStateException(
                        "No reply from the ECU — check the ignition is on, the cable is a data " +
                            "cable, and no laptop is still connected to the same port.",
                    )
                }
            }
        }
    }
}
