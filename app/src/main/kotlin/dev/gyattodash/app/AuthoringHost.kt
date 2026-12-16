package dev.gyattodash.app

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import dev.gyattodash.decoder.HttpTransport
import dev.gyattodash.decoder.LlmProviderConfig
import dev.gyattodash.decoder.UrlConnectionTransport

/** Home (New chat, Revise existing…, history) or one chat conversation. */
internal sealed interface AuthoringRoute {
    data object Home : AuthoringRoute

    data class Chat(
        val conversationId: String?,
        val initialTarget: ConversationTarget,
        val token: Int,
    ) : AuthoringRoute
}

/**
 * State and dependencies shared by both authoring hosts: the AI tab embedded
 * in MainActivity's three-tab shell and the standalone [AuthoringActivity]
 * wrapper kept for existing callers (palette "Revise with AI…" and other
 * intents). Both read the same persisted conversation store
 * (`filesDir/authoring_conversations`), config store, library and skill prompt;
 * the injected [transport] keeps tests on a fake transport.
 *
 * The route lives here so switching tabs inside MainActivity keeps the AI
 * tab on the same home/chat destination; chat streaming state itself stays
 * alive because the tab composition is kept alive by the shell.
 */
internal class AuthoringHostState(
    val skillPrompt: String?,
    val store: LibraryStore,
    val conversations: AuthoringConversations,
    val configStore: AuthoringConfigStore,
    val transport: HttpTransport = UrlConnectionTransport(),
    initialRoute: AuthoringRoute = AuthoringRoute.Home,
) {
    var route: AuthoringRoute by mutableStateOf(initialRoute)
        private set

    private var nextToken: Int = 1

    fun openNewChat(target: ConversationTarget = ConversationTarget()) {
        route = AuthoringRoute.Chat(
            conversationId = null,
            initialTarget = target,
            token = nextToken++,
        )
    }

    fun openConversation(id: String) {
        route = AuthoringRoute.Chat(
            conversationId = id,
            initialTarget = ConversationTarget(),
            token = nextToken++,
        )
    }

    fun backToHome() {
        route = AuthoringRoute.Home
    }
}

/**
 * Leading icon for one AI-tab overflow item (shared by the AI home and chat
 * top bars).
 */
@Composable
internal fun AuthoringMenuIcon(action: AuthoringMenuAction) {
    when (action) {
        AuthoringMenuAction.SaveSkill -> Icon(
            painterResource(R.drawable.ic_save),
            contentDescription = null,
        )
        AuthoringMenuAction.ShareSkill -> Icon(
            Icons.Filled.Share,
            contentDescription = null,
        )
        AuthoringMenuAction.PasteDashboard -> Icon(
            painterResource(R.drawable.ic_content_copy),
            contentDescription = null,
        )
    }
}

/** Builds the initial route for a launch (standalone wrapper's intent extras). */
internal fun authoringInitialRoute(launch: AuthoringLaunch): AuthoringRoute =
    if (launch.openChat) {
        AuthoringRoute.Chat(
            conversationId = launch.conversationId,
            initialTarget = launch.target,
            token = 0,
        )
    } else {
        AuthoringRoute.Home
    }

/**
 * The reusable in-app authoring surface: Author home, saved conversations and
 * the streaming chat. Owned by [state]; hosted by MainActivity's AI tab (with
 * the bottom bar visible) and by [AuthoringActivity] (standalone window).
 */
@Composable
internal fun AuthoringHost(
    state: AuthoringHostState,
    settings: Settings,
    onSettings: (Settings) -> Unit,
    authoringConfig: LlmProviderConfig,
    onAuthoringConfig: (LlmProviderConfig) -> Unit,
    active: Boolean = true,
    onClose: (() -> Unit)? = null,
    onSaveSkill: () -> Unit,
    onShareSkill: () -> Unit,
    onPasteDashboard: () -> Unit,
    onFullScreen: (Boolean) -> Unit = {},
) {
    val skill = state.skillPrompt
    if (skill == null) {
        AuthoringSkillMissing(onClose)
        return
    }
    when (val current = state.route) {
        AuthoringRoute.Home -> {
            LaunchedEffect(Unit) { onFullScreen(false) }
            AuthoringHomeScreen(
                store = state.store,
                conversations = state.conversations,
                onNewChat = { state.openNewChat() },
                onOpenConversation = { id -> state.openConversation(id) },
                onReviseDashboard = { entry, designJson ->
                    state.openNewChat(
                        ConversationTarget(
                            kind = ConversationTargetKind.DASHBOARD,
                            linkedEntryId = entry.id,
                            linkedName = entry.name,
                            currentDesignJson = designJson,
                        ),
                    )
                },
                onReviseGauge = { entry ->
                    state.openNewChat(
                        ConversationTarget(
                            kind = ConversationTargetKind.GAUGE,
                            linkedEntryId = entry.id,
                            linkedName = entry.name,
                            currentDesignJson = entry.document.toString(),
                        ),
                    )
                },
                onClose = onClose,
                onSaveSkill = onSaveSkill,
                onShareSkill = onShareSkill,
                onPasteDashboard = onPasteDashboard,
            )
        }

        is AuthoringRoute.Chat -> key(current.token) {
            AuthoringChatScreen(
                skillPrompt = skill,
                transport = state.transport,
                store = state.store,
                conversations = state.conversations,
                configStore = state.configStore,
                conversationId = current.conversationId,
                initialTarget = current.initialTarget,
                settings = settings,
                onSettings = onSettings,
                authoringConfig = authoringConfig,
                onAuthoringConfig = onAuthoringConfig,
                onBack = { state.backToHome() },
                active = active,
                onFullScreen = onFullScreen,
                onSaveSkill = onSaveSkill,
                onShareSkill = onShareSkill,
                onPasteDashboard = onPasteDashboard,
            )
        }
    }
}
