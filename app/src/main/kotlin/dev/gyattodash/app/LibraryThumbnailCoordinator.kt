package dev.gyattodash.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.util.concurrent.Executors

/**
 * Keeps the library's cached first-page thumbnails fresh (issue #104).
 *
 * Scanning and fingerprinting run on a background thread; a single renderer
 * WebView renders one ticket at a time on the main thread. A render is
 * committed only when the stored documents still match its fingerprint, so a
 * document change during a render cannot stamp a stale frame.
 */
internal class LibraryThumbnailCoordinator(
    private val context: Context,
    private val store: LibraryStore,
    private val onChanged: (String) -> Unit,
) {
    private data class PreparedThumbnail(
        val bundleJson: String,
        val aspect: Double,
    )

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { task ->
        Thread(task, "library-thumbnails").apply { isDaemon = true }
    }
    private val queue = ThumbnailRenderQueue()
    private val prepared = HashMap<String, PreparedThumbnail>()
    private var entries: List<LibraryEntry> = emptyList()
    private var backgroundArgb: Int = 0xFF121212.toInt()
    @Volatile
    private var disposed = false
    private var visible = false
    private var scanScheduled = false
    private var scanRunning = false
    private var rescanNeeded = false
    private var active: ThumbnailTicket? = null
    private var activeTemp: File? = null
    private var renderer: LibraryThumbnailRenderer? = null
    private val scanTask = Runnable {
        scanScheduled = false
        startScan()
    }

    /** Requests a fresh scan for [entries]; call on library visibility/entry changes. */
    fun refresh(entries: List<LibraryEntry>, backgroundArgb: Int) {
        if (disposed) return
        visible = true
        this.entries = entries
        this.backgroundArgb = backgroundArgb
        queue.clearFailures()
        if (scanRunning) {
            rescanNeeded = true
        } else {
            scheduleScan()
        }
    }

    /**
     * Stops rendering while the library is hidden or backgrounded: cancels the
     * active offscreen WebView and keeps pending tickets for the next [refresh]
     * instead of doing main-thread work offscreen (issue #107).
     */
    fun pause() {
        if (disposed || !visible) return
        visible = false
        main.removeCallbacks(scanTask)
        scanScheduled = false
        val ticket = active
        renderer?.cancel()
        renderer = null
        active = null
        activeTemp?.let { temp -> runCatching { temp.delete() } }
        activeTemp = null
        if (ticket != null) queue.finish(ticket, ThumbnailOutcome.Stale)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        visible = false
        main.removeCallbacksAndMessages(null)
        renderer?.cancel()
        renderer = null
        active = null
        activeTemp?.let { temp -> runCatching { temp.delete() } }
        activeTemp = null
        prepared.clear()
        // Let an already-submitted commit task run to clean up its temp file;
        // it observes [disposed] and skips publishing (issue #107).
        io.shutdown()
    }

    private fun scheduleScan() {
        if (disposed || !visible || scanScheduled || scanRunning) return
        scanScheduled = true
        main.postDelayed(scanTask, SCAN_DEBOUNCE_MS)
    }

    private fun startScan() {
        if (disposed || !visible) return
        val snapshot = entries
        scanRunning = true
        io.execute {
            val tickets = ArrayList<ThumbnailTicket>()
            val payloads = HashMap<String, PreparedThumbnail>()
            for (entry in snapshot) {
                val document = runCatching { store.thumbnailDocument(entry) }.getOrNull() ?: continue
                val decision = ThumbnailRules.decision(
                    document.fingerprint,
                    store.thumbFile(entry.id).isFile,
                    store.thumbnailStamp(entry.id),
                )
                if (decision is ThumbnailDecision.Render) {
                    tickets.add(ThumbnailTicket(entry.id, document.fingerprint))
                    payloads[entry.id] = PreparedThumbnail(document.bundleJson, document.aspect)
                }
            }
            main.post {
                scanRunning = false
                if (disposed) return@post
                prepared.clear()
                prepared.putAll(payloads)
                queue.sync(tickets)
                if (rescanNeeded) {
                    rescanNeeded = false
                    scheduleScan()
                }
                startNext()
            }
        }
    }

    private fun startNext() {
        if (disposed || !visible || active != null) return
        val ticket = queue.take() ?: return
        val payload = prepared[ticket.id]
        if (payload == null) {
            queue.finish(ticket, ThumbnailOutcome.Failed)
            startNext()
            return
        }
        val temp = try {
            File.createTempFile("lib-thumb-", ".png", context.cacheDir)
        } catch (e: Exception) {
            null
        }
        if (temp == null) {
            queue.finish(ticket, ThumbnailOutcome.Failed)
            startNext()
            return
        }
        active = ticket
        activeTemp = temp
        val view = LibraryThumbnailRenderer(context)
        renderer = view
        val size = ThumbnailRules.sizeFor(payload.aspect)
        view.render(payload.bundleJson, payload.aspect, size, backgroundArgb, temp) { ok ->
            main.post { onRendered(ticket, temp, ok) }
        }
    }

    private fun onRendered(ticket: ThumbnailTicket, temp: File, ok: Boolean) {
        if (activeTemp == temp) activeTemp = null
        if (disposed) {
            runCatching { temp.delete() }
            return
        }
        renderer?.cancel()
        renderer = null
        if (active != ticket) {
            runCatching { temp.delete() }
            return
        }
        active = null
        if (!ok) {
            runCatching { temp.delete() }
            queue.finish(ticket, ThumbnailOutcome.Failed)
            startNext()
            return
        }
        try {
            io.execute {
                val committed = if (disposed) {
                    false
                } else {
                    runCatching {
                        store.commitThumbnail(ticket.id, ticket.fingerprint, temp)
                    }.getOrDefault(false)
                }
                // Delete on the worker, so a disposed coordinator's removed
                // main callbacks cannot abandon the temp file (issue #107).
                runCatching { temp.delete() }
                if (disposed) return@execute
                main.post {
                    if (disposed) return@post
                    if (committed) {
                        queue.finish(ticket, ThumbnailOutcome.Written)
                        onChanged(ticket.id)
                        startNext()
                    } else {
                        queue.finish(ticket, ThumbnailOutcome.Stale)
                        rescanNeeded = true
                        scheduleScan()
                    }
                }
            }
        } catch (e: Exception) {
            runCatching { temp.delete() }
            if (!disposed) {
                queue.finish(ticket, ThumbnailOutcome.Failed)
                startNext()
            }
        }
    }

    private companion object {
        const val SCAN_DEBOUNCE_MS = 80L
    }
}

/**
 * Wires the coordinator into the main activity's composition: refreshes when
 * the library entries or its visibility change and disposes the renderer with
 * the composition.
 */
@Composable
internal fun LibraryThumbnailEffects(
    store: LibraryStore,
    entries: List<LibraryEntry>,
    visible: Boolean,
    backgroundArgb: Int,
    onChanged: (String) -> Unit,
) {
    val context = LocalContext.current
    val latestChanged = rememberUpdatedState(onChanged)
    val coordinator = remember(context, store) {
        LibraryThumbnailCoordinator(context, store) { id -> latestChanged.value(id) }
    }
    DisposableEffect(coordinator) {
        onDispose { coordinator.dispose() }
    }
    LaunchedEffect(coordinator, entries, visible, backgroundArgb) {
        if (visible) {
            coordinator.refresh(entries, backgroundArgb)
        } else {
            coordinator.pause()
        }
    }
}
