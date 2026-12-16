package dev.gyattodash.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import dev.gyattodash.decoder.LlmAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

/** A compressed, downscaled, EXIF-oriented JPEG prepared for a provider turn. */
data class PreparedPhoto(
    val bytes: ByteArray,
    val mimeType: String = "image/jpeg",
    val name: String,
) {
    fun toLlmAttachment(): LlmAttachment =
        LlmAttachment(mimeType = mimeType, base64 = Base64.getEncoder().encodeToString(bytes))
}

sealed interface PhotoPrepResult {
    data class Ok(val photo: PreparedPhoto) : PhotoPrepResult
    data class Failed(val message: String) : PhotoPrepResult
}

/**
 * Android-side photo preparation (#76): read the picker/camera URI, decode
 * bounds, downsample, cap the long edge at [AuthoringImagePolicy.TARGET_LONG_EDGE],
 * apply EXIF orientation and compress to JPEG at quality 85. All calls run on
 * the caller's IO dispatcher; failures carry a user-facing notice with the
 * photo's name.
 */
object AuthoringImages {

    fun prepareUri(context: Context, uri: Uri): PhotoPrepResult {
        val name = displayName(context, uri)
        val bytes = try {
            readLimited(context, uri, AuthoringImagePolicy.MAX_SOURCE_BYTES)
        } catch (e: Exception) {
            return PhotoPrepResult.Failed(AuthoringImagePolicy.unreadableMessage(name))
        } ?: return PhotoPrepResult.Failed(AuthoringImagePolicy.unreadableMessage(name))
        if (bytes.size.toLong() > AuthoringImagePolicy.MAX_SOURCE_BYTES) {
            return PhotoPrepResult.Failed(AuthoringImagePolicy.tooLargeMessage(name))
        }
        return prepareBytes(bytes, name)
    }

    fun prepareFile(file: File, name: String = file.name): PhotoPrepResult {
        val size = runCatching { file.length() }.getOrDefault(0L)
        if (size > AuthoringImagePolicy.MAX_SOURCE_BYTES) {
            return PhotoPrepResult.Failed(AuthoringImagePolicy.tooLargeMessage(name))
        }
        val bytes = runCatching { file.readBytes() }.getOrNull()
            ?: return PhotoPrepResult.Failed(AuthoringImagePolicy.unreadableMessage(name))
        return prepareBytes(bytes, name)
    }

    private fun prepareBytes(source: ByteArray, name: String): PhotoPrepResult {
        if (source.isEmpty()) {
            return PhotoPrepResult.Failed(AuthoringImagePolicy.unreadableMessage(name))
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(source, 0, source.size, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return PhotoPrepResult.Failed(AuthoringImagePolicy.unreadableMessage(name))
        }
        val sample = AuthoringImagePolicy.sampleSizeFor(bounds.outWidth, bounds.outHeight)
        val decoded = runCatching {
            BitmapFactory.decodeByteArray(
                source,
                0,
                source.size,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            )
        }.getOrNull() ?: return PhotoPrepResult.Failed(
            AuthoringImagePolicy.unreadableMessage(name),
        )

        val (targetW, targetH) = AuthoringImagePolicy.scaledDimensions(
            decoded.width,
            decoded.height,
        )
        val scaled = if (decoded.width == targetW && decoded.height == targetH) {
            decoded
        } else {
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also { out ->
                if (out !== decoded) decoded.recycle()
            }
        }
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(source)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val oriented = applyOrientation(scaled, orientation)
        val output = ByteArrayOutputStream()
        val compressed = runCatching {
            oriented.compress(Bitmap.CompressFormat.JPEG, AuthoringImagePolicy.JPEG_QUALITY, output)
        }.getOrDefault(false)
        oriented.recycle()
        if (!compressed || output.size() == 0) {
            return PhotoPrepResult.Failed(AuthoringImagePolicy.unreadableMessage(name))
        }
        return PhotoPrepResult.Ok(PreparedPhoto(bytes = output.toByteArray(), name = name))
    }

    private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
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
        val rotated = runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrNull() ?: return bitmap
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    private fun readLimited(context: Context, uri: Uri, limit: Long): ByteArray? {
        val stream = context.contentResolver.openInputStream(uri) ?: return null
        return stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > limit) return@use ByteArray(limit.toInt() + 1)
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
    }

    fun displayName(context: Context, uri: Uri): String {
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0) cursor.getString(index) else null
                    } else {
                        null
                    }
                }
        }.getOrNull()
        return queried?.trim()?.takeIf { it.isNotEmpty() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "photo.jpg"
    }
}

/** Thumbnail for a prepared (in-composer) or stored conversation photo. */
@Composable
fun PhotoThumb(
    bitmap: ImageBitmap?,
    modifier: Modifier = Modifier,
    label: String = "Photo",
    placeholderText: String = "photo",
) {
    val shape = RoundedCornerShape(10.dp)
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = label,
            contentScale = ContentScale.Crop,
            modifier = modifier.size(64.dp).clip(shape),
        )
    } else {
        Box(
            modifier = modifier
                .size(64.dp)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                placeholderText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun PreparedPhotoThumb(photo: PreparedPhoto, modifier: Modifier = Modifier) {
    val bitmap by produceState<ImageBitmap?>(null, photo.bytes) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                BitmapFactory.decodeByteArray(photo.bytes, 0, photo.bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }
    PhotoThumb(bitmap, modifier, label = photo.name, placeholderText = photo.name.take(6))
}

@Composable
fun StoredPhotoThumb(
    conversations: AuthoringConversations,
    conversationId: String,
    attachment: ConversationAttachment,
    modifier: Modifier = Modifier,
) {
    val bitmap by produceState<ImageBitmap?>(null, conversationId, attachment.fileName) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                conversations.readImage(conversationId, attachment)?.let { bytes ->
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }
            }.getOrNull()
        }
    }
    PhotoThumb(bitmap, modifier, label = attachment.originalName, placeholderText = "photo")
}
