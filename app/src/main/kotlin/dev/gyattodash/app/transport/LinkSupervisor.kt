package dev.gyattodash.app.transport

import dev.gyattodash.app.Diag
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.ChannelOverride
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private const val BACKOFF_START_MS = 250L
private const val BACKOFF_CAP_MS = 3_000L

/** 250 ms, doubling each attempt, never more than 3 s. */
fun nextBackoffMs(attempt: Int): Long {
    val index = attempt.coerceAtLeast(0)
    if (index >= 5) return BACKOFF_CAP_MS
    return (BACKOFF_START_MS shl index).coerceAtMost(BACKOFF_CAP_MS)
}

/** A reconnect banner is shown only while the supervisor is retrying. */
fun lossBannerVisible(state: LinkState): Boolean = state is LinkState.Reconnecting

/** The failure dialog is shown only for a hard failure. */
fun lossDialogVisible(state: LinkState): Boolean = state is LinkState.Failed

/**
 * Keeps a dashboard's link alive: watches the stream, retries a lost link
 * forever, and publishes one state the UI derives every loss surface from.
 *
 * The supervisor is a thin loop around [DashboardConnection]. All decisions
 * worth testing live in the pure functions above; the loop only schedules
 * attempts and forwards the connection's state.
 *
 * A lost **Live** link is retried with [nextBackoffMs] between attempts. A link
 * that never becomes Live (ignition off, wrong adapter, permission refused) is
 * left to the connection's own diagnosis, which becomes [LinkState.Failed] and
 * stops the supervisor.
 *
 * Once a link has been Live it has earned patience: a later attempt that cannot
 * even open (a Bluetooth puck rebooting through a key cycle, or briefly out of
 * range) is another [LinkState.Reconnecting] step rather than a hard failure.
 * The banner is the loss surface then; the failure dialog stays reserved for a
 * link that has never worked, where its diagnosis is the useful thing.
 */
class LinkSupervisor(
    /**
     * Builds one byte link per attempt. A retry opens a fresh USB port or
     * Bluetooth socket: after a key cycle the old one is dead, and a socket
     * cannot be reopened.
     */
    private val linkFactory: () -> SerialLink,
    private val bundle: Bundle,
    private val onValues: (Map<String, Double>) -> Unit,
    /** Phone-side channel remaps: what the decoder and the poll must follow. */
    private val overrides: List<ChannelOverride> = emptyList(),
    /** The user's pacing target; read per attempt, so a change needs no reconnect. */
    private val pollRate: PollRate = PollRate(),
) {
    private val _state = MutableStateFlow<LinkState>(LinkState.Idle)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

    /** Bumped whenever a connection attempt becomes stale, so late callbacks are ignored. */
    private val generation = AtomicInteger(0)
    private val lock = Any()

    @Volatile
    private var attached = false

    val isRunning: Boolean get() = loop?.isActive == true

    /** The ECU link is available (a cable is plugged, or an adapter is chosen): start the retry loop. */
    fun onAttached() {
        attached = true
        if (loop?.isActive != true) {
            Diag.event("link", "transport attached; supervisor starting")
            startLoop(retrying = false)
        }
    }

    /** The link was taken away (device detached, adapter switched): stop everything and drop the surfaces. */
    fun onDetached() {
        attached = false
        Diag.event("link", "transport detached; supervisor idle")
        stopLoop()
        publish(LinkState.Idle)
    }

    /** Retry from the failure dialog or the chrome Connect button. */
    fun retry() {
        if (!attached) {
            Diag.event("link", "retry ignored: no transport attached")
            return
        }
        Diag.event("link", "retry requested")
        stopLoop()
        startLoop(retrying = true)
    }

    /** The user asked to disconnect; the dash falls back to the test signal. */
    fun stop() {
        stopLoop()
        publish(LinkState.Idle)
    }

    /** The dashboard closed: no loop, no surfaces, no service state. */
    fun close() {
        attached = false
        stopLoop()
        publish(LinkState.Idle)
        scope.cancel()
    }

    private fun startLoop(retrying: Boolean) {
        if (!attached) return
        loop = scope.launch {
            try {
                runLoop(retrying)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                publish(LinkState.Failed(describe(e)))
            }
        }
    }

    private fun stopLoop() {
        invalidate()
        loop?.cancel()
        loop = null
    }

    private suspend fun runLoop(retrying: Boolean) {
        var tries = 0
        var everLive = false
        if (retrying) {
            tries = 1
            publish(LinkState.Reconnecting(tries))
            val backoff = nextBackoffMs(tries - 1)
            Diag.event("link", "retry attempt=$tries backoff=${backoff}ms")
            delay(backoff)
        } else {
            publish(LinkState.Connecting)
        }

        while (attached && currentCoroutineContext().isActive) {
            when (val outcome = attempt(onLive = { everLive = true })) {
                is Outcome.HardFailed -> {
                    // The dash may have closed while the failure came in.
                    currentCoroutineContext().ensureActive()
                    if (!everLive) {
                        publish(LinkState.Failed(outcome.message))
                        Diag.event("link", "supervisor stopped: hard failure")
                        return
                    }
                    // This link worked once, so a failure to reopen is a loss:
                    // the puck is rebooting or out of range. Keep the backoff
                    // going; Disconnect or leaving the dash still stops it.
                    tries += 1
                    Diag.event("link", "reopen failed after live: ${outcome.message}")
                    publish(LinkState.Reconnecting(tries))
                    delay(nextBackoffMs(tries - 1))
                }
                is Outcome.Lost -> {
                    currentCoroutineContext().ensureActive()
                    // A confirmed-live link starts the backoff over; an attempt
                    // that never got a frame keeps counting.
                    tries = if (outcome.wasLive) 1 else tries + 1
                    if (outcome.wasLive) everLive = true
                    publish(LinkState.Reconnecting(tries))
                    val backoff = nextBackoffMs(tries - 1)
                    Diag.event("link", "reconnecting try=$tries backoff=${backoff}ms")
                    delay(backoff)
                }
            }
        }
    }

    private suspend fun attempt(onLive: () -> Unit): Outcome {
        val attemptGeneration = nextGeneration()
        val failed = CompletableDeferred<String>()
        val sawLive = AtomicBoolean(false)

        val connection = DashboardConnection(
            link = linkFactory(),
            bundle = bundle,
            onState = { state ->
                when (state) {
                    is LinkState.Live -> {
                        if (sawLive.compareAndSet(false, true)) {
                            onLive()
                            Diag.event("link", "live: ${state.device}")
                        }
                        publishFrom(attemptGeneration, state)
                    }
                    is LinkState.Failed ->
                        if (generation.get() == attemptGeneration) failed.complete(state.message)
                    else -> Unit
                }
            },
            onValues = onValues,
            overrides = overrides,
            pollRate = pollRate,
        )
        connection.start(scope)

        try {
            while (true) {
                if (failed.isCompleted) return Outcome.HardFailed(failed.await())
                val silentFor = System.currentTimeMillis() - connection.lastFrameAtMs
                if (sawLive.get() && silentFor > SILENCE_WATCHDOG_MS) {
                    Diag.event("link", "silence watchdog: no frame for ${silentFor}ms")
                    return Outcome.Lost(wasLive = true)
                }
                if (!connection.isRunning && !failed.isCompleted) {
                    return Outcome.Lost(wasLive = sawLive.get())
                }
                delay(WATCHDOG_TICK_MS)
            }
        } finally {
            // Any callback still in flight belongs to this attempt; ignore it.
            invalidate()
            connection.stop()
        }
    }

    private fun nextGeneration(): Int = synchronized(lock) { generation.incrementAndGet() }

    private fun invalidate() {
        synchronized(lock) { generation.incrementAndGet() }
    }

    /** A connection callback only lands if its attempt is still the current one. */
    private fun publishFrom(expectedGeneration: Int, next: LinkState) {
        synchronized(lock) {
            if (generation.get() != expectedGeneration) return
            apply(next)
        }
    }

    private fun publish(next: LinkState) {
        synchronized(lock) { apply(next) }
    }

    private fun apply(next: LinkState) {
        val previous = _state.value
        if (previous == next) return
        // Live refreshes arrive twice a second; only the transitions matter here.
        if (previous is LinkState.Live && next is LinkState.Live) {
            _state.value = next
            return
        }
        _state.value = next
        Diag.event("link", "state ${label(previous)} -> ${label(next)}")
    }

    private fun label(state: LinkState): String = when (state) {
        LinkState.Idle -> "idle"
        LinkState.Connecting -> "connecting"
        is LinkState.Live -> "live"
        is LinkState.Reconnecting -> "reconnecting ${state.attempt}"
        is LinkState.Failed -> "failed"
    }

    private fun describe(e: Throwable): String {
        val detail = e.message?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName
        return "The link supervisor stopped: $detail"
    }

    private sealed interface Outcome {
        data class Lost(val wasLive: Boolean) : Outcome
        data class HardFailed(val message: String) : Outcome
    }

    private companion object {
        const val SILENCE_WATCHDOG_MS = 1_500L
        const val WATCHDOG_TICK_MS = 100L
    }
}
