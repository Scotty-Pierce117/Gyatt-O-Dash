package dev.gyattodash.app

import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.ChannelManifest
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.EcuFamily
import dev.gyattodash.decoder.EntrySource
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.RawSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec #98 Ticket D pure app seams: conversion trigger decisions, per-session
 * warning offer/dismissal state, permanent-disable visibility, derived-on-demand
 * offer and the palette gauge missing-channel warning set.
 */
class DefinitionWarningsTest {

    @Test
    fun `the unmapped channels hint caps the list and reports the remainder`() {
        val names = listOf("a", "b", "c", "d", "e")
        assertEquals(
            "Not in MS3: a, b, c, +2 more",
            unmappedChannelsHintDetail("MS3", names, limit = 3),
        )
        assertEquals(
            "Not in MS3: a, b",
            unmappedChannelsHintDetail("MS3", listOf("a", "b"), limit = 3),
        )
        assertEquals(
            "Not in MS3: a, +4 more",
            unmappedChannelsHintDetail("MS3", names, limit = 1),
        )
    }

    private fun channel(name: String) = ChannelEntry(
        name = name,
        source = EntrySource.raw,
        raw = RawSpec(offset = 0, type = "u16"),
    )

    private fun definition(
        id: String,
        signature: String = "rusEFI 2026",
        channels: List<String> = listOf("rpm", "map"),
        hidden: Boolean = false,
    ) = EcuDefinition(
        id = id,
        family = EcuFamily.RUSEFI,
        name = id,
        signature = signature,
        channels = ChannelManifest(
            blockSize = 32,
            entries = channels.map(::channel),
            catalogue = channels.map(::channel),
        ),
        hidden = hidden,
    )

    private fun entry(
        id: String = "dash",
        name: String = "Dash",
        signature: String? = "rusEFI 2026",
        definitionId: String? = "def-a",
        definitionVersion: Int? = 1,
    ) = LibraryEntry(
        id = id,
        name = name,
        importedAt = "2026-01-01T00:00:00Z",
        pages = 1,
        gauges = 1,
        instances = 1,
        signature = signature,
        definitionId = definitionId,
        definitionVersion = definitionVersion,
    )

    private fun gauge(channel: String, extra: String = ""): JsonObject =
        Json.parseToJsonElement(
            """
            {
              "schema_version": 2,
              "id": "g1",
              "name": "Gauge",
              "data": {
                "channel": "$channel",
                $extra
                "range": {"min": 0, "max": 100}
              }
            }
            """.trimIndent(),
        ).jsonObject

    @Test
    fun `conversion is needed only when the linked definition differs from the active one`() {
        val active = definition("def-b")
        assertTrue(
            DefinitionWarnings.conversionNeeded(entry(definitionId = "def-a"), active),
        )
        assertFalse(
            DefinitionWarnings.conversionNeeded(entry(definitionId = "def-b"), active),
        )
        // Unlinked entries fall back to their recorded signature.
        assertTrue(
            DefinitionWarnings.conversionNeeded(
                entry(definitionId = null, definitionVersion = null, signature = "Old ECU"),
                active,
            ),
        )
        assertFalse(
            DefinitionWarnings.conversionNeeded(
                entry(definitionId = null, definitionVersion = null, signature = "rusefi 2026"),
                active,
            ),
        )
        // No active definition means no conversion offer.
        assertFalse(DefinitionWarnings.conversionNeeded(entry(definitionId = "def-a"), null))
    }

    @Test
    fun `conversion sheet is offered once per session and again after a restart`() {
        val session = DefinitionWarningSession()
        assertFalse(session.hasOfferedConversion("dash", "def-b"))
        session.markConversionOffered("dash", "def-b")
        assertTrue(session.hasOfferedConversion("dash", "def-b"))
        // Another entry or another active definition has its own offer.
        assertFalse(session.hasOfferedConversion("other", "def-b"))
        assertFalse(session.hasOfferedConversion("dash", "def-c"))

        // A fresh process has a fresh session: the sheet offers again.
        val restarted = DefinitionWarningSession()
        assertFalse(restarted.hasOfferedConversion("dash", "def-b"))
    }

    @Test
    fun `unmapped banner dismissal lasts for the session and reappears after restart`() {
        val session = DefinitionWarningSession()
        val channels = listOf("oldRpm", "oilPressure")
        assertFalse(session.isBannerDismissed("dash", "def-b", channels))
        session.dismissBanner("dash", "def-b", channels)
        assertTrue(session.isBannerDismissed("dash", "def-b", channels))
        // Channel order/case does not make a dismissed warning come back.
        assertTrue(session.isBannerDismissed("dash", "def-b", listOf("OILPRESSURE", "oldrpm")))
        assertFalse(session.isBannerDismissed("other", "def-b", channels))

        // Restart: a new session has no dismissal, so the warning reappears.
        val restarted = DefinitionWarningSession()
        assertFalse(restarted.isBannerDismissed("dash", "def-b", channels))
    }

    @Test
    fun `banner visibility honours the switch, the conversion offer, channels and dismissal`() {
        assertTrue(
            DefinitionWarnings.bannerVisible(
                warningsEnabled = true,
                conversionNeeded = true,
                conversionOffered = true,
                unmappedChannels = listOf("oldRpm"),
                dismissed = false,
            ),
        )
        // The banner waits until the conversion sheet has been offered.
        assertFalse(
            DefinitionWarnings.bannerVisible(true, true, false, listOf("oldRpm"), false),
        )
        // A same-definition dashboard with unmapped channels warns without an offer wait.
        assertTrue(
            DefinitionWarnings.bannerVisible(true, false, false, listOf("oldRpm"), false),
        )
        assertFalse(
            DefinitionWarnings.bannerVisible(
                warningsEnabled = false,
                conversionNeeded = true,
                conversionOffered = true,
                unmappedChannels = listOf("oldRpm"),
                dismissed = false,
            ),
        )
        assertFalse(
            DefinitionWarnings.bannerVisible(true, true, true, emptyList(), false),
        )
        assertFalse(
            DefinitionWarnings.bannerVisible(true, true, true, listOf("oldRpm"), true),
        )
    }

    @Test
    fun `derived-on-demand is offered only when no stored definition matches the dashboard`() {
        val stored = listOf(definition("def-a", signature = "rusEFI 2026"))
        assertFalse(DefinitionWarnings.canDeriveFromDashboard(entry(signature = "rusEFI 2026"), stored))
        assertFalse(
            DefinitionWarnings.canDeriveFromDashboard(
                entry(signature = "rusefi 2026", definitionId = "missing", definitionVersion = null),
                stored,
            ),
        )
        assertTrue(DefinitionWarnings.canDeriveFromDashboard(entry(signature = "Unknown ECU 1.0"), stored))
        assertFalse(DefinitionWarnings.canDeriveFromDashboard(entry(signature = null), stored))
        assertFalse(DefinitionWarnings.canDeriveFromDashboard(entry(signature = "  "), stored))
    }

    @Test
    fun `palette warning set names gauges whose channel binds the active definition lacks`() {
        val active = definition("active", channels = listOf("rpm", "coolant", "map"))

        val resolved = gauge("RPM", """"fallbacks":["bogus"],"inputs":{"aux":{"channel":"coolant"}},""")
        val fallbackResolved = gauge("bogus", """"fallbacks":["MAP"],""")
        val missing = gauge("oilPressure", """"fallbacks":["oilPress"],"inputs":{"temp":{"channel":"clt"}},""")
        val device = gauge("compassHeading")
        val preview = gauge("preview")
        val blank = gauge("")

        assertEquals(emptyList<String>(), PaletteDefinitionWarnings.missingChannels(resolved, active))
        assertEquals(emptyList<String>(), PaletteDefinitionWarnings.missingChannels(fallbackResolved, active))
        assertEquals(
            listOf("oilPressure", "clt"),
            PaletteDefinitionWarnings.missingChannels(missing, active),
        )
        assertEquals(emptyList<String>(), PaletteDefinitionWarnings.missingChannels(device, active))
        assertEquals(emptyList<String>(), PaletteDefinitionWarnings.missingChannels(preview, active))
        assertEquals(emptyList<String>(), PaletteDefinitionWarnings.missingChannels(blank, active))
        // Without an active definition there is nothing to compare against.
        assertEquals(emptyList<String>(), PaletteDefinitionWarnings.missingChannels(missing, null))

        val entries = listOf(
            GaugeLibrary.Entry("g1", "Resolved", resolved, 1L),
            GaugeLibrary.Entry("g2", "Missing", missing, 2L),
            GaugeLibrary.Entry("g3", "Device", device, 3L),
        )
        assertEquals(setOf("g2"), PaletteDefinitionWarnings.warningEntryIds(entries, active))
        assertEquals(emptySet<String>(), PaletteDefinitionWarnings.warningEntryIds(entries, null))
    }
}
