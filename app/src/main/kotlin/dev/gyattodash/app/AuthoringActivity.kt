package dev.gyattodash.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * **In-app authoring** (#69 re-scope, overhauled by #76): a dedicated
 * Activity/window opening on the **Author home** (saved conversation history
 * with a plus FAB that starts a new chat). A conversation is one design
 * lineage: gauge or dashboard target, linked library entry and current design
 * JSON, persisted on-device by [AuthoringConversations]. Chat streams provider
 * replies through [AuthoringChat.sendStreaming] with collapsible thinking,
 * markdown/code rendering, reference photos and a Stop button. Every reply still
 * passes the existing validation and preview/accept gate before anything is
 * written; the Accept screens carry an editable name. Accepted designs become
 * new library entries and bind the conversation's lineage for later revisions.
 *
 * Overhaul phase 1B embeds the same [AuthoringHost] in MainActivity's AI screen;
 * this Activity remains the standalone wrapper for existing callers such as
 * the palette window's "Revise with AI…", sharing the persisted conversation
 * store and using the same [AuthoringHostState].
 *
 * Activity-level window enter/exit transitions are intentionally skipped here
 * (like the palette and preview windows) to avoid edge-to-edge inset flicker
 * and WebView first-paint/window-transition risk; a follow-up can add a shared
 * window transition once the embedded surface is warm.
 */
class AuthoringActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableGyattEdgeToEdge()
        val authoringRuns = (application as GyattApp).authoringRuns
        val conversations = authoringRuns.conversations
        val configStore = EncryptedAuthoringConfigStore(this)
        val library = LibraryStore(this, sweepOnInit = false)
        val settingsStore = SettingsStore(this)
        val initialSettings = settingsStore.load()
        applyGyattWindowBackground(initialSettings.dynamicColor)
        val launch = parseAuthoringLaunch(
            conversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID),
            targetKindWire = intent.getStringExtra(EXTRA_TARGET_KIND),
            entryId = intent.getStringExtra(EXTRA_ENTRY_ID),
            entryName = intent.getStringExtra(EXTRA_ENTRY_NAME),
            currentDesignJson = intent.getStringExtra(EXTRA_CURRENT_DESIGN_JSON),
            startNewChat = intent.getBooleanExtra(EXTRA_START_NEW_CHAT, false),
            returnToEditor = intent.getBooleanExtra(EXTRA_RETURN_TO_EDITOR, false),
        )
        val hostState = AuthoringHostState(
            skillPrompt = null,
            skillLoaded = false,
            store = library,
            conversations = conversations,
            configStore = configStore,
            initialRoute = authoringInitialRoute(launch),
            runManager = authoringRuns,
            hostKey = "standalone",
            returnToEditor = launch.returnToEditor,
        )
        setContent {
            var settings by remember { mutableStateOf(initialSettings) }
            var libraryReady by remember { mutableStateOf(false) }
            val configBinding = rememberAuthoringConfig(configStore)
            LaunchedEffect(library) {
                withContext(Dispatchers.IO) { library.sweepAtLaunch() }
                libraryReady = true
            }
            LaunchedEffect(hostState) {
                val skill = withContext(Dispatchers.IO) { AuthoringPack.read(this@AuthoringActivity) }
                hostState.skillPrompt = skill
                hostState.skillLoaded = true
            }
            // Settings → Definitions may be reached from a standalone prompt
            // (MainActivity), so refresh the active definition on return.
            LifecycleResumeEffect(settingsStore) {
                val current = settingsStore.load()
                if (current != settings) settings = current
                onPauseOrDispose { }
            }
            val context = LocalContext.current
            val scope = rememberCoroutineScope()
            var pendingSkillText by remember { mutableStateOf<String?>(null) }
            val skillSaver = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("text/markdown"),
            ) { uri ->
                val pending = pendingSkillText
                pendingSkillText = null
                if (uri == null || pending == null) return@rememberLauncherForActivityResult
                scope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        runCatching {
                            val stream = context.contentResolver.openOutputStream(uri)
                                ?: error("The chosen location could not be opened.")
                            stream.use { it.write(pending.toByteArray(Charsets.UTF_8)) }
                        }
                    }
                    saved.onSuccess { Diag.event("export", "saved authoring skill to $uri") }
                        .onFailure { Diag.event("export", "saving the authoring skill failed: ${it.message}") }
                    Toast.makeText(
                        context,
                        if (saved.isSuccess) {
                            "Saved \"${AuthoringPack.SUGGESTED_NAME}\"."
                        } else {
                            "The authoring skill could not be saved: ${saved.exceptionOrNull()?.message}"
                        },
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            GyattTheme(dynamicColor = settings.dynamicColor) {
                androidx.compose.runtime.LaunchedEffect(settings.dynamicColor) {
                    applyGyattWindowBackground(settings.dynamicColor)
                }
                // Gate once: the first settled decision is latched so a later
                // resume refresh failure cannot tear down an open authoring
                // host or replace an open setup prompt (issue #171).
                val entryGate = remember { AuthoringEntryGate() }
                var entryGateRevision by remember { mutableStateOf(0) }
                val entryState = entryGateRevision.let {
                    entryGate.resolve(
                        AuthoringEntryDecision.whenLoaded(
                            profiles = configBinding.profiles,
                            unavailable = configBinding.unavailable,
                        ),
                    )
                }
                when (entryState) {
                    AuthoringEntryGateState.Waiting -> AuthoringSkillLoading()
                    is AuthoringEntryGateState.SelectAndOpen -> {
                        LaunchedEffect(entryState.profileId) {
                            if (entryGate.markSelectionRequested(entryState.profileId)) {
                                configBinding.profileActions.select(entryState.profileId)
                                entryGateRevision += 1
                            }
                        }
                        AuthoringSkillLoading()
                    }
                    AuthoringEntryGateState.SetupPrompt -> {
                        val closeCancelled = {
                            setResult(Activity.RESULT_CANCELED)
                            finish()
                        }
                        BackHandler { closeCancelled() }
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            AuthoringSetupPromptDialog(
                                onOpenAiAuthoring = {
                                    runCatching {
                                        startActivity(MainActivity.aiAuthoringIntent(context))
                                    }.onFailure {
                                        Toast.makeText(
                                            context,
                                            "There is no settings screen to open: ${it.message}",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                    closeCancelled()
                                },
                                onDismiss = closeCancelled,
                            )
                        }
                    }
                    AuthoringEntryGateState.Open -> AuthoringHost(
                    state = hostState,
                    settings = settings,
                    onSettings = { next ->
                        settings = next
                        settingsStore.save(next)
                    },
                    authoringConfig = configBinding.config,
                    onAuthoringConfig = configBinding.update,
                    authoringProfiles = configBinding.profiles,
                    authoringProfilesUnavailable = configBinding.unavailable,
                    authoringProfileActions = configBinding.profileActions,
                    active = true,
                    libraryReady = libraryReady,
                    onClose = { finish() },
                    onSaveSkill = {
                        val text = hostState.skillPrompt
                        if (text == null) {
                            Toast.makeText(
                                context,
                                "The authoring skill could not be read.",
                                Toast.LENGTH_SHORT,
                            ).show()
                        } else {
                            pendingSkillText = text
                            runCatching { skillSaver.launch(AuthoringPack.SUGGESTED_NAME) }
                                .onFailure {
                                    pendingSkillText = null
                                    Toast.makeText(
                                        context,
                                        "There is no file picker to save the skill: ${it.message}",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                        }
                    },
                    onShareSkill = {
                        val text = hostState.skillPrompt
                        if (text == null) {
                            Toast.makeText(
                                context,
                                "The authoring skill could not be read.",
                                Toast.LENGTH_SHORT,
                            ).show()
                        } else {
                            runCatching {
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, AuthoringPack.SHARE_SUBJECT)
                                    putExtra(Intent.EXTRA_TEXT, text)
                                }
                                context.startActivity(
                                    Intent.createChooser(send, "Share authoring skill"),
                                )
                            }.onFailure {
                                Toast.makeText(
                                    context,
                                    "Could not open the share sheet: ${it.message}",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                    onPasteDashboard = {
                        runCatching {
                            startActivity(MainActivity.pasteIntent(context))
                        }.onFailure {
                            Toast.makeText(
                                context,
                                "There is no paste screen to open: ${it.message}",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    onOpenDashboard = { entryId ->
                        runCatching {
                            startActivity(MainActivity.openDashboardIntent(context, entryId))
                        }.onFailure {
                            Toast.makeText(
                                context,
                                "There is no dashboard screen to open: ${it.message}",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    onOpenDefinitions = {
                        runCatching {
                            startActivity(MainActivity.definitionsIntent(context))
                        }.onFailure {
                            Toast.makeText(
                                context,
                                "There is no definitions screen to open: ${it.message}",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    onUseInEditor = { gaugeJson, chosenName ->
                        setResult(
                            Activity.RESULT_OK,
                            Intent()
                                .putExtra(AuthoringReturn.EXTRA_GAUGE_JSON, gaugeJson)
                                .putExtra(AuthoringReturn.EXTRA_CHOSEN_NAME, chosenName),
                        )
                        finish()
                    },
                    )
                }
            }
        }
    }

    companion object {
        private const val EXTRA_CONVERSATION_ID = "dev.gyattodash.app.AUTHORING_CONVERSATION_ID"
        private const val EXTRA_TARGET_KIND = "dev.gyattodash.app.AUTHORING_TARGET_KIND"
        private const val EXTRA_ENTRY_ID = "dev.gyattodash.app.AUTHORING_ENTRY_ID"
        private const val EXTRA_ENTRY_NAME = "dev.gyattodash.app.AUTHORING_ENTRY_NAME"
        private const val EXTRA_CURRENT_DESIGN_JSON =
            "dev.gyattodash.app.AUTHORING_CURRENT_DESIGN_JSON"
        private const val EXTRA_START_NEW_CHAT = "dev.gyattodash.app.AUTHORING_START_NEW_CHAT"
        private const val EXTRA_RETURN_TO_EDITOR = "dev.gyattodash.app.AUTHORING_RETURN_TO_EDITOR"

        /**
         * Opens the authoring home, an existing conversation, or a new chat
         * already bound to an existing design ("Revise with AI…"). With
         * [returnToEditor] the gauge editor launched Edit with AI: confirm reads
         * "Use in editor" and the validated document returns as an Activity
         * result instead of creating a palette entry.
         */
        fun intent(
            context: Context,
            conversationId: String? = null,
            targetKind: ConversationTargetKind = ConversationTargetKind.UNSET,
            entryId: String? = null,
            entryName: String? = null,
            currentDesignJson: String? = null,
            startNewChat: Boolean = false,
            returnToEditor: Boolean = false,
        ): Intent = Intent(context, AuthoringActivity::class.java).apply {
            if (!conversationId.isNullOrBlank()) putExtra(EXTRA_CONVERSATION_ID, conversationId)
            if (targetKind != ConversationTargetKind.UNSET) putExtra(EXTRA_TARGET_KIND, targetKind.wire)
            if (!entryId.isNullOrBlank()) putExtra(EXTRA_ENTRY_ID, entryId)
            if (!entryName.isNullOrBlank()) putExtra(EXTRA_ENTRY_NAME, entryName)
            if (!currentDesignJson.isNullOrBlank()) {
                putExtra(EXTRA_CURRENT_DESIGN_JSON, currentDesignJson)
            }
            if (startNewChat) putExtra(EXTRA_START_NEW_CHAT, true)
            if (returnToEditor) putExtra(EXTRA_RETURN_TO_EDITOR, true)
        }
    }
}

/** Shown while the bundled authoring skill asset is still being read off-main. */
@Composable
internal fun AuthoringSkillLoading() {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator()
        }
    }
}

/** Shown when the bundled authoring skill asset cannot be read. */
@Composable
internal fun AuthoringSkillMissing(onClose: (() -> Unit)?) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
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
            if (onClose != null) {
                Spacer(Modifier.size(12.dp))
                Button(onClick = onClose) { Text("Back") }
            }
        }
    }
}
