package dev.gyattodash.app

import dev.gyattodash.app.transport.LinkState

/**
 * What the test signal starts as on every cold start: off.
 *
 * Deliberately session state, not a setting. The sweep is a transient demo
 * tool; persisted on, a later launch would show a live-moving dash with no ECU
 * attached, which reads as a working link. Cold-starting off costs at most one
 * tap on the chrome bar's chip.
 */
internal const val TEST_SIGNAL_DEFAULT = false

/** What the gauge surface should render for the current link and toggle. */
enum class TestSignalMode {
    Sweep,
    Parked,
    Live,
}

/**
 * Live data always wins. With no live link, the user's toggle decides whether
 * the synthetic test signal sweeps or the gauges stay parked at their minimum.
 */
fun testSignalMode(linkState: LinkState, userToggle: Boolean): TestSignalMode = when {
    linkState is LinkState.Live -> TestSignalMode.Live
    userToggle -> TestSignalMode.Sweep
    else -> TestSignalMode.Parked
}
