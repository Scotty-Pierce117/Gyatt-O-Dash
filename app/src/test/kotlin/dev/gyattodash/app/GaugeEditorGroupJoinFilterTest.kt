package dev.gyattodash.app

import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.Thresholds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Group section's join list model: only groups compatible with the
 * placement's effective channel and gauge fallbacks are offered.
 */
class GaugeEditorGroupJoinFilterTest {

    private fun facts(
        id: String,
        channel: String,
        fallbacks: List<String> = emptyList(),
    ) = GroupEdits.Facts(
        id = id,
        channel = channel,
        thresholds = Thresholds.Values(warn = 10.0),
        jitter = emptyMap(),
        fadeMs = null,
        members = emptyList(),
        fallbacks = fallbacks,
    )

    @Test
    fun `join candidates list only channel-compatible group ids`() {
        val section = GroupEdits.Section(
            group = null,
            dangling = null,
            groups = listOf(
                facts("coolant-alarm", "Coolant"),
                facts("map-alarm", "map"),
                facts("clt-alarm", "CLT"),
                facts("rpm-fallback-alarm", "map", fallbacks = listOf("rpm")),
            ),
            stateColours = emptyMap(),
            fallbacks = listOf("clt"),
        )

        assertEquals(
            listOf("coolant-alarm", "clt-alarm"),
            groupJoinCandidates(section, "coolant").map { it.id },
        )
        assertTrue(groupJoinCandidates(section, null).isEmpty())
        assertTrue(groupJoinCandidates(null, "coolant").isEmpty())
    }
}
