package dev.gyattodash.app.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import dev.gyattodash.app.Diag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Bluetooth Classic SPP access: an RFCOMM socket to a bonded RS-232 adapter
 * (BT578-class pucks are the reference hardware).
 *
 * The socket is just a byte pipe at 115200 8N1 — framing, slicing, pacing and
 * decoding are the same code as USB. The adapter's own UART must be set to
 * 115200 8N1 with no flow control; the app cannot configure the puck.
 *
 * Pairing is the system's job: this class resolves a bonded address, opens the
 * SPP service and hands back a stream. `BLUETOOTH_CONNECT` is requested by the
 * dashboard before a socket is opened — [open] refuses rather than assuming it.
 *
 * An RFCOMM stream has no read timeout (Android's `BluetoothSocket` exposes
 * none), while the poll expects [read] to return 0 after [read]'s timeout and to
 * keep working when the ECU goes quiet. A small daemon reader therefore drains
 * the socket into a queue and [read] polls it: the poll above sees exactly the
 * USB semantics, including the silence watchdog's chance to fire.
 */
class SppSerialLink(
    private val context: Context,
    private val address: String,
    private val name: String? = null,
) : SerialLink {

    override val label = Spp.LABEL

    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private var reader: Thread? = null

    /** Chunks the reader thread has received, in arrival order. */
    private val chunks = LinkedBlockingQueue<ByteArray>()

    /** The chunk being consumed, so a short buffer never drops bytes. */
    private var carry: ByteArray? = null
    private var carryAt = 0

    @Volatile
    private var readError: IOException? = null

    @Volatile
    private var eof = false

    @Volatile
    private var closed = false

    @SuppressLint("MissingPermission")
    override suspend fun open(baud: Int): String {
        val target = normaliseBluetoothAddress(address)
            ?: throw IllegalStateException("\"$address\" is not a Bluetooth adapter address.")
        requireConnectPermission()
        val adapter = bluetoothAdapter(context)
            ?: throw IllegalStateException("This phone has no Bluetooth adapter.")
        if (!adapter.isEnabled) {
            throw IllegalStateException("Bluetooth is off — turn it on, then tap Connect again.")
        }

        // Only an already-bonded device resolves; the app never pairs or scans.
        val device = runCatching { adapter.getRemoteDevice(target) }.getOrElse {
            throw IllegalStateException("Android has no Bluetooth device at $target.", it)
        }

        val opened = device.createRfcommSocketToServiceRecord(Spp.UUID)
        // A socket connect blocks for seconds when the puck is absent, and this
        // runs on the poll's IO dispatcher anyway; the withContext keeps the
        // suspend contract honest for any future caller.
        withContext(Dispatchers.IO) {
            try {
                opened.connect()
            } catch (e: SecurityException) {
                runCatching { opened.close() }
                throw e
            } catch (e: IOException) {
                runCatching { opened.close() }
                throw IOException(
                    "The SPP adapter at $target did not answer. Check that it is powered " +
                        "and in range, paired as an SPP (not BLE) device, and set to " +
                        "115200 8N1 with no flow control.",
                    e,
                )
            }
        }

        val stream = opened.inputStream
        socket = opened
        input = stream
        output = opened.outputStream
        closed = false
        readError = null
        eof = false
        carry = null
        carryAt = 0
        chunks.clear()
        reader = Thread({ drain(stream) }, "spp-reader").apply {
            isDaemon = true
            start()
        }

        val shown = name?.trim()?.ifBlank { null }
            ?: runCatching { device.name }.getOrNull()
            ?: target
        Diag.event("bt", "opened \"$shown\" ($target, SPP)")
        return "$shown @ SPP"
    }

    /** Reader thread: RFCOMM reads block until bytes arrive or the socket dies. */
    private fun drain(stream: InputStream) {
        val buffer = ByteArray(4096)
        try {
            while (!Thread.currentThread().isInterrupted) {
                val count = stream.read(buffer)
                if (count < 0) {
                    eof = true
                    break
                }
                if (count > 0) chunks.offer(buffer.copyOf(count))
            }
        } catch (e: IOException) {
            // A close by us is not a fault; anything else is the puck going away.
            if (!closed) readError = e
        }
    }

    override fun read(buffer: ByteArray, timeoutMs: Int): Int {
        var written = 0
        while (written < buffer.size) {
            val existing = carry
            val chunk: ByteArray
            if (existing != null && carryAt < existing.size) {
                chunk = existing
            } else {
                carry = null
                carryAt = 0
                chunk = chunks.poll(
                    if (written == 0) timeoutMs.toLong() else 0L,
                    TimeUnit.MILLISECONDS,
                ) ?: return finishRead(written)
                carry = chunk
            }
            val take = minOf(chunk.size - carryAt, buffer.size - written)
            System.arraycopy(chunk, carryAt, buffer, written, take)
            written += take
            carryAt += take
        }
        return written
    }

    /** What an empty read means: nothing yet, end of stream, or a dead socket. */
    private fun finishRead(written: Int): Int {
        if (written > 0) return written
        readError?.let { throw it }
        return if (eof) -1 else 0
    }

    override fun write(bytes: ByteArray, timeoutMs: Int) {
        // timeoutMs is a USB driver concept; an RFCOMM write blocks until the
        // controller hands the bytes over or the socket fails.
        val stream = output ?: throw IOException("The Bluetooth link is not open.")
        stream.write(bytes)
        stream.flush()
    }

    override fun close() {
        closed = true
        // Closing the socket is what unblocks the reader's stream.read().
        runCatching { socket?.close() }
        reader?.interrupt()
        reader = null
        socket = null
        input = null
        output = null
        chunks.clear()
        carry = null
        carryAt = 0
    }

    private fun requireConnectPermission() {
        if (hasConnectPermission(context)) return
        throw SecurityException(
            "Android refused Bluetooth access: the Nearby devices permission is not granted.",
        )
    }

    companion object {

        /** The adapters Android is bonded to, as the picker lists them. */
        @SuppressLint("MissingPermission")
        fun bondedDevices(context: Context): List<BondedDevice> {
            if (!hasConnectPermission(context)) return emptyList()
            val adapter = bluetoothAdapter(context) ?: return emptyList()
            return runCatching {
                adapter.bondedDevices.orEmpty().map { device ->
                    BondedDevice(
                        name = runCatching { device.name }.getOrNull().orEmpty(),
                        address = device.address,
                    )
                }
            }.onFailure {
                Diag.event("bt", "bonded device list failed: ${it.message}")
            }.getOrDefault(emptyList())
                .let(::orderBondedDevices)
        }

        /** Whether the runtime permission [open] needs is held right now. */
        fun hasConnectPermission(context: Context): Boolean =
            bluetoothPermissionSatisfied(Build.VERSION.SDK_INT) { permission ->
                ContextCompat.checkSelfPermission(context, permission) ==
                    PackageManager.PERMISSION_GRANTED
            }

        private fun bluetoothAdapter(context: Context): BluetoothAdapter? =
            context.getSystemService(BluetoothManager::class.java)?.adapter
    }
}
