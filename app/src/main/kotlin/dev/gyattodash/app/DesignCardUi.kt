package dev.gyattodash.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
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
                    supportingContent = {
                        Text(
                            item.supporting,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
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
    onSelectChannelSource: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onImport: () -> Unit,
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
    ModalBottomSheet(
        onDismissRequest = { if (!sheet.busy) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Text("Save to library", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                "$kindLabel · Saving creates a new library entry.",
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
            if (request is DesignSaveRequest.Dashboard && request.channelSourceId == null) {
                if (request.importMessage != null) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Text(
                            request.importMessage,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = onImport, enabled = !sheet.busy) { Text("Import") }
                } else {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Channels source",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(Modifier.height(6.dp))
                    for (entry in request.channelSources) {
                        SourceRow(
                            entry = entry,
                            selected = entry.id == sheet.selectedChannelSourceId,
                            onClick = {
                                if (!sheet.busy) onSelectChannelSource(entry.id)
                            },
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                }
            } else if (request is DesignSaveRequest.Dashboard) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Uses this conversation's linked channels source.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss, enabled = !sheet.busy) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = onConfirm, enabled = !sheet.busy) {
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

/** The design-card overlays: long-press sheet, save confirmation and source picker. */
@Composable
internal fun DesignCardOverlays(controller: DesignCardController) {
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
    val importMimeTypes = arrayOf(
        "application/json",
        "application/octet-stream",
        "text/plain",
        "*/*",
    )
    val tapImport = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> controller.onTapPickerImport(uri) }
    val saveImport = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> controller.onSaveSheetImport(uri) }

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
            onSelectChannelSource = { controller.onSaveSheetChannelSourceSelected(it) },
            onDismiss = { controller.dismissSaveSheet() },
            onConfirm = { controller.confirmSaveToLibrary() },
            onImport = { saveImport.launch(importMimeTypes) },
        )
    }

    controller.tapSourcePicker?.let { picker ->
        DashboardSourcePickerDialog(
            channelSources = picker.channelSources,
            busy = picker.busy,
            message = picker.message,
            onStage = { channelSourceId -> controller.onTapPickerStage(channelSourceId) },
            onImport = { tapImport.launch(importMimeTypes) },
            onDismiss = { controller.dismissTapPicker() },
        )
    }
}
