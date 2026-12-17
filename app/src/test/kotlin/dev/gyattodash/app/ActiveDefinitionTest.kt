package dev.gyattodash.app

import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.ChannelManifest
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.EcuFamily
import dev.gyattodash.decoder.EntrySource
import dev.gyattodash.decoder.RawSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec #98 Ticket C pure seams: one active ECU definition gates authoring,
 * supplies every editor's channel list, and carries the identity rows/chrome
 * show.
 */
class ActiveDefinitionTest {

    private fun channel(name: String) = ChannelEntry(
        name = name,
        source = EntrySource.raw,
        raw = RawSpec(offset = 0, type = "u16"),
    )

    private fun definition(
        id: String,
        family: EcuFamily = EcuFamily.RUSEFI,
        signature: String = "rusEFI 2026",
        entries: List<ChannelEntry> = listOf(channel("rpm")),
        catalogue: List<ChannelEntry> = listOf(channel("rpm"), channel("map")),
        hidden: Boolean = false,
    ) = EcuDefinition(
        id = id,
        family = family,
        name = id,
        signature = signature,
        channels = ChannelManifest(
            blockSize = 32,
            entries = entries,
            catalogue = catalogue,
        ),
        hidden = hidden,
    )

    @Test
    fun `resolve picks the visible active definition and refuses missing or hidden ids`() {
        val active = definition("active")
        val hidden = definition("hidden", hidden = true)
        val definitions = listOf(active, hidden)

        assertEquals(active, ActiveDefinition.resolve("active", definitions))
        assertNull(ActiveDefinition.resolve("hidden", definitions))
        assertNull(ActiveDefinition.resolve("missing", definitions))
        assertNull(ActiveDefinition.resolve(null, definitions))
        assertNull(ActiveDefinition.resolve("", definitions))
    }

    @Test
    fun `channel list reads the active definition catalogue and falls back to entries`() {
        val full = definition("full")
        assertEquals(
            listOf("rpm", "map"),
            ActiveDefinition.channelList(full).map { it.name },
        )

        // A hand-trimmed/derived manifest without a catalogue dump still offers
        // its entries to the editors.
        val thin = definition("thin", catalogue = emptyList())
        assertEquals(listOf("rpm"), ActiveDefinition.channelList(thin).map { it.name })

        assertTrue(ActiveDefinition.channelList(null).isEmpty())
    }

    @Test
    fun `the no-active-definition prompt names the active ECU definition and settings`() {
        assertTrue(ActiveDefinition.NONE_MESSAGE.contains("active ECU definition"))
        assertTrue(ActiveDefinition.NONE_MESSAGE.contains("Settings → Definitions"))
    }
}
