package dev.gyattodash.app.transport

import dev.gyattodash.app.Diag

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.FtdiSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.app.PendingIntent
import android.os.Build

/**
 * USB-OTG serial access.
 *
 * The MS3Pro's port is an FTDI FT232R (`0403:6001`), which usb-serial-for-android
 * covers; `UsbSerialProber.getDefaultProber()` also finds CDC-ACM, CH34x, CP21xx
 * and PL2303, so a different adapter on the bench is not a code change.
 *
 * The permission grant lasts until the device is unplugged â€” Android remembers it
 * per app per device â€” so re-plugging during a drive reconnects without a dialog.
 *
 * One [SerialLink] beside [SppSerialLink]; the poll above it cannot tell them
 * apart.
 */
class UsbSerialLink(private val context: Context) : SerialLink {

    override val label = "USB"

    private var port: UsbSerialPort? = null

    /** Devices Android can see, whether or not this app may open them. */
    fun attached(): List<UsbDevice> {
        val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        return manager.deviceList.values.toList()
    }

    /**
     * Opens the first device a serial driver claims.
     *
     * @return a human description of the device, for the status line.
     */
    override suspend fun open(baud: Int): String {
        val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(manager)
        val driver = drivers.firstOrNull()
            ?: throw IllegalStateException(
                if (manager.deviceList.isEmpty()) {
                    "No USB device attached â€” check the cable is an OTG data cable."
                } else {
                    "The attached device is not a serial adapter Android can drive."
                },
            )

        if (!manager.hasPermission(driver.device)) {
            // A permission dialog the user ignores must not leave the button
            // stuck on "connecting" for ever.
            Diag.event("usb", "permission not held; asking")
            val granted = withTimeoutOrNull(30_000) {
                awaitPermission(manager, driver.device)
            } ?: false
            Diag.event("usb", "permission granted=$granted")
            if (!granted) {
                throw IllegalStateException("USB permission was refused or timed out â€” tap Connect again.")
            }
        }

        val connection = manager.openDevice(driver.device)
            ?: throw IllegalStateException("Could not open the USB device (another app may hold it).")

        val opened = driver.ports.first()
        opened.open(connection)
        opened.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)

        // FTDI batches received bytes for its latency timer (16 ms by default)
        // before handing them to us. With four small requests per poll that is
        // 64 ms of pure waiting per cycle — the difference between 15 Hz and the
        // wire's ceiling. The library exposes no API for it, so set the vendor
        // register directly: bRequest 9 = SET_LATENCY_TIMER, 1 ms.
        if (driver is FtdiSerialDriver) {
            val set = runCatching {
                connection.controlTransfer(0x40, 0x09, 1, 0, null, 0, 1_000)
            }
            Diag.event("usb", "ftdi latency timer -> 1ms (${if (set.isSuccess) "ok" else "failed: ${set.exceptionOrNull()?.message}"})")
        }

        // Harmless on FTDI; some CDC adapters need them de-asserted to send.
        runCatching {
            opened.dtr = true
            opened.rts = true
        }
        port = opened

        val name = runCatching { driver.device.productName }.getOrNull()
            ?: driver.device.deviceName
        Diag.event(
            "usb",
            "opened $name vid=%04x pid=%04x driver=%s baud=$baud"
                .format(driver.device.vendorId, driver.device.productId,
                    driver.javaClass.simpleName),
        )
        return "$name @ $baud"
    }

    override fun read(buffer: ByteArray, timeoutMs: Int): Int =
        port?.read(buffer, timeoutMs) ?: 0

    override fun write(bytes: ByteArray, timeoutMs: Int) {
        port?.write(bytes, timeoutMs)
    }

    override fun close() {
        runCatching { port?.close() }
        port = null
    }

    private suspend fun awaitPermission(manager: UsbManager, device: UsbDevice): Boolean =
        suspendCancellableCoroutine { continuation ->
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(receiverContext: Context, intent: Intent) {
                    if (intent.action != ACTION_PERMISSION) return
                    runCatching { receiverContext.unregisterReceiver(this) }
                    if (continuation.isActive) {
                        continuation.resume(
                            intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false),
                        )
                    }
                }
            }

            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(ACTION_PERMISSION),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )

            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            val intent = Intent(ACTION_PERMISSION).setPackage(context.packageName)
            val pending = PendingIntent.getBroadcast(context, 0, intent, flags)
            manager.requestPermission(device, pending)

            continuation.invokeOnCancellation {
                runCatching { context.unregisterReceiver(receiver) }
            }
        }

    companion object {
        private const val ACTION_PERMISSION = "dev.gyattodash.app.USB_PERMISSION"
    }
}

