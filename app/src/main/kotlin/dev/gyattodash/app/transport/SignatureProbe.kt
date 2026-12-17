package dev.gyattodash.app.transport

import android.content.Context
import kotlinx.coroutines.CancellationException
import java.io.IOException

/** The outcome of one manual read of the connected ECU's reported signature. */
sealed interface SignatureReadResult {
    data class Ok(val signature: String) : SignatureReadResult

    data class Failed(val message: String) : SignatureReadResult
}

/** The transport seam behind the manual Use connected ECU action. */
fun interface SignatureSource {
    suspend fun read(): SignatureReadResult
}

/**
 * The ECU signature handshake (Spec #98, Ticket B item 7): the framed query
 * first (new-comms), then the bare `r` byte this INI's queryCommand starts
 * with (legacy). Shared by the live dashboard connection and the manual
 * Settings → Definitions read so both speak exactly the same handshake.
 */
internal object SignatureHandshake {

    /** `r <canid> 0x0f 00 00 00 0x14` - the MS3 queryCommand. */
    private val QUERY_PAYLOAD = byteArrayOf(0x72, 0x00, 0x0f, 0x00, 0x00, 0x00, 0x14)

    suspend fun read(
        link: SerialLink,
        readBuffer: ByteArray,
        framedTimeoutMs: Long = 1_200,
        legacyTimeoutMs: Long = 1_200,
    ): String? {
        val lenient = Ms3.Parser()

        link.write(Ms3.frame(QUERY_PAYLOAD))
        val framedDeadline = System.currentTimeMillis() + framedTimeoutMs
        while (System.currentTimeMillis() < framedDeadline) {
            val read = link.read(readBuffer, 100)
            if (read <= 0) continue
            for (payload in lenient.feed(readBuffer, read)) {
                asciiOf(payload)?.let { return it }
            }
        }

        link.write(byteArrayOf(0x72))
        val legacyDeadline = System.currentTimeMillis() + legacyTimeoutMs
        var collected = ByteArray(0)
        while (System.currentTimeMillis() < legacyDeadline) {
            val read = link.read(readBuffer, 100)
            if (read <= 0) continue
            collected += readBuffer.copyOf(read)
            asciiOf(collected)?.let { return it }
        }
        return null
    }

    private fun asciiOf(bytes: ByteArray): String? {
        val text = bytes
            .filter { it.toInt() in 32..126 }
            .toByteArray()
            .decodeToString()
            .trim()
        return text.takeIf { it.length >= 6 && it.any { c -> c.isLetter() } }
    }
}

/**
 * One manual signature read over a [SerialLink] (Spec #98, Ticket B item 7).
 * Opens the link, runs the shared [SignatureHandshake], closes the link, and
 * reports failures as named errors instead of inventing a signature.
 */
object SignatureProbe {

    suspend fun read(
        link: SerialLink,
        framedTimeoutMs: Long = 1_200,
        legacyTimeoutMs: Long = 1_200,
    ): SignatureReadResult {
        return try {
            link.open()
            val signature = SignatureHandshake.read(
                link = link,
                readBuffer = ByteArray(8192),
                framedTimeoutMs = framedTimeoutMs,
                legacyTimeoutMs = legacyTimeoutMs,
            )
            if (signature.isNullOrBlank()) {
                SignatureReadResult.Failed("The connected ECU did not report a signature.")
            } else {
                SignatureReadResult.Ok(signature)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SignatureReadResult.Failed(describe(link.label, e))
        } finally {
            runCatching { link.close() }
        }
    }

    private fun describe(label: String, e: Throwable): String {
        val detail = e.message?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName
        return when (e) {
            is SecurityException -> "Android refused $label access: $detail"
            is IOException -> "The $label link dropped: $detail"
            is NoClassDefFoundError -> "The $label driver is missing from this build: $detail"
            else -> detail
        }
    }
}

/**
 * The Android-facing [SignatureSource]: opens the transport chosen in
 * Settings (Bluetooth SPP adapter or the USB-OTG cable) for a brief handshake
 * and closes it. Used only when no live dashboard link is holding the port.
 */
class TransportSignatureReader(
    private val context: Context,
    private val bluetoothAddress: String?,
    private val bluetoothName: String?,
) : SignatureSource {

    override suspend fun read(): SignatureReadResult {
        val link: SerialLink = bluetoothAddress
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { address -> SppSerialLink(context, address, bluetoothName) }
            ?: UsbSerialLink(context)
        return SignatureProbe.read(link)
    }
}
