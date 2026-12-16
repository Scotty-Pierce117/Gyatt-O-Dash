package dev.gyattodash.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File

/**
 * **In-app authoring** (#69 re-scope, overhauled by #76): a dedicated
 * Activity/window opening on the **Author home** (New chat, Revise existing…,
 * saved conversation history). A conversation is one design lineage: gauge or
 * dashboard target, linked library entry and current design JSON, persisted
 * on-device by [AuthoringConversations]. Chat streams provider replies through
 * [AuthoringChat.sendStreaming] with collapsible thinking, markdown/code
 * rendering, reference photos and a Stop button. Every reply still passes the
 * existing validation and preview/accept gate before anything is written; the
 * Accept screens carry an editable name. Accepted designs become new library
 * entries and bind the conversation's lineage for later revisions.
 */
class AuthoringActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val skill = AuthoringPack.read(this)
        val conversations = AuthoringConversations(File(filesDir, "authoring_conversations"))
        val configStore = EncryptedAuthoringConfigStore(this)
        val library = LibraryStore(this)
        val settingsStore = SettingsStore(this)
        val launch = parseAuthoringLaunch(
            conversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID),
            targetKindWire = intent.getStringExtra(EXTRA_TARGET_KIND),
            entryId = intent.getStringExtra(EXTRA_ENTRY_ID),
            entryName = intent.getStringExtra(EXTRA_ENTRY_NAME),
            currentDesignJson = intent.getStringExtra(EXTRA_CURRENT_DESIGN_JSON),
            startNewChat = intent.getBooleanExtra(EXTRA_START_NEW_CHAT, false),
        )
        setContent {
            var settings by remember { mutableStateOf(settingsStore.load()) }
            var authoringConfig by remember { mutableStateOf(configStore.load()) }
            GyattTheme(dynamicColor = settings.dynamicColor) {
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
                    var route by remember {
                        mutableStateOf<AuthoringRoute>(
                            if (launch.openChat) {
                                AuthoringRoute.Chat(
                                    conversationId = launch.conversationId,
                                    initialTarget = launch.target,
                                    token = 0,
                                )
                            } else {
                                AuthoringRoute.Home
                            },
                        )
                    }
                    var nextToken by remember { mutableStateOf(1) }
                    when (val current = route) {
                        AuthoringRoute.Home -> AuthoringHomeScreen(
                            store = library,
                            conversations = conversations,
                            onNewChat = {
                                route = AuthoringRoute.Chat(
                                    conversationId = null,
                                    initialTarget = ConversationTarget(),
                                    token = nextToken++,
                                )
                            },
                            onOpenConversation = { id ->
                                route = AuthoringRoute.Chat(
                                    conversationId = id,
                                    initialTarget = ConversationTarget(),
                                    token = nextToken++,
                                )
                            },
                            onReviseDashboard = { entry, designJson ->
                                route = AuthoringRoute.Chat(
                                    conversationId = null,
                                    initialTarget = ConversationTarget(
                                        kind = ConversationTargetKind.DASHBOARD,
                                        linkedEntryId = entry.id,
                                        linkedName = entry.name,
                                        currentDesignJson = designJson,
                                    ),
                                    token = nextToken++,
                                )
                            },
                            onReviseGauge = { entry ->
                                route = AuthoringRoute.Chat(
                                    conversationId = null,
                                    initialTarget = ConversationTarget(
                                        kind = ConversationTargetKind.GAUGE,
                                        linkedEntryId = entry.id,
                                        linkedName = entry.name,
                                        currentDesignJson = entry.document.toString(),
                                    ),
                                    token = nextToken++,
                                )
                            },
                            onClose = { finish() },
                        )

                        is AuthoringRoute.Chat -> key(current.token) {
                            AuthoringChatScreen(
                                skillPrompt = skill,
                                store = library,
                                conversations = conversations,
                                configStore = configStore,
                                conversationId = current.conversationId,
                                initialTarget = current.initialTarget,
                                settings = settings,
                                onSettings = { next ->
                                    settings = next
                                    settingsStore.save(next)
                                },
                                authoringConfig = authoringConfig,
                                onAuthoringConfig = { next ->
                                    authoringConfig = next
                                    configStore.save(next)
                                },
                                onBack = { route = AuthoringRoute.Home },
                            )
                        }
                    }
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

        /**
         * Opens the authoring home, an existing conversation, or a new chat
         * already bound to an existing design ("Revise with AI…").
         */
        fun intent(
            context: Context,
            conversationId: String? = null,
            targetKind: ConversationTargetKind = ConversationTargetKind.UNSET,
            entryId: String? = null,
            entryName: String? = null,
            currentDesignJson: String? = null,
            startNewChat: Boolean = false,
        ): Intent = Intent(context, AuthoringActivity::class.java).apply {
            if (!conversationId.isNullOrBlank()) putExtra(EXTRA_CONVERSATION_ID, conversationId)
            if (targetKind != ConversationTargetKind.UNSET) putExtra(EXTRA_TARGET_KIND, targetKind.wire)
            if (!entryId.isNullOrBlank()) putExtra(EXTRA_ENTRY_ID, entryId)
            if (!entryName.isNullOrBlank()) putExtra(EXTRA_ENTRY_NAME, entryName)
            if (!currentDesignJson.isNullOrBlank()) {
                putExtra(EXTRA_CURRENT_DESIGN_JSON, currentDesignJson)
            }
            if (startNewChat) putExtra(EXTRA_START_NEW_CHAT, true)
        }
    }
}

internal sealed interface AuthoringRoute {
    data object Home : AuthoringRoute

    data class Chat(
        val conversationId: String?,
        val initialTarget: ConversationTarget,
        val token: Int,
    ) : AuthoringRoute
}
