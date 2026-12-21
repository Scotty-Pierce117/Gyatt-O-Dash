package dev.gyattodash.app

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

/**
 * Shared Material 3 tonal **Ask AI to fix** action, used on a **refusal
 * notice** bubble and inline in the Save to library sheet.
 */
@Composable
internal fun AskAiToFixButton(
    onClick: () -> Unit,
    enabled: Boolean,
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Icon(
            painterResource(R.drawable.ic_auto_awesome),
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(AuthoringRepair.ASK_AI_TO_FIX_LABEL)
    }
}
