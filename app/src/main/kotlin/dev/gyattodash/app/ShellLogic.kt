package dev.gyattodash.app

import java.io.File
import java.util.Locale

/**
 * Pure shell logic for the Google-style three-tab home (overhaul phase 1B):
 * tab visibility, Back precedence, Gmail-style dashboard search/metadata,
 * swipe-delete/Undo state, the AI tab overflow model and diagnostics status.
 * Kept free of Compose and Android types so every rule tests on the plain JVM.
 */

/**
 * The three top-level destinations in the bottom navigation bar, declared in
 * their visual left-to-right order (AI left, Dashboards center, Settings
 * right). [tabTransitionDirection] reads the ordinal, so the enum order must
 * stay in step with the NavigationBar's item order.
 */
enum class AppTab(val label: String) {
    AI("AI"),
    Dashboards("Dashboards"),
    Settings("Settings"),
}

/**
 * The bottom [androidx.compose.material3.NavigationBar] belongs to the
 * top-level tabs only: an open dashboard (viewer or editor), the full-screen
 * paste editor, a staged dashboard preview and the AI tab's staged preview all
 * take the whole window. Palette, Preview and Authoring are separate
 * Activities and never draw this shell's bar.
 */
fun bottomBarVisible(
    openDashboard: Boolean,
    pasteOpen: Boolean,
    stagedPreview: Boolean,
    authoringFullScreen: Boolean,
): Boolean = !openDashboard && !pasteOpen && !stagedPreview && !authoringFullScreen

/**
 * The shell's bottom chrome (NavigationBar and Dashboard FAB) is hidden while
 * the IME is visible, Material-style. Keeping the bar out of the layout lets
 * the outer Scaffold stop reserving its height above the keyboard so the AI
 * chat composer can sit directly on the IME instead of floating a bar-height
 * above it. The selected tab and transitions are untouched.
 */
fun bottomChromeVisible(showBar: Boolean, imeVisible: Boolean): Boolean =
    showBar && !imeVisible

/**
 * Which way a top-level tab switch moves in the shared-axis transition:
 * +1 when the destination sits later in the bar (slide left), -1 when earlier
 * (slide right), and 0 when nothing moved. Pure so the shell's motion direction
 * is reasoned about off the phone.
 */
fun tabTransitionDirection(from: AppTab, to: AppTab): Int = when {
    to.ordinal > from.ordinal -> 1
    to.ordinal < from.ordinal -> -1
    else -> 0
}

/**
 * Back on a top-level tab goes to Dashboards before it leaves the app (the
 * second Back on Dashboards exits). Null means this handler does not consume
 * Back.
 */
fun tabBackTarget(selectedTab: AppTab): AppTab? =
    if (selectedTab == AppTab.Dashboards) null else AppTab.Dashboards

/** Gmail-style live filter: case-insensitive name, counts or signature. */
fun filterDashboards(entries: List<LibraryEntry>, query: String): List<LibraryEntry> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return entries
    return entries.filter { entry ->
        entry.name.lowercase().contains(needle) ||
            entry.signature?.lowercase()?.contains(needle) == true ||
            dashboardMeta(entry).lowercase().contains(needle)
    }
}

/** "N pages · N gauges · M instances · INI <signature>" (signature optional). */
fun dashboardMeta(entry: LibraryEntry): String {
    val parts = mutableListOf(
        countLabel(entry.pages, "page"),
        countLabel(entry.gauges, "gauge"),
        countLabel(entry.instances, "instance"),
    )
    entry.signature?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += "INI $it" }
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

/** Entry list after restoring [entry], keeping the library's name order. */
fun listAfterRestore(entries: List<LibraryEntry>, entry: LibraryEntry): List<LibraryEntry> =
    (entries.filterNot { it.id == entry.id } + entry).sortedBy { it.name.lowercase() }

/** One row in the AI tab's overflow menu. */
enum class AuthoringMenuAction { SaveSkill, ShareSkill, PasteDashboard }

data class AuthoringMenuItem(val action: AuthoringMenuAction, val label: String)

/**
 * The AI tab overflow owns the authoring tools that used to live in the
 * Library Author dialog: export the skill (Files or share) and paste a
 * dashboard JSON.
 */
object AuthoringTabModel {
    val overflowItems: List<AuthoringMenuItem> = listOf(
        AuthoringMenuItem(AuthoringMenuAction.SaveSkill, "Save skill to Files…"),
        AuthoringMenuItem(AuthoringMenuAction.ShareSkill, "Share skill…"),
        AuthoringMenuItem(AuthoringMenuAction.PasteDashboard, "Paste dashboard JSON…"),
    )

    fun items(): List<AuthoringMenuItem> = overflowItems
}

/** Where Back goes while the AI tab is showing: chat → AI home, home → Dashboards. */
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

fun diagnosticsSizeLabel(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
