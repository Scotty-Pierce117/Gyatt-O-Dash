package dev.gyattodash.app

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * The bottom strips (sensor hint, reconnecting, error) in one M3 surface.
 *
 * Which strip exists, and when, is decided by the callers from link state
 * alone; this only draws the treatment.
 */
@Composable
internal fun StatusStrip(
    text: String,
    container: Color,
    content: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = container,
        contentColor = content,
        tonalElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The hard-failure dialog, styled with the same M3 container as the remap confirm. */
@Composable
internal fun LinkFailureDialog(
    message: String,
    onRetry: () -> Unit,
    onShareDiagnostics: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { },
        title = { Text("Link failed") },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onRetry) { Text("Retry") }
        },
        dismissButton = {
            TextButton(onClick = onShareDiagnostics) { Text("Share diagnostics") }
        },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 6.dp,
    )
}
