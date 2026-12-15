package dev.gyattodash.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.UrlConnectionTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * **In-app authoring** (issue #69 re-scope): a dedicated Activity/window (the
 * PreviewActivity precedent, not a popup/dialog) for the chat conversation.
 * The **authoring skill** is the lead/system prompt; the user's configured
 * provider answers one gauge at a time; the reply is extracted defensively,
 * validated through the exact paste reader ([GaugeLibrary.validateText]), and
 * on success opened in the **preview window** with confirm label "Add to
 * library" and the action id [AuthoringChat.PREVIEW_ACTION_ADD_TO_LIBRARY].
 *
 * Only `RESULT_OK` from the preview with that matching action writes the
 * candidate into Your gauges, through the existing library import path
 * ([LibraryStore.importPaletteGaugeText]). Back/cancel writes nothing. Network
 * calls run on `Dispatchers.IO`; the API key is read from the encrypted store
 * only to build the provider request and is never logged or displayed.
 */
class AuthoringActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val skill = AuthoringPack.read(this)
        setContent {
            GyattTheme(dynamicColor = false) {
                if (skill == null) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            "The authoring skill could not be read.",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.size(12.dp))
                        Button(onClick = { finish() }) { Text("Back") }
                    }
                } else {
                    AuthoringScreen(skillPrompt = skill, onClose = { finish() })
                }
            }
        }
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, AuthoringActivity::class.java)
    }
}

private enum class Speaker { USER, ASSISTANT, NOTICE }

private data class ChatLine(val speaker: Speaker, val text: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AuthoringScreen(skillPrompt: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val chat = remember(skillPrompt) {
        AuthoringChat(
            configStore = EncryptedAuthoringConfigStore(context.applicationContext),
            skillPrompt = skillPrompt,
            transport = UrlConnectionTransport(),
        )
    }
    val lines = remember {
        mutableStateListOf(
            ChatLine(
                Speaker.NOTICE,
                "Describe the gauge you want (one gauge at a time; for a whole " +
                    "dashboard use Paste dashboard JSON in the library). Every reply is " +
                    "validated with the same reader as Paste gauge JSON and previewed " +
                    "on the test signal — nothing is added to Your gauges until you " +
                    "confirm \"${AuthoringChat.PREVIEW_CONFIRM_LABEL}\".",
            ),
        )
    }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var pendingCandidate by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    val previewLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val candidate = pendingCandidate
        pendingCandidate = null
        val returned = result.data?.getStringExtra(PreviewActivity.EXTRA_ACTION)
        if (
            result.resultCode != Activity.RESULT_OK ||
            candidate == null ||
            returned != AuthoringChat.PREVIEW_ACTION_ADD_TO_LIBRARY
        ) {
            lines += ChatLine(Speaker.NOTICE, "Preview cancelled — nothing was added.")
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    LibraryStore(context.applicationContext).importPaletteGaugeText(candidate)
                }.getOrElse {
                    GaugeLibrary.Outcome.Refused(it.message ?: "The gauge could not be added.")
                }
            }
            when (outcome) {
                is GaugeLibrary.Outcome.Ok -> lines += ChatLine(
                    Speaker.NOTICE,
                    "Added \"${outcome.entry.name}\" to Your gauges.",
                )
                is GaugeLibrary.Outcome.Refused -> lines += ChatLine(
                    Speaker.NOTICE,
                    "The gauge was refused: ${outcome.message}",
                )
            }
        }
    }

    fun send() {
        val text = input.trim()
        if (text.isEmpty() || busy) return
        input = ""
        lines += ChatLine(Speaker.USER, text)
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { chat.send(text) }
            busy = false
            when (result) {
                is AuthoringChat.SendResult.NotConfigured ->
                    lines += ChatLine(Speaker.NOTICE, result.message)
                is AuthoringChat.SendResult.Failed ->
                    lines += ChatLine(Speaker.NOTICE, result.message)
                is AuthoringChat.SendResult.NoJson -> {
                    if (result.reply.isNotBlank()) {
                        lines += ChatLine(Speaker.ASSISTANT, result.reply)
                    }
                    lines += ChatLine(Speaker.NOTICE, result.message)
                }
                is AuthoringChat.SendResult.Refused -> {
                    if (result.reply.isNotBlank()) {
                        lines += ChatLine(Speaker.ASSISTANT, result.reply)
                    }
                    lines += ChatLine(
                        Speaker.NOTICE,
                        "The gauge was refused: ${result.message}\n" +
                            "The conversation is still open — ask the model to fix it and send again.",
                    )
                }
                is AuthoringChat.SendResult.BundleReply -> {
                    if (result.reply.isNotBlank()) {
                        lines += ChatLine(Speaker.ASSISTANT, result.reply)
                    }
                    lines += ChatLine(Speaker.NOTICE, result.message)
                }
                is AuthoringChat.SendResult.Candidate -> {
                    if (result.reply.isNotBlank()) {
                        lines += ChatLine(Speaker.ASSISTANT, result.reply)
                    }
                    lines += ChatLine(
                        Speaker.NOTICE,
                        "Validated \"${result.gaugeName}\". Opening the preview — confirm " +
                            "\"${AuthoringChat.PREVIEW_CONFIRM_LABEL}\" to add it, or Back to cancel.",
                    )
                    pendingCandidate = result.gaugeJson
                    runCatching {
                        previewLauncher.launch(
                            PreviewActivity.intent(
                                context = context,
                                gaugeJson = result.gaugeJson,
                                confirmLabel = AuthoringChat.PREVIEW_CONFIRM_LABEL,
                                action = AuthoringChat.PREVIEW_ACTION_ADD_TO_LIBRARY,
                            ),
                        )
                    }.onFailure {
                        pendingCandidate = null
                        lines += ChatLine(
                            Speaker.NOTICE,
                            "There is no preview window to open: ${it.message}",
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.size - 1)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Author in app")
                        Text(
                            "Your API key goes only to the provider set in Settings.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = { TextButton(onClick = onClose) { Text("Back") } },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(lines) { _, line -> ChatBubble(line) }
            }
            if (busy) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Waiting for the model…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    maxLines = 4,
                    placeholder = { Text("Describe one gauge…") },
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = ::send, enabled = !busy && input.isNotBlank()) {
                    Text("Send")
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(line: ChatLine) {
    val isUser = line.speaker == Speaker.USER
    val isNotice = line.speaker == Speaker.NOTICE
    val container = when {
        isUser -> MaterialTheme.colorScheme.primaryContainer
        isNotice -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val content = when {
        isUser -> MaterialTheme.colorScheme.onPrimaryContainer
        isNotice -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = container,
            contentColor = content,
            modifier = Modifier.fillMaxWidth(if (isUser) 0.86f else 0.96f),
        ) {
            Text(
                line.text,
                modifier = Modifier.padding(12.dp),
                style = if (isNotice) {
                    MaterialTheme.typography.bodySmall
                } else {
                    MaterialTheme.typography.bodyMedium
                },
                fontFamily = if (line.speaker == Speaker.ASSISTANT && line.text.contains("{")) {
                    FontFamily.Monospace
                } else {
                    FontFamily.Default
                },
            )
        }
    }
}
