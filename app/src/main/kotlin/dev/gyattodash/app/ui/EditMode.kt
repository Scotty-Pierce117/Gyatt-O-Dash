package dev.gyattodash.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.ChannelEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.json.JSONArray

/** One instance as the WebView currently paints it, in page and screen units. */
internal data class PlacedInstance(
    val pageId: String,
    val gaugeRef: String,
    val z: Int,
    /** Normalized rect in the page's own 0..1 space. */
    val layout: LayoutRect,
    /** The same rect as a fraction of the surface, after fill/fit mapping. */
    val screen: LayoutRect,
) {
    val key: String get() = "$pageId::$gaugeRef"

    /** Moves the local rect without waiting for a WebView round trip. */
    fun withLayout(next: LayoutRect): PlacedInstance {
        if (layout.w <= 0.0 || layout.h <= 0.0 || screen.w <= 0.0 || screen.h <= 0.0) {
            return copy(layout = next)
        }
        val sx = screen.w / layout.w
        val sy = screen.h / layout.h
        return copy(
            layout = next,
            screen = LayoutRect(
                x = screen.x + (next.x - layout.x) * sx,
                y = screen.y + (next.y - layout.y) * sy,
                w = next.w * sx,
                h = next.h * sy,
            ),
        )
    }
}

internal fun parseInstances(json: String): List<PlacedInstance> {
    val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
    val out = ArrayList<PlacedInstance>(array.length())
    for (index in 0 until array.length()) {
        val item = array.optJSONObject(index) ?: continue
        val pageId = item.optString("page_id").takeIf { it.isNotBlank() } ?: continue
        val gaugeRef = item.optString("gauge_ref").takeIf { it.isNotBlank() } ?: continue
        val layout = item.optJSONObject("layout")?.let {
            LayoutRect(it.optDouble("x"), it.optDouble("y"), it.optDouble("w"), it.optDouble("h"))
        } ?: continue
        val screen = item.optJSONObject("screen")?.let {
            LayoutRect(it.optDouble("x"), it.optDouble("y"), it.optDouble("w"), it.optDouble("h"))
        } ?: continue
        out += PlacedInstance(pageId, gaugeRef, item.optInt("z"), layout, screen)
    }
    return out
}

/** The authored facts the sheet needs, read once from the bundle's gauges. */
internal data class GaugeInfo(
    val id: String,
    val name: String,
    val channel: String?,
    val units: String?,
    val motionPreset: String?,
)

private val gaugeJson = Json { ignoreUnknownKeys = true }

internal fun Bundle.gaugeInfo(): Map<String, GaugeInfo> = gaugesJson.mapNotNull { text ->
    val root = runCatching { gaugeJson.parseToJsonElement(text).jsonObject }.getOrNull()
        ?: return@mapNotNull null
    val id = root.string("id") ?: return@mapNotNull null
    val data = root["data"] as? JsonObject
    GaugeInfo(
        id = id,
        name = root.string("name") ?: id,
        channel = data?.string("channel"),
        units = data?.string("units"),
        motionPreset = (root["motion"] as? JsonObject)?.string("preset"),
    )
}.associateBy { it.id }

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

/** The six presets gauge-core ships, with the specs written out for the sheet. */
internal data class MotionPresetChoice(
    val id: String,
    val label: String,
    val detail: String,
)

internal val MOTION_PRESETS = listOf(
    MotionPresetChoice("instant", "Instant", "snaps to each sample"),
    MotionPresetChoice("responsive", "Responsive", "EMA τ45 ms"),
    MotionPresetChoice("smooth", "Smooth", "EMA τ160 ms"),
    MotionPresetChoice("analog", "Analog", "spring 300 / 0.9 / fall 0.7"),
    MotionPresetChoice("heavy", "Heavy", "spring 90 / 1.0 / fall 0.8"),
    MotionPresetChoice("racing", "Racing", "spring 900 / 0.55 / fall 0.5"),
)

/** A frame's worth of drag output, rendered only while a gesture is active. */
private data class EditPreview(
    val guides: Guides = Guides(),
    val readout: String? = null,
)

private enum class EditGesture { None, Move, Resize, Pinch }

/** How a press that has not moved (yet) ended: see [holdForLongPress]. */
private enum class Hold { Pressed, Moved, Released }

/**
 * The native edit surface: hit-testing, drag/scale gestures, the M3 selection
 * outline and its 48 dp corner targets, and the full-canvas snap guides.
 *
 * The WebView owns the fill/fit mapping and reports each instance's screen
 * rect; this layer only decides what the gesture means. All the geometry lives
 * in [EditGeometry], so the feel is testable off-device.
 *
 * Resizing follows the interaction's [AspectMode] (issues #39, #58): a long
 * press on a selected corner cycles locked → free → width → height, the handle
 * routing and pinch obey it, and the readout says which one is active.
 */
@Composable
internal fun EditOverlay(
    modifier: Modifier,
    instances: List<PlacedInstance>,
    selectedKey: String?,
    /** The page frame's on-screen rect, as the host mapped it; null before it reports. */
    frame: LayoutRect? = null,
    onSelect: (String?) -> Unit,
    onOpenProperties: (PlacedInstance) -> Unit,
    onManipulating: (Boolean) -> Unit,
    /**
     * One rect for the host. [mode] is the aspect mode the rect was made
     * under, so a commit can store a locked rect as measured.
     */
    onLayout: (PlacedInstance, LayoutRect, Boolean, AspectMode) -> Unit,
) {
    val latestInstances = rememberUpdatedState(instances)
    val latestSelected = rememberUpdatedState(selectedKey)
    val latestFrame = rememberUpdatedState(frame)
    val latestSelect = rememberUpdatedState(onSelect)
    val latestOpen = rememberUpdatedState(onOpenProperties)
    val latestManipulating = rememberUpdatedState(onManipulating)
    val latestLayout = rememberUpdatedState(onLayout)
    val density = LocalDensity.current
    var preview by remember { mutableStateOf(EditPreview()) }
    // The aspect mode is per interaction (issues #39, #58): it follows the
    // selection, is never persisted, and the readout below keeps telling the
    // user which one is active.
    var aspect by remember { mutableStateOf(AspectModeState()) }
    // A cycle is announced even when it lands back on the default, so the
    // last step of the ring says what it did.
    var announced by remember { mutableStateOf<AspectMode?>(null) }

    // Selecting another instance (or nothing) re-asserts the default. The
    // gesture paths below do this the moment the selection changes; this
    // catches a selection that arrives from outside the overlay, such as a
    // restored edit session.
    LaunchedEffect(selectedKey) { aspect = aspect.select(selectedKey) }
    LaunchedEffect(announced) {
        if (announced != null) {
            delay(ANNOUNCE_MS)
            announced = null
        }
    }

    val primary = MaterialTheme.colorScheme.primary
    val handleFill = MaterialTheme.colorScheme.surfaceVariant
    val guideColor = MaterialTheme.colorScheme.secondary
    val chipColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f)

    Box(modifier = modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    val handleRadiusPx = with(density) { 24.dp.toPx() }
                    val touchSlop = viewConfiguration.touchSlop

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        val height = size.height.toFloat().coerceAtLeast(1f)
                        val selected = latestInstances.value.firstOrNull {
                            it.key == latestSelected.value
                        }

                        val corner = handleAt(down.position, selected, width, height, handleRadiusPx)
                        val hit = instanceAt(down.position, latestInstances.value, width, height)
                        // Only the frame is editable: a `fit` dash's letterbox
                        // is not part of the page, and nothing is placed there.
                        // No frame reported yet means no selection: the gate
                        // fails closed rather than treating the stage as page.
                        val inFrame = latestFrame.value?.let {
                            insideFrame(down.position, it, width, height)
                        } ?: false
                        val startCorner = if (inFrame) corner else null
                        val startHit = if (inFrame) hit else null
                        val wasSelected = startHit != null && startHit.key == latestSelected.value

                        var gesture = EditGesture.None
                        var start: PlacedInstance? = null
                        var current = LayoutRect(0.0, 0.0, 0.0, 0.0)

                        when {
                            startCorner != null && selected != null -> {
                                // A still press on a corner cycles the aspect
                                // mode (issues #39, #58) instead of resizing:
                                // it is the one gesture that must not move
                                // the gauge.
                                when (holdForLongPress(down, touchSlop)) {
                                    Hold.Pressed -> {
                                        aspect = aspect.select(selected.key).cycle()
                                        announced = aspect.mode
                                        return@awaitEachGesture
                                    }
                                    Hold.Released -> return@awaitEachGesture
                                    Hold.Moved -> Unit
                                }
                                gesture = EditGesture.Resize
                                start = selected
                                current = selected.layout
                            }
                            startHit != null -> {
                                gesture = EditGesture.Move
                                start = startHit
                                current = startHit.layout
                                if (!wasSelected) {
                                    latestSelect.value(startHit.key)
                                    // A fresh selection starts locked.
                                    aspect = aspect.select(startHit.key)
                                }
                            }
                            else -> if (inFrame) {
                                latestSelect.value(null)
                                aspect = aspect.select(null)
                            }
                        }

                        if (start != null) latestManipulating.value(true)
                        var moved = false
                        var pinchStart = 0f
                        var pinchBase = current

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break

                            val active = start
                            if (active != null) {
                                if (pressed.size >= 2) {
                                    val distance = (pressed[0].position - pressed[1].position).getDistance()
                                    if (pinchStart == 0f) {
                                        pinchStart = distance
                                        pinchBase = current
                                    }
                                    if (pinchStart > 0f) {
                                        gesture = EditGesture.Pinch
                                        current = EditGeometry.scaleBy(
                                            pinchBase,
                                            (distance / pinchStart).toDouble(),
                                            aspect.mode,
                                        )
                                        moved = true
                                        preview = previewFor(active, current, null, aspect.mode)
                                        latestLayout.value(active, current, false, aspect.mode)
                                    }
                                } else {
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                    if (change != null && gesture != EditGesture.Pinch) {
                                        val dx = change.position.x - down.position.x
                                        val dy = change.position.y - down.position.y
                                        val activeFrame = latestFrame.value
                                        val pageDx = pageDelta(activeFrame, active, dx, width, horizontal = true)
                                        val pageDy = pageDelta(activeFrame, active, dy, height, horizontal = false)
                                        if ((change.position - down.position).getDistance() > touchSlop) {
                                            moved = true
                                        }
                                        // A sub-slop wobble must not leave a live
                                        // preview behind when the tap opens the sheet.
                                        if (moved) {
                                            if (gesture == EditGesture.Move) {
                                                val result = EditGeometry.move(
                                                    active.layout,
                                                    pageDx,
                                                    pageDy,
                                                    neighbours = latestInstances.value
                                                        .filter { it.key != active.key }
                                                        .map { it.layout },
                                                )
                                                current = result.rect
                                                preview = previewFor(active, current, result.guides, aspect.mode)
                                            } else if (gesture == EditGesture.Resize && startCorner != null) {
                                                current = EditGeometry.resize(
                                                    active.layout,
                                                    startCorner,
                                                    pageDx,
                                                    pageDy,
                                                    aspect.mode,
                                                )
                                                preview = previewFor(active, current, null, aspect.mode)
                                            }
                                            latestLayout.value(active, current, false, aspect.mode)
                                        }
                                    }
                                }
                            }
                            event.changes.forEach { it.consume() }
                        }

                        if (start != null) {
                            if (moved) {
                                // The selection's mode decides how the commit
                                // stores the rect: the shaped modes keep what
                                // the gesture measured, the default Free keeps
                                // the 1% grid (see EditGeometry.clamp).
                                latestLayout.value(start, current, true, aspect.mode)
                            } else if (gesture == EditGesture.Move && wasSelected) {
                                latestOpen.value(start)
                            }
                            latestManipulating.value(false)
                        }
                        preview = EditPreview()
                    }
                },
        ) {
            // The frame is the page: outline it when it is letterboxed, so the
            // editor shows exactly where the dash begins and ends.
            val visibleFrame = frame
            if (visibleFrame != null &&
                (visibleFrame.x > 0.0 || visibleFrame.y > 0.0 ||
                    visibleFrame.w < 1.0 || visibleFrame.h < 1.0)
            ) {
                drawRect(
                    color = guideColor.copy(alpha = 0.35f),
                    topLeft = Offset(
                        visibleFrame.x.toFloat() * size.width,
                        visibleFrame.y.toFloat() * size.height,
                    ),
                    size = Size(
                        visibleFrame.w.toFloat() * size.width,
                        visibleFrame.h.toFloat() * size.height,
                    ),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }

            val frameTop = (visibleFrame?.y ?: 0.0).toFloat() * size.height
            val frameBottom = ((visibleFrame?.y ?: 0.0) + (visibleFrame?.h ?: 1.0))
                .toFloat() * size.height
            val frameLeft = (visibleFrame?.x ?: 0.0).toFloat() * size.width
            val frameRight = ((visibleFrame?.x ?: 0.0) + (visibleFrame?.w ?: 1.0))
                .toFloat() * size.width

            val selected = instances.firstOrNull { it.key == selectedKey }
            if (selected != null) {
                val left = selected.screen.x.toFloat() * size.width
                val top = selected.screen.y.toFloat() * size.height
                val right = (selected.screen.x + selected.screen.w).toFloat() * size.width
                val bottom = (selected.screen.y + selected.screen.h).toFloat() * size.height
                drawRect(
                    color = primary,
                    topLeft = Offset(left, top),
                    size = Size(right - left, bottom - top),
                    style = Stroke(width = 2.dp.toPx()),
                )

                val radius = 7.dp.toPx()
                listOf(
                    Offset(left, top),
                    Offset(right, top),
                    Offset(left, bottom),
                    Offset(right, bottom),
                ).forEach { center ->
                    drawCircle(handleFill, radius = radius, center = center)
                    drawCircle(primary, radius = radius, center = center, style = Stroke(2.dp.toPx()))
                }
            }

            preview.guides.vertical?.let { pageX ->
                val selectedOrStart = selected
                if (selectedOrStart != null && selectedOrStart.layout.w > 0.0) {
                    val x = (
                        selectedOrStart.screen.x +
                            (pageX - selectedOrStart.layout.x) *
                            (selectedOrStart.screen.w / selectedOrStart.layout.w)
                        ).toFloat() * size.width
                    drawLine(
                        color = guideColor,
                        start = Offset(x, frameTop),
                        end = Offset(x, frameBottom),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
            }
            preview.guides.horizontal?.let { pageY ->
                val selectedOrStart = selected
                if (selectedOrStart != null && selectedOrStart.layout.h > 0.0) {
                    val y = (
                        selectedOrStart.screen.y +
                            (pageY - selectedOrStart.layout.y) *
                            (selectedOrStart.screen.h / selectedOrStart.layout.h)
                        ).toFloat() * size.height
                    drawLine(
                        color = guideColor,
                        start = Offset(frameLeft, y),
                        end = Offset(frameRight, y),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
            }
        }

        // The readout area is where the mode is told to the user (issues #39,
        // #58): the live drag wins, then a mode that was just cycled to, then
        // — for as long as a non-default mode is active — the mode itself.
        val readout = preview.readout
            ?: announced?.readout
            ?: aspect.mode.takeIf { it != AspectMode.Locked }?.readout
        readout?.let { text ->
            Text(
                text,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 52.dp)
                    .background(chipColor, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

/** How long a mode cycle stays announced when the mode is the default again. */
private const val ANNOUNCE_MS = 2_200L

/**
 * Holds a touch still for the platform's long-press timeout (issue #58).
 *
 * A corner drag must still begin on the first past-slop move, so movement ends
 * the hold instead of waiting it out, and a lift is a tap. Only a finger that
 * stays put for the whole timeout reports [Hold.Pressed].
 */
private suspend fun AwaitPointerEventScope.holdForLongPress(
    down: PointerInputChange,
    slop: Float,
): Hold {
    val timeout = viewConfiguration.longPressTimeoutMillis * 1_000_000L
    val deadline = System.nanoTime() + timeout
    while (true) {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0L) return Hold.Pressed
        // The timeout is what turns a hold into a long press; `awaitPointerEvent`
        // alone would wait for the finger to do something.
        val event = withTimeoutOrNull(remaining / 1_000_000L + 1L) { awaitPointerEvent() }
            ?: return Hold.Pressed
        val pressed = event.changes.filter { it.pressed }
        if (pressed.isEmpty()) return Hold.Released
        // A second finger is a pinch, not a hold.
        if (pressed.size > 1) return Hold.Moved
        if (pressed.any { (it.position - down.position).getDistance() > slop }) {
            return Hold.Moved
        }
    }
}

private fun previewFor(
    instance: PlacedInstance,
    rect: LayoutRect,
    guides: Guides?,
    mode: AspectMode,
): EditPreview {
    val text = "x %.1f  y %.1f  w %.1f  h %.1f  ·  %s".format(
        rect.x * 100.0,
        rect.y * 100.0,
        rect.w * 100.0,
        rect.h * 100.0,
        mode.readout,
    )
    return EditPreview(guides = guides ?: Guides(), readout = text)
}

/**
 * A pixel displacement as page units, through the frame's screen rect — the
 * same mapping the host laid the page out with. A host that has not reported
 * a frame yet (an older surface) falls back to the selected instance's own
 * screen ratio, which is the same number whenever one was reported.
 */
private fun pageDelta(
    frame: LayoutRect?,
    instance: PlacedInstance,
    pixels: Float,
    screen: Float,
    horizontal: Boolean,
): Double {
    if (frame != null) return EditGeometry.pageDelta(frame, pixels, screen, horizontal)
    val screenFraction = if (horizontal) instance.screen.w else instance.screen.h
    val pageSize = if (horizontal) instance.layout.w else instance.layout.h
    if (screenFraction <= 0.0 || pageSize <= 0.0) return 0.0
    return pixels / (screenFraction * screen) * pageSize
}

/** Whether a touch is inside the page frame rather than its letterbox. */
private fun insideFrame(position: Offset, frame: LayoutRect, width: Float, height: Float): Boolean {
    val fx = position.x / width
    val fy = position.y / height
    return fx >= frame.x && fx <= frame.right && fy >= frame.y && fy <= frame.bottom
}

/** The frame rect the host reports, normalized to the surface. */
internal fun parseFrame(json: String): LayoutRect? {
    val root = runCatching { gaugeJson.parseToJsonElement(json).jsonObject }.getOrNull()
        ?: return null
    fun number(key: String): Double? =
        (root[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
    val rect = LayoutRect(
        x = number("x") ?: return null,
        y = number("y") ?: return null,
        w = number("w") ?: return null,
        h = number("h") ?: return null,
    )
    if (!rect.x.isFinite() || !rect.y.isFinite() || !rect.w.isFinite() || !rect.h.isFinite()) {
        return null
    }
    if (rect.w <= 0.0 || rect.h <= 0.0) return null
    return rect
}

private fun instanceAt(
    position: Offset,
    instances: List<PlacedInstance>,
    width: Float,
    height: Float,
): PlacedInstance? {
    val fx = position.x / width
    val fy = position.y / height
    return instances
        .withIndex()
        .filter { (_, instance) ->
            fx >= instance.screen.x &&
                fy >= instance.screen.y &&
                fx <= instance.screen.x + instance.screen.w &&
                fy <= instance.screen.y + instance.screen.h
        }
        .maxWithOrNull(compareBy({ it.value.z }, { it.index }))
        ?.value
}

private fun handleAt(
    position: Offset,
    selected: PlacedInstance?,
    width: Float,
    height: Float,
    radiusPx: Float,
): Corner? {
    if (selected == null) return null
    val left = selected.screen.x.toFloat() * width
    val top = selected.screen.y.toFloat() * height
    val right = (selected.screen.x + selected.screen.w).toFloat() * width
    val bottom = (selected.screen.y + selected.screen.h).toFloat() * height
    val corners = listOf(
        Corner.TopLeft to Offset(left, top),
        Corner.TopRight to Offset(right, top),
        Corner.BottomLeft to Offset(left, bottom),
        Corner.BottomRight to Offset(right, bottom),
    )
    return corners.firstOrNull { (_, center) ->
        (position - center).getDistance() <= radiusPx
    }?.first
}

/** The edit-mode bar: exit, reset everything, background, and the changed-gauge hint. */
@Composable
internal fun EditTopBar(
    gaugeName: String?,
    canReset: Boolean,
    onDone: () -> Unit,
    onBackground: () -> Unit,
    onResetAll: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xCC000000))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onDone) { Text("Done") }
        Text(
            gaugeName?.let { "Editing $it" } ?: "Edit layout",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
        )
        TextButton(onClick = onBackground) { Text("Background") }
        TextButton(enabled = canReset, onClick = onResetAll) { Text("Reset all") }
    }
}

/** A cross-quantity remap is a decision, not something to apply silently. */
internal data class PendingRemap(val target: ChannelEntry, val message: String)

@Composable
internal fun RemapWarningDialog(
    pending: PendingRemap,
    onConfirm: (ChannelEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Different quantity") },
        text = { Text(pending.message) },
        confirmButton = {
            TextButton(onClick = { onConfirm(pending.target) }) { Text("Switch anyway") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 6.dp,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun InstancePropertiesSheet(
    gauge: GaugeInfo,
    binding: String?,
    preset: String?,
    /** False on a from-scratch dashboard: it has no Baseline to reset to. */
    canReset: Boolean,
    onDismiss: () -> Unit,
    onPickChannel: () -> Unit,
    onPreset: (String) -> Unit,
    onReset: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(gauge.name, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                if (canReset) {
                    "Saves into the dashboard's documents; the Baseline stays untouched."
                } else {
                    "Saves into the dashboard's documents."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onPickChannel)
                    .padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Channel",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        binding ?: "Unbound",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                Text("Choose", color = MaterialTheme.colorScheme.primary)
            }

            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            Text("Gauge response", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MOTION_PRESETS.forEach { choice ->
                    FilterChip(
                        selected = choice.id == preset,
                        onClick = { onPreset(choice.id) },
                        label = { Text(choice.label) },
                    )
                }
            }
            val detail = MOTION_PRESETS.firstOrNull { it.id == preset }?.detail
            if (detail != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(20.dp))
            if (canReset) {
                TextButton(onClick = onReset) { Text("Reset to Baseline") }
            }
        }
    }
}

/**
 * The full-screen channel picker: search, units-grouped catalogue, current
 * binding marked. The authored range, zones and units are never touched.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChannelPicker(
    gaugeName: String,
    channels: List<ChannelEntry>,
    current: String?,
    deviceNote: String?,
    onDismiss: () -> Unit,
    onPick: (ChannelEntry) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("Back") }
                    Text(
                        "Channel · $gaugeName",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                    )
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    singleLine = true,
                    placeholder = { Text("Search channels") },
                )

                if (deviceNote != null) {
                    Text(
                        deviceNote,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(8.dp),
                            )
                            .padding(10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                val filtered = remember(channels, query) {
                    val needle = query.trim()
                    if (needle.isEmpty()) channels
                    else channels.filter { entry ->
                        entry.name.contains(needle, ignoreCase = true) ||
                            (entry.units ?: "").contains(needle, ignoreCase = true)
                    }
                }
                val groups = remember(filtered) {
                    filtered.groupBy { it.units?.takeIf { unit -> unit.isNotBlank() } ?: "No units" }
                        .toSortedMap(
                            compareBy<String> { it == "No units" }.thenBy { it.lowercase() },
                        )
                }

                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    groups.forEach { (units, entries) ->
                        item(key = "units:$units") {
                            Text(
                                units,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        items(entries, key = { "channel:${it.name}" }) { entry ->
                            val bound = entry.name.equals(current, ignoreCase = true)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPick(entry) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    entry.name,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (bound) FontWeight.Bold else FontWeight.Normal,
                                )
                                if (bound) {
                                    Text("✓", color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
