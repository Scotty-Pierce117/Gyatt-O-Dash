package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Connected-ECU acquisition decisions and signature-addressed upstream
 * lookups (Spec #98, Ticket B item 7): pure rules, no network.
 */
class DefinitionAcquisitionTest {

    private fun stored(
        id: String,
        signature: String,
        revision: Int = 1,
        family: EcuFamily = DefinitionMatching.detectFamily(signature) ?: EcuFamily.DERIVED,
    ): EcuDefinition = EcuDefinition(
        id = id,
        family = family,
        name = id,
        signature = signature,
        revision = revision,
        channels = ChannelManifest(blockSize = 8, entries = emptyList()),
    )

    private val rusefiSignature = "rusEFI master.2026.12.16.proteus_f4.3987388026"
    private val fomeSignature = "rusEFI (FOME) master.2026.12.15.proteus_f4.982284827"
    private val speeduinoSignature = "speeduino 202504-dev"

    @Test
    fun `rusEFI signatures resolve to their online signature-addressed ini`() {
        val source = DefinitionAcquisition.upstreamUrl(rusefiSignature)!!

        assertEquals(EcuFamily.RUSEFI, source.family)
        assertEquals(
            "https://rusefi.com/online/ini/rusefi/master/2026/12/16/proteus_f4/3987388026.ini",
            source.url,
        )
        assertEquals("GPL-3.0-or-later", source.licence)

        // A two-digit date in a build-stamp branch keeps its padding and shape.
        val fixture = DefinitionAcquisition.upstreamUrl(
            "rusEFI 2025062409.2025.06.26.epicECU.2089451084",
        )!!
        assertEquals(
            "https://rusefi.com/online/ini/rusefi/2025062409/2025/06/26/epicECU/2089451084.ini",
            fixture.url,
        )

        assertNull(DefinitionAcquisition.upstreamUrl("rusEFI weird"))
    }

    @Test
    fun `FOME signatures resolve to the upstream generated board ini`() {
        val source = DefinitionAcquisition.upstreamUrl(fomeSignature)!!

        assertEquals(EcuFamily.FOME, source.family)
        assertEquals(
            "https://raw.githubusercontent.com/FOME-Tech/fome-fw/master/firmware/tunerstudio/generated/fome_proteus_f4.ini",
            source.url,
        )
        assertEquals("GPL-3.0-or-later", source.licence)

        // FOME is checked before rusEFI even though its signature names rusEFI.
        assertNull(DefinitionAcquisition.upstreamUrl("rusEFI (FOME) nonsense"))
    }

    @Test
    fun `Speeduino signatures resolve to their release tag or master for dev builds`() {
        val release = DefinitionAcquisition.upstreamUrl("speeduino 202501")!!
        assertEquals(EcuFamily.SPEEDUINO, release.family)
        assertEquals(
            "https://raw.githubusercontent.com/speeduino/speeduino/202501/reference/speeduino.ini",
            release.url,
        )
        assertEquals("GPL-2.0", release.licence)

        val dev = DefinitionAcquisition.upstreamUrl(speeduinoSignature)!!
        assertEquals(
            "https://raw.githubusercontent.com/speeduino/speeduino/master/reference/speeduino.ini",
            dev.url,
        )
        assertNull(DefinitionAcquisition.upstreamUrl("speeduino not a ref!"))
    }

    @Test
    fun `MegaSquirt and unknown signatures have no upstream ini fetch`() {
        assertNull(DefinitionAcquisition.upstreamUrl("MS3 Format 0601.16P"))
        assertNull(DefinitionAcquisition.upstreamUrl("MS2Extra 3.4.4"))
        assertNull(DefinitionAcquisition.upstreamUrl("CustomECU 1.0"))
    }

    @Test
    fun `a stored match that is already active needs no offer`() {
        val active = stored("bundled-speeduino", speeduinoSignature, family = EcuFamily.SPEEDUINO)
        val decision = DefinitionAcquisition.decide(
            speeduinoSignature,
            listOf(active),
            activeDefinitionId = active.id,
        )

        assertTrue(decision.matchesActive)
        assertEquals(active, decision.storedDefinition)
        assertNull(decision.switchTarget)
        assertFalse(decision.canAdd)
        assertFalse(decision.needsOffer)
        assertIs<ConnectedAcquisition.Stored>(decision.acquisition)
    }

    @Test
    fun `a stored match that differs from the active definition offers switching only`() {
        val active = stored("bundled-speeduino", speeduinoSignature, family = EcuFamily.SPEEDUINO)
        val rusefi = stored("downloaded-rusefi", rusefiSignature)
        val decision = DefinitionAcquisition.decide(
            rusefiSignature,
            listOf(active, rusefi),
            activeDefinitionId = active.id,
        )

        assertFalse(decision.matchesActive)
        assertEquals(rusefi, decision.storedDefinition)
        assertEquals(rusefi, decision.switchTarget)
        assertFalse(decision.canAdd)
        assertTrue(decision.needsOffer)
        assertEquals(speeduinoSignature, decision.activeSignature)
    }

    @Test
    fun `an unstored rusEFI signature offers adding from its upstream source`() {
        val active = stored("bundled-speeduino", speeduinoSignature, family = EcuFamily.SPEEDUINO)
        val decision = DefinitionAcquisition.decide(
            rusefiSignature,
            listOf(active),
            activeDefinitionId = active.id,
        )

        assertFalse(decision.matchesActive)
        assertNull(decision.storedDefinition)
        assertNull(decision.switchTarget)
        assertTrue(decision.canAdd)
        assertTrue(decision.needsOffer)
        val acquisition = assertIs<ConnectedAcquisition.Upstream>(decision.acquisition)
        assertEquals(EcuFamily.RUSEFI, acquisition.source.family)
        assertTrue(acquisition.source.url.contains("/online/ini/rusefi/"))
    }

    @Test
    fun `an unstored MegaSquirt signature opens the firmware page for a user import`() {
        val ms3 = "MS3 Format 0601.16P"
        val active = stored("bundled-speeduino", speeduinoSignature, family = EcuFamily.SPEEDUINO)
        val decision = DefinitionAcquisition.decide(ms3, listOf(active), active.id)

        assertFalse(decision.matchesActive)
        assertNull(decision.storedDefinition)
        assertTrue(decision.canAdd)
        val acquisition = assertIs<ConnectedAcquisition.FirmwarePage>(decision.acquisition)
        assertEquals(EcuFamily.MS3, acquisition.family)
        assertEquals(DefinitionAcquisition.MSEXTRA_DOWNLOADS_URL, acquisition.url)

        val ms2Decision = DefinitionAcquisition.decide("MS2Extra 3.4.4", listOf(active), active.id)
        val ms2 = assertIs<ConnectedAcquisition.FirmwarePage>(ms2Decision.acquisition)
        assertEquals(EcuFamily.MS2, ms2.family)
    }

    @Test
    fun `an unknown signature falls back to a manual import`() {
        val decision = DefinitionAcquisition.decide("CustomECU 1.0", emptyList(), activeDefinitionId = null)

        assertNull(decision.family)
        assertNull(decision.switchTarget)
        assertTrue(decision.canAdd)
        val acquisition = assertIs<ConnectedAcquisition.ManualImport>(decision.acquisition)
        assertNull(acquisition.family)
        assertNull(decision.activeSignature)
    }

    @Test
    fun `an ambiguous stored signature never picks a switch target silently`() {
        val first = stored("imp-1", rusefiSignature)
        val second = stored("imp-2", rusefiSignature)
        val active = stored("bundled-speeduino", speeduinoSignature, family = EcuFamily.SPEEDUINO)
        val decision = DefinitionAcquisition.decide(
            rusefiSignature,
            listOf(active, first, second),
            active.id,
        )

        assertFalse(decision.matchesActive)
        assertNull(decision.storedDefinition)
        assertNull(decision.switchTarget)
        assertEquals(listOf("imp-1", "imp-2"), decision.ambiguousCandidates.map { it.id })
        assertNotNull(decision.acquisition as? ConnectedAcquisition.Stored)
    }

    @Test
    fun `no active definition still offers the stored match to switch to`() {
        val rusefi = stored("imported-rusefi", rusefiSignature)
        val decision = DefinitionAcquisition.decide(rusefiSignature, listOf(rusefi), activeDefinitionId = null)

        assertFalse(decision.matchesActive)
        assertEquals(rusefi, decision.switchTarget)
        assertNull(decision.activeSignature)
    }
}
