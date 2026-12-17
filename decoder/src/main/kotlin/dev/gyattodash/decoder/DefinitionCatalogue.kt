package dev.gyattodash.decoder

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** How one catalogue entry can be acquired (Spec #98, Ticket B item 4). */
sealed interface CatalogueEntryKind {
    /** An open family's `.ini` fetched from upstream at runtime. */
    data class Download(
        val url: String,
        /**
         * The exact signature the file must report, when the URL is pinned to
         * one build. Null for a moving upstream (master/branch) URL, where the
         * family check still verifies the file.
         */
        val expectedSignature: String? = null,
        /** Optional lower-case hex SHA-256 of the file bytes. */
        val sha256: String? = null,
        val revision: Int = 1,
    ) : CatalogueEntryKind

    /** A proprietary family: the app links out to the firmware page only. */
    data class ExternalLink(
        val url: String,
        val note: String,
    ) : CatalogueEntryKind
}

/** One installable (or link-out) definition in the definition catalogue. */
data class CatalogueEntry(
    val key: String,
    val family: EcuFamily,
    val title: String,
    val description: String,
    val licence: String,
    val kind: CatalogueEntryKind,
)

/**
 * The pure download state machine for one catalogue entry (Ticket B items 4
 * and 8). Every transition is emitted through the caller's callback, so the
 * UI can show progress and cancellation without owning the rules.
 */
sealed interface CatalogueDownloadState {
    data object Idle : CatalogueDownloadState

    data class Downloading(val received: Long, val total: Long?) : CatalogueDownloadState {
        /** 0..1, or null when the server did not send a content length. */
        val fraction: Float?
            get() = total?.takeIf { it > 0 }?.let { (received.toFloat() / it).coerceIn(0f, 1f) }
    }

    data object Verifying : CatalogueDownloadState

    data class Installed(
        val definitionId: String,
        val signature: String,
        val revision: Int,
        /** True when an equal-or-newer revision was already stored: nothing was written. */
        val alreadyInstalled: Boolean = false,
    ) : CatalogueDownloadState

    data class Failed(val message: String) : CatalogueDownloadState

    data object Cancelled : CatalogueDownloadState
}

/**
 * The curated definition catalogue (Spec #98, Ticket B item 4; ADR 0009):
 * one-tap downloads for the open families from upstream, external firmware
 * links for the proprietary MegaSquirt families, and never a bundled or hosted
 * MS2/MS3 file.
 */
object DefinitionCatalogue {

    const val RUSEFI_INI_URL =
        "https://rusefi.com/online/ini/rusefi/master/2026/12/16/proteus_f4/3987388026.ini"
    const val RUSEFI_INI_SIGNATURE = "rusEFI master.2026.12.16.proteus_f4.3987388026"
    const val RUSEFI_INI_SHA256 =
        "b89b72a30a184458e6a193bd3e5afbc15aea976075295d0a164a00eae3e8f636"
    const val FOME_INI_URL =
        "https://raw.githubusercontent.com/FOME-Tech/fome-fw/master/firmware/tunerstudio/generated/fome_proteus_f4.ini"
    const val SPEEDUINO_INI_URL =
        "https://raw.githubusercontent.com/speeduino/speeduino/master/reference/speeduino.ini"

    const val MS2_FIRMWARE_URL =
        "https://www.msextra.com/download/ms2-extra-3-4-4-release-firmware/"
    const val MS3_FIRMWARE_URL =
        "https://www.msextra.com/download/ms3-1-6-2-release-firmware/"

    /** The hosted update manifest, served raw from GitHub (see docs/definitions). */
    const val MANIFEST_URL =
        "https://raw.githubusercontent.com/Scotty-Pierce117/Gyatt-O-Dash/main/docs/definitions/manifest.json"

    val entries: List<CatalogueEntry> = listOf(
        CatalogueEntry(
            key = "rusefi",
            family = EcuFamily.RUSEFI,
            title = "rusEFI",
            description = "rusEFI firmware definition (proteus_f4 build) fetched from the " +
                "rusEFI online definition store. GPL-3.0-or-later with additional terms; " +
                "downloaded at runtime and not bundled in the app.",
            licence = DefinitionAcquisition.LICENCE_RUSEFI,
            kind = CatalogueEntryKind.Download(
                url = RUSEFI_INI_URL,
                expectedSignature = RUSEFI_INI_SIGNATURE,
                sha256 = RUSEFI_INI_SHA256,
                revision = 1,
            ),
        ),
        CatalogueEntry(
            key = "fome",
            family = EcuFamily.FOME,
            title = "FOME",
            description = "FOME (a rusEFI fork) definition generated for the proteus_f4 board " +
                "in the upstream repository. GPL-3.0-or-later; downloaded at runtime and " +
                "not bundled in the app.",
            licence = DefinitionAcquisition.LICENCE_FOME,
            kind = CatalogueEntryKind.Download(
                url = FOME_INI_URL,
                revision = 1,
            ),
        ),
        CatalogueEntry(
            key = "speeduino",
            family = EcuFamily.SPEEDUINO,
            title = "Speeduino",
            description = "The latest Speeduino reference definition from upstream. A Speeduino " +
                "definition is also bundled with the app; download the current upstream file " +
                "when your firmware is newer.",
            licence = DefinitionAcquisition.LICENCE_SPEEDUINO,
            kind = CatalogueEntryKind.Download(
                url = SPEEDUINO_INI_URL,
                revision = 1,
            ),
        ),
        CatalogueEntry(
            key = "ms2",
            family = EcuFamily.MS2,
            title = "MegaSquirt MS2",
            description = "MegaSquirt MS2/Extra definitions are proprietary and not distributed " +
                "with or hosted by this app. Open the firmware package page, download the " +
                "release matching your ECU, and import its .ini from your own copy.",
            licence = DefinitionAcquisition.LICENCE_PROPRIETARY,
            kind = CatalogueEntryKind.ExternalLink(
                url = MS2_FIRMWARE_URL,
                note = "Firmware package page (external). Import its .ini after downloading.",
            ),
        ),
        CatalogueEntry(
            key = "ms3",
            family = EcuFamily.MS3,
            title = "MegaSquirt MS3",
            description = "MegaSquirt MS3 definitions are proprietary and not distributed " +
                "with or hosted by this app. Open the firmware package page, download the " +
                "release matching your ECU, and import its .ini from your own copy.",
            licence = DefinitionAcquisition.LICENCE_PROPRIETARY,
            kind = CatalogueEntryKind.ExternalLink(
                url = MS3_FIRMWARE_URL,
                note = "Firmware package page (external). Import its .ini after downloading.",
            ),
        ),
    )

    fun entry(key: String): CatalogueEntry? = entries.firstOrNull { it.key == key }
}

/**
 * The pure download/verify/install pipeline shared by catalogue downloads,
 * manifest updates and connected-ECU upstream fetches (Ticket B items 4, 5, 7).
 *
 * The bytes are fetched through [DefinitionFetcher], verified (checksum when
 * known, exact signature when expected, and family detection), and only then
 * stored with downloaded provenance. An equal-or-newer revision is never
 * overwritten: it is reported as [CatalogueDownloadState.Installed] with
 * `alreadyInstalled = true` and nothing is written.
 */
object DefinitionDownloads {

    fun install(
        sourceUrl: String,
        family: EcuFamily,
        licence: String,
        revision: Int,
        expectedSignature: String?,
        sha256: String?,
        fetcher: DefinitionFetcher,
        store: EcuDefinitionsStore,
        onState: (CatalogueDownloadState) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): CatalogueDownloadState {
        fun finish(state: CatalogueDownloadState): CatalogueDownloadState {
            onState(state)
            return state
        }

        if (revision <= 0) {
            return finish(CatalogueDownloadState.Failed("Definition revision must be positive."))
        }
        if (sourceUrl.isBlank()) {
            return finish(CatalogueDownloadState.Failed("A downloaded definition needs its source URL."))
        }
        if (licence.isBlank()) {
            return finish(CatalogueDownloadState.Failed("A downloaded definition needs its licence."))
        }
        onState(CatalogueDownloadState.Downloading(0, null))
        if (isCancelled()) return finish(CatalogueDownloadState.Cancelled)

        val fetched = fetcher.fetch(
            sourceUrl,
            { received, total ->
                onState(CatalogueDownloadState.Downloading(received, total.takeIf { it > 0 }))
            },
            isCancelled,
        )
        if (fetched is DefinitionFetchResult.Cancelled || isCancelled()) {
            return finish(CatalogueDownloadState.Cancelled)
        }
        if (fetched is DefinitionFetchResult.Failed) {
            return finish(CatalogueDownloadState.Failed(fetched.message))
        }
        val bytes = (fetched as DefinitionFetchResult.Ok).bytes
        onState(CatalogueDownloadState.Verifying)

        if (!sha256.isNullOrBlank()) {
            val actual = DefinitionChecksums.sha256Hex(bytes)
            if (!actual.equals(sha256.trim(), ignoreCase = true)) {
                return finish(
                    CatalogueDownloadState.Failed(
                        "Checksum mismatch: expected ${sha256.trim()} but the download is $actual.",
                    ),
                )
            }
        }

        val parsed = try {
            IniDefinitionParser.parse(IniDefinitionParser.decodeBytes(bytes))
        } catch (e: IniDefinitionException) {
            return finish(
                CatalogueDownloadState.Failed(
                    "The downloaded file is not a valid ECU definition: ${e.message}",
                ),
            )
        }
        if (expectedSignature != null && !DefinitionMatching.sameSignature(parsed.signature, expectedSignature)) {
            return finish(
                CatalogueDownloadState.Failed(
                    "Signature mismatch: expected \"$expectedSignature\" but the file reports " +
                        "\"${parsed.signature}\".",
                ),
            )
        }
        if (parsed.family != family) {
            return finish(
                CatalogueDownloadState.Failed(
                    "Signature mismatch: expected a ${family.label} definition but the file " +
                        "reports \"${parsed.signature}\" (${parsed.family?.label ?: "unknown family"}).",
                ),
            )
        }

        val existing = store.definitions(includeHidden = true)
            .filter { DefinitionMatching.sameSignature(it.signature, parsed.signature) }
        val newest = existing.maxByOrNull { it.revision }
        if (newest != null && newest.revision >= revision) {
            return finish(
                CatalogueDownloadState.Installed(
                    definitionId = newest.id,
                    signature = newest.signature,
                    revision = newest.revision,
                    alreadyInstalled = true,
                ),
            )
        }

        return when (
            val saved = store.saveDownloaded(
                bytes = bytes,
                sourceUrl = sourceUrl,
                licence = licence,
                familyOverride = family,
                revision = revision,
            )
        ) {
            is EcuDefinitionsStore.InstallResult.Ok -> finish(
                CatalogueDownloadState.Installed(
                    definitionId = saved.definition.id,
                    signature = saved.definition.signature,
                    revision = saved.definition.revision,
                ),
            )
            is EcuDefinitionsStore.InstallResult.Refused ->
                finish(CatalogueDownloadState.Failed(saved.message))
        }
    }
}

/** One-tap catalogue download entry point over [DefinitionDownloads]. */
object DefinitionCatalogueDownloader {
    fun download(
        entry: CatalogueEntry,
        fetcher: DefinitionFetcher,
        store: EcuDefinitionsStore,
        revision: Int? = null,
        expectedSignature: String? = null,
        onState: (CatalogueDownloadState) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): CatalogueDownloadState {
        val kind = entry.kind as? CatalogueEntryKind.Download
            ?: return CatalogueDownloadState.Failed(
                "${entry.title} is a firmware link, not a downloadable definition.",
            ).also(onState)
        return DefinitionDownloads.install(
            sourceUrl = kind.url,
            family = entry.family,
            licence = entry.licence,
            revision = revision ?: kind.revision,
            expectedSignature = expectedSignature ?: kind.expectedSignature,
            sha256 = kind.sha256,
            fetcher = fetcher,
            store = store,
            onState = onState,
            isCancelled = isCancelled,
        )
    }
}

/**
 * The persisted update-check snapshot: the last successfully fetched hosted
 * manifest and when it was checked. Kept beside the definitions index so an
 * offline phone still shows the last-checked time and badges.
 */
@Serializable
data class DefinitionUpdateSnapshot(
    val lastCheckedAt: String = "",
    val manifest: DefinitionManifest = DefinitionManifest(),
)

class DefinitionUpdateStore(private val root: File) {
    private val file = File(root, "updates.json")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /** The last successful snapshot, or null when none/corrupt (never throws). */
    fun load(): DefinitionUpdateSnapshot? {
        if (!file.isFile) return null
        return runCatching {
            json.decodeFromString(DefinitionUpdateSnapshot.serializer(), file.readText())
        }.getOrNull()?.takeIf { it.lastCheckedAt.isNotBlank() }
    }

    /** Writes atomically so an interrupted save leaves the previous snapshot whole. */
    fun save(manifest: DefinitionManifest, lastCheckedAt: String) {
        root.mkdirs()
        writeAtomically(
            file,
            json.encodeToString(
                DefinitionUpdateSnapshot.serializer(),
                DefinitionUpdateSnapshot(lastCheckedAt = lastCheckedAt, manifest = manifest),
            ),
        )
    }
}

/** The update-badge view of the stored definitions against the hosted manifest. */
data class DefinitionUpdateStatus(
    val updates: List<DefinitionUpdate> = emptyList(),
    val label: String = "No updates available",
    val lastCheckedAt: String? = null,
) {
    val checkedAtLabel: String get() = DefinitionUpdates.checkedAtLabel(lastCheckedAt)
    val hasUpdates: Boolean get() = updates.isNotEmpty()
}

sealed interface UpdateRefreshResult {
    data class Ok(val status: DefinitionUpdateStatus) : UpdateRefreshResult

    /** Offline/failed refresh; [status] still carries the previous snapshot and last-checked time. */
    data class Failed(val message: String, val status: DefinitionUpdateStatus) : UpdateRefreshResult
}

/**
 * Manual update check (Ticket B item 5): fetch the hosted manifest on demand,
 * compare signatures/revisions, persist the last-checked time, and keep the
 * previous snapshot when the phone is offline. No background checks.
 */
object DefinitionUpdates {

    /**
     * Restores hidden bundled definitions that have an available hosted
     * update so the update badge and the visible, actionable row agree
     * (Spec #98: bundled definitions hide, restored by update). Returns the
     * restored definition ids.
     */
    fun restoreHidden(status: DefinitionUpdateStatus, store: EcuDefinitionsStore): List<String> {
        val updatedIds = status.updates.mapNotNull { it.installedDefinitionId }.toSet()
        if (updatedIds.isEmpty()) return emptyList()
        val restored = ArrayList<String>()
        for (definition in store.definitions(includeHidden = true)) {
            if (!definition.hidden) continue
            if (definition.provenance != DefinitionProvenance.BUNDLED) continue
            if (definition.id !in updatedIds) continue
            if (store.unhide(definition.id)) restored.add(definition.id)
        }
        return restored
    }

    fun status(
        manifest: DefinitionManifest?,
        lastCheckedAt: String?,
        stored: List<EcuDefinition>,
    ): DefinitionUpdateStatus {
        val cleanChecked = lastCheckedAt?.trim()?.takeIf { it.isNotEmpty() }
        if (manifest == null) {
            return DefinitionUpdateStatus(
                updates = emptyList(),
                label = "No updates available",
                lastCheckedAt = cleanChecked,
            )
        }
        return DefinitionUpdateStatus(
            updates = manifest.updatesAvailable(stored),
            label = manifest.updateLabel(stored),
            lastCheckedAt = cleanChecked,
        )
    }

    /** The per-row badge for [definition], if a hosted entry has a newer revision. */
    fun rowUpdate(definition: EcuDefinition, status: DefinitionUpdateStatus): DefinitionUpdate? =
        status.updates.firstOrNull { it.installedDefinitionId == definition.id }

    /** Human-readable last-checked label; never throws on a malformed timestamp. */
    fun checkedAtLabel(iso: String?): String {
        val clean = iso?.trim().orEmpty()
        if (clean.isEmpty()) return "Never checked"
        return runCatching {
            val instant = java.time.Instant.parse(clean)
            val formatter = java.time.format.DateTimeFormatter
                .ofPattern("yyyy-MM-dd HH:mm")
                .withZone(java.time.ZoneId.systemDefault())
            formatter.format(instant)
        }.getOrDefault(clean)
    }

    /**
     * One manual refresh: fetch [url] through [fetcher], parse the manifest,
     * save the snapshot with [now] as the last-checked time, and compare with
     * [stored]. Any failure keeps the previous snapshot and reports the error
     * alongside the last-checked status.
     */
    fun refresh(
        fetcher: DefinitionFetcher,
        url: String = DefinitionCatalogue.MANIFEST_URL,
        store: DefinitionUpdateStore,
        stored: List<EcuDefinition>,
        now: String = java.time.Instant.now().toString(),
    ): UpdateRefreshResult {
        val previous = store.load()
        fun fallbackStatus() = status(previous?.manifest, previous?.lastCheckedAt, stored)

        val fetched = fetcher.fetch(url, { _, _ -> }, { false })
        when (fetched) {
            DefinitionFetchResult.Cancelled ->
                return UpdateRefreshResult.Failed("The update check was cancelled.", fallbackStatus())
            is DefinitionFetchResult.Failed ->
                return UpdateRefreshResult.Failed(fetched.message, fallbackStatus())
            is DefinitionFetchResult.Ok -> Unit
        }
        val ok = fetched as DefinitionFetchResult.Ok
        val manifest = try {
            DefinitionManifest.parse(ok.bytes.decodeToString())
        } catch (e: DefinitionManifestException) {
            return UpdateRefreshResult.Failed(
                e.message ?: "The hosted definition manifest could not be read.",
                fallbackStatus(),
            )
        }
        return try {
            store.save(manifest, now)
            UpdateRefreshResult.Ok(status(manifest, now, stored))
        } catch (e: Exception) {
            UpdateRefreshResult.Failed(
                "The update result could not be saved: ${e.message ?: "storage failed"}",
                fallbackStatus(),
            )
        }
    }
}
