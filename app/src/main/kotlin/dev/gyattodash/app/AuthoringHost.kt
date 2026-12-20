package dev.gyattodash.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
    skillPrompt: String?,
    val store: LibraryStore,
    val conversations: AuthoringConversations,
    val configStore: AuthoringConfigStore,
    val transport: HttpTransport = UrlConnectionTransport(),
    initialRoute: AuthoringRoute = AuthoringRoute.Home,
    val runManager: AuthoringRunManager? = null,
    val hostKey: String = "main",
    /** False while the off-main skill read is still in flight (issue #107). */
    skillLoaded: Boolean = true,
    /** True when launched by the gauge editor's Edit with AI (issue #146). */
    val returnToEditor: Boolean = false,
) {
    /** Loaded off the main thread by the in-app shell (issue #107). */
    var skillPrompt: String? by mutableStateOf(skillPrompt)

    /** True once the skill read completed (successfully or not). */
    var skillLoaded: Boolean by mutableStateOf(skillLoaded)

    private var nextToken: Int = 1

    var route: AuthoringRoute by mutableStateOf(
        if (initialRoute is AuthoringRoute.Chat) {
            initialRoute
        } else {
            runManager?.discoverableConversationId(hostKey)?.let { id ->
                AuthoringRoute.Chat(
                    conversationId = id,
                    initialTarget = ConversationTarget(),
                    token = nextToken++,
                )
            } ?: initialRoute
        },
    )
        private set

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

/**
 * Shared-axis travel for the home ↔ chat route change: +1 moves forward into
 * a chat (from the right), -1 returns to the Author home (from the left), 0
 * leaves the route in place. Pure so the direction is reasoned about off the
 * phone and tested beside the other authoring logic.
 */
internal fun authoringRouteDirection(from: AuthoringRoute, to: AuthoringRoute): Int = when {
    from is AuthoringRoute.Home && to is AuthoringRoute.Chat -> 1
    from is AuthoringRoute.Chat && to is AuthoringRoute.Home -> -1
    else -> 0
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
    authoringConfig: LlmProviderConfig?,
    onAuthoringConfig: (LlmProviderConfig) -> Unit,
    active: Boolean = true,
    /** False while launch store maintenance is still running (issue #107). */
    libraryReady: Boolean = true,
    onClose: (() -> Unit)? = null,
    onSaveSkill: () -> Unit,
    onShareSkill: () -> Unit,
    onPasteDashboard: () -> Unit,
    onFullScreen: (Boolean) -> Unit = {},
    /** A staged dashboard was accepted: refresh the shell's library entries. */
    onLibraryChanged: () -> Unit = {},
    /** A staged dashboard was accepted: open the new entry on the Dashboards tab. */
    onOpenDashboard: (String) -> Unit = {},
    /** Opens Settings → Definitions from a no-active-definition prompt. */
    onOpenDefinitions: () -> Unit = {},
    /** Return-to-editor confirm: hands the validated document back to the gauge editor. */
    onUseInEditor: (gaugeJson: String, chosenName: String?) -> Unit = { _, _ -> },
) {
    if (!libraryReady || !state.skillLoaded) {
        AuthoringSkillLoading()
        return
    }
    val skill = state.skillPrompt
    if (skill == null) {
        AuthoringSkillMissing(onClose)
        return
    }
    // Production hosts supply the application-scoped manager (issue #92); a
    // legacy caller without one still gets a working, composition-scoped one.
    val fallbackManager = remember(state.conversations) {
        state.runManager ?: AuthoringRunManager(conversations = state.conversations)
    }
    val runManager = state.runManager ?: fallbackManager
    AnimatedContent(
        targetState = state.route,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            val direction = authoringRouteDirection(initialState, targetState)
            val enter = slideInHorizontally(
                animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
                initialOffsetX = { width -> direction * width / 6 },
            ) + fadeIn(tween(durationMillis = 200, delayMillis = 40))
            val exit = slideOutHorizontally(
                animationSpec = tween(durationMillis = 190, easing = FastOutLinearInEasing),
                targetOffsetX = { width -> -direction * width / 8 },
            ) + fadeOut(tween(durationMillis = 120))
            enter togetherWith exit
        },
        label = "authoringRoute",
    ) { route ->
        when (route) {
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

            is AuthoringRoute.Chat -> key(route.token) {
                AuthoringChatScreen(
                    skillPrompt = skill,
                    transport = state.transport,
                    store = state.store,
                    conversations = state.conversations,
                    configStore = state.configStore,
                    runManager = runManager,
                    hostKey = state.hostKey,
                    conversationId = route.conversationId,
                    newChatToken = route.token,
                    initialTarget = route.initialTarget,
                    settings = settings,
                    onSettings = onSettings,
                    authoringConfig = authoringConfig,
                    onAuthoringConfig = onAuthoringConfig,
                    onBack = { state.backToHome() },
                    // An exiting chat must not keep swallowing Back while the
                    // home route is already entering.
                    active = active && state.route is AuthoringRoute.Chat,
                    onFullScreen = onFullScreen,
                    onSaveSkill = onSaveSkill,
                    onShareSkill = onShareSkill,
                    onPasteDashboard = onPasteDashboard,
                    onLibraryChanged = onLibraryChanged,
                    onOpenDashboard = onOpenDashboard,
                    onOpenDefinitions = onOpenDefinitions,
                    returnToEditor = state.returnToEditor,
                    onUseInEditor = onUseInEditor,
                )
            }
        }
    }
}
