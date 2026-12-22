package dev.gyattodash.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.transport.LinkState
import dev.gyattodash.app.ui.InfoHint

/**
 * The swipe-down chrome (issue #87): a slim Google-style Material 3 pill
 * surface carrying Back, the dashboard title, the live connection pill, the
 * Edit layout button and the More overflow button. Everything secondary lives
 * in the More [AppBottomSheet], so the revealed chrome is one compact bar
 * plus the page dots instead of wrapped rows of chips.
 *
 * The revealed surface keeps the gesture contract untouched: a swipe down in
 * the WebView's zone reveals it, the host hides it after four seconds and Back
 * dismisses it before the dashboard. The More sheet is a deliberate open
 * surface: the host pauses the four-second auto-hide while it is up (see
 * DashboardScreen) so chrome never disappears under an open sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChromeBar(
    name: String,
    /** The current value of the global Orientation setting. */
    orientation: String,
    /** The orientation layout currently shown (portrait or landscape). */
    layoutOrientation: String,
    /** True when that shown layout is the document layout (else the alternate). */
    isDocumentLayout: Boolean,
    /** The shown orientation layout's frame-aspect override; null is its default. */
    aspect: Double?,
    /** What the shown layout's default resolves to, for the label. */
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
    /** Whether the More sheet is open; owned by DashboardState for Back. */
    moreOpen: Boolean,
    /** The Android gesture/status zone in DP, so the bar clears the cutout. */
    topInset: Dp,
    onMoreOpenChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    onOrientation: () -> Unit,
    onAspect: () -> Unit,
    onToggleTestSignal: () -> Unit,
    showResetTelltales: Boolean = true,
    onResetTelltales: () -> Unit = {},
    onEdit: () -> Unit,
    onSettings: () -> Unit,
    onConnect: () -> Unit,
    /** Opens the bonded-adapter picker, or returns to the cable when on SPP. */
    onBluetooth: () -> Unit,
    onPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusText = linkLabel(linkState, expectedSignature, testSignalOn)
    val targetStatus = statusColoursFor(linkState)
    val statusContainer by animateColorAsState(
        targetValue = targetStatus.container,
        animationSpec = tween(durationMillis = 240),
        label = "linkStatusContainer",
    )
    val statusContent by animateColorAsState(
        targetValue = targetStatus.content,
        animationSpec = tween(durationMillis = 240),
        label = "linkStatusContent",
    )
    val statusDot by animateColorAsState(
        targetValue = targetStatus.dot,
        animationSpec = tween(durationMillis = 240),
        label = "linkStatusDot",
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .padding(top = topInset + 8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                    )
                }
                Text(
                    name,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                FilledTonalButton(
                    onClick = onEdit,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 40.dp),
                ) {
                    Icon(
                        Icons.Filled.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Edit layout", maxLines = 1)
                }
                IconButton(onClick = { onMoreOpenChange(true) }) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = "More",
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                shape = RoundedCornerShape(50),
                color = statusContainer,
                contentColor = statusContent,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusDot),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        statusText,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if (pageCount > 1) {
                PageIndicator(
                    pageCount = pageCount,
                    currentPage = currentPage,
                    onPage = onPage,
                )
            }
        }
    }

    if (moreOpen) {
        AppBottomSheet(
            onDismissRequest = { onMoreOpenChange(false) },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            MoreSheetContent(
                name = name,
                orientation = orientation,
                layoutOrientation = layoutOrientation,
                isDocumentLayout = isDocumentLayout,
                aspect = aspect,
                baselineAspect = baselineAspect,
                testSignalOn = testSignalOn,
                linkState = linkState,
                supervisorReady = supervisorReady,
                running = running,
                bluetoothActive = bluetoothActive,
                connectReady = connectReady,
                onDismiss = { onMoreOpenChange(false) },
                onOrientation = onOrientation,
                onAspect = onAspect,
                onToggleTestSignal = onToggleTestSignal,
                showResetTelltales = showResetTelltales,
                onResetTelltales = onResetTelltales,
                onSettings = onSettings,
                onConnect = onConnect,
                onBluetooth = onBluetooth,
            )
        }
    }
}

/**
 * The More sheet's secondary controls: Connect / Disconnect, transport,
 * global Orientation setting cycle, test-signal switch, frame aspect and
 * Settings. Navigating rows close the sheet first so the dialog/picker/aspect
 * dialog they open sits
 * directly over the dashboard, not over a stale sheet.
 */
@Composable
private fun MoreSheetContent(
    name: String,
    orientation: String,
    layoutOrientation: String,
    isDocumentLayout: Boolean,
    aspect: Double?,
    baselineAspect: Double,
    testSignalOn: Boolean,
    linkState: LinkState,
    supervisorReady: Boolean,
    running: Boolean,
    bluetoothActive: Boolean,
    connectReady: Boolean,
    onDismiss: () -> Unit,
    onOrientation: () -> Unit,
    onAspect: () -> Unit,
    onToggleTestSignal: () -> Unit,
    showResetTelltales: Boolean,
    onResetTelltales: () -> Unit,
    onSettings: () -> Unit,
    onConnect: () -> Unit,
    onBluetooth: () -> Unit,
) {
    val connectEnabled = connectionButtonEnabled(running = running, connectReady = connectReady)
    val testSignalEnabled = testSignalToggleEnabled(linkState)
    fun navigate(action: () -> Unit): () -> Unit = {
        onDismiss()
        action()
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
    ) {
        Text("More", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(2.dp))
        Text(
            name,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        MoreSectionLabel("Connection")
        MoreActionRow(
            title = if (running) "Disconnect" else "Connect",
            supporting = when {
                !connectEnabled ->
                    "No transport attached — plug in USB-OTG or choose Bluetooth."
                running -> "Stop the live link."
                else -> "Start decoding from the attached transport."
            },
            enabled = connectEnabled,
            icon = {
                Icon(
                    if (running) Icons.Filled.Close else Icons.Filled.PlayArrow,
                    contentDescription = null,
                )
            },
            onClick = navigate(onConnect),
        )
        MoreActionRow(
            title = transportToggleLabel(bluetoothActive),
            supporting = when {
                !supervisorReady ->
                    "Open a dashboard to choose a transport."
                bluetoothActive -> "Bluetooth selected · tap to switch to USB."
                else -> "USB cable selected · tap to switch to Bluetooth."
            },
            enabled = supervisorReady,
            icon = {
                Icon(
                    painterResource(
                        if (bluetoothActive) R.drawable.ic_usb else R.drawable.ic_bluetooth,
                    ),
                    contentDescription = null,
                )
            },
            onClick = navigate(onBluetooth),
        )

        MoreSectionLabel("Display")
        MoreActionRow(
            title = "Orientation",
            supporting = "Current: ${orientationLabel(orientation)} · tap to cycle.",
            icon = {
                Icon(painterResource(R.drawable.ic_rotate_screen), contentDescription = null)
            },
            onClick = navigate(onOrientation),
        )
        MoreSwitchRow(
            title = "Test signal",
            supporting = when {
                !testSignalEnabled -> "Unavailable while the ECU link is live."
                testSignalOn -> "On — sweeps the test signal."
                else -> "Off — gauges park at minimum."
            },
            checked = testSignalOn,
            enabled = testSignalEnabled,
            icon = { Icon(Icons.Filled.PlayArrow, contentDescription = null) },
            onCheckedChange = { onToggleTestSignal() },
        )
        if (showResetTelltales) {
            MoreActionRow(
                title = RESET_TELLTALES_TITLE,
                supporting = RESET_TELLTALES_SUPPORT,
                icon = {
                    Icon(painterResource(R.drawable.ic_reset), contentDescription = null)
                },
                onClick = navigate(onResetTelltales),
            )
        }
        MoreActionRow(
            title = frameAspectRowTitle(layoutOrientation),
            supporting = frameAspectRowSupport(
                layoutOrientation,
                aspect,
                baselineAspect,
                isDocumentLayout,
            ),
            icon = {
                Icon(painterResource(R.drawable.ic_aspect), contentDescription = null)
            },
            onClick = navigate(onAspect),
        )

        MoreSectionLabel("App")
        MoreActionRow(
            title = "Settings",
            supporting = "Frame rate, poll rate, appearance and diagnostics.",
            icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
            onClick = navigate(onSettings),
        )
    }
}

@Composable
private fun MoreSectionLabel(text: String) {
    Text(
        text,
        modifier = Modifier.padding(start = 12.dp, top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun MoreActionRow(
    title: String,
    supporting: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        color = Color.Transparent,
        shape = MaterialTheme.shapes.medium,
    ) {
        MoreRowContent(
            title = title,
            supporting = supporting,
            icon = icon,
            enabled = enabled,
        )
    }
}

@Composable
private fun MoreSwitchRow(
    title: String,
    supporting: String,
    checked: Boolean,
    enabled: Boolean,
    icon: @Composable () -> Unit,
    onCheckedChange: (Boolean) -> Unit,
) {
    MoreRowContent(
        title = title,
        supporting = supporting,
        icon = icon,
        enabled = enabled,
        modifier = Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = { onCheckedChange(it) },
        ),
        trailing = {
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        },
    )
}

@Composable
private fun MoreRowContent(
    title: String,
    supporting: String,
    icon: @Composable () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colours = MaterialTheme.colorScheme
    val content = if (enabled) colours.onSurface else colours.onSurface.copy(alpha = 0.38f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            icon()
        }
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = content)
            Text(
                supporting,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) {
                    colours.onSurfaceVariant
                } else {
                    colours.onSurfaceVariant.copy(alpha = 0.6f)
                },
            )
        }
        trailing?.invoke()
    }
}

private data class StatusColours(
    val container: Color,
    val content: Color,
    val dot: Color,
)

@Composable
private fun statusColoursFor(state: LinkState): StatusColours {
    val colours = MaterialTheme.colorScheme
    return when (state) {
        is LinkState.Failed -> StatusColours(
            container = colours.errorContainer,
            content = colours.onErrorContainer,
            dot = colours.error,
        )
        is LinkState.Connecting, is LinkState.Reconnecting -> StatusColours(
            container = colours.tertiaryContainer,
            content = colours.onTertiaryContainer,
            dot = colours.tertiary,
        )
        is LinkState.Live -> StatusColours(
            container = colours.secondaryContainer,
            content = colours.onSecondaryContainer,
            dot = colours.primary,
        )
        LinkState.Idle -> StatusColours(
            container = colours.surfaceContainerHighest,
            content = colours.onSurfaceVariant,
            dot = colours.outline,
        )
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
    /** The shown orientation layout (portrait or landscape). */
    layoutOrientation: String,
    /** True when that shown layout is the document layout (else the alternate). */
    isDocumentLayout: Boolean,
    /** The shown layout's override, or null for its default. */
    current: Double?,
    /** What the shown layout's default resolves to, for its label. */
    baseline: Double,
    onPick: (Double?) -> Unit,
    onDismiss: () -> Unit,
) {
    var custom by remember { mutableStateOf("") }
    val parsed = remember(custom) { parseAspect(custom) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(frameAspectDialogTitle(layoutOrientation), modifier = Modifier.weight(1f))
                InfoHint(
                    title = "Frame aspect",
                    detail = "The page frame is the normalized canvas every gauge is " +
                        "placed in for this orientation layout. Match Baseline follows " +
                        "the dashboard's design aspect; the alternate layout's default is " +
                        "its reciprocal. An override re-maps the frame, its letterbox " +
                        "and its backgrounds on this phone only.",
                )
            }
        },
        text = {
            DialogTextColumn {
                FilterChip(
                    selected = current == null,
                    onClick = { onPick(null) },
                    label = { Text(frameAspectDefaultLabel(isDocumentLayout, baseline)) },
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
                    "Width:height ratio, or a number above zero.",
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
 * Tappable M3 dots/pills; the current page is wider, so it reads at a glance.
 * The 32 dp touch boxes and "Page N" semantics stay as they were.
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
            val dotWidth by animateDpAsState(
                targetValue = if (active) 20.dp else 8.dp,
                animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                label = "pageDotWidth",
            )
            val dotColor by animateColorAsState(
                targetValue = if (active) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
                animationSpec = tween(durationMillis = 220),
                label = "pageDotColor",
            )
            Box(
                modifier = Modifier
                    .size(width = 32.dp, height = 32.dp)
                    .clickable { onPage(index) }
                    .semantics {
                        contentDescription = "Page ${index + 1}"
                        selected = active
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = dotWidth, height = 8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(dotColor),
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
        val mismatch = if (signatureMismatch(state.signature, expectedSignature)) {
            " · different definition"
        } else {
            ""
        }
        base + gap + mismatch
    }
    is LinkState.Failed -> "link failed"
}

/**
 * The chrome compares the connected ECU's reported signature with the one
 * active ECU definition (ADR 0008), not the dashboard's frozen snapshot. A
 * mismatch is a warning, never a refusal — the offsets are usually identical
 * across firmware revisions of the same family, and a dark dash at the
 * roadside is worse.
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

/** Test signal cannot overlay live ECU data; the More-sheet toggle disables while Live. */
internal fun testSignalToggleEnabled(linkState: LinkState): Boolean =
    linkState !is LinkState.Live

internal fun nextOrientation(current: String): String = when (current) {
    "landscape" -> "portrait"
    "portrait" -> "sensor"
    else -> "landscape"
}
