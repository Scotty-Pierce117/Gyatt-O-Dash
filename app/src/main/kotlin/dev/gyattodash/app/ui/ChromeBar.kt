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
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
    scale: String,
    testSignalOn: Boolean,
    linkState: LinkState,
    expectedSignature: String?,
    supervisorReady: Boolean,
    running: Boolean,
    pageCount: Int,
    currentPage: Int,
    onBack: () -> Unit,
    onOrientation: () -> Unit,
    onScale: (String) -> Unit,
    onToggleTestSignal: () -> Unit,
    onEdit: () -> Unit,
    onSettings: () -> Unit,
    onConnect: () -> Unit,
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
                TextButton(enabled = supervisorReady, onClick = onConnect) {
                    Text(if (running) "Disconnect" else "Connect")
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
                FilterChip(
                    selected = scale == "fill",
                    onClick = { onScale("fill") },
                    label = { Text("Fill") },
                )
                FilterChip(
                    selected = scale == "fit",
                    onClick = { onScale("fit") },
                    label = { Text("Fit") },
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

/** Tappable M3 pills; the current page is wider, so it reads at a glance. */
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

internal fun nextOrientation(current: String): String = when (current) {
    "landscape" -> "portrait"
    "portrait" -> "sensor"
    else -> "landscape"
}
