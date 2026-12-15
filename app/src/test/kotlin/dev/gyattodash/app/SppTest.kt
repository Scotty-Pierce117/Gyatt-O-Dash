package dev.gyattodash.app

import dev.gyattodash.app.transport.BLUETOOTH_NO_PAIRED_DEVICES
import dev.gyattodash.app.transport.BLUETOOTH_SLOWER_WARNING
import dev.gyattodash.app.transport.BondedDevice
import dev.gyattodash.app.transport.Spp
import dev.gyattodash.app.transport.bluetoothPermissionSatisfied
import dev.gyattodash.app.transport.bluetoothRuntimePermissions
import dev.gyattodash.app.transport.bondedDeviceLabel
import dev.gyattodash.app.transport.isBluetoothAddress
import dev.gyattodash.app.transport.normaliseBluetoothAddress
import dev.gyattodash.app.transport.orderBondedDevices
import dev.gyattodash.app.transport.resolveBondedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The SPP link's decisions that do not need a radio: which bonded adapter a
 * saved address names, how the picker orders them, and when Android requires
 * the Nearby devices permission. The socket itself is hardware-verified.
 */
class SppTest {

    private val puck = BondedDevice("BT578", "aa:bb:cc:dd:ee:ff")

    @Test
    fun `the socket is the serial port profile, not a bespoke service`() {
        // RFCOMM channel derived from SPP's 0x1101.
        assertEquals("00001101-0000-1000-8000-00805f9b34fb", Spp.UUID.toString())
    }

    @Test
    fun `addresses are normalised, and only real addresses pass`() {
        assertEquals("AA:BB:CC:DD:EE:FF", normaliseBluetoothAddress(" aa:bb:cc:dd:ee:ff "))
        assertNull(normaliseBluetoothAddress(null))
        assertNull(normaliseBluetoothAddress(""))
        assertNull(normaliseBluetoothAddress("BT578_SPP_1234"))
        assertNull("five octets are not an address", normaliseBluetoothAddress("AA:BB:CC:DD:EE"))
        assertNull(
            "seven octets are not an address",
            normaliseBluetoothAddress("AA:BB:CC:DD:EE:FF:00"),
        )
        assertFalse(isBluetoothAddress("not an address"))
        assertTrue(isBluetoothAddress("00:11:22:33:44:55"))
    }

    @Test
    fun `the picker orders by name, unnamed last`() {
        val ordered = orderBondedDevices(
            listOf(
                BondedDevice("", "00:00:00:00:00:03"),
                BondedDevice("zephyr", "00:00:00:00:00:02"),
                BondedDevice("Ampire", "00:00:00:00:00:01"),
                BondedDevice("ampire", "00:00:00:00:00:04"),
                BondedDevice("   ", "00:00:00:00:00:00"),
            ),
        ).map { it.address }

        assertEquals(
            listOf(
                "00:00:00:00:00:01",
                "00:00:00:00:00:04",
                "00:00:00:00:00:02",
                "00:00:00:00:00:00",
                "00:00:00:00:00:03",
            ),
            ordered,
        )
    }

    @Test
    fun `one entry per address even if the system repeats it`() {
        val ordered = orderBondedDevices(
            listOf(
                BondedDevice("BT578", "AA:BB:CC:DD:EE:FF"),
                BondedDevice("BT578", "aa:bb:cc:dd:ee:ff"),
            ),
        )
        assertEquals(1, ordered.size)
    }

    @Test
    fun `an unnamed adapter still gets a readable label`() {
        assertEquals(
            "Unnamed adapter · 00:11:22:33:44:55",
            bondedDeviceLabel(BondedDevice("   ", "00:11:22:33:44:55")),
        )
        assertEquals("BT578 · AA:BB:CC:DD:EE:FF", bondedDeviceLabel(puck))
    }

    @Test
    fun `a saved address resolves only to a device that is still bonded`() {
        val devices = listOf(puck, BondedDevice("Other", "11:22:33:44:55:66"))

        assertEquals("BT578", resolveBondedDevice(devices, "AA:BB:CC:DD:EE:FF")?.name)
        assertNull(resolveBondedDevice(devices, "22:33:44:55:66:77"))
        assertNull("no stored choice means no adapter", resolveBondedDevice(devices, null))
        assertNull(resolveBondedDevice(devices, "BT578_SPP"))
    }

    @Test
    fun `the permission gate matches the platform split`() {
        assertTrue("pre-12 needs no runtime permission", bluetoothRuntimePermissions(26).isEmpty())
        assertTrue(bluetoothRuntimePermissions(30).isEmpty())
        assertEquals(listOf(Spp.CONNECT_PERMISSION), bluetoothRuntimePermissions(31))
        assertEquals(listOf(Spp.CONNECT_PERMISSION), bluetoothRuntimePermissions(35))

        // Below 31 the install-time permission is not a runtime ask.
        assertTrue(bluetoothPermissionSatisfied(30) { false })

        // From 31 the runtime grant is required — and only CONNECT is asked
        // for: the app never scans.
        val asked = mutableListOf<String>()
        assertFalse(bluetoothPermissionSatisfied(31) { asked += it; false })
        assertEquals(listOf(Spp.CONNECT_PERMISSION), asked)
        assertTrue(bluetoothPermissionSatisfied(31) { it == Spp.CONNECT_PERMISSION })
    }

    @Test
    fun `the warning says the reads are lower than a cable`() {
        val warning = BLUETOOTH_SLOWER_WARNING.lowercase()
        assertTrue("must say the rate is lower", warning.contains("lower"))
        assertTrue(warning.contains("read"))
        assertTrue("must say USB is the faster route", warning.contains("usb"))
    }

    @Test
    fun `the empty picker says where pairing happens`() {
        val text = BLUETOOTH_NO_PAIRED_DEVICES.lowercase()
        assertTrue(text.contains("pair"))
        assertTrue("the system settings own pairing", text.contains("settings"))
    }
}
