package dev.gyattodash.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.transport.LinkState

/**
 * The swipe-down chrome: a tonal M3 surface that survives, and hides itself,
 * exactly as the legacy bar did. The controls wrap rather than clip, so a
 * portrait dash keeps every action reachable.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun ChromeBar(
    name: String,
    orientation: String,
    /** The entry's frame-aspect override; null is "match baseline". */
    aspect: Double?,
    /** What "match baseline" resolves to on this entry, for the label. */
    baselineAspect: Double,
    testSignalOn: Boolean,
    linkState: LinkState,
    expectedSignature: String?,
    /** A bundle is loaded, so the chrome's transport actions exist. */
    supervisorReady: Boolean,
    running: Boolean,
    /** The saved transport is Bluetooth (regardless of whether it has a name). */
    bluetoothActive: Boolean,
    /** A transport is attached (USB cable or saved adapter) or the link is live. */
    connectReady: Boolean,
    pageCount: Int,
    currentPage: Int,
    onBack: () -> Unit,
    onOrientation: () -> Unit,
    onAspect: () -> Unit,
    onToggleTestSignal: () -> Unit,
    onEdit: () -> Unit,
    onSettings: () -> Unit,
    onConnect: () -> Unit,
    /** Opens the bonded-adapter picker, or returns to the cable when on SPP. */
    onBluetooth: () -> Unit,
    onPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 3.dp,
        shape = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("Back") }
                Text(
                    name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(
                    enabled = connectionButtonEnabled(running = running, connectReady = connectReady),
                    onClick = onConnect,
                ) {
                    Text(if (running) "Disconnect" else "Connect")
                }
                // The Bluetooth entry sits beside Connect, where the cable's
                // affordance lives: it picks a bonded SPP adapter, and once one
                // is chosen it becomes the way back to the cable. The label
                // follows the stored transport, not the optional adapter name.
                TextButton(enabled = supervisorReady, onClick = onBluetooth) {
                    Text(transportToggleLabel(bluetoothActive))
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                AssistChip(
                    onClick = onOrientation,
                    label = { Text(orientationLabel(orientation)) },
                )
                AssistChip(
                    onClick = onAspect,
                    label = { Text(aspectSummary(aspect, baselineAspect)) },
                )
                FilterChip(
                    selected = testSignalOn,
                    enabled = linkState !is LinkState.Live,
                    onClick = onToggleTestSignal,
                    label = { Text("Test signal") },
                )
                OutlinedButton(
                    onClick = onEdit,
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Text("Edit layout")
                }
                OutlinedButton(
                    onClick = onSettings,
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Text("Settings")
                }
            }

            Spacer(Modifier.height(4.dp))
            Text(
                linkLabel(linkState, expectedSignature, testSignalOn),
                modifier = Modifier.padding(horizontal = 6.dp),
                style = MaterialTheme.typography.labelSmall,
                color = when (linkState) {
                    is LinkState.Failed -> MaterialTheme.colorScheme.error
                    is LinkState.Reconnecting -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            if (pageCount > 1) {
                PageIndicator(
                    pageCount = pageCount,
                    currentPage = currentPage,
                    onPage = onPage,
                )
            }
        }
    }
}

/**
 * The frame aspect setting (issues #39, #58): "Match Baseline" plus the short
 * preset list and a custom ratio.
 *
 * Every choice applies at once and closes the dialog — the surface this sits
 * on (orientation) works the same way. Applying re-maps the page
 * frame, and the host re-lays the dash, its letterbox and its backgrounds from
 * the pinned aspect; "Match baseline" hands the frame back to the bundle's own
 * derivation (ADR 0005).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FrameAspectDialog(
    /** The entry's override, or null for "match Baseline". */
    current: Double?,
    /** What "match Baseline" resolves to on this entry, for its label. */
    baseline: Double,
    onPick: (Double?) -> Unit,
    onDismiss: () -> Unit,
) {
    var custom by remember { mutableStateOf("") }
    val parsed = remember(custom) { parseAspect(custom) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Frame aspect") },
        text = {
            Column {
                Text(
                    "The page canvas every gauge is placed in. Matching the Baseline " +
                        "follows the dashboard's own design aspect; an override re-maps the " +
                        "frame, its letterbox and its backgrounds on this phone only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                FilterChip(
                    selected = current == null,
                    onClick = { onPick(null) },
                    label = { Text("Match Baseline · ${ratioLabel(baseline)}") },
                )
                Spacer(Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ASPECT_PRESETS.forEach { preset ->
                        FilterChip(
                            selected = current != null && sameAspect(current, preset.aspect),
                            onClick = { onPick(preset.aspect) },
                            label = { Text(preset.label) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = custom,
                    onValueChange = { custom = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Custom") },
                    placeholder = { Text("21:9 or 2.35") },
                    isError = custom.isNotBlank() && parsed == null,
                )
                Text(
                    "A ratio or a number above zero; the width comes first.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = parsed != null, onClick = { parsed?.let(onPick) }) {
                Text("Use custom")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/**
 * Tappable M3 pills; the current page is wider, so it reads at a glance.
 */
@Composable
private fun PageIndicator(pageCount: Int, currentPage: Int, onPage: (Int) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(32.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (index in 0 until pageCount) {
            val active = index == currentPage
            Box(
                modifier = Modifier
                    .size(width = 32.dp, height = 32.dp)
                    .clickable { onPage(index) }
                    .semantics { contentDescription = "Page ${index + 1}" },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = if (active) 20.dp else 8.dp, height = 8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (active) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
                )
            }
        }
    }
}

/**
 * The status line under the controls. The idle state has no link to speak of,
 * so it reports whether the sweep is actually on: cold start parks the dash and
 * only the toggle (or a live link) makes the gauges move.
 */
internal fun linkLabel(
    state: LinkState,
    expectedSignature: String?,
    testSignalOn: Boolean,
): String = when (state) {
    LinkState.Idle -> if (testSignalOn) "test signal" else "test signal off"
    LinkState.Connecting -> "connecting…"
    is LinkState.Reconnecting -> "reconnecting… (try ${state.attempt})"
    is LinkState.Live -> {
        val base = "${state.hz.toInt()} Hz · ${state.mode} · ${state.frames} frames"
        val gap = if (state.maxGapMs > 250) " · gap ${state.maxGapMs} ms" else ""
        val mismatch = if (signatureMismatch(state.signature, expectedSignature)) " · different INI" else ""
        base + gap + mismatch
    }
    is LinkState.Failed -> "link failed"
}

/**
 * The bundle records the definition it was exported against. A mismatch is a
 * warning, never a refusal — the offsets are usually identical across firmware
 * revisions of the same family, and a dark dash at the roadside is worse.
 */
private fun signatureMismatch(actual: String?, expected: String?): Boolean {
    if (actual.isNullOrBlank() || expected.isNullOrBlank()) return false
    val a = actual.trim().lowercase()
    val b = expected.trim().lowercase()
    return !a.contains(b) && !b.contains(a)
}

internal fun orientationLabel(current: String): String = when (current) {
    "landscape" -> "Landscape"
    "portrait" -> "Portrait"
    else -> "Sensor"
}

/** Connect is meaningful only once a transport is attached or the link runs. */
internal fun connectionButtonEnabled(running: Boolean, connectReady: Boolean): Boolean =
    running || connectReady

/** The transport toggle names the route back: USB cable when on Bluetooth. */
internal fun transportToggleLabel(bluetoothActive: Boolean): String =
    if (bluetoothActive) "USB cable" else "Bluetooth"

internal fun nextOrientation(current: String): String = when (current) {
    "landscape" -> "portrait"
    "portrait" -> "sensor"
    else -> "landscape"
}
