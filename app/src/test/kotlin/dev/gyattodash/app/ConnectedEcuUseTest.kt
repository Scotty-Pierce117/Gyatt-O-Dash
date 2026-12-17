package dev.gyattodash.app

import dev.gyattodash.app.transport.Ms3
import dev.gyattodash.app.transport.SerialLink
import dev.gyattodash.app.transport.SignatureProbe
import dev.gyattodash.app.transport.SignatureReadResult
import dev.gyattodash.decoder.ChannelManifest
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.EcuFamily
import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec #98 Ticket B item 7: the manual Use connected ECU action reads the
 * reported signature through the transport/handshake seam, prefers a live
 * link's already-reported signature while the ECU stays linked, and reports
 * failures instead of faking success.
 */
class ConnectedEcuUseTest {

    private val signature = "rusEFI master.2026.12.16.proteus_f4.3987388026"

    private class FakeProbeLink(
        private val framedReply: ByteArray? = null,
        private val legacyReply: ByteArray? = null,
        private val openFailure: Throwable? = null,
        private val writeFailure: Throwable? = null,
    ) : SerialLink {
        override val label: String = "USB"

        @Volatile
        var opened = false

        @Volatile
        var closed = false

        val writes: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())
        private val pending = ArrayDeque<Byte>()

        override suspend fun open(baud: Int): String {
            openFailure?.let { throw it }
            opened = true
            return "Fake ECU"
        }

        override fun read(buffer: ByteArray, timeoutMs: Int): Int {
            if (pending.isEmpty()) return 0
            var read = 0
            while (read < buffer.size && pending.isNotEmpty()) {
                buffer[read++] = pending.removeFirst()
            }
            return read
        }

        override fun write(bytes: ByteArray, timeoutMs: Int) {
            writeFailure?.let { throw it }
            writes += bytes.copyOf()
            if (framedReply != null && writes.size == 1) {
                pending.addAll(Ms3.frame(framedReply).toList())
            } else if (legacyReply != null && writes.size == 2) {
                pending.addAll(legacyReply.toList())
            }
        }

        override fun close() {
            closed = true
        }
    }

    private fun definition(
        id: String,
        signature: String,
        family: EcuFamily = EcuFamily.RUSEFI,
    ) = EcuDefinition(
        id = id,
        family = family,
        name = id,
        signature = signature,
        channels = ChannelManifest(blockSize = 8, entries = emptyList()),
    )

    @Test
    fun `the handshake probe reads a framed signature and closes the link`() = runBlocking {
        val link = FakeProbeLink(framedReply = "speeduino 202501".encodeToByteArray())

        val result = SignatureProbe.read(link, framedTimeoutMs = 200, legacyTimeoutMs = 50)

        val ok = result as? SignatureReadResult.Ok ?: error("expected Ok, got $result")
        assertEquals("speeduino 202501", ok.signature)
        assertTrue(link.opened)
        assertTrue(link.closed)
    }

    @Test
    fun `the handshake probe falls back to the legacy query byte`() = runBlocking {
        val link = FakeProbeLink(legacyReply = "MS3 Format 0601.16P".encodeToByteArray())

        val result = SignatureProbe.read(link, framedTimeoutMs = 50, legacyTimeoutMs = 200)

        val ok = result as? SignatureReadResult.Ok ?: error("expected Ok, got $result")
        assertEquals("MS3 Format 0601.16P", ok.signature)
        assertTrue(link.closed)
    }

    @Test
    fun `a link that cannot open or answers nothing reports a clear failure`() = runBlocking {
        val noDevice = SignatureProbe.read(
            FakeProbeLink(openFailure = IllegalStateException("No USB device attached")),
            framedTimeoutMs = 20,
            legacyTimeoutMs = 20,
        )
        val noDeviceFailure = noDevice as? SignatureReadResult.Failed
            ?: error("expected Failed, got $noDevice")
        assertTrue(noDeviceFailure.message.contains("No USB device attached"))

        val silentLink = FakeProbeLink()
        val silent = SignatureProbe.read(silentLink, framedTimeoutMs = 20, legacyTimeoutMs = 20)
        val silentFailure = silent as? SignatureReadResult.Failed
            ?: error("expected Failed, got $silent")
        assertTrue(silentFailure.message.contains("did not report a signature"))
        assertTrue(silentLink.closed)

        val broken = SignatureProbe.read(
            FakeProbeLink(writeFailure = IOException("adapter unplugged")),
            framedTimeoutMs = 20,
            legacyTimeoutMs = 20,
        )
        val brokenFailure = broken as? SignatureReadResult.Failed
            ?: error("expected Failed, got $broken")
        assertTrue(brokenFailure.message.contains("adapter unplugged"))
    }

    @Test
    fun `manual use performs a transport read and resolves the connected decision`() = runBlocking {
        val stored = definition("downloaded-rusefi", signature)
        var readCalls = 0
        val outcome = ConnectedEcuAction.use(
            linkedSignature = null,
            definitions = listOf(stored),
            activeDefinitionId = null,
        ) {
            readCalls += 1
            SignatureReadResult.Ok(signature)
        }

        assertEquals(1, readCalls)
        val resolved = outcome as? ConnectedUseOutcome.Resolved
            ?: error("expected Resolved, got $outcome")
        assertEquals(signature, resolved.signature)
        assertEquals(SignatureOrigin.TRANSPORT_READ, resolved.source)
        assertEquals(stored.id, resolved.decision.switchTarget?.id)
        assertTrue(resolved.decision.needsOffer)
        assertTrue(ConnectedEcuAction.message(resolved.decision).contains("Switch"))
    }

    @Test
    fun `manual use reports a read failure and never fakes a signature`() = runBlocking {
        var readCalls = 0
        val outcome = ConnectedEcuAction.use(
            linkedSignature = null,
            definitions = emptyList(),
            activeDefinitionId = null,
        ) {
            readCalls += 1
            SignatureReadResult.Failed("No USB device attached; check the cable.")
        }

        assertEquals(1, readCalls)
        val failed = outcome as? ConnectedUseOutcome.Failed
            ?: error("expected Failed, got $outcome")
        assertTrue(failed.message.contains("Could not read the connected ECU"))
        assertTrue(failed.message.contains("No USB device attached"))
    }

    @Test
    fun `manual use reuses the live link's reported signature while the ECU stays linked`() = runBlocking {
        val stored = definition("bundled-speeduino", "speeduino 202501", EcuFamily.SPEEDUINO)
        var readCalls = 0
        val outcome = ConnectedEcuAction.use(
            linkedSignature = "  speeduino 202501  ",
            definitions = listOf(stored),
            activeDefinitionId = stored.id,
        ) {
            readCalls += 1
            SignatureReadResult.Failed("port is held by the live link")
        }

        assertEquals(0, readCalls)
        val resolved = outcome as? ConnectedUseOutcome.Resolved
            ?: error("expected Resolved, got $outcome")
        assertEquals("speeduino 202501", resolved.signature)
        assertEquals(SignatureOrigin.LIVE_LINK, resolved.source)
        assertTrue(resolved.decision.matchesActive)
        assertFalse(resolved.decision.needsOffer)
        assertEquals("Connected ECU matches the active definition.", ConnectedEcuAction.message(resolved.decision))
    }

    @Test
    fun `an empty reported signature is a failure rather than a silent success`() = runBlocking {
        val outcome = ConnectedEcuAction.use(
            linkedSignature = null,
            definitions = emptyList(),
            activeDefinitionId = null,
        ) {
            SignatureReadResult.Ok("   ")
        }
        val failed = outcome as? ConnectedUseOutcome.Failed
            ?: error("expected Failed, got $outcome")
        assertTrue(failed.message.contains("signature"))
    }
}
