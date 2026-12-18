package dev.gyattodash.app.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RichTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.R
import kotlinx.coroutines.launch

/**
 * A tappable info icon beside a control or section label whose persistent
 * Material 3 rich tooltip/popover holds the fuller explanation. The visible
 * caption stays a concise actionable line; the popover closes on a second tap,
 * an outside tap, Back, or leaving the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InfoHint(
    detail: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    contentDescription: String = title?.takeIf { it.isNotBlank() }?.let { "About $it" }
        ?: "More information",
) {
    val state = rememberTooltipState(isPersistent = true)
    val scope = rememberCoroutineScope()
    TooltipBox(
        positionProvider = TooltipDefaults.rememberRichTooltipPositionProvider(),
        tooltip = {
            RichTooltip(
                title = title?.takeIf { it.isNotBlank() }?.let { heading ->
                    { Text(heading, style = MaterialTheme.typography.titleSmall) }
                },
                text = { Text(detail, style = MaterialTheme.typography.bodySmall) },
            )
        },
        state = state,
        enableUserInput = false,
    ) {
        IconButton(
            onClick = {
                if (state.isVisible) {
                    state.dismiss()
                } else {
                    scope.launch { state.show() }
                }
            },
            modifier = modifier.size(48.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_info),
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
