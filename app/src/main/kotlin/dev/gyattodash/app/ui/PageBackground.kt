package dev.gyattodash.app

import android.content.Context
import android.graphics.Bitmap.CompressFormat
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.Backgrounds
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
 * The Background sheet (issue #41): colours for the current page plus an
 * imported image, written through the dash document on Apply. Imported bytes
 * go through [Backgrounds] (budgets + SVG safety) before they can reach the
 * document; a JPEG is transcoded to PNG because v2's ImageKind has no JPEG.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PageBackgroundSheet(
    draft: PageBackgroundDraft,
    onDismiss: () -> Unit,
    onApply: (color: String?, image: Backgrounds.PreparedImage?, removeImage: Boolean) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
            val bytes = withContext(Dispatchers.IO) { readBackgroundBytes(context, uri) }
            if (bytes == null) {
                error = "That image could not be read."
                return@launch
            }
            when (val check = withContext(Dispatchers.Default) { Backgrounds.prepare(bytes) }) {
                is Backgrounds.Check.Accepted -> {
                    pending = check.image
                    removeImage = false
                    notice = check.image.warning
                }
                is Backgrounds.Check.Refused -> error = check.message
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text("Page background", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                draft.pageName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(16.dp))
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
            colorError?.let {
                Spacer(Modifier.height(4.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(20.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            Text("Image", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "PNG, JPEG, GIF or SVG (a JPEG is stored as PNG). " +
                    "Warns above 256 KiB, refused above 2 MiB.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))

            val previewData = pending?.data
                ?: if (!removeImage && draft.hasImage) draft.imageData else null
            val previewBitmap = remember(previewData) {
                previewData?.let { data ->
                    runCatching {
                        val bytes = Base64.getDecoder().decode(data)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }.getOrNull()
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val bitmap = previewBitmap
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "Page background preview",
                        modifier = Modifier.fillMaxWidth().height(150.dp),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Text(
                        "No background image",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    picker.launch(arrayOf("image/*", "image/svg+xml"))
                }) {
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
                    Text("Remove image")
                }
            }

            notice?.let {
                Spacer(Modifier.height(4.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            error?.let {
                Spacer(Modifier.height(4.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                    Text("Apply")
                }
            }
        }
    }
}

@Composable
private fun ColorSwatch(hex: String, selected: Boolean, onClick: () -> Unit) {
    val border = if (selected) {
        Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
    } else {
        Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
    }
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(colorOf(hex), CircleShape)
            .then(border)
            .clickable(onClick = onClick),
    )
}

private fun colorOf(hex: String): Color = try {
    Color(android.graphics.Color.parseColor(hex))
} catch (e: Exception) {
    Color.Transparent
}

/**
 * Reads the picked document, capped so a huge file cannot exhaust memory. A
 * JPEG is re-encoded to PNG: the v2 image model carries png/gif/svg only, and
 * a re-encoded photo still reaches desktop authoring as a valid asset.
 */
private fun readBackgroundBytes(context: Context, uri: Uri): ByteArray? {
    val raw = try {
        context.contentResolver.openInputStream(uri)?.use(::readLimited)
    } catch (e: Exception) {
        null
    } ?: return null
    if (!Backgrounds.isJpeg(raw)) return raw

    val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return null
    return try {
        ByteArrayOutputStream().use { out ->
            if (bitmap.compress(CompressFormat.PNG, 100, out)) out.toByteArray() else null
        }
    } finally {
        bitmap.recycle()
    }
}

private const val RAW_IMAGE_CAP = 8 * 1024 * 1024

private fun readLimited(stream: InputStream): ByteArray? {
    val buffer = ByteArray(RAW_IMAGE_CAP + 1)
    var read = 0
    while (read < buffer.size) {
        val count = stream.read(buffer, read, buffer.size - read)
        if (count < 0) break
        read += count
    }
    return if (read > RAW_IMAGE_CAP) null else buffer.copyOf(read)
}
