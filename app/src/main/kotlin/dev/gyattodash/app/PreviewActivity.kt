package dev.gyattodash.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

/**
 * The **preview window** (issue #68 re-scope, item 3; ADR 0006): a dedicated
 * Activity with its own window, not a Compose dialog. It renders ONE gauge
 * document through the vendored engine on a JS-side synthetic sweep so
 * motion, zone colours and threshold transitions are visible before
 * committing.
 *
 * It is the accept step for **in-app authoring**: the caller supplies the
 * gauge document, the confirm label and action id ([EXTRA_CONFIRM_LABEL],
 * [EXTRA_ACTION]) and the editable name prefilled on the screen
 * ([EXTRA_EDITABLE_NAME]). The window itself performs no placement or write;
 * it reports `RESULT_OK` with the action id and the confirmed name
 * ([EXTRA_CHOSEN_NAME]), or `RESULT_CANCELED` on Back.
 *
 * Activity-level window enter/exit transitions are intentionally skipped here
 * (like the palette and standalone authoring windows) to avoid WebView
 * first-paint/edge-to-edge inset flicker and window-transition risk; a future
 * follow-up can revisit shared window transitions once the preview is warm.
 */
class PreviewActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableGyattEdgeToEdge()
        val gaugeJson = intent.getStringExtra(EXTRA_GAUGE_JSON)
        if (gaugeJson.isNullOrBlank()) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        val confirmLabel = intent.getStringExtra(EXTRA_CONFIRM_LABEL)
            ?.takeIf { it.isNotBlank() }
        val action = intent.getStringExtra(EXTRA_ACTION)
            ?.takeIf { it.isNotBlank() }
        if (confirmLabel == null || action == null) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        val gaugeName = runCatching {
            JSONObject(gaugeJson).optString("name")
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Gauge preview"
        val editableName = intent.getStringExtra(EXTRA_EDITABLE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: gaugeName
        val dynamicColor = SettingsStore(applicationContext).load().dynamicColor

        setContent {
            GyattTheme(dynamicColor = dynamicColor) {
                PreviewScreen(
                    gaugeJson = gaugeJson,
                    gaugeName = gaugeName,
                    confirmLabel = confirmLabel,
                    editableName = editableName,
                    onCancel = {
                        setResult(Activity.RESULT_CANCELED)
                        finish()
                    },
                    onConfirm = { chosenName ->
                        setResult(
                            Activity.RESULT_OK,
                            Intent()
                                .putExtra(EXTRA_ACTION, action)
                                .putExtra(EXTRA_CHOSEN_NAME, chosenName),
                        )
                        finish()
                    },
                )
            }
        }
    }

    companion object {
        const val EXTRA_GAUGE_JSON = "dev.gyattodash.app.PREVIEW_GAUGE_JSON"
        const val EXTRA_CONFIRM_LABEL = "dev.gyattodash.app.PREVIEW_CONFIRM_LABEL"
        const val EXTRA_ACTION = "dev.gyattodash.app.PREVIEW_ACTION"

        /** The editable name field's initial value on the Accept screen. */
        const val EXTRA_EDITABLE_NAME = "dev.gyattodash.app.PREVIEW_EDITABLE_NAME"

        /** The name the user confirmed on the Accept screen (trimmed, never blank). */
        const val EXTRA_CHOSEN_NAME = "dev.gyattodash.app.PREVIEW_CHOSEN_NAME"

        /** Build the preview window's intent: document + accept contract + name. */
        fun intent(
            context: Context,
            gaugeJson: String,
            confirmLabel: String,
            action: String,
            editableName: String,
        ): Intent = Intent(context, PreviewActivity::class.java)
            .putExtra(EXTRA_GAUGE_JSON, gaugeJson)
            .putExtra(EXTRA_CONFIRM_LABEL, confirmLabel)
            .putExtra(EXTRA_ACTION, action)
            .putExtra(EXTRA_EDITABLE_NAME, editableName)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PreviewScreen(
    gaugeJson: String,
    gaugeName: String,
    confirmLabel: String,
    editableName: String,
    onCancel: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val fallbackName = editableName.ifBlank { gaugeName }
    var chosenName by remember(editableName) { mutableStateOf(fallbackName) }
    var nameFocused by remember { mutableStateOf(false) }
    val nameBorder by animateColorAsState(
        targetValue = if (nameFocused) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outline
        },
        animationSpec = tween(durationMillis = 180),
        label = "previewNameBorder",
    )
    val usingFallback = chosenName.trim().isEmpty()
    val confirmContainer by animateColorAsState(
        targetValue = if (usingFallback) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.primary
        },
        animationSpec = tween(durationMillis = 180),
        label = "previewConfirmContainer",
    )
    val confirmContent by animateColorAsState(
        targetValue = if (usingFallback) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onPrimary
        },
        animationSpec = tween(durationMillis = 180),
        label = "previewConfirmContent",
    )
    val backInteraction = remember { MutableInteractionSource() }
    val confirmInteraction = remember { MutableInteractionSource() }
    val fieldEntrance = remember {
        MutableTransitionState(false).apply { targetState = true }
    }
    BackHandler(enabled = true) { onCancel() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            gaugeName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "Test-signal preview — sweeps through the gauge's range.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
            ) {
                Row(
                    // Union IME with navigation bars so the action bar sits
                    // directly above the keyboard, with no stacked nav-bar gap
                    // above the IME; Scaffold's content padding keeps the
                    // name field and preview above this bar.
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .weight(1f)
                            .pressScale(backInteraction),
                        interactionSource = backInteraction,
                    ) { Text("Back") }
                    Button(
                        onClick = { onConfirm(chosenName.trim().ifEmpty { fallbackName }) },
                        modifier = Modifier
                            .weight(1f)
                            .pressScale(confirmInteraction),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = confirmContainer,
                            contentColor = confirmContent,
                        ),
                        interactionSource = confirmInteraction,
                    ) { Text(confirmLabel) }
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            AnimatedVisibility(
                visibleState = fieldEntrance,
                enter = fadeIn(tween(durationMillis = 180)) + scaleIn(
                    initialScale = 0.98f,
                    animationSpec = tween(
                        durationMillis = 200,
                        easing = FastOutSlowInEasing,
                    ),
                ),
            ) {
                OutlinedTextField(
                    value = chosenName,
                    onValueChange = { chosenName = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { nameFocused = it.isFocused },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    label = { Text("Name") },
                    supportingText = {
                        Text("Leave blank to use \"$fallbackName\".")
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = nameBorder,
                        unfocusedBorderColor = nameBorder,
                    ),
                )
            }
            Spacer(Modifier.height(10.dp))
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                PreviewGaugeSurface(
                    gaugeJson = gaugeJson,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
