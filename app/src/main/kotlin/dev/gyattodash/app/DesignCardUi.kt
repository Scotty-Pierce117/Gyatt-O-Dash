package dev.gyattodash.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint

/** The chat's compact Material design card: glyph, name and Gauge/Dashboard. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AssistantDesignCard(
    card: DesignCard,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onTap,
                onLongClick = onLongPress,
                onClickLabel = "Preview ${card.kindLabel}",
                onLongClickLabel = "Design actions",
            ),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        ListItem(
            headlineContent = {
                Text(
                    card.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Text(
                    card.kindLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            leadingContent = {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(
                                if (card.kind == ConversationTargetKind.DASHBOARD) {
                                    R.drawable.ic_dashboard
                                } else {
                                    R.drawable.ic_auto_awesome
                                },
                            ),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            },
            trailingContent = {
                Icon(
                    painterResource(R.drawable.ic_chevron_right),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DesignCardActionSheet(
    card: DesignCard,
    onDismiss: () -> Unit,
    onAction: (DesignCardAction) -> Unit,
) {
    AppBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 20.dp),
        ) {
            ListItem(
                headlineContent = { Text("Design actions", style = MaterialTheme.typography.titleLarge) },
                supportingContent = {
                    Text(
                        "${card.kindLabel} · ${card.name}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            for (item in DesignCardMenu.items) {
                ListItem(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onAction(item.action) },
                    leadingContent = {
                        val tint = MaterialTheme.colorScheme.onSurfaceVariant
                        Icon(
                            painterResource(
                                when (item.action) {
                                    DesignCardAction.SaveToLibrary -> R.drawable.ic_add
                                    DesignCardAction.SaveToDevice -> R.drawable.ic_save
                                    DesignCardAction.Share -> R.drawable.ic_share
                                },
                            ),
                            contentDescription = null,
                            tint = tint,
                        )
                    },
                    headlineContent = { Text(item.label, style = MaterialTheme.typography.bodyLarge) },
                    supportingContent = item.supporting?.let { supporting ->
                        {
                            Text(
                                supporting,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DesignSaveToLibrarySheet(
    sheet: DesignSaveSheetState,
    onNameChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onOpenDefinitions: () -> Unit,
    onAskAiToFix: (ConversationRefusal) -> Unit,
    askAiToFixEnabled: Boolean,
) {
    val kindLabel = if (sheet.document.kind == ConversationTargetKind.DASHBOARD) {
        "Dashboard"
    } else {
        "Gauge"
    }
    val fallbackName = when (val request = sheet.request) {
        is DesignSaveRequest.Gauge -> request.defaultName
        is DesignSaveRequest.Dashboard -> request.defaultName
    }
    val blocked = (sheet.request as? DesignSaveRequest.Dashboard)?.blockedMessage != null
    AppBottomSheet(
        onDismissRequest = { if (!sheet.busy) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        closeEnabled = !sheet.busy,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Save to library", style = MaterialTheme.typography.titleLarge)
                InfoHint(
                    title = "Save to library",
                    detail = "The $kindLabel is validated before it is added. Existing library entries " +
                        "are never overwritten.",
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "$kindLabel · Creates a new library entry.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = sheet.enteredName,
                onValueChange = onNameChange,
                modifier = Modifier.fillMaxWidth(),
                enabled = !sheet.busy,
                singleLine = true,
                label = { Text("Name") },
                supportingText = { Text("Leave blank to use \"$fallbackName\".") },
            )
            val request = sheet.request
            if (request is DesignSaveRequest.Dashboard) {
                val blockedMessage = request.blockedMessage
                if (blockedMessage != null) {
                    Spacer(Modifier.height(10.dp))
                    ActiveDefinitionNotice(
                        message = blockedMessage,
                        enabled = !sheet.busy,
                        onOpenDefinitions = onOpenDefinitions,
                    )
                } else {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        request.activeDefinitionLabel?.let {
                            "Uses the active ECU definition: $it."
                        } ?: "Uses the active ECU definition.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            sheet.message?.let { message ->
                Spacer(Modifier.height(8.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (sheet.messageIsError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            sheet.refusal?.let { refusal ->
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = { onAskAiToFix(refusal) },
                    enabled = !sheet.busy && askAiToFixEnabled,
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
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss, enabled = !sheet.busy) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = onConfirm, enabled = !sheet.busy && !blocked) {
                    if (sheet.busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Saving…")
                    } else {
                        Text("Save to library")
                    }
                }
            }
        }
    }
}

/** The design-card overlays: long-press sheet, save confirmation and blocked prompt. */
@Composable
internal fun DesignCardOverlays(
    controller: DesignCardController,
    onAskAiToFix: (ConversationRefusal) -> Unit = {},
    askAiToFixEnabled: Boolean = true,
) {
    val deviceSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri -> controller.onDeviceSaveResult(uri) }
    val deviceLaunch = controller.deviceSaveLaunch
    if (deviceLaunch != null) {
        LaunchedEffect(deviceLaunch.id) {
            val launched = runCatching { deviceSaver.launch(deviceLaunch.fileName) }
            controller.onDeviceSaveLaunchConsumed(deviceLaunch.id)
            launched.onFailure { error ->
                controller.onDeviceSavePickerFailed(deviceLaunch.id, error)
            }
        }
    }

    controller.actionSheetMessage?.let { message ->
        val card = remember(message.id, message.content, message.candidate) {
            DesignCardMapper.forMessage(message)
        }
        if (card != null) {
            DesignCardActionSheet(
                card = card,
                onDismiss = { controller.dismissActionSheet() },
                onAction = { action ->
                    routeDesignCardAction(
                        action = action,
                        saveToLibrary = { controller.chooseSaveToLibrary() },
                        saveToDevice = { controller.saveToDevice() },
                        share = { controller.share() },
                    )
                },
            )
        }
    }

    controller.saveSheet?.let { sheet ->
        DesignSaveToLibrarySheet(
            sheet = sheet,
            onNameChange = { controller.onSaveSheetNameChange(it) },
            onDismiss = { controller.dismissSaveSheet() },
            onConfirm = { controller.confirmSaveToLibrary() },
            onOpenDefinitions = { controller.openDefinitions() },
            onAskAiToFix = { refusal ->
                controller.dismissSaveSheet()
                onAskAiToFix(refusal)
            },
            askAiToFixEnabled = askAiToFixEnabled,
        )
    }

    controller.blockedPrompt?.let { message ->
        ActiveDefinitionPromptDialog(
            message = message,
            onOpenDefinitions = { controller.openDefinitions() },
            onDismiss = { controller.dismissBlockedPrompt() },
        )
    }
}
