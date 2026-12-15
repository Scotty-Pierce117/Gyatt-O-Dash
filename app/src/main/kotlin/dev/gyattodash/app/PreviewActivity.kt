package dev.gyattodash.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.ByteArrayInputStream

/**
 * The **preview** window (issue #68 re-scope, item 3): a dedicated Activity
 * with its own window, not a Compose dialog. It renders ONE gauge document
 * through the vendored engine on a JS-side synthetic sweep so motion, zone
 * colours and threshold transitions are visible before committing.
 *
 * **Reuse seam.** The palette passes a gauge document and a completion
 * contract: the caller supplies the confirm button's label and action id
 * ([EXTRA_CONFIRM_LABEL], [EXTRA_ACTION]). The window itself performs no
 * placement or write; it only reports `RESULT_OK` plus the returned action id
 * (or `RESULT_CANCELED` on Back). The palette uses label "Place" and action
 * [ACTION_PLACE] and runs the existing add-through-session path on RESULT_OK.
 * A later ticket's model-authored-gauge accept step opens this same window
 * with label "Add to library" and its own action id, and interprets the result
 * its own way without changing this Activity.
 */
class PreviewActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val gaugeJson = intent.getStringExtra(EXTRA_GAUGE_JSON)
        if (gaugeJson.isNullOrBlank()) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        val confirmLabel = intent.getStringExtra(EXTRA_CONFIRM_LABEL)
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_CONFIRM_LABEL
        val action = intent.getStringExtra(EXTRA_ACTION)
            ?.takeIf { it.isNotBlank() }
            ?: ACTION_PLACE
        val gaugeName = runCatching {
            JSONObject(gaugeJson).optString("name")
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Gauge preview"

        setContent {
            GyattTheme(dynamicColor = false) {
                PreviewScreen(
                    gaugeJson = gaugeJson,
                    gaugeName = gaugeName,
                    confirmLabel = confirmLabel,
                    onConfirm = {
                        setResult(
                            Activity.RESULT_OK,
                            Intent().putExtra(EXTRA_ACTION, action),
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

        /** The palette's confirm action: place the previewed gauge through the session. */
        const val ACTION_PLACE = "place"

        /** Default confirm label when a caller supplies none. */
        const val DEFAULT_CONFIRM_LABEL = "Place"

        /** Build the preview window's intent: document + completion contract. */
        fun intent(
            context: Context,
            gaugeJson: String,
            confirmLabel: String = DEFAULT_CONFIRM_LABEL,
            action: String = ACTION_PLACE,
        ): Intent = Intent(context, PreviewActivity::class.java)
            .putExtra(EXTRA_GAUGE_JSON, gaugeJson)
            .putExtra(EXTRA_CONFIRM_LABEL, confirmLabel)
            .putExtra(EXTRA_ACTION, action)
    }
}

@Composable
private fun PreviewScreen(
    gaugeJson: String,
    gaugeName: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
) {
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
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            PreviewSurface(gaugeJson = gaugeJson, modifier = Modifier.fillMaxSize())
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
            Button(onClick = onConfirm) { Text(confirmLabel) }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PreviewSurface(gaugeJson: String, modifier: Modifier) {
    val latestGauge = rememberUpdatedState(gaugeJson)
    val webViewRef = remember { mutableStateOf<WebView?>(null) }
    val loaderRef = remember { mutableStateOf<PreviewPageLoader?>(null) }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            val assetLoader = WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
                .build()

            WebView(context).apply {
                setBackgroundColor(AndroidColor.BLACK)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.mediaPlaybackRequiresUserGesture = false
                setVScrollingEnabledSafe(false)
                overScrollMode = WebView.OVER_SCROLL_NEVER

                addJavascriptInterface(
                    object {
                        @JavascriptInterface
                        fun report(message: String) {
                            Diag.event("preview", message)
                        }
                    },
                    "PreviewBridge",
                )

                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? {
                        if (request.url.path?.endsWith("/preview-gauge.ltgauge") == true) {
                            return WebResourceResponse(
                                "application/json",
                                "utf-8",
                                ByteArrayInputStream(latestGauge.value.toByteArray(Charsets.UTF_8)),
                            )
                        }
                        return assetLoader.shouldInterceptRequest(request.url)
                    }
                }

                // Attach + layout gated load, the same rule as the palette
                // window's pane (PreviewPageLoader, issue #71).
                webViewRef.value = this
                loaderRef.value = PreviewPageLoader(this).also { it.start() }
            }
        },
    )

    DisposableEffect(Unit) {
        onDispose {
            loaderRef.value?.dispose()
            loaderRef.value = null
            webViewRef.value?.let { view ->
                (view.parent as? ViewGroup)?.removeView(view)
                view.removeAllViews()
                view.destroy()
            }
            webViewRef.value = null
        }
    }
}

private fun WebView.setVScrollingEnabledSafe(enabled: Boolean) {
    isVerticalScrollBarEnabled = enabled
    isHorizontalScrollBarEnabled = enabled
}
