package dev.gyattodash.app

import android.os.Bundle
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.core.content.FileProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import dev.gyattodash.decoder.Exports
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = LibraryStore(this)
        // ADR 0004's one-time upgrade: every frozen <id>.gdash +
        // <id>.overrides.json pair thaws into documents with its patches
        // baked in. Idempotent and interrupt-safe, so it runs at every
        // launch and only acts when the old files are still there. Every skip
        // is logged with its reason: a silently skipped entry is a dashboard
        // the user will find frozen on the next launch with no explanation.
        val migration = runCatching { store.migrate() }
            .onFailure { Diag.event("library", "migration failed: $it") }
            .getOrNull()
        migration?.migrated?.forEach { id ->
            Diag.event("library", "migrated $id")
        }
        migration?.skipped?.forEach { skip ->
            Diag.event("library", "migration skipped ${skip.id}: ${skip.reason}")
        }
        // Issue #68: every launch seeds the curated factory gauges, filling
        // only missing files. Never overwrites a factory file or a user copy;
        // a damaged asset is logged and skipped rather than aborting launch.
        val seeded = runCatching { FactoryGauges.seed(this, store) }
            .onFailure { Diag.event("palette", "factory gauge seeding failed: $it") }
            .getOrNull()
        seeded?.added?.forEach { id -> Diag.event("palette", "seeded factory gauge $id") }
        seeded?.refused?.forEach { (id, why) ->
            Diag.event("palette", "factory gauge $id refused: $why")
        }
        val settingsStore = SettingsStore(this)
        val authoringConfigStore = EncryptedAuthoringConfigStore(this)
        setContent {
            var settings by remember { mutableStateOf(settingsStore.load()) }
            var authoringConfig by remember { mutableStateOf(authoringConfigStore.load()) }
            GyattTheme(dynamicColor = settings.dynamicColor) {
                App(
                    store = store,
                    settings = settings,
                    authoringConfig = authoringConfig,
                    onAuthoringConfig = { next ->
                        authoringConfig = next
                        authoringConfigStore.save(next)
                    },
                    activity = this,
                    onSettings = { next ->
                        settings = next
                        // A settings file is a few hundred bytes; writing it in
                        // place keeps the stored order identical to the taps.
                        settingsStore.save(next)
                    },
                )
            }
        }
    }
}

@Composable
fun App(
    store: LibraryStore,
    settings: Settings,
    authoringConfig: dev.gyattodash.decoder.LlmProviderConfig,
    onAuthoringConfig: (dev.gyattodash.decoder.LlmProviderConfig) -> Unit,
    activity: ComponentActivity,
    onSettings: (Settings) -> Unit,
) {
    var entries by remember { mutableStateOf(store.entries()) }
    // Cold launch lands on the library (issue #46). The index still records the
    // last-used dashboard — `markOpened` below and `LibraryStore.lastUsed()`
    // keep that mark for a future resume affordance — but remembering is not
    // resuming: nothing auto-opens, and opening a dash stays one tap.
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    // Settings is app-scoped, so the library can open the same surface the
    // dashboard chrome does, with Back returning here. A recreation keeps the
    // overlay exactly where it was: settings is part of the session, and a
    // headlight day/night switch used to dump the user back on the library
    // with the overlay gone.
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    // A failed export names the gauge and the channel; it is not a banner.
    var exportError by remember { mutableStateOf<String?>(null) }
    // The export text waits here for the system's create-document picker: the
    // user names the file and chooses the destination (issue #56). A dismissed
    // picker drops it and writes nothing.
    var pendingExport by remember { mutableStateOf<PendingExport?>(null) }
    // A re-import waits here for ADR 0004's decision; until answered, the
    // bundle is not installed and dismissing it installs nothing.
    var pendingImport by remember { mutableStateOf<PendingImport?>(null) }
    // Whole-dashboard authoring (issue #73): the full-screen paste editor, its
    // kept text/error, and the staged preview waiting for Accept or Discard.
    var pasteOpen by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var pasteError by remember { mutableStateOf<String?>(null) }
    var pasteBusy by remember { mutableStateOf(false) }
    var staged by remember { mutableStateOf<StagedDashboard?>(null) }
    var previewBusy by remember { mutableStateOf(false) }
    var previewMessage by remember { mutableStateOf<String?>(null) }
    // A crash in the car has no adb: show the previous one until dismissed.
    var message by remember {
        mutableStateOf(
            CrashLog.read(context)?.let { report ->
                "The last run crashed:\n" + report.lineSequence().take(6).joinToString("\n")
            },
        )
    }
    val scope = rememberCoroutineScope()

    // The authoring window writes new gauges/dashboards; refreshing on return
    // makes accepted designs visible in the library immediately.
    val authoringLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        entries = store.entries()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) { store.import(uri, context.contentResolver) }
            entries = store.entries()
            when (result) {
                is ImportResult.Ok ->
                    message = if (result.replaced) {
                        "Updated \"${result.entry.name}\"."
                    } else {
                        "Imported \"${result.entry.name}\"."
                    }
                is ImportResult.Failed -> message = result.message
                is ImportResult.NeedsDecision -> pendingImport = result.pending
            }
        }
    }

    // Issue #56: the Export action saves through the system's create-document
    // picker, so the user renames the file and picks somewhere the Files app
    // can show — Downloads, Drive, anywhere the picker offers. A dismissed
    // picker writes nothing and says nothing.
    val exportSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val pending = pendingExport
        pendingExport = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (pending == null) {
            // The process was recreated while the picker was open, so the text
            // is gone: writing now would leave an empty document behind.
            message = "The export was interrupted before it could be written. " +
                "Export the dashboard again."
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { store.exportTo(uri, context.contentResolver, pending.text) }
            }
            saved.onSuccess {
                Diag.event("export", "saved \"${pending.name}\" to $uri")
                // The unresolved-channel banner is unchanged and lands here, on
                // the file that actually exists; a cancelled picker never shows
                // it because no file was written.
                unresolvedMessage(pending.name, pending.unresolved)?.let { message = it }
            }.onFailure {
                Diag.event("export", "saving \"${pending.name}\" failed: ${it.message}")
                exportError = "The export could not be saved: ${it.message}"
            }
        }
    }

    // The authoring skill's Save-to-Files text waits here while the system's
    // create-document picker names and places `gyatt-authoring-skill.md`. A
    // dismissed picker drops it and writes nothing (the dash export pattern).
    var pendingSkillText by remember { mutableStateOf<String?>(null) }
    val skillSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri ->
        val pending = pendingSkillText
        pendingSkillText = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (pending == null) {
            message = "The skill export was interrupted before it could be written. " +
                "Save the authoring skill again."
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: error("The chosen location could not be opened.")
                    stream.use { it.write(pending.toByteArray(Charsets.UTF_8)) }
                }
            }
            saved.onSuccess {
                Diag.event("export", "saved authoring skill to $uri")
                message = "Saved \"${AuthoringPack.SUGGESTED_NAME}\"."
            }.onFailure {
                Diag.event("export", "saving the authoring skill failed: ${it.message}")
                message = "The authoring skill could not be saved: ${it.message}"
            }
        }
    }

    val resolveReimport: (PendingImport, ReimportChoice) -> Unit = { pending, choice ->
        pendingImport = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { store.resolve(pending, choice) }
            entries = store.entries()
            message = when (result) {
                is ImportResult.Ok ->
                    if (choice == ReimportChoice.KeepBoth) {
                        "Imported \"${result.entry.name}\" as a separate dashboard."
                    } else {
                        "Updated \"${result.entry.name}\"."
                    }
                is ImportResult.Failed -> result.message
                is ImportResult.NeedsDecision -> "The import could not be completed."
            }
        }
    }

    val open = openId?.let { id -> entries.firstOrNull { it.id == id } }
    // ADR 0004: a from-scratch dashboard clones an imported entry's contract,
    // so only entries with a Baseline are offered as a channels source.
    val donors = remember(entries) { store.channelSources() }

    // One activity, two surfaces: opening and closing a dashboard swaps state
    // instead of stacking destinations, so repeated open/Back cycles cannot
    // leave duplicate libraries behind the user (issue #46).
    val activeStaged = staged
    val acceptStaged: () -> Unit = {
        val current = activeStaged
        if (current != null && !previewBusy) {
            previewBusy = true
            previewMessage = null
            scope.launch {
                val result = withContext(Dispatchers.IO) { store.acceptStaged(current) }
                previewBusy = false
                when (result) {
                    is AcceptResult.Ok -> {
                        entries = store.entries()
                        staged = null
                        previewMessage = null
                        pasteOpen = false
                        pasteText = ""
                        pasteError = null
                        openId = result.entry.id
                        scope.launch(Dispatchers.IO) { store.markOpened(result.entry.id) }
                    }
                    is AcceptResult.Failed -> previewMessage = result.message
                }
            }
        }
    }
    val discardStaged: () -> Unit = {
        val current = activeStaged
        if (current != null && !previewBusy) {
            previewBusy = true
            scope.launch {
                withContext(Dispatchers.IO) { store.discardStaged(current) }
                previewBusy = false
                staged = null
                previewMessage = null
            }
        }
    }

    if (activeStaged != null) {
        // The staged entry opens read-only on the dashboard screen, without an
        // index row; Accept indexes it and stays on the dashboard, Discard
        // deletes the staged files and returns to the paste screen.
        val opened = remember(activeStaged.stagedId) { store.open(activeStaged.stagedId) }
        DashboardScreen(
            entry = activeStaged.entry,
            bundle = (opened as? OpenResult.Ready)?.bundle,
            bundleJson = (opened as? OpenResult.Ready)?.bundleJson,
            openError = (opened as? OpenResult.Unreadable)?.message,
            store = store,
            settings = settings,
            onSettings = onSettings,
            authoringConfig = authoringConfig,
            onAuthoringConfig = onAuthoringConfig,
            onBack = discardStaged,
            onOrientation = {},
            onScale = {},
            onAspect = {},
            preview = StagedPreviewUi(
                warnings = activeStaged.warnings,
                busy = previewBusy,
                message = previewMessage,
                onAccept = acceptStaged,
                onDiscard = discardStaged,
            ),
        )
    } else if (pasteOpen) {
        PasteDashboardScreen(
            text = pasteText,
            onTextChange = { pasteText = it },
            sources = donors,
            error = pasteError,
            busy = pasteBusy,
            onError = { pasteError = it },
            onStage = { text, donorId ->
                pasteBusy = true
                pasteError = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        store.stagePasted(text, donorId)
                    }
                    pasteBusy = false
                    when (result) {
                        is StageResult.Ok -> {
                            previewMessage = null
                            pasteError = null
                            staged = result.staged
                        }
                        is StageResult.Refused -> pasteError = result.message
                    }
                }
            },
            onImport = {
                picker.launch(
                    arrayOf("application/json", "application/octet-stream", "text/plain", "*/*"),
                )
            },
            onBack = {
                pasteOpen = false
                pasteError = null
            },
        )
    } else if (open == null) {
        LibraryScreen(
            entries = entries,
            donors = donors,
            message = message,
            exportError = exportError,
            pendingImport = pendingImport,
            thumbnailFor = { id -> store.thumbnail(id) },
            onDismissMessage = {
                message = null
                CrashLog.clear(context)
            },
            onDismissExportError = { exportError = null },
            onChooseReimport = { choice ->
                pendingImport?.let { resolveReimport(it, choice) }
            },
            onDismissReimport = { pendingImport = null },
            onImport = { picker.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*")) },
            onCreateDashboard = { name, donorId ->
                scope.launch {
                    val result = withContext(Dispatchers.IO) { store.create(name, donorId) }
                    entries = store.entries()
                    message = when (result) {
                        is CreateResult.Ok -> "Created \"${result.entry.name}\"."
                        is CreateResult.Failed -> result.message
                    }
                }
            },
            onOpen = { entry ->
                openId = entry.id
                scope.launch(Dispatchers.IO) { store.markOpened(entry.id) }
            },
            onExport = { entry ->
                scope.launch {
                    // The re-bundle is the phone's documents against the
                    // Baseline (ADR 0004). The text is produced first, so a
                    // failure is reported here rather than after the picker
                    // has asked where to put a file that cannot exist.
                    val exported = withContext(Dispatchers.IO) {
                        runCatching { store.exportText(entry.id) }
                    }
                    exported.onSuccess { outcome ->
                        pendingExport = PendingExport(
                            name = entry.name,
                            text = outcome.text,
                            unresolved = outcome.unresolved,
                        )
                        // The suggested name is the dashboard id, exactly as
                        // the app named the intermediate file; the picker's
                        // field is editable, so this is a default, not a limit.
                        runCatching { exportSaver.launch("${entry.id}.gdash") }
                            .onFailure {
                                pendingExport = null
                                exportError =
                                    "There is no file picker to save the export: ${it.message}"
                            }
                    }.onFailure {
                        exportError = it.message ?: "The export failed."
                    }
                }
            },
            onShare = { entry ->
                scope.launch {
                    // Issue #57: Share reuses the store's own export file —
                    // `dashboards/exports/<id>.gdash`, which the FileProvider's
                    // root already exposes — so the save path is untouched and
                    // never writes a copy the user did not choose.
                    val shared = withContext(Dispatchers.IO) {
                        runCatching { store.export(entry.id) }
                    }
                    shared.onSuccess { outcome ->
                        runCatching {
                            val uri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.files",
                                outcome.file,
                            )
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                putExtra(Intent.EXTRA_SUBJECT, entry.name)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(send, "Share dashboard"))
                        }.onFailure {
                            Diag.event("export", "sharing \"${entry.name}\" failed: ${it.message}")
                            exportError = "The export could not be shared: ${it.message}"
                        }
                        // #55's rule is about the export, not the route: the
                        // file exists, so what it could not resolve is named.
                        unresolvedMessage(entry.name, outcome.unresolved)?.let { message = it }
                    }.onFailure {
                        exportError = it.message ?: "The export failed."
                    }
                }
            },
            onRename = { entry, name ->
                scope.launch {
                    val result = withContext(Dispatchers.IO) { store.rename(entry.id, name) }
                    // The library sorts by name, so a rename is also a re-order:
                    // re-read rather than patching the list in place.
                    entries = store.entries()
                    message = when (result) {
                        is RenameResult.Ok -> "Renamed to \"${result.entry.name}\"."
                        is RenameResult.Failed -> result.message
                    }
                }
            },
            onReviseWithAi = { entry ->
                scope.launch {
                    val opened = withContext(Dispatchers.IO) {
                        runCatching { store.open(entry.id) }.getOrNull()
                    }
                    when (opened) {
                        is OpenResult.Ready -> runCatching {
                            authoringLauncher.launch(
                                AuthoringActivity.intent(
                                    context = context,
                                    targetKind = ConversationTargetKind.DASHBOARD,
                                    entryId = entry.id,
                                    entryName = entry.name,
                                    currentDesignJson = opened.bundleJson,
                                ),
                            )
                        }.onFailure {
                            message = "There is no authoring window to open: ${it.message}"
                        }
                        is OpenResult.Unreadable -> message = opened.message
                        null -> message = "This dashboard could not be read."
                    }
                }
            },
            onShareLog = {
                val file = Diag.file(context)
                if (!file.isFile || file.length() == 0L) {
                    message = NO_DIAGNOSTICS_MESSAGE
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
            onSettings = { settingsOpen = true },
            onSaveAuthoringSkill = {
                val text = AuthoringPack.read(context)
                if (text == null) {
                    message = "The authoring skill could not be read."
                } else {
                    pendingSkillText = text
                    runCatching { skillSaver.launch(AuthoringPack.SUGGESTED_NAME) }
                        .onFailure {
                            pendingSkillText = null
                            message = "There is no file picker to save the skill: ${it.message}"
                        }
                }
            },
            onShareAuthoringSkill = {
                val text = AuthoringPack.read(context)
                if (text == null) {
                    message = "The authoring skill could not be read."
                } else {
                    runCatching {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, AuthoringPack.SHARE_SUBJECT)
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        context.startActivity(Intent.createChooser(send, "Share authoring skill"))
                    }.onFailure {
                        message = "Could not open the share sheet: ${it.message}"
                    }
                }
            },
            onInAppAuthor = {
                runCatching { authoringLauncher.launch(AuthoringActivity.intent(context)) }
                    .onFailure {
                        message = "There is no authoring window to open: ${it.message}"
                    }
            },
            onPasteDashboard = {
                pasteOpen = true
                pasteError = null
            },
        )
        if (settingsOpen) {
            // The library's Settings entry (issue #46): the same app-scoped
            // surface the dashboard chrome opens. Drawn over the library, so a
            // Back — the bar's or the system's — returns to it untouched.
            BackHandler(enabled = true) { settingsOpen = false }
            SettingsScreen(
                frameRateFps = settings.frameRateFps,
                pollHz = settings.pollHz,
                dynamicColor = settings.dynamicColor,
                authoringConfig = authoringConfig,
                onFrameRate = { onSettings(settings.copy(frameRateFps = it)) },
                onPollHz = { onSettings(settings.copy(pollHz = it)) },
                onDynamicColor = { onSettings(settings.copy(dynamicColor = it)) },
                onAuthoringConfig = onAuthoringConfig,
                onShareDiagnostics = {
                    shareDiagnostics(context) { message = NO_DIAGNOSTICS_MESSAGE }
                },
                onBack = { settingsOpen = false },
            )
        }
    } else {
        // Opening is a store decision, not a composition one: an unreadable
        // document comes back with its reason and the screen says so.
        val opened = remember(open.id) { store.open(open.id) }
        DashboardScreen(
            entry = open,
            bundle = (opened as? OpenResult.Ready)?.bundle,
            bundleJson = (opened as? OpenResult.Ready)?.bundleJson,
            openError = (opened as? OpenResult.Unreadable)?.message,
            store = store,
            settings = settings,
            onSettings = onSettings,
            authoringConfig = authoringConfig,
            onAuthoringConfig = onAuthoringConfig,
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
            onAspect = { aspect ->
                // The frame aspect is phone-side entry metadata like the two
                // above: the documents and the Baseline do not know it.
                entries = entries.map { if (it.id == open.id) it.copy(aspect = aspect) else it }
                scope.launch(Dispatchers.IO) { store.setAspect(open.id, aspect) }
            },
        )
    }

    // Orientation is a property of the dashboard being viewed, not of the app.
    val shownEntry = activeStaged?.entry ?: open
    LaunchedEffect(shownEntry?.id, shownEntry?.orientation) {
        activity.requestedOrientation = when (shownEntry?.orientation) {
            "landscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}

/**
 * An export waiting for the create-document picker (issue #56). The text is
 * produced once Export is tapped and held here while the picker owns the file
 * name and the destination; the write happens when it returns a Uri. It is
 * deliberately not saveable: the export text can be hundreds of KB, and a
 * recreate in the middle of picking writes nothing rather than an empty file.
 */
private data class PendingExport(
    val name: String,
    val text: String,
    val unresolved: List<Exports.Unresolved>,
)

/**
 * The report for an export that landed: which channels the Baseline does not
 * carry and will render unbound, named so a typo'd binding is findable
 * (issue #55). Null when every binding resolved — a clean export says nothing.
 *
 * Shared by both routes (issue #57): the document-picker save and Share land
 * the same bundle, so they say the same thing about it.
 */
private fun unresolvedMessage(name: String, unresolved: List<Exports.Unresolved>): String? {
    if (unresolved.isEmpty()) return null
    val names = unresolved.map { it.channel }.distinctBy { it.lowercase() }
    val shown = if (names.size > 6) {
        names.take(6).joinToString(", ") + ", +${names.size - 6} more"
    } else {
        names.joinToString(", ")
    }
    return "Exported \"$name\". ${names.size} channel(s) not in this Baseline will render " +
        "unbound: $shown."
}
