package dev.gyattodash.app

import dev.gyattodash.app.transport.LinkState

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
