package dev.gyattodash.app.transport

import java.util.UUID

/**
 * Bluetooth SPP, minus the radio.
 *
 * Everything here is a pure decision: which bonded adapter a stored address
 * names, how the picker orders them, and which runtime permission the platform
 * demands before the link may be opened. The Android objects live in
 * [SppSerialLink], so these rules are tested on the JVM.
 *
 * SPP is Classic Bluetooth RFCOMM, **not BLE**: a GATT-only adapter exposes no
 * serial port and is not a candidate. The adapter itself must be configured
 * 115200 8N1 with no flow control, because the MS3Pro cable carries no
 * handshake lines.
 */
object Spp {

    /** The Serial Port Profile's standard UUID (`0x1101`). */
    val UUID: UUID = java.util.UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    /** What the chrome and failure text call this transport. */
    const val LABEL = "Bluetooth"

    /** The runtime permission name; also the manifest entry. */
    const val CONNECT_PERMISSION = "android.permission.BLUETOOTH_CONNECT"
}

/**
 * One adapter Android is already bonded to. The app never pairs: the system's
 * Bluetooth settings own that, and this app only opens a socket to a device the
 * user has paired.
 */
data class BondedDevice(val name: String, val address: String)

/** `AA:BB:CC:DD:EE:FF`, uppercased; null for anything else. */
fun normaliseBluetoothAddress(value: String?): String? {
    val trimmed = value?.trim()?.uppercase() ?: return null
    return trimmed.takeIf { it.matches(Regex("^[0-9A-F]{2}(:[0-9A-F]{2}){5}$")) }
}

/** Whether a stored value could name a Bluetooth adapter at all. */
fun isBluetoothAddress(value: String?): Boolean = normaliseBluetoothAddress(value) != null

/** The picker's line for one adapter; an unnamed device still says something. */
fun bondedDeviceLabel(device: BondedDevice): String {
    val name = device.name.trim().ifBlank { "Unnamed adapter" }
    return "$name · ${normaliseBluetoothAddress(device.address) ?: device.address.trim()}"
}

/**
 * Bonded adapters as the picker shows them: by name, case-insensitively, with
 * unnamed entries last and the address breaking ties. One entry per address.
 */
fun orderBondedDevices(devices: List<BondedDevice>): List<BondedDevice> = devices
    .distinctBy { normaliseBluetoothAddress(it.address) ?: it.address.trim() }
    .sortedWith(
        compareBy<BondedDevice> { it.name.isBlank() }
            .thenBy { it.name.trim().lowercase() }
            .thenBy { normaliseBluetoothAddress(it.address) ?: it.address.trim() },
    )

/**
 * The adapter a stored address resolves to, or null.
 *
 * A saved address that no longer matches a bonded device is not guessed at: the
 * user picks again, because opening the wrong puck is a silent dark dash.
 */
fun resolveBondedDevice(devices: List<BondedDevice>, address: String?): BondedDevice? {
    val wanted = normaliseBluetoothAddress(address) ?: return null
    return devices.firstOrNull { normaliseBluetoothAddress(it.address) == wanted }
}

/**
 * The runtime permissions the SPP link needs on [sdk].
 *
 * Android 12 (API 31) split Bluetooth into `BLUETOOTH_CONNECT` (and `SCAN`);
 * below that the install-time `BLUETOOTH` permission is enough. Only CONNECT is
 * required here: the app opens a socket to a bonded device and never scans or
 * pairs, so it does not ask for `BLUETOOTH_SCAN`.
 */
fun bluetoothRuntimePermissions(sdk: Int): List<String> =
    if (sdk >= 31) listOf(Spp.CONNECT_PERMISSION) else emptyList()

/** True when every runtime permission for [sdk] is held; no permission below 31. */
fun bluetoothPermissionSatisfied(sdk: Int, granted: (String) -> Boolean): Boolean =
    bluetoothRuntimePermissions(sdk).all(granted)

/** Why the permission is asked for, in the dialog the user sees first. */
const val BLUETOOTH_PERMISSION_RATIONALE: String =
    "Android requires the Nearby devices permission before an app can open a " +
        "Bluetooth serial link. Gyatt-O-Dash only connects to an adapter you have " +
        "already paired in Android's Bluetooth settings — it never pairs, scans or " +
        "changes the adapter."

/** The ticket's warning: the SPP route is real, and slower than the cable. */
const val BLUETOOTH_SLOWER_WARNING: String =
    "Bluetooth read rates are lower than a cable. A good SPP adapter still manages " +
        "20+ reads a second, but some give up to 45% fewer, and the link reconnects " +
        "more often. That is fine for live gauges; use USB for high-rate work, and " +
        "keep the adapter powered and in range."

/** Shown when nothing is bonded yet. Pairing happens in the system settings. */
const val BLUETOOTH_NO_PAIRED_DEVICES: String =
    "No paired Bluetooth adapters. Pair the SPP adapter in Android Settings → " +
        "Bluetooth first — this app only connects to devices that are already paired."
