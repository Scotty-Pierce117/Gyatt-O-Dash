package dev.gyattodash.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Bitmap.CompressFormat
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.Backgrounds
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The current page's `background { color, image }`, resolved against the
 * dashboard's own image assets so the sheet can preview the existing artwork.
 */
internal data class PageBackgroundDraft(
    val pageId: String,
    val pageName: String,
    val color: String?,
    val imageId: String?,
    val imageKind: String?,
    val imageData: String?,
) {
    val hasImage: Boolean get() = !imageId.isNullOrBlank() && !imageData.isNullOrBlank()

    fun dataUrl(): String? {
        if (!hasImage) return null
        val mime = when (imageKind) {
            "svg" -> "image/svg+xml"
            "gif" -> "image/gif"
            else -> "image/png"
        }
        return "data:$mime;base64,$imageData"
    }
}

/** One page's background, or null when the id is not in the dash document. */
internal fun pageBackgroundOf(dash: JsonObject?, pageId: String): PageBackgroundDraft? {
    val pages = dash?.get("pages") as? JsonArray ?: return null
    val page = pages.firstOrNull {
        (it as? JsonObject)?.get("id").text() == pageId
    } as? JsonObject ?: return null
    val background = page["background"] as? JsonObject
    val color = background?.get("color").text()?.takeIf { it.isNotBlank() }
    val imageId = background?.get("image").text()?.takeIf { it.isNotBlank() }
    val asset = imageAsset(dash, imageId)
    return PageBackgroundDraft(
        pageId = pageId,
        pageName = page["name"].text()?.takeIf { it.isNotBlank() } ?: "Page",
        color = color,
        imageId = if (asset != null) imageId else null,
        imageKind = asset?.get("kind").text(),
        imageData = asset?.get("data").text(),
    )
}

/** The id of the page at [index], as the host counts pages. */
internal fun pageIdAt(dash: JsonObject?, index: Int): String? =
    (dash?.get("pages") as? JsonArray)?.let { pages ->
        (pages.getOrNull(index) as? JsonObject)?.get("id").text()
    }

private fun imageAsset(dash: JsonObject?, id: String?): JsonObject? {
    if (id.isNullOrBlank()) return null
    val images = (dash?.get("assets") as? JsonObject)?.get("images") as? JsonArray ?: return null
    return images.firstOrNull {
        (it as? JsonObject)?.get("id").text() == id
    } as? JsonObject
}

private fun kotlinx.serialization.json.JsonElement?.text(): String? =
    (this as? JsonPrimitive)?.contentOrNull

private val BACKGROUND_PALETTE = listOf(
    "#000000", "#0b0e13", "#101820", "#181d26", "#222833",
    "#2c3340", "#3b4250", "#123a5a", "#e8e8e8", "#ffffff",
)

/**
 * The Background sheet (issue #41, restyled #87): colours for the current page
 * plus an imported image, written through the dash document on Apply. Imported
 * bytes go through [Backgrounds] (budgets + SVG safety) before they can reach
 * the document; a JPEG is transcoded to PNG because v2's ImageKind has no JPEG.
 *
 * A full-height Material 3 sheet with a fixed header/close, sectioned scroll
 * body (Colour, Image, preview and pick actions) and a fixed Cancel/Apply bar.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PageBackgroundSheet(
    draft: PageBackgroundDraft,
    onDismiss: () -> Unit,
    onApply: (color: String?, image: Backgrounds.PreparedImage?, removeImage: Boolean) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberAnimatedSheetDismiss(sheetState, onDismiss)
    var colorText by remember(draft.pageId) { mutableStateOf(draft.color.orEmpty()) }
    var pending by remember(draft.pageId) { mutableStateOf<Backgrounds.PreparedImage?>(null) }
    var removeImage by remember(draft.pageId) { mutableStateOf(false) }
    var notice by remember(draft.pageId) { mutableStateOf<String?>(null) }
    var error by remember(draft.pageId) { mutableStateOf<String?>(null) }
    var colorError by remember(draft.pageId) { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            error = null
            when (val picked = preparePickedImage(context, uri)) {
                is PickedImage.Refused -> error = picked.message
                is PickedImage.Prepared -> {
                    pending = picked.image
                    removeImage = false
                    notice = picked.image.warning
                }
            }
        }
    }

    val previewData = pending?.data
        ?: if (!removeImage && draft.hasImage) draft.imageData else null
    val previewKind = when {
        previewData == null -> null
        pending != null -> pending?.kind ?: "png"
        else -> draft.imageKind
    }
    // Decode off the main thread: a stored background may be megabytes, and an
    // SVG has no bitmap preview at all.
    val previewBitmap by produceState<Bitmap?>(null, previewData, previewKind) {
        value = if (previewData == null || previewKind == "svg") {
            null
        } else {
            withContext(Dispatchers.Default) {
                runCatching {
                    val bytes = Base64.getDecoder().decode(previewData)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }.getOrNull()
            }
        }
    }

    AppBottomSheet(
        onDismissRequest = dismiss,
        sheetState = sheetState,
        showCloseButton = false,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(),
        ) {
            val compactSheet = compactSurfaceFor(
                widthDp = maxWidth.value,
                heightDp = maxHeight.value,
                imeVisible = rememberImeVisible(),
            )
            val previewHeight = backgroundPreviewHeightDp(maxHeight.value).dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Page background",
                            style = if (compactSheet) {
                                MaterialTheme.typography.titleLarge
                            } else {
                                MaterialTheme.typography.headlineSmall
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!compactSheet) Spacer(Modifier.height(2.dp))
                        Text(
                            draft.pageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                TextButton(onClick = dismiss) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Close")
                }
            }
            HorizontalDivider()

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(top = 16.dp, bottom = 16.dp),
            ) {
                Text("Colour", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = colorText.isBlank(),
                        onClick = { colorText = ""; colorError = null },
                        label = { Text("None") },
                    )
                    BACKGROUND_PALETTE.forEach { hex ->
                        ColorSwatch(
                            hex = hex,
                            selected = colorText.equals(hex, ignoreCase = true),
                            onClick = { colorText = hex; colorError = null },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = colorText,
                    onValueChange = { colorText = it; colorError = null },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Hex colour") },
                    placeholder = { Text("#rrggbb") },
                    isError = colorError != null,
                )
                AnimatedNoticeText(
                    text = colorError,
                    color = MaterialTheme.colorScheme.error,
                )

                Spacer(Modifier.height(20.dp))
                HorizontalDivider()
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Image",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    InfoHint(
                        title = "Background image",
                        detail = "PNG, JPEG, GIF, HEIC, WEBP or SVG. Photos are stored as " +
                            "PNG and downscaled to ~2048 px. Files above 256 KiB warn; " +
                            "above 2 MiB are refused.",
                    )
                }
                Spacer(Modifier.height(4.dp))

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(previewHeight),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Crossfade(
                            targetState = previewBitmap,
                            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            label = "backgroundPreviewFade",
                        ) { bitmap ->
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = "Page background preview",
                                    modifier = Modifier.fillMaxWidth().height(previewHeight),
                                    contentScale = ContentScale.Crop,
                                )
                            } else {
                                Text(
                                    if (previewData != null && previewKind == "svg") {
                                        "SVG background"
                                    } else {
                                        "No background image"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        picker.launch(arrayOf("image/*", "image/svg+xml"))
                    }) {
                        Icon(
                            painterResource(R.drawable.ic_upload),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Choose image…")
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        enabled = pending != null || draft.hasImage,
                        onClick = {
                            pending = null
                            removeImage = true
                            notice = null
                            error = null
                        },
                    ) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Remove image")
                    }
                }

                AnimatedNoticeText(
                    text = notice,
                    color = MaterialTheme.colorScheme.tertiary,
                )
                AnimatedNoticeText(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    when (val check = Backgrounds.normalizeColor(colorText)) {
                        is Backgrounds.ColorCheck.Invalid -> colorError = check.message
                        is Backgrounds.ColorCheck.Ok ->
                            onApply(check.color, pending, removeImage && pending == null)
                    }
                }) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Apply")
                }
            }
            }
        }
    }
}

@Composable
private fun ColorSwatch(hex: String, selected: Boolean, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.92f
            selected -> 1.08f
            else -> 1f
        },
        animationSpec = tween(durationMillis = 160),
        label = "backgroundSwatchScale",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outlineVariant
        },
        animationSpec = tween(durationMillis = 180),
        label = "backgroundSwatchBorder",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (selected) 2.dp else 1.dp,
        animationSpec = tween(durationMillis = 180),
        label = "backgroundSwatchBorderWidth",
    )
    Box(
        modifier = Modifier
            .size(48.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .semantics {
                contentDescription = "Colour $hex"
                this.selected = selected
            }
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(colorOf(hex), CircleShape)
                .border(borderWidth, borderColor, CircleShape),
        )
    }
}

/**
 * A validation/notice line that expands and fades in and out, keeping its
 * last text while leaving so the sheet never jumps or clips the message.
 */
@Composable
private fun AnimatedNoticeText(
    text: String?,
    color: Color,
    modifier: Modifier = Modifier,
) {
    var lastText by remember { mutableStateOf<String?>(null) }
    if (text != null) lastText = text
    AnimatedVisibility(
        visible = text != null,
        modifier = modifier,
        enter = fadeIn(tween(durationMillis = 160)) + expandVertically(
            animationSpec = tween(durationMillis = 180),
        ),
        exit = fadeOut(tween(durationMillis = 100)) + shrinkVertically(
            animationSpec = tween(durationMillis = 140),
        ),
    ) {
        lastText?.let { message ->
            Text(
                message,
                modifier = Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = color,
            )
        }
    }
}

private fun colorOf(hex: String): Color = try {
    Color(android.graphics.Color.parseColor(hex))
} catch (e: Exception) {
    Color.Transparent
}

/**
 * The shared image-pick seam (page backgrounds and pictogram artwork): reads
 * the picked document under the raw cap, transcodes/downscales/auto-orients
 * photos to PNG, and runs the result through [Backgrounds.prepare] (budgets
 * and SVG safety). A refusal names the reason for the sheet.
 */
internal sealed class PickedImage {
    data class Prepared(val image: Backgrounds.PreparedImage) : PickedImage()
    data class Refused(val message: String) : PickedImage()
}

internal suspend fun preparePickedImage(context: Context, uri: Uri): PickedImage {
    val read = withContext(Dispatchers.IO) { readBackgroundBytes(context, uri) }
    val bytes = when (read) {
        is BackgroundBytes.Refused -> return PickedImage.Refused(read.message)
        is BackgroundBytes.Ok -> read.bytes
    }
    return when (val check = withContext(Dispatchers.Default) { Backgrounds.prepare(bytes) }) {
        is Backgrounds.Check.Accepted -> PickedImage.Prepared(check.image)
        is Backgrounds.Check.Refused -> PickedImage.Refused(check.message)
    }
}

/**
 * Reads the picked document, capped so a huge file cannot exhaust memory. PNG,
 * GIF and SVG bytes travel unchanged; every other image the platform can decode
 * (JPEG, HEIC, WEBP) is probed and downsampled before it is decoded, then
 * auto-oriented and re-encoded as PNG: v2's image model carries png/gif/svg
 * only, and a full-resolution phone photo would otherwise exhaust the heap.
 */
private fun readBackgroundBytes(context: Context, uri: Uri): BackgroundBytes {
    val raw = try {
        context.contentResolver.openInputStream(uri)?.use(::readLimited)
    } catch (e: Exception) {
        null
    } ?: return BackgroundBytes.Refused(COULD_NOT_READ)
    return when (raw) {
        is LimitedRead.TooLarge -> BackgroundBytes.Refused(
            "That image is larger than 8 MB. Choose a smaller one.",
        )
        is LimitedRead.Bytes -> transcodeIfNeeded(raw.value)
    }
}

private const val COULD_NOT_READ = "That image could not be read."

private sealed class BackgroundBytes {
    data class Ok(val bytes: ByteArray) : BackgroundBytes()
    data class Refused(val message: String) : BackgroundBytes()
}

private sealed class LimitedRead {
    data class Bytes(val value: ByteArray) : LimitedRead()
    object TooLarge : LimitedRead()
}

/** The long edge a stored photo is brought down to (see [sampleSizeFor]). */
internal const val MAX_BACKGROUND_EDGE = 2048

/**
 * The smallest integer [BitmapFactory.Options.inSampleSize] that brings the
 * long edge to at most [maxEdge], so a 48–50 MP photo decodes to ~2048 px
 * instead of hundreds of megabytes of ARGB.
 */
internal fun sampleSizeFor(width: Int, height: Int, maxEdge: Int): Int {
    if (width <= 0 || height <= 0 || maxEdge <= 0) return 1
    val longest = maxOf(width, height)
    if (longest <= maxEdge) return 1
    return (longest + maxEdge - 1) / maxEdge
}

private fun transcodeIfNeeded(raw: ByteArray): BackgroundBytes {
    if (Backgrounds.isPng(raw) || Backgrounds.isGif(raw) || Backgrounds.isSvg(raw)) {
        return BackgroundBytes.Ok(raw)
    }

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
        // Not an image the platform knows: pass it through so the decoder's own
        // "not a PNG, GIF or SVG" refusal is what the sheet shows.
        return BackgroundBytes.Ok(raw)
    }

    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, MAX_BACKGROUND_EDGE)
    }
    val decoded = try {
        BitmapFactory.decodeByteArray(raw, 0, raw.size, options)
    } catch (e: OutOfMemoryError) {
        null
    } ?: return BackgroundBytes.Refused("That photo is too large to decode. Choose a smaller one.")

    val bitmap = orient(decoded, exifOrientation(raw))
    return try {
        ByteArrayOutputStream().use { out ->
            if (bitmap.compress(CompressFormat.PNG, 100, out)) {
                BackgroundBytes.Ok(out.toByteArray())
            } else {
                BackgroundBytes.Refused(COULD_NOT_READ)
            }
        }
    } finally {
        bitmap.recycle()
        if (bitmap !== decoded) decoded.recycle()
    }
}

/**
 * Applies the EXIF orientation to the decoded bitmap: a phone photo is stored
 * landscape with `Orientation=6/8` and must be turned upright before it is
 * embedded, since the document has no rotate field.
 */
private fun orient(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.setRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.setRotate(-90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
        else -> return bitmap
    }
    return try {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    } catch (e: OutOfMemoryError) {
        bitmap
    }
}

private fun exifOrientation(raw: ByteArray): Int = try {
    ExifInterface(ByteArrayInputStream(raw)).getAttributeInt(
        ExifInterface.TAG_ORIENTATION,
        ExifInterface.ORIENTATION_NORMAL,
    )
} catch (e: Exception) {
    ExifInterface.ORIENTATION_NORMAL
}

private const val RAW_IMAGE_CAP = 8 * 1024 * 1024

private fun readLimited(stream: InputStream): LimitedRead {
    val buffer = ByteArray(RAW_IMAGE_CAP + 1)
    var read = 0
    while (read < buffer.size) {
        val count = stream.read(buffer, read, buffer.size - read)
        if (count < 0) break
        read += count
    }
    return if (read > RAW_IMAGE_CAP) {
        LimitedRead.TooLarge
    } else {
        LimitedRead.Bytes(buffer.copyOf(read))
    }
}
