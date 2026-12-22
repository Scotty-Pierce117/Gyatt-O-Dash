package dev.gyattodash.app

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import java.io.ByteArrayInputStream
import kotlinx.coroutines.delay

/**
 * The bridge report `preview.js` sends once the page has built its host and
 * installed `window.PreviewControls` (the opt-in `?controls=1` protocol). The
 * Compose controls stay disabled until this handshake arrives after each mount
 * or reload, then reset to the page's playing state.
 */
internal const val PREVIEW_CONTROLS_READY_REPORT = "controls: ready"

/**
 * Quiet period before a changed preview document reloads the mount: rapid
 * edits (per-keystroke analog field writes) coalesce into one reload instead
 * of aborting each other's fetch and flickering the preview.
 */
internal const val PREVIEW_RELOAD_SETTLE_MS = 150L

/**
 * Sends the opt-in test-signal control commands to the preview page's
 * `window.PreviewControls` protocol. The parent keeps one link per preview
 * pane; [PreviewGaugeSurface] attaches/detaches the WebView with it.
 */
internal class PreviewControlLink {
    private var webView: WebView? = null

    fun attach(view: WebView) {
        webView = view
    }

    fun detach(view: WebView?) {
        if (webView === view) webView = null
    }

    fun send(action: PreviewControlAction) {
        val view = webView ?: return
        view.evaluateJavascript(
            "window.PreviewControls && window.PreviewControls.${action.wire}()",
            null,
        )
    }
}

/**
 * The JS bridge both preview surfaces install as `PreviewBridge` (issues #68,
 * #71). Every mount lifecycle line goes to Diag under the `preview` tag; when
 * the mount reports a stalled stage, the WebView's own measured Android pixels
 * are logged beside it, so one diagnostics.log line names both layers: the
 * page's `#stage`/`#gauge` sizes from JS and the WebView's measured px from
 * Android. [onReport] feeds the first-paint gate ([FirstPaintGate]) on the main
 * thread; the raw report line is kept unchanged for diagnostics.
 */
internal class PreviewBridge(
    private val webView: WebView,
    private val onReport: (String) -> Unit = {},
) {
    @JavascriptInterface
    fun report(message: String) {
        Diag.event("preview", message)
        if (message.startsWith("error:") && message.contains("nothing can paint")) {
            Diag.event("preview", "webview ${webView.width}x${webView.height} px")
        }
        webView.post { onReport(message) }
    }
}

/**
 * Themed loading placeholder for gauge and dashboard preview surfaces
 * (Spec #93 black-flash fix). Shown over the mount until the asset reports
 * `info: first-painted`, so the surface is never an empty dark pane while
 * fonts and the host load.
 */
@Composable
internal fun PreviewLoadingPlaceholder(
    modifier: Modifier = Modifier,
    label: String = "Loading preview…",
    background: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.background,
) {
    Box(
        modifier = modifier.background(background),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                strokeWidth = 3.dp,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Themed failure surface for a preview mount whose first frame failed. */
@Composable
internal fun PreviewErrorPlaceholder(
    message: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Loads the shared preview mount once its WebView is attached and measured
 * (issue #71).
 *
 * A WebView created mid-interaction (the palette window creates its pane on
 * the row tap that selects the first gauge) can be laid out at 0x0 when
 * `loadUrl` runs inside the AndroidView factory; the page's stage then
 * measures zero and the engine paints into an empty canvas. This gate defers
 * the load until the view is attached to a window and has a non-zero size,
 * and reloads the same mount once it has loaded for a newly selected gauge.
 */
internal class PreviewPageLoader(
    private val view: WebView,
    private val url: String = PREVIEW_URL,
) {
    private var loaded = false
    private var pending = false
    private var disposed = false
    private val layoutListener =
        View.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            if (right - left > 0 && bottom - top > 0) maybeLoad()
        }
    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = maybeLoad()
        override fun onViewDetachedFromWindow(v: View) {}
    }

    /** Request the first load, deferred until attached and measured if needed. */
    fun start() {
        if (disposed || loaded || pending) return
        pending = true
        view.addOnLayoutChangeListener(layoutListener)
        view.addOnAttachStateChangeListener(attachListener)
        maybeLoad()
    }

    /** Reload the mount for a changed gauge, through the same attach-aware gate. */
    fun reload() {
        if (disposed) return
        if (loaded) {
            view.loadUrl(url)
        } else {
            start()
        }
    }

    private fun maybeLoad() {
        if (disposed || loaded || !pending) return
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return
        loaded = true
        pending = false
        view.removeOnLayoutChangeListener(layoutListener)
        view.removeOnAttachStateChangeListener(attachListener)
        view.loadUrl(url)
    }

    fun dispose() {
        disposed = true
        pending = false
        view.removeOnLayoutChangeListener(layoutListener)
        view.removeOnAttachStateChangeListener(attachListener)
    }
}

/**
 * The one preview-gauge WebView mount shared by the **preview window** and the
 * palette window's right pane. It intercepts `/preview-gauge.ltgauge` from
 * [gaugeJson] and defers the load through [PreviewPageLoader] until the view
 * is attached and measured. [reloadOnChange] reloads when the caller swaps the
 * selected gauge; the preview Activity holds one gauge for its lifetime.
 *
 * The WebView and page use theme surface tokens instead of pure black, and a
 * themed loading placeholder covers the mount until `preview.js` reports its
 * first painted frame (Spec #93).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun PreviewGaugeSurface(
    gaugeJson: String,
    modifier: Modifier,
    reloadOnChange: Boolean = false,
    /** Opt-in `?controls=1` protocol for the gauge editor's live preview. */
    testSignalControls: Boolean = false,
    /** Opt-in `?group=1` group-override payload protocol for the live preview. */
    groupOverrides: Boolean = false,
    /** Optional engine-shaped group JSON served at `/preview-group.json`; null serves `null`. */
    previewGroupJson: String? = null,
    /** Commands Play/Pause, Restart and Step to the opt-in control protocol. */
    controlLink: PreviewControlLink? = null,
    /** Called when the preview WebView mounts/recreates or reloads starts: await controls readiness. */
    onControlsReset: (() -> Unit)? = null,
    /** Called when the latest page reports [PREVIEW_CONTROLS_READY_REPORT]. */
    onControlsReady: (() -> Unit)? = null,
) {
    val latestGauge = rememberUpdatedState(gaugeJson)
    val latestGroup = rememberUpdatedState(previewGroupJson)
    val latestOnControlsReset = rememberUpdatedState(onControlsReset)
    val latestOnControlsReady = rememberUpdatedState(onControlsReady)
    val webViewRef = remember { mutableStateOf<WebView?>(null) }
    val loaderRef = remember { mutableStateOf<PreviewPageLoader?>(null) }
    var loadedGauge by remember { mutableStateOf(gaugeJson) }
    var loadedGroup by remember { mutableStateOf(previewGroupJson) }
    val paintState = remember { mutableStateOf(FirstPaintGate.initial()) }
    val background = MaterialTheme.colorScheme.surfaceContainerLowest
    val backgroundArgb = background.toArgb()
    val mountUrl = remember(testSignalControls, groupOverrides) {
        previewMountUrl(testSignalControls, groupOverrides)
    }

    // A recreated WebView starts a fresh loading cycle; wait for its
    // controls-ready handshake before accepting taps.
    LaunchedEffect(webViewRef.value) {
        if (webViewRef.value != null) latestOnControlsReset.value?.invoke()
    }

    LaunchedEffect(backgroundArgb) {
        webViewRef.value?.setBackgroundColor(backgroundArgb)
    }

    Box(modifier = modifier.background(background)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                val assetLoader = WebViewAssetLoader.Builder()
                    .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
                    .build()

                WebView(context).apply {
                    setBackgroundColor(backgroundArgb)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mediaPlaybackRequiresUserGesture = false
                    isVerticalScrollBarEnabled = false
                    isHorizontalScrollBarEnabled = false
                    overScrollMode = WebView.OVER_SCROLL_NEVER

                    addJavascriptInterface(
                        PreviewBridge(this) { message ->
                            paintState.value = FirstPaintGate.onBridgeMessage(
                                paintState.value,
                                message,
                            )
                            if (message.trim() == PREVIEW_CONTROLS_READY_REPORT) {
                                latestOnControlsReady.value?.invoke()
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
                                    ByteArrayInputStream(
                                        latestGauge.value.toByteArray(Charsets.UTF_8),
                                    ),
                                )
                            }
                            if (request.url.path?.endsWith("/preview-group.json") == true) {
                                return WebResourceResponse(
                                    "application/json",
                                    "utf-8",
                                    ByteArrayInputStream(
                                        (latestGroup.value ?: "null").toByteArray(Charsets.UTF_8),
                                    ),
                                )
                            }
                            return assetLoader.shouldInterceptRequest(request.url)
                        }
                    }

                    // The load is gated on attach + a non-zero measured layout
                    // (PreviewPageLoader): a WebView created on a row tap can be
                    // laid out at 0x0 if loadUrl runs inside this factory (#71).
                    webViewRef.value = this
                    controlLink?.attach(this)
                    loaderRef.value = PreviewPageLoader(this, mountUrl).also { it.start() }
                }
            },
        )

        val paint = paintState.value
        if (paint.showLoading) {
            PreviewLoadingPlaceholder(Modifier.fillMaxSize(), background = background)
        } else {
            paint.error?.let { error ->
                PreviewErrorPlaceholder(error, Modifier.fillMaxSize())
            }
        }
    }

    if (reloadOnChange) {
        // A changed working document or group override payload reloads the
        // same mount so preview.js fetches the new documents and restarts its
        // sweep; the deferred gate already serves the latest values before the
        // first load. Rapid changes wait for the quiet period so only the last
        // document reloads; taps wait for the reloaded page's controls-ready
        // handshake, which resets the Compose UI to its playing state.
        LaunchedEffect(gaugeJson, previewGroupJson) {
            if (gaugeJson == loadedGauge && previewGroupJson == loadedGroup) return@LaunchedEffect
            delay(PREVIEW_RELOAD_SETTLE_MS)
            if (gaugeJson == loadedGauge && previewGroupJson == loadedGroup) return@LaunchedEffect
            loadedGauge = gaugeJson
            loadedGroup = previewGroupJson
            paintState.value = FirstPaintGate.initial()
            loaderRef.value?.reload()
            latestOnControlsReset.value?.invoke()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            loaderRef.value?.dispose()
            loaderRef.value = null
            webViewRef.value?.let { view ->
                controlLink?.detach(view)
                (view.parent as? ViewGroup)?.removeView(view)
                view.removeAllViews()
                view.destroy()
            }
            webViewRef.value = null
        }
    }
}
