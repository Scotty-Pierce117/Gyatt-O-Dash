package dev.gyattodash.app.ui

import dev.gyattodash.app.Diag
import dev.gyattodash.app.FirstPaintGate

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File

/**
 * The gauge surface: `gauge-core` running in a WebView, one canvas per instance.
 *
 * The bundle is *served* rather than injected as a JS string: `evaluateJavascript`
 * with a 350 KB JSON literal is slow and escapes badly, so the page fetches
 * `/bundle.gdash` and this client answers it.
 *
 * Everything the page needs to reach the engine lives under `WebViewAssetLoader`
 * (`https://appassets.androidplatform.net`), which is the only origin where
 * workers and modules behave — `file://` does not.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GaugeSurface(
    modifier: Modifier,
    bundleJson: String,
    /** The entry's page-frame aspect (ADR 0005); the host lays the page out at it. */
    frameAspect: Double,
    testSignalOn: Boolean,
    onLoaded: () -> Unit,
    onError: (String) -> Unit,
    onShowChrome: () -> Unit = {},
    onViewReady: (WebView) -> Unit = {},
    dashJson: String = "{}",
    /**
     * The buffered session's gauge documents (issue #62). Empty means the
     * bundle's own gauges are the truth; a restore, undo/redo or a reset-all
     * replaces the whole set so a rebuild starts from the buffer.
     */
    gaugesJson: List<String> = emptyList(),
    /** In-flight drag rects for the geometry-only preview seam; "" is idle. */
    layoutPreview: String = "",
    editMode: Boolean = false,
    /** The top system inset in CSS pixels (issue #67): Android's gesture zone. */
    safeInsetTop: Float = 0f,
    onInstances: (String) -> Unit = {},
    onFrame: (String) -> Unit = {},
    /** Fired once when the host reports its first painted dashboard frame. */
    onFirstPaint: () -> Unit = {},
) {
    val latestBundle = rememberUpdatedState(bundleJson)
    val latestLoaded = rememberUpdatedState(onLoaded)
    val latestError = rememberUpdatedState(onError)
    val latestShowChrome = rememberUpdatedState(onShowChrome)
    val latestFirstPaint = rememberUpdatedState(onFirstPaint)
    val latestAspect = rememberUpdatedState(frameAspect)
    val latestTestSignal = rememberUpdatedState(testSignalOn)
    val latestDash = rememberUpdatedState(dashJson)
    val latestGauges = rememberUpdatedState(gaugesJson)
    val latestEditMode = rememberUpdatedState(editMode)
    val latestInstances = rememberUpdatedState(onInstances)
    val latestFrame = rememberUpdatedState(onFrame)
    val latestSafeInsetTop = rememberUpdatedState(safeInsetTop)
    val webViewRef = remember { mutableStateOf<WebView?>(null) }
    val backgroundArgb = MaterialTheme.colorScheme.background.toArgb()

    // The page is transparent so the WebView's own colour (the resolved theme
    // background) shows through; keep it in step when dynamic colour changes.
    LaunchedEffect(backgroundArgb) {
        webViewRef.value?.setBackgroundColor(backgroundArgb)
    }

    // The frame aspect is parsed once, in Kotlin, and pushed: the viewer and
    // the edit overlay then share one mapping (ADR 0005).
    LaunchedEffect(frameAspect) {
        webViewRef.value?.evaluateJavascript(
            "window.GyattHost && GyattHost.setAspect($frameAspect)",
            null,
        )
    }

    // The test-signal toggle is session state, pushed the same way.
    LaunchedEffect(testSignalOn) {
        webViewRef.value?.evaluateJavascript(
            "window.GyattHost && GyattHost.setTestSignal($testSignalOn)",
            null,
        )
    }

    // Edits are live: a dash document is pushed as the document the host lays
    // out from — there is no patch layer. During a buffered edit session the
    // pushed text is the session's buffer, not `dash.json` (issue #62).
    LaunchedEffect(dashJson) {
        webViewRef.value?.setDash(dashJson)
    }

    // The rest of the buffer: a restore, undo/redo or reset-all can move every
    // gauge document at once, and the bundle the page fetched carries only the
    // committed ones. Pushed after the dash so a rebuild sees both.
    LaunchedEffect(gaugesJson) {
        if (gaugesJson.isEmpty()) return@LaunchedEffect
        webViewRef.value?.setGauges(gaugesJson)
    }

    // A drag preview is geometry only. The document — with its background
    // asset — is not read, re-serialised or pushed per touch move: the host
    // repositions the boxes it already built.
    LaunchedEffect(layoutPreview) {
        if (layoutPreview.isEmpty()) return@LaunchedEffect
        webViewRef.value?.evaluateJavascript(
            "window.GyattHost && GyattHost.setLayouts(${JSONObject.quote(layoutPreview)})",
            null,
        )
    }

    LaunchedEffect(editMode) {
        webViewRef.value?.evaluateJavascript(
            "window.GyattHost && GyattHost.setEditMode($editMode)",
            null,
        )
    }

    // The gesture zones (issue #67): the top system inset is Android's, the
    // canvas below it reveals app chrome. Pushed on change like the aspect.
    LaunchedEffect(safeInsetTop) {
        webViewRef.value?.evaluateJavascript(
            "window.GyattHost && GyattHost.setSafeInset(${safeInsetCss(safeInsetTop)})",
            null,
        )
    }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            val assetLoader = WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
                .build()

            WebView(context).apply {
                setBackgroundColor(backgroundArgb)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // A local file is the one thing this page never needs to touch.
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.mediaPlaybackRequiresUserGesture = false
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                overScrollMode = WebView.OVER_SCROLL_NEVER

                addJavascriptInterface(
                    object {
                        @JavascriptInterface
                        fun loaded(pages: Int) {
                            this@apply.post {
                                // The gauge documents first: a restored buffer or
                                // a fresh add can name a gauge the fetched bundle
                                // does not carry yet, and its instance must find
                                // it when the dash is laid out (issue #65).
                                if (latestGauges.value.isNotEmpty()) {
                                    webViewRef.value?.setGauges(latestGauges.value)
                                }
                                webViewRef.value?.setDash(latestDash.value)
                                webViewRef.value?.evaluateJavascript(
                                    "window.GyattHost && GyattHost.setEditMode(${latestEditMode.value})",
                                    null,
                                )
                                webViewRef.value?.evaluateJavascript(
                                    "window.GyattHost && GyattHost.setAspect(${latestAspect.value})",
                                    null,
                                )
                                webViewRef.value?.evaluateJavascript(
                                    "window.GyattHost && GyattHost.setTestSignal(${latestTestSignal.value})",
                                    null,
                                )
                                webViewRef.value?.evaluateJavascript(
                                    "window.GyattHost && GyattHost.setSafeInset(${safeInsetCss(latestSafeInsetTop.value)})",
                                    null,
                                )
                                latestLoaded.value()
                            }
                        }

                        @JavascriptInterface
                        fun instances(json: String) {
                            this@apply.post { latestInstances.value(json) }
                        }

                        @JavascriptInterface
                        fun frame(json: String) {
                            this@apply.post { latestFrame.value(json) }
                        }

                        @JavascriptInterface
                        fun report(message: String) {
                            Diag.event("js", message)
                            when {
                                // Warnings (a missing optional asset, a fallback)
                                // belong in the log, not in a strip that covers
                                // the dash; errors stay on screen, as before.
                                message.startsWith("warning:") -> Unit
                                // Lifecycle/first-paint reports reveal the
                                // dashboard surface; they are not errors.
                                message.startsWith("info:") -> {
                                    if (message.trim().endsWith(FirstPaintGate.FIRST_PAINT_TOKEN)) {
                                        this@apply.post { latestFirstPaint.value() }
                                    }
                                }
                                else -> this@apply.post { latestError.value(message) }
                            }
                        }

                        @JavascriptInterface
                        fun showChrome() {
                            this@apply.post { latestShowChrome.value() }
                        }
                    },
                    "GyattBridge",
                )

                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? {
                        if (request.url.path?.endsWith("/bundle.gdash") == true) {
                            return WebResourceResponse(
                                "application/json",
                                "utf-8",
                                ByteArrayInputStream(latestBundle.value.toByteArray()),
                            )
                        }
                        return assetLoader.shouldInterceptRequest(request.url)
                    }
                }

                loadUrl("https://appassets.androidplatform.net/assets/host.html")
                webViewRef.value = this
                onViewReady(this)
            }
        },
    )

    // Every open/Back round trip leaves composition with its own WebView, so
    // the view is torn down here: an undestroyed one strands its Chromium
    // renderer and JS bridge for the life of the process. The bridge object is
    // only reachable from the WebView, so destroying it releases both.
    DisposableEffect(Unit) {
        onDispose {
            webViewRef.value?.let { view ->
                (view.parent as? ViewGroup)?.removeView(view)
                view.removeAllViews()
                view.destroy()
            }
            webViewRef.value = null
        }
    }
}

/** A finite, non-negative CSS-pixel inset (issue #67); unusable values mean none. */
private fun safeInsetCss(top: Float): Float = if (top.isFinite() && top > 0f) top else 0f

/** The dash document is an object literal the host lays out from directly. */
private fun WebView.setDash(json: String) {
    // Pushed on load and on commit only. It can carry a multi-megabyte
    // background asset, so a drag preview never goes through here (see
    // GyattHost.setLayouts); a plain literal is still fine at commit rate.
    evaluateJavascript(
        "window.GyattHost && GyattHost.setDash(${JSONObject.quote(json)})",
        null,
    )
}

/**
 * The session's gauge documents, one `setGauges` push (issue #62). The host
 * replaces the bundle's gauge of each id and appends a new one (issue #65),
 * then rebuilds only if a binding fact moved, so a whole-buffer push is safe
 * and cheap when nothing changed.
 */
private fun WebView.setGauges(texts: List<String>) {
    if (texts.isEmpty()) return
    val array = "[" + texts.joinToString(",") + "]"
    evaluateJavascript(
        "window.GyattHost && GyattHost.setGauges(${JSONObject.quote(array)})",
        null,
    )
}

/**
 * Captures the current surface into [target] as a PNG.
 *
 * Runs the WebView's software draw, so it must be called on the UI thread with
 * the view attached and laid out. Returns false when the view has no size yet.
 */
fun captureThumbnail(webView: WebView, target: File, width: Int = 640): Boolean {
    if (webView.width <= 0 || webView.height <= 0) return false
    val height = (width * webView.height / webView.width.toFloat()).toInt().coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.scale(width / webView.width.toFloat(), height / webView.height.toFloat())
    webView.draw(canvas)

    return try {
        target.parentFile?.mkdirs()
        target.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 90, out) }
        true
    } catch (e: Exception) {
        false
    } finally {
        bitmap.recycle()
    }
}

