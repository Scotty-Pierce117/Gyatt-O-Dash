package dev.gyattodash.app

import dev.gyattodash.decoder.EcuDefinition
import java.io.File
import java.util.Locale

/**
 * Pure shell logic for the Google-style shell (spec #155): home FAB and
 * speed-dial visibility/actions, Back precedence, Gmail-style dashboard
 * search/metadata, swipe-delete/Undo state, the AI screen overflow model and
 * diagnostics status. Kept free of Compose and Android types so every rule
 * tests on the plain JVM.
 */

/**
 * The three shell destinations, kept in their historical enum order (AI,
 * Dashboards, Settings) so no existing state or test changes. The shell renders
 * no navigation bar; [tabTransitionDirection] reads the ordinal for the
 * shared-axis destination transition.
 */
enum class AppTab(val label: String) {
    AI("AI"),
    Dashboards("Dashboards"),
    Settings("Settings"),
}

/**
 * The home plus FAB's two speed-dial actions, in their visual order above the
 * button.
 */
enum class HomeFabAction(val label: String) {
    NewDashboard("New dashboard"),
    ImportBundle("Import .gdash bundle"),
}

val homeFabActions: List<HomeFabAction> = HomeFabAction.entries

/** Routes one chosen home speed-dial action to its single destination. */
internal fun routeHomeFabAction(
    action: HomeFabAction,
    onNewDashboard: () -> Unit,
    onImport: () -> Unit,
) {
    when (action) {
        HomeFabAction.NewDashboard -> onNewDashboard()
        HomeFabAction.ImportBundle -> onImport()
    }
}

/**
 * The home plus FAB and its speed dial belong to Dashboards home only: they are
 * hidden on the AI and Settings destinations, behind every full-screen surface
 * and while the IME is visible, and wait for launch store maintenance.
 */
fun homeFabVisible(
    selectedTab: AppTab,
    storeReady: Boolean,
    fullScreen: Boolean,
    imeVisible: Boolean,
): Boolean =
    selectedTab == AppTab.Dashboards && storeReady && !fullScreen && !imeVisible

/** Material 3 small FAB size, its bottom edge margin, and content clearances. */
internal const val SMALL_FAB_SIZE_DP: Int = 40
internal const val FAB_BOTTOM_MARGIN_DP: Int = 16
internal const val FAB_CONTENT_GAP_DP: Int = 16
internal const val SNACKBAR_FAB_GAP_DP: Int = 28

/** Bottom scroll clearance so the Author home FAB never covers a history row. */
internal const val AUTHORING_HOME_FAB_CLEARANCE_DP: Int =
    SMALL_FAB_SIZE_DP + FAB_BOTTOM_MARGIN_DP + FAB_CONTENT_GAP_DP

/** Bottom snackbar clearance so the home snackbar sits clear of the home FAB. */
internal const val HOME_SNACKBAR_FAB_CLEARANCE_DP: Int =
    SMALL_FAB_SIZE_DP + FAB_BOTTOM_MARGIN_DP + SNACKBAR_FAB_GAP_DP

/**
 * Which way a top-level destination switch moves in the shared-axis transition:
 * +1 when the destination sits later in the order (slide left), -1 when earlier
 * (slide right), and 0 when nothing moved. Pure so the shell's motion direction
 * is reasoned about off the phone.
 */
fun tabTransitionDirection(from: AppTab, to: AppTab): Int = when {
    to.ordinal > from.ordinal -> 1
    to.ordinal < from.ordinal -> -1
    else -> 0
}

/**
 * Horizontal placement for a shell tab slot. A hidden tab keeps its full-size
 * measurement (issue #105) but, once its fade-out has finished, is placed just
 * outside the left edge so its inert input-clearing pointerInput node cannot
 * compete with a full-screen surface laid over the shell — notably the
 * dashboard WebView's swipe-down chrome gesture.
 */
fun tabSlotPlacementX(active: Boolean, hiddenOffscreen: Boolean, widthPx: Int): Int =
    if (!active && hiddenOffscreen && widthPx > 0) -widthPx - 1 else 0

/**
 * Back on the AI screen or Settings returns to Dashboards home before it
 * leaves the app (the second Back on Dashboards exits). Null means this handler
 * does not consume Back.
 */
fun tabBackTarget(selectedTab: AppTab): AppTab? =
    if (selectedTab == AppTab.Dashboards) null else AppTab.Dashboards

/**
 * Gmail-style live filter: case-insensitive name, counts, linked definition
 * family/signature or bare signature. [definitions] maps stored definition id
 * to the linked definition for display.
 */
fun filterDashboards(
    entries: List<LibraryEntry>,
    query: String,
    definitions: Map<String, EcuDefinition> = emptyMap(),
): List<LibraryEntry> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return entries
    return entries.filter { entry ->
        val linked = definitions[entry.definitionId]
        entry.name.lowercase().contains(needle) ||
            entry.signature?.lowercase()?.contains(needle) == true ||
            linked?.label?.lowercase()?.contains(needle) == true ||
            dashboardMeta(entry, linked).lowercase().contains(needle)
    }
}

/**
 * "N pages · N gauges · M instances · <family> · <signature>" — the linked
 * ECU definition's identity replaces the bare INI signature. An unlinked entry
 * keeps its recorded signature without the retired prefix.
 */
fun dashboardMeta(entry: LibraryEntry, definition: EcuDefinition? = null): String {
    val parts = mutableListOf(
        countLabel(entry.pages, "page"),
        countLabel(entry.gauges, "gauge"),
        countLabel(entry.instances, "instance"),
    )
    val identity = definition?.label
        ?: entry.signature?.trim()?.takeIf { it.isNotEmpty() }
    identity?.let { parts += it }
    return parts.joinToString(" · ")
}

internal fun countLabel(count: Int, noun: String): String =
    "$count $noun${if (count == 1) "" else "s"}"

/** Pure mirror of Compose's SwipeToDismissBoxValue for gesture tests. */
enum class RowSwipeDirection { StartToEnd, EndToStart, Settled }

enum class SwipeDecision { Ignore, Delete }

/**
 * Gmail-style full swipe: only an EndToStart swipe deletes, and never while a
 * modal (action sheet, rename dialog, re-import decision, export error or the
 * New dashboard sheet) is open.
 */
fun swipeDeleteDecision(direction: RowSwipeDirection, gesturesEnabled: Boolean): SwipeDecision =
    if (gesturesEnabled && direction == RowSwipeDirection.EndToStart) {
        SwipeDecision.Delete
    } else {
        SwipeDecision.Ignore
    }

/** One pending Undo token; only the latest delete owns the snackbar action. */
data class PendingUndo(
    val token: String,
    val entryId: String,
    val name: String,
)

/** A newer delete replaces the Undo snackbar; the old token stays safely trashed. */
fun latestPendingUndo(current: PendingUndo?, next: PendingUndo): PendingUndo = next

/** Entry list after moving [id] to the durable trash. */
fun listAfterDelete(entries: List<LibraryEntry>, id: String): List<LibraryEntry> =
    entries.filterNot { it.id == id }

/** Entry list after adding or replacing [entry], keeping the library's name order. */
fun listAfterUpsert(entries: List<LibraryEntry>, entry: LibraryEntry): List<LibraryEntry> =
    (entries.filterNot { it.id == entry.id } + entry).sortedBy { it.name.lowercase() }

/** Entry list after restoring [entry], keeping the library's name order. */
fun listAfterRestore(entries: List<LibraryEntry>, entry: LibraryEntry): List<LibraryEntry> =
    listAfterUpsert(entries, entry)

/**
 * Launch/return refresh policy for the Dashboards library list (issue #107).
 * The first entries read runs unconditionally once launch maintenance finishes,
 * even when a dashboard, paste screen or staged preview was restored into the
 * foreground; returning to the visible Dashboards home keeps the existing
 * resume-refresh semantics.
 */
object LibraryRefreshPolicy {
    fun shouldLoadInitial(storeReady: Boolean, libraryLoaded: Boolean): Boolean =
        storeReady && !libraryLoaded

    fun shouldRefreshOnReturn(
        selectedTab: AppTab,
        resumed: Boolean,
        dashboardOpen: Boolean,
        pasteOpen: Boolean,
        stagedPreview: Boolean,
    ): Boolean =
        !dashboardOpen &&
            !pasteOpen &&
            !stagedPreview &&
            AcceptNavigation.shouldRefreshEntries(selectedTab, resumed)
}

/**
 * Shell state captured before a deferred dashboard open (issue #107). If the
 * user changes tab, authoring route or any full-screen surface while a library
 * reload is suspending, [stillCurrent] drops the open instead of hijacking the
 * destination the user navigated to.
 */
internal data class ShellNavigationSnapshot(
    val tab: AppTab,
    val authoringRoute: AuthoringRoute?,
    val dashboardId: String?,
    val pasteOpen: Boolean,
    val stagedId: String?,
    val definitionsOpen: Boolean,
) {
    fun stillCurrent(
        tab: AppTab,
        authoringRoute: AuthoringRoute?,
        dashboardId: String?,
        pasteOpen: Boolean,
        stagedId: String?,
        definitionsOpen: Boolean,
    ): Boolean =
        this.tab == tab &&
            this.authoringRoute == authoringRoute &&
            this.dashboardId == dashboardId &&
            this.pasteOpen == pasteOpen &&
            this.stagedId == stagedId &&
            this.definitionsOpen == definitionsOpen
}

/** One row in the AI screen's overflow menu. */
enum class AuthoringMenuAction { SaveSkill, ShareSkill, PasteDashboard }

data class AuthoringMenuItem(val action: AuthoringMenuAction, val label: String)

/** One saved AI profile row in the AI screen/chat overflow's Profile section (#171). */
data class AuthoringProfileMenuItem(
    val id: String,
    val name: String,
    val subtitle: String,
    val active: Boolean,
)

/** The Authoring actions menu: Profile section first, then the existing tools (#171). */
data class AuthoringMenuModel(
    val profileHeader: String,
    val profiles: List<AuthoringProfileMenuItem>,
    val actions: List<AuthoringMenuItem>,
)

/**
 * The AI screen overflow owns the authoring tools that used to live in the
 * Library Author dialog: export the skill (Files or share) and paste a
 * dashboard JSON. Since #171 it opens with the saved **AI profiles** in
 * creation order (checkmark on the active one), then a divider and these tools.
 */
object AuthoringTabModel {
    const val PROFILE_HEADER = "Profile"

    val overflowItems: List<AuthoringMenuItem> = listOf(
        AuthoringMenuItem(AuthoringMenuAction.SaveSkill, "Save skill to Files…"),
        AuthoringMenuItem(AuthoringMenuAction.ShareSkill, "Share skill…"),
        AuthoringMenuItem(AuthoringMenuAction.PasteDashboard, "Paste dashboard JSON…"),
    )

    fun items(): List<AuthoringMenuItem> = overflowItems

    fun profileItems(state: AuthoringProfilesState?): List<AuthoringProfileMenuItem> {
        if (state == null) return emptyList()
        val activeId = state.activeProfile?.id
        return state.profiles.map { profile ->
            AuthoringProfileMenuItem(
                id = profile.id,
                name = profile.name,
                subtitle = AuthoringSettingsLogic.profileSubtitle(profile),
                active = profile.id == activeId,
            )
        }
    }

    fun model(state: AuthoringProfilesState?): AuthoringMenuModel = AuthoringMenuModel(
        profileHeader = PROFILE_HEADER,
        profiles = profileItems(state),
        actions = items(),
    )
}

/** How the shell routes an external Open AI authoring request (issue #171). */
internal sealed interface AiAuthoringRedirectPlan {
    /** Select the Settings tab now; SettingsScreen consumes the request. */
    data object OpenSettingsNow : AiAuthoringRedirectPlan

    /** An open dashboard owns the screen: ask its exit guard to leave. */
    data object RequestDashboardLeave : AiAuthoringRedirectPlan

    /** A dashboard is already closing: reveal Settings when its fade completes. */
    data object AfterDashboardClose : AiAuthoringRedirectPlan

    /** A staged preview awaits Accept/Discard: resolve it before revealing Settings. */
    data object DeferStagedPreview : AiAuthoringRedirectPlan

    /** A request is already being routed or awaits a warning answer: do not duplicate. */
    data object AlreadyPending : AiAuthoringRedirectPlan
}

internal fun planAiAuthoringRedirect(
    dashboardRendered: Boolean,
    dashboardClosing: Boolean,
    stagedPreviewOpen: Boolean,
    requestPending: Boolean,
): AiAuthoringRedirectPlan = when {
    requestPending -> AiAuthoringRedirectPlan.AlreadyPending
    stagedPreviewOpen -> AiAuthoringRedirectPlan.DeferStagedPreview
    dashboardClosing -> AiAuthoringRedirectPlan.AfterDashboardClose
    dashboardRendered -> AiAuthoringRedirectPlan.RequestDashboardLeave
    else -> AiAuthoringRedirectPlan.OpenSettingsNow
}

/** Where Back goes while the AI screen is showing: chat → AI home, home → Dashboards home. */
enum class AiBackStep { ToAiHome, ToDashboardsTab }

fun aiBackStep(inChat: Boolean): AiBackStep =
    if (inChat) AiBackStep.ToAiHome else AiBackStep.ToDashboardsTab

/** Diagnostics hub summary derived from the rolling log and last crash report. */
data class DiagnosticsSummary(
    val hasLog: Boolean,
    val logBytes: Long,
    val hasCrash: Boolean,
    val text: String,
)

fun diagnosticsSummary(logFile: File?, crashReport: String?): DiagnosticsSummary {
    val bytes = if (logFile != null && logFile.isFile) logFile.length() else 0L
    val hasLog = bytes > 0L
    val hasCrash = !crashReport.isNullOrBlank()
    val logPart = if (hasLog) {
        "Diagnostics log: ${diagnosticsSizeLabel(bytes)}"
    } else {
        "No diagnostics log yet"
    }
    val crashPart = if (hasCrash) "Crash report saved" else "No crash report"
    return DiagnosticsSummary(
        hasLog = hasLog,
        logBytes = bytes,
        hasCrash = hasCrash,
        text = "$logPart · $crashPart",
    )
}

/**
 * The exact text the Diagnostics copy button places on the clipboard, or null
 * when there is no recorded report to copy. Kept pure so the button's enabled
 * state and copied payload cannot drift apart.
 */
fun crashReportClipboardText(crashReport: String?): String? =
    crashReport?.takeIf { it.isNotBlank() }

fun diagnosticsSizeLabel(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
