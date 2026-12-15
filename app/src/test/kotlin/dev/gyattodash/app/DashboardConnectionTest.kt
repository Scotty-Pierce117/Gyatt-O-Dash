package dev.gyattodash.app

import dev.gyattodash.app.transport.DashboardConnection
import dev.gyattodash.app.transport.LinkState
import dev.gyattodash.app.transport.LinkSupervisor
import dev.gyattodash.app.transport.Ms3
import dev.gyattodash.app.transport.SerialLink
import dev.gyattodash.app.transport.Slices
import dev.gyattodash.app.transport.Spp
import dev.gyattodash.app.transport.lossBannerVisible
import dev.gyattodash.app.transport.lossDialogVisible
import dev.gyattodash.decoder.Bundle
import java.io.File
import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The poll over a link that is not USB.
 *
 * [SerialLink] is the whole interface the SPP implementation puts a socket
 * behind; this fake ECU is that contract with no radio, so the framing, slicing
 * and pacing the loop performs are pinned for both transports at once. The
 * reconnect test then shows a socket-style loss takes the supervisor's backoff
 * path, not the hard-failure dialog.
 */
class DashboardConnectionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun bundle(): Bundle {
        val store = LibraryStore(tmp.newFolder("library"))
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        return store.load(entry)!!
    }

    /**
     * An MS3 behind any [SerialLink]: it answers the framed handshake with a
     * signature and every framed OCH request with a status byte plus the
     * requested block bytes. It can be told to die like an RFCOMM socket does
     * when the puck loses power, or to fail at open.
     */
    private class FakeEcuLink(
        private val block: ByteArray,
        private val dieAfterWrites: Int = Int.MAX_VALUE,
        private val openFailure: Throwable? = null,
    ) : SerialLink {

        override val label = Spp.LABEL

        @Volatile
        var opened = false

        @Volatile
        var closed = false

        val writes: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())

        private val parser = Ms3.Parser(expectPayload = REQUEST_PAYLOAD)
        private val pending = ArrayDeque<Byte>()

        override suspend fun open(baud: Int): String {
            openFailure?.let { throw it }
            opened = true
            return "BT578 @ SPP"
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
            // An RFCOMM write fails once the peer is gone.
            if (writes.size >= dieAfterWrites) {
                throw IOException("read failed, socket might closed or timeout, read ret: -1")
            }
            writes += bytes.copyOf()

            for (payload in parser.feed(bytes, bytes.size)) {
                when {
                    payload.contentEquals(QUERY_PAYLOAD) ->
                        reply(Ms3.frame("MS3Format 0564.1".encodeToByteArray()))

                    payload.size == REQUEST_PAYLOAD && payload[0] == 0x72.toByte() -> {
                        val offset = be16(payload, 3)
                        val count = be16(payload, 5)
                        // One status byte, then the bytes the poll asked for.
                        val answer = ByteArray(count + 1)
                        for (i in 0 until count) {
                            answer[i + 1] = block[(offset + i) % block.size]
                        }
                        reply(Ms3.frame(answer))
                    }
                }
            }
        }

        override fun close() {
            closed = true
        }

        private fun reply(frame: ByteArray) {
            pending.addAll(frame.toList())
        }

        private fun be16(bytes: ByteArray, at: Int): Int =
            ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)
    }

    @Test
    fun `the poll drives a transport-blind link with the same frames`() = runBlocking {
        val bundle = bundle()
        val block = ByteArray(bundle.channels.blockSize) { (it * 3 and 0xFF).toByte() }
        val slices = Slices.forBundle(bundle)
        assertTrue("the fixture must need at least one slice", slices.isNotEmpty())

        val link = FakeEcuLink(block)
        val states: MutableList<LinkState> = Collections.synchronizedList(mutableListOf())
        val values = CompletableDeferred<Map<String, Double>>()
        val connection = DashboardConnection(
            link = link,
            bundle = bundle,
            onState = { states += it },
            onValues = { if (!values.isCompleted) values.complete(it) },
        )

        connection.start(this)
        val pushed = withTimeout(5_000) { values.await() }
        connection.stop()

        assertTrue("the SPP-shaped link must be opened", link.opened)
        assertTrue("stop closes the link", link.closed)
        assertTrue("the poll delivered no channels", pushed.isNotEmpty())
        assertTrue("a complete cycle must publish Live", states.any { it is LinkState.Live })
        assertEquals("BT578 @ SPP", states.filterIsInstance<LinkState.Live>().first().device)

        // First write: the handshake frame, exactly as over USB.
        val recorded = link.writes.toList()
        assertTrue(recorded.isNotEmpty())
        assertArrayEqualsBytes(Ms3.frame(QUERY_PAYLOAD), recorded.first())
        // Then one framed OCH request per slice, byte for byte.
        assertTrue("expected at least one poll cycle", recorded.size >= 1 + slices.size)
        slices.forEachIndexed { index, slice ->
            assertArrayEqualsBytes(
                Ms3.frame(Ms3.ochPayload(slice.offset, slice.count)),
                recorded[1 + index],
            )
        }
    }

    @Test
    fun `a lost SPP-style link reconnects with the supervisor's backoff`() = runBlocking {
        val bundle = bundle()
        val block = ByteArray(bundle.channels.blockSize)
        val slices = Slices.forBundle(bundle)

        val links: MutableList<FakeEcuLink> = Collections.synchronizedList(mutableListOf())
        val supervisor = LinkSupervisor(
            linkFactory = {
                // One full cycle answers, then the socket dies mid-write, which
                // is how RFCOMM reports a puck that lost power.
                FakeEcuLink(block, dieAfterWrites = 1 + slices.size).also { links += it }
            },
            bundle = bundle,
            onValues = { },
        )

        supervisor.onAttached()
        val reconnecting = withTimeout(8_000) {
            supervisor.state.first { it is LinkState.Reconnecting }
        }
        // The retry's backoff is real time: wait for the second socket to open.
        withTimeout(5_000) {
            while (links.size < 2) delay(25)
        }
        supervisor.close()

        assertEquals(1, (reconnecting as LinkState.Reconnecting).attempt)
        assertTrue("a retry opens a fresh socket", links.size >= 2)
        assertTrue("the retry's link is opened", links[1].opened)
        assertTrue("the dead socket is closed", links.first().closed)
        assertTrue(lossBannerVisible(reconnecting))
        assertFalse(lossDialogVisible(reconnecting))
    }

    @Test
    fun `a link that never opens is a hard failure with the dialog`() = runBlocking {
        val bundle = bundle()
        val supervisor = LinkSupervisor(
            linkFactory = {
                FakeEcuLink(
                    ByteArray(bundle.channels.blockSize),
                    openFailure = IOException("The SPP adapter did not answer."),
                )
            },
            bundle = bundle,
            onValues = { },
        )

        supervisor.onAttached()
        val failed = withTimeout(5_000) {
            supervisor.state.first { it is LinkState.Failed } as LinkState.Failed
        }
        supervisor.close()

        assertTrue(
            "the failure must name the transport: ${failed.message}",
            failed.message.contains("Bluetooth link dropped"),
        )
        assertTrue(lossDialogVisible(failed))
        assertFalse(lossBannerVisible(failed))
    }

    @Test
    fun `a live link keeps retrying when a rebooted puck refuses to connect`() = runBlocking {
        val bundle = bundle()
        val block = ByteArray(bundle.channels.blockSize)
        val slices = Slices.forBundle(bundle)

        // First attempt works, then dies. Every retry finds the puck off (a
        // key cycle: the adapter reboots with the ECU's 5 V reference).
        var attempts = 0
        val supervisor = LinkSupervisor(
            linkFactory = {
                attempts += 1
                if (attempts == 1) {
                    FakeEcuLink(block, dieAfterWrites = 1 + slices.size)
                } else {
                    FakeEcuLink(block, openFailure = IOException("puck is rebooting"))
                }
            },
            bundle = bundle,
            onValues = { },
        )

        supervisor.onAttached()
        val retry = withTimeout(8_000) {
            supervisor.state.first { it is LinkState.Reconnecting && it.attempt >= 2 }
        }
        val current = supervisor.state.value
        supervisor.close()

        // A link that was Live is not declared dead while the puck reboots:
        // the banner keeps counting instead of the failure dialog appearing.
        assertFalse("a live link must not hard-fail on reopen", current is LinkState.Failed)
        assertTrue(lossBannerVisible(retry as LinkState.Reconnecting))
    }

    private fun assertArrayEqualsBytes(expected: ByteArray, actual: ByteArray) {
        assertEquals(expected.joinToString("") { "%02x".format(it) }, actual.joinToString("") { "%02x".format(it) })
    }

    private companion object {
        const val REQUEST_PAYLOAD = 7

        /** `r 00 0f 0000 0014` — DashboardConnection's signature query. */
        val QUERY_PAYLOAD = byteArrayOf(0x72, 0x00, 0x0f, 0x00, 0x00, 0x00, 0x14)
    }
}
