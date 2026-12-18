package dev.gyattodash.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.WebViewAssetLoader
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Renders one library thumbnail from a composed bundle through the real host
 * page, offscreen and software-safe (issue #104).
 *
 * The WebView is a throwaway attached behind the activity's content with an
 * explicit software layer, laid out at the page's CSS size times density, so
 * `draw(Canvas)` captures a real, settled frame instead of the live
 * hardware-accelerated dashboard surface. The page is put into
 * `GyattHost.prepareThumbnail()`: page 0, normal viewer mode, test signal on
 * and a frozen representative sample; `info: thumbnail-ready` arrives only
 * after fonts and several rendered frames have settled. Every instance is
 * disposed after one capture.
 */
internal class LibraryThumbnailRenderer(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var host: FrameLayout? = null
    private var target: File? = null
    private var size: ThumbnailSize? = null
    private var layoutWidth = 0
    private var layoutHeight = 0
    private var callback: ((Boolean) -> Unit)? = null
    private var finished = false
    private var captureScheduled = false

    private val timeout = Runnable { finish(false) }
    private val encodeTimeout = Runnable { finish(false) }

    private fun clearTimers() {
        main.removeCallbacks(timeout)
        main.removeCallbacks(encodeTimeout)
    }

    fun render(
        bundleJson: String,
        aspect: Double,
        size: ThumbnailSize,
        backgroundArgb: Int,
        target: File,
        onDone: (Boolean) -> Unit,
    ) {
        cancel()
        this.finished = false
        this.callback = onDone
        this.target = target
        this.size = size
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        layoutWidth = (size.width * density).toInt().coerceAtLeast(1)
        layoutHeight = (size.height * density).toInt().coerceAtLeast(1)
        val view = createWebView(bundleJson, aspect, backgroundArgb)
        webView = view
        view.measure(
            View.MeasureSpec.makeMeasureSpec(layoutWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(layoutHeight, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, layoutWidth, layoutHeight)
        mountHidden(view)
        main.postDelayed(timeout, RENDER_TIMEOUT_MS)
        view.loadUrl(HOST_URL)
    }

    /** Abandons an in-flight render without invoking its callback. */
    fun cancel() {
        finished = true
        callback = null
        clearTimers()
        disposeView()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(
        bundleJson: String,
        aspect: Double,
        backgroundArgb: Int,
    ): WebView {
        val view = WebView(context)
        view.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        view.setBackgroundColor(backgroundArgb)
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.allowFileAccess = false
        view.settings.allowContentAccess = false
        view.settings.mediaPlaybackRequiresUserGesture = false
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        view.overScrollMode = WebView.OVER_SCROLL_NEVER
        view.isClickable = false
        view.isFocusable = false
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()

        view.addJavascriptInterface(
            object {
                @JavascriptInterface
                fun loaded(pages: Int) {
                    main.post { onLoaded(view, aspect) }
                }

                @JavascriptInterface
                fun report(message: String) {
                    main.post { onReport(view, message) }
                }

                @JavascriptInterface
                fun instances(json: String) = Unit

                @JavascriptInterface
                fun frame(json: String) = Unit

                @JavascriptInterface
                fun showChrome() = Unit
            },
            "GyattBridge",
        )

        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                web: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                if (request.url.path?.endsWith("/bundle.gdash") == true) {
                    return WebResourceResponse(
                        "application/json",
                        "utf-8",
                        ByteArrayInputStream(bundleJson.toByteArray(Charsets.UTF_8)),
                    )
                }
                return assetLoader.shouldInterceptRequest(request.url)
            }
        }
        return view
    }

    /**
     * A visible, laid-out WebView can only rasterize while attached to a
     * window. It sits at the bottom of the activity's content, underneath the
     * opaque Compose surface, so it never shows while it renders.
     */
    private fun mountHidden(view: WebView) {
        val content = context.findActivity()
            ?.findViewById<ViewGroup>(android.R.id.content)
            ?: return
        val container = FrameLayout(context)
        container.isClickable = false
        container.isFocusable = false
        container.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        container.addView(
            view,
            FrameLayout.LayoutParams(layoutWidth, layoutHeight),
        )
        runCatching {
            content.addView(
                container,
                0,
                FrameLayout.LayoutParams(layoutWidth, layoutHeight),
            )
        }
        host = container
    }

    private fun onLoaded(view: WebView, aspect: Double) {
        if (finished || view !== webView) return
        // The page is live: pin the entry's frame aspect and put the host into
        // its deterministic thumbnail pose (page 0, test signal on, still clock).
        view.evaluateJavascript(
            "window.GyattHost && GyattHost.setAspect($aspect) && GyattHost.prepareThumbnail()",
        ) { result ->
            if (!finished && view === webView && result != "true") finish(false)
        }
    }

    private fun onReport(view: WebView, message: String) {
        if (finished || view !== webView) return
        // Non-fatal host reports (a missing font falling back to the system
        // face, a broken optional asset) still paint a readable dashboard; the
        // ready token or the timeout decides the capture.
        if (message.startsWith("info:") &&
            message.trim().endsWith(THUMBNAIL_READY_TOKEN)
        ) {
            scheduleCapture(view)
        }
    }

    private fun scheduleCapture(view: WebView) {
        if (captureScheduled) return
        captureScheduled = true
        // Give the settled canvas one more vsync to reach the WebView's layer.
        main.postDelayed({
            if (!finished && view === webView) capture(view)
        }, CAPTURE_SETTLE_MS)
    }

    private fun capture(view: WebView) {
        val out = target
        val bitmapSize = size
        if (out == null || bitmapSize == null || layoutWidth <= 0 || layoutHeight <= 0) {
            finish(false)
            return
        }
        var frame: Bitmap? = null
        val drawn = try {
            val bitmap = Bitmap.createBitmap(
                bitmapSize.width,
                bitmapSize.height,
                Bitmap.Config.ARGB_8888,
            )
            frame = bitmap
            val canvas = Canvas(bitmap)
            canvas.scale(
                bitmapSize.width / layoutWidth.toFloat(),
                bitmapSize.height / layoutHeight.toFloat(),
            )
            view.draw(canvas)
            true
        } catch (e: Exception) {
            false
        }
        if (!drawn || frame == null) {
            runCatching { frame?.recycle() }
            finish(false)
            return
        }
        // The frame is captured; detach the software WebView before encoding so
        // its animation loop cannot keep drawing behind the home screen.
        disposeView()
        // Bound the off-view PNG encode so a stalled compress cannot hold the
        // coordinator's active ticket forever (issue #107).
        main.postDelayed(encodeTimeout, ENCODE_TIMEOUT_MS)
        val bitmap = frame
        Thread({
            val ok = try {
                out.parentFile?.mkdirs()
                out.outputStream().use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            } catch (e: Exception) {
                false
            } finally {
                runCatching { bitmap.recycle() }
            }
            main.post {
                main.removeCallbacks(encodeTimeout)
                if (finished) {
                    runCatching { out.delete() }
                } else {
                    finish(ok)
                }
            }
        }, "library-thumbnail-png").start()
    }

    private fun finish(ok: Boolean) {
        if (finished) return
        finished = true
        clearTimers()
        val done = callback
        callback = null
        disposeView()
        done?.invoke(ok)
    }

    private fun disposeView() {
        captureScheduled = false
        target = null
        size = null
        val view = webView
        webView = null
        val container = host
        host = null
        if (container != null) {
            runCatching { (container.parent as? ViewGroup)?.removeView(container) }
            runCatching { container.removeAllViews() }
        }
        if (view != null) {
            runCatching { view.stopLoading() }
            runCatching { (view.parent as? ViewGroup)?.removeView(view) }
            runCatching { view.removeAllViews() }
            runCatching { view.destroy() }
        }
    }

    private companion object {
        const val HOST_URL = "https://appassets.androidplatform.net/assets/host.html"
        const val RENDER_TIMEOUT_MS = 12_000L
        const val ENCODE_TIMEOUT_MS = 5_000L
        const val CAPTURE_SETTLE_MS = 80L
        const val THUMBNAIL_READY_TOKEN = "thumbnail-ready"
    }
}

private tailrec fun Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
