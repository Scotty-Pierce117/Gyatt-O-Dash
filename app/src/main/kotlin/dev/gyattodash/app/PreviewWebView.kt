package dev.gyattodash.app

import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView

internal const val PREVIEW_URL = "https://appassets.androidplatform.net/assets/preview.html"

/**
 * The JS bridge both preview surfaces install as `PreviewBridge` (issues #68,
 * #71). Every mount lifecycle line goes to Diag under the `preview` tag; when
 * the mount reports a stalled stage, the WebView's own measured Android pixels
 * are logged beside it, so one diagnostics.log line names both layers: the
 * page's `#stage`/`#gauge` sizes from JS and the WebView's measured px from
 * Android.
 */
internal class PreviewBridge(private val webView: WebView) {
    @JavascriptInterface
    fun report(message: String) {
        Diag.event("preview", message)
        if (message.startsWith("error:") && message.contains("nothing can paint")) {
            Diag.event("preview", "webview ${webView.width}x${webView.height} px")
        }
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
internal class PreviewPageLoader(private val view: WebView) {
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
            view.loadUrl(PREVIEW_URL)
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
        view.loadUrl(PREVIEW_URL)
    }

    fun dispose() {
        disposed = true
        pending = false
        view.removeOnLayoutChangeListener(layoutListener)
        view.removeOnAttachStateChangeListener(attachListener)
    }
}
