package dev.gyattodash.app

import android.os.Bundle
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.content.FileProvider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = LibraryStore(this)
        setContent {
            GyattTheme {
                App(store = store, activity = this)
            }
        }
    }
}

@Composable
fun GyattTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF7CFFB2),
            onPrimary = Color(0xFF00210F),
            primaryContainer = Color(0xFF12351F),
            onPrimaryContainer = Color(0xFFB8FFD0),
            background = Color(0xFF070A07),
            onBackground = Color(0xFFD8E8DC),
            surface = Color(0xFF101610),
            onSurface = Color(0xFFD8E8DC),
            surfaceVariant = Color(0xFF1A231B),
            onSurfaceVariant = Color(0xFF9FB3A3),
            error = Color(0xFFFF8A80),
        ),
        content = content,
    )
}

@Composable
fun App(store: LibraryStore, activity: ComponentActivity) {
    var entries by remember { mutableStateOf(store.entries()) }
    var openId by rememberSaveable { mutableStateOf(store.lastUsed()?.id) }
    val context = LocalContext.current
    // A crash in the car has no adb: show the previous one until dismissed.
    var message by remember {
        mutableStateOf(
            CrashLog.read(context)?.let { report ->
                "The last run crashed:\n" + report.lineSequence().take(6).joinToString("\n")
            },
        )
    }
    val scope = rememberCoroutineScope()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) { store.import(uri, context.contentResolver) }
            entries = store.entries()
            message = when (result) {
                is ImportResult.Ok ->
                    if (result.replaced) "Updated \"${result.entry.name}\"." else "Imported \"${result.entry.name}\"."
                is ImportResult.Failed -> result.message
            }
        }
    }

    val open = openId?.let { id -> entries.firstOrNull { it.id == id } }

    if (open == null) {
        LibraryScreen(
            entries = entries,
            message = message,
            thumbnailFor = { id -> store.thumbnail(id) },
            onDismissMessage = {
                message = null
                CrashLog.clear(context)
            },
            onImport = { picker.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*")) },
            onOpen = { entry ->
                openId = entry.id
                scope.launch(Dispatchers.IO) { store.markOpened(entry.id) }
            },
            onShareLog = {
                val file = Diag.file(context)
                if (!file.isFile || file.length() == 0L) {
                    message = "No diagnostics yet — connect once, then share."
                } else {
                    runCatching {
                        val uri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.files",
                            file,
                        )
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, "Gyatt-O-Dash diagnostics")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(send, "Send diagnostics"))
                    }.onFailure { message = "Could not share the log: ${it.message}" }
                }
            },
        )
    } else {
        DashboardScreen(
            entry = open,
            bundle = remember(open.id) { store.load(open) },
            bundleJson = remember(open.id) { store.bundleText(open.id) },
            store = store,
            onBack = {
                openId = null
                // The surface may have cached a thumbnail while it was open.
                entries = store.entries()
            },
            onOrientation = { orientation ->
                entries = entries.map { if (it.id == open.id) it.copy(orientation = orientation) else it }
                scope.launch(Dispatchers.IO) { store.setOrientation(open.id, orientation) }
            },
            onScale = { scale ->
                entries = entries.map { if (it.id == open.id) it.copy(scale = scale) else it }
                scope.launch(Dispatchers.IO) { store.setScale(open.id, scale) }
            },
        )
    }

    // Orientation is a property of the dashboard being viewed, not of the app.
    LaunchedEffect(open?.id, open?.orientation) {
        activity.requestedOrientation = when (open?.orientation) {
            "landscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}
