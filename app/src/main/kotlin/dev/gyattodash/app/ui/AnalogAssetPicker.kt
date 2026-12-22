package dev.gyattodash.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * Shared gauge-asset image picker for the analog editor's branding and needle
 * image slots (ticket #202). It reuses the app's existing [preparePickedImage]
 * seam (budgets and SVG safety) and only forwards a prepared asset or null to
 * remove; the caller owns the validated document edit.
 */
@Composable
internal fun AnalogImagePickerControl(
    gaugeId: String,
    stateKey: String,
    label: String,
    imageId: String?,
    detail: String,
    enabled: Boolean,
    onPick: (JsonObject?) -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val key = "$gaugeId/$stateKey/image"
    var notice by rememberSaveable(key) { mutableStateOf<String?>(null) }
    var error by rememberSaveable(key) { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            error = null
            when (val picked = preparePickedImage(context, uri)) {
                is PickedImage.Refused -> error = picked.message
                is PickedImage.Prepared -> {
                    notice = picked.image.warning
                    onPick(picked.image.toJson())
                }
            }
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        LabelWithInfo(label = label, detail = detail)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                imageId?.let { "Image set: $it" } ?: "No image",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            AnalogButton(
                label = if (imageId == null) "Choose…" else "Replace…",
                enabled = enabled,
                onClick = {
                    error = null
                    focusManager.clearFocus()
                    picker.launch(arrayOf("image/*", "image/svg+xml"))
                },
            )
            if (imageId != null) {
                AnalogButton(
                    label = "Remove",
                    enabled = enabled,
                    onClick = {
                        notice = null
                        error = null
                        onPick(null)
                    },
                )
            }
        }
        EditorMessage(
            text = notice,
            color = MaterialTheme.colorScheme.tertiary,
        )
        EditorMessage(text = error)
    }
}
