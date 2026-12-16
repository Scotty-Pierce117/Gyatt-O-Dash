package dev.gyattodash.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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

@Composable
private fun PreviewScreen(
    gaugeJson: String,
    gaugeName: String,
    confirmLabel: String,
    editableName: String,
    onConfirm: (String) -> Unit,
) {
    val fallbackName = editableName.ifBlank { gaugeName }
    var chosenName by remember(editableName) { mutableStateOf(fallbackName) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .padding(16.dp),
    ) {
        Text(gaugeName, style = MaterialTheme.typography.titleMedium, color = Color(0xFFE0E8E1))
        Text(
            "Test-signal preview — sweeps through the gauge's range.",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFBFC9C1),
        )
        OutlinedTextField(
            value = chosenName,
            onValueChange = { chosenName = it },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            singleLine = true,
            label = { Text("Name") },
            supportingText = {
                Text("Leave blank to use \"$fallbackName\".")
            },
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            PreviewGaugeSurface(gaugeJson = gaugeJson, modifier = Modifier.fillMaxSize())
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "Back cancels",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFBFC9C1),
            )
            Button(
                onClick = { onConfirm(chosenName.trim().ifEmpty { fallbackName }) },
            ) { Text(confirmLabel) }
        }
    }
}
