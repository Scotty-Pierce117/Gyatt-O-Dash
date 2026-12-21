package dev.gyattodash.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The shared **Authoring actions** overflow menu for the AI screen's Author
 * home and chat top bars (issue #171). The **Profile** section lists the saved
 * **AI profiles** in creation order with a checkmark on the active one and
 * switches immediately (persisting through [onSelectProfile]) before closing;
 * a divider separates them from the existing authoring tools.
 */
@Composable
internal fun AuthoringActionsMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    authoringProfiles: AuthoringProfilesState?,
    onSelectProfile: (String) -> Unit,
    onSaveSkill: () -> Unit,
    onShareSkill: () -> Unit,
    onPasteDashboard: () -> Unit,
) {
    val model = AuthoringTabModel.model(authoringProfiles)
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
    ) {
        if (model.profiles.isNotEmpty()) {
            Text(
                model.profileHeader,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Column(
                modifier = Modifier
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                model.profiles.forEach { item ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(
                                    item.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    item.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        trailingIcon = if (item.active) {
                            {
                                Icon(
                                    Icons.Filled.Check,
                                    contentDescription = "Active profile",
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            onDismissRequest()
                            onSelectProfile(item.id)
                        },
                    )
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        }
        model.actions.forEach { item ->
            DropdownMenuItem(
                text = { Text(item.label) },
                leadingIcon = { AuthoringMenuIcon(item.action) },
                onClick = {
                    onDismissRequest()
                    when (item.action) {
                        AuthoringMenuAction.SaveSkill -> onSaveSkill()
                        AuthoringMenuAction.ShareSkill -> onShareSkill()
                        AuthoringMenuAction.PasteDashboard -> onPasteDashboard()
                    }
                },
            )
        }
    }
}

/**
 * The Material 3 **AI setup prompt** (issue #171), shared by the shell AI icon
 * and standalone `AuthoringActivity` launches.
 */
@Composable
internal fun AuthoringSetupPromptDialog(
    onOpenAiAuthoring: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(AuthoringSetupPrompt.TITLE) },
        text = { Text(AuthoringSetupPrompt.BODY) },
        confirmButton = {
            TextButton(onClick = onOpenAiAuthoring) {
                Text(AuthoringSetupPrompt.OPEN)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(AuthoringSetupPrompt.NOT_NOW)
            }
        },
    )
}
