package dev.gyattodash.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.transport.BLUETOOTH_NO_PAIRED_DEVICES
import dev.gyattodash.app.transport.BLUETOOTH_PERMISSION_RATIONALE
import dev.gyattodash.app.transport.BLUETOOTH_SLOWER_WARNING
import dev.gyattodash.app.transport.BondedDevice
import dev.gyattodash.app.transport.bondedDeviceLabel
import dev.gyattodash.app.transport.normaliseBluetoothAddress
import dev.gyattodash.app.ui.InfoHint

/**
 * The Bluetooth link's three dialogs, in the order the user meets them:
 * permission rationale, bonded-adapter picker, and the slower-than-a-cable
 * warning (once per adapter).
 *
 * Pairing itself is not offered here. The system's Bluetooth settings own the
 * bond, the PIN and the adapter name; the app only opens a socket to what is
 * already paired.
 */
@Composable
internal fun BluetoothRationaleDialog(
    onContinue: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Bluetooth permission") },
        text = {
            DialogTextColumn {
                Text(BLUETOOTH_PERMISSION_RATIONALE)
            }
        },
        confirmButton = {
            TextButton(onClick = onContinue) { Text("Continue") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Not now") }
        },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
    )
}

@Composable
internal fun BluetoothPickerDialog(
    devices: List<BondedDevice>,
    currentAddress: String?,
    onRefresh: () -> Unit,
    onPick: (BondedDevice) -> Unit,
    onUseUsb: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Bluetooth adapter") },
        text = {
            DialogTextColumn {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Pair the SPP adapter in Android Settings → Bluetooth, then pick it here.",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    InfoHint(
                        title = "Bluetooth adapter",
                        detail = "Set the adapter itself to 115200 8N1 with no flow control; " +
                            "the app cannot change the adapter's UART.",
                    )
                }
                Spacer(Modifier.height(12.dp))
                if (devices.isEmpty()) {
                    Text(
                        BLUETOOTH_NO_PAIRED_DEVICES,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        devices.forEach { device ->
                            val selected = normaliseBluetoothAddress(device.address) ==
                                normaliseBluetoothAddress(currentAddress)
                            TextButton(
                                onClick = { onPick(device) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    (if (selected) "✓ " else "") + bondedDeviceLabel(device),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onUseUsb) { Text("Use USB cable") }
        },
        dismissButton = {
            Row(modifier = Modifier.padding(end = 8.dp)) {
                TextButton(onClick = onRefresh) { Text("Refresh") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
    )
}

@Composable
internal fun BluetoothSlowerWarningDialog(
    device: BondedDevice,
    onConnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Bluetooth is slower than a cable") },
        text = {
            DialogTextColumn {
                Text(
                    bondedDeviceLabel(device),
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    BLUETOOTH_SLOWER_WARNING,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConnect) { Text("Connect over Bluetooth") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
    )
}
