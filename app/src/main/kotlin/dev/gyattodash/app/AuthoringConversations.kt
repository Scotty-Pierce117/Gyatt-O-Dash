package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeExtraction
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.LlmAttachment
import dev.gyattodash.decoder.LlmMessage
import dev.gyattodash.decoder.PastedDashboards
import dev.gyattodash.decoder.writeAtomically
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

enum class ConversationTargetKind(val wire: String) {
    UNSET("unset"),
    GAUGE("gauge"),
    DASHBOARD("dashboard");

    companion object {
        fun fromWire(raw: String?): ConversationTargetKind =
            entries.firstOrNull { it.wire == raw?.trim()?.lowercase() } ?: UNSET
    }
}

/** The one design lineage a conversation is working on. */
data class ConversationTarget(
    val kind: ConversationTargetKind = ConversationTargetKind.UNSET,
    val linkedEntryId: String? = null,
    val linkedName: String? = null,
    val currentDesignJson: String? = null,
)

/**
 * Lightweight metadata for one valid assistant reply's design card (Spec #93):
 * only the document kind and its display name. The raw document JSON stays in
 * the message's [ConversationMessage.content], so old conversations can derive
 * the same metadata lazily from the stored reply via [ConversationCandidates.derive].
 *
 * [kind] is always [ConversationTargetKind.GAUGE] or
 * [ConversationTargetKind.DASHBOARD]; [name] is trimmed and capped to the
 * library's 64-character name limit.
 */
data class ConversationCandidate(
    val kind: ConversationTargetKind,
    val name: String,
)

/**
 * Structured metadata for a **refusal notice** (Spec #172): the exact
 * validation error and the kind of document that was refused. Persisted on
 * the NOTICE message so **Ask AI to fix** survives reopening and the
 * **repair prompt** uses the raw validation error rather than the notice's
 * visible prefix.
 */
data class ConversationRefusal(
    val error: String,
    val kind: ConversationTargetKind,
) {
    init {
        require(
            kind == ConversationTargetKind.GAUGE ||
                kind == ConversationTargetKind.DASHBOARD,
        ) { "A refusal notice must name a gauge or dashboard." }
    }
}

/** The validated design document extracted from one assistant reply. */
data class ValidatedDesignReply(
    val kind: ConversationTargetKind,
    val json: String,
    val documentName: String?,
)

/**
 * Pure derivation of [ConversationCandidate] metadata from an assistant reply's
 * stored raw text. [validate] uses the exact paste gates — [GaugeExtraction]
 * to find the JSON object, [PastedDashboards.validate] for a whole dashboard
 * bundle and [GaugeLibrary.validateText] for a gauge — so a prose, malformed
 * or refused reply returns null; design-card actions resolve through the same
 * function. The metadata is persisted on assistant messages; old conversations
 * without it are hydrated once on [AuthoringConversations.load] from the
 * stored reply and cached back into `conversation.json`.
 */
object ConversationCandidates {
    /** Extracts and validates the best design document in [reply]. */
    fun validate(reply: String): ValidatedDesignReply? {
        val extracted = GaugeExtraction.extract(reply) ?: return null
        if (PastedDashboards.isBundle(extracted.document)) {
            return when (val checked = PastedDashboards.validate(extracted.text)) {
                is PastedDashboards.Check.Refused -> null
                is PastedDashboards.Check.Ok -> ValidatedDesignReply(
                    kind = ConversationTargetKind.DASHBOARD,
                    json = extracted.text,
                    documentName = checked.dashboard.name,
                )
            }
        }
        return when (val checked = GaugeLibrary.validateText(extracted.text)) {
            is GaugeLibrary.TextCheck.Refused -> null
            is GaugeLibrary.TextCheck.Ok -> ValidatedDesignReply(
                kind = ConversationTargetKind.GAUGE,
                json = extracted.text,
                documentName = GaugeFiles.name(checked.document),
            )
        }
    }

    fun derive(reply: String): ConversationCandidate? {
        val validated = validate(reply) ?: return null
        val default = if (validated.kind == ConversationTargetKind.DASHBOARD) "Dashboard" else "Gauge"
        return ConversationCandidate(
            kind = validated.kind,
            name = AuthoringConversations.suggestedName(
                candidateName = validated.documentName,
                fallback = null,
                default = default,
            ),
        )
    }
}

enum class ConversationRole(val wire: String) {
    USER("user"),
    ASSISTANT("assistant"),
    NOTICE("notice");

    companion object {
        fun fromWire(raw: String?): ConversationRole =
            entries.firstOrNull { it.wire == raw?.trim()?.lowercase() } ?: NOTICE
    }
}

/** Reference to a compressed image stored under the conversation folder. */
data class ConversationAttachment(
    /** Stored safe file name under `<conversation>/images/`. */
    val fileName: String,
    val mimeType: String,
    val thumbnailPath: String? = null,
    /** The user-visible original file name (display only). */
    val originalName: String = fileName,
)

data class ConversationMessage(
    val id: String,
    val role: ConversationRole,
    val content: String,
    val thinking: String? = null,
    val attachments: List<ConversationAttachment> = emptyList(),
    /** Opaque provider reasoning metadata for assistant-turn replay. */
    val reasoningMeta: String? = null,
    /**
     * Persisted design-card metadata for a valid assistant reply; null for
     * prose/refused replies or until an old conversation is hydrated.
     */
    val candidate: ConversationCandidate? = null,
    /**
     * Whether [candidate] has been resolved (including a cached "none" result).
     * Old `conversation.json` files omit the candidate key, leaving this false
     * so the first [AuthoringConversations.load] derives and caches it once.
     */
    val candidateChecked: Boolean = false,
    /**
     * Structured validation-refusal metadata for a **refusal notice**; null
     * for ordinary notices and old `conversation.json` files without it.
     */
    val refusal: ConversationRefusal? = null,
    val createdAt: Long = 0L,
)

data class Conversation(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val target: ConversationTarget = ConversationTarget(),
    val messages: List<ConversationMessage> = emptyList(),
) {
    val targetKind: ConversationTargetKind get() = target.kind
    val linkedEntryId: String? get() = target.linkedEntryId
    val linkedName: String? get() = target.linkedName
    val currentDesignJson: String? get() = target.currentDesignJson
}

data class ConversationSummary(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val messageCount: Int,
    val targetKind: ConversationTargetKind,
    val linkedEntryId: String?,
    val linkedName: String?,
)

/** Shared newest-first ordering for saved authoring conversation summaries. */
internal val conversationSummaryOrder: Comparator<ConversationSummary> =
    compareByDescending<ConversationSummary> { it.updatedAt }
        .thenBy { it.createdAt }
        .thenBy { it.id }

/** File operations behind a trash/restore move; injectable to test partial failures. */
internal interface ConversationFileOps {
    fun rename(source: File, target: File): Boolean
    fun copy(source: File, target: File)
    fun delete(source: File): Boolean
}

private object DefaultConversationFileOps : ConversationFileOps {
    override fun rename(source: File, target: File): Boolean = source.renameTo(target)

    override fun copy(source: File, target: File) {
        if (source.isDirectory) {
            source.copyRecursively(target, overwrite = true)
        } else {
            source.copyTo(target, overwrite = true)
        }
    }

    override fun delete(source: File): Boolean =
        if (source.isDirectory) source.deleteRecursively() else source.delete()
}

/**
 * The fallback copy completed but deleting the source failed partially: the
 * target holds the complete copy while the source is only a remnant.
 */
private class PartialMoveException(
    val source: File,
    val target: File,
    message: String,
) : IOException(message)

/**
 * Moving one conversation to the temporary Undo trash (#158): the token that
 * names its temporary trash slot, or why nothing moved.
 */
sealed interface ConversationDeleteResult {
    data class Ok(val token: String) : ConversationDeleteResult

    data class Failed(val message: String) : ConversationDeleteResult
}

/** Restoring a trashed conversation (#158): its id put back, or why not. */
sealed interface ConversationRestoreResult {
    data class Ok(val id: String) : ConversationRestoreResult

    data class Failed(val message: String) : ConversationRestoreResult
}

/**
 * App-private, on-device conversation history for in-app authoring (#77).
 *
 * Pure JVM with an injected root directory so tests use a temp folder. Each
 * conversation is a folder `<root>/<id>/` holding `conversation.json` (written
 * atomically through [writeAtomically]) and `images/` for the compressed photo
 * attachments referenced by messages. Removing a conversation moves the whole
 * folder, photos included, to an internal `.trash/<token>/<id>/` slot with
 * [deleteForUndo], puts it back with [restoreDeleted], and permanently drops it
 * with [purgeDeleted] or the launch [sweepTrash]. Notice messages are persisted
 * transcript entries and are never sent back to the model by [llmHistory].
 */
class AuthoringConversations internal constructor(
    private val root: File,
    /**
     * Candidate-metadata derivation seam (defaults to [ConversationCandidates.derive]);
     * injected in tests to prove old-conversation hydration happens once.
     */
    private val deriveCandidate: (String) -> ConversationCandidate? = ConversationCandidates::derive,
    private val fileOps: ConversationFileOps = DefaultConversationFileOps,
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    private fun conversationDir(id: String): File? {
        if (!ID_PATTERN.matches(id)) return null
        return File(root, id)
    }

    private fun conversationFile(id: String): File? =
        conversationDir(id)?.let { File(it, "conversation.json") }

    private fun imagesDir(id: String): File? =
        conversationDir(id)?.let { File(it, IMAGES_DIR) }

    /** Every conversation summary, most recently updated first. */
    @Synchronized
    fun list(): List<ConversationSummary> {
        val dirs = root.listFiles { file -> file.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { dir ->
            val file = File(dir, "conversation.json")
            if (!file.isFile) return@mapNotNull null
            readFile(file)?.let { conversation ->
                ConversationSummary(
                    id = conversation.id,
                    title = conversation.title,
                    createdAt = conversation.createdAt,
                    updatedAt = conversation.updatedAt,
                    messageCount = conversation.messages.size,
                    targetKind = conversation.target.kind,
                    linkedEntryId = conversation.target.linkedEntryId,
                    linkedName = conversation.target.linkedName,
                )
            }
        }.sortedWith(conversationSummaryOrder)
    }

    /** Alias for [list] matching the "list summaries" wording. */
    fun listSummaries(): List<ConversationSummary> = list()

    /** Creates a new empty conversation (target-less or with a target). */
    @Synchronized
    fun create(
        target: ConversationTarget = ConversationTarget(),
        title: String = "",
    ): Conversation {
        var id = GaugeFiles.newId()
        while (conversationDir(id)?.exists() == true) id = GaugeFiles.newId()
        val timestamp = now()
        val conversation = Conversation(
            id = id,
            title = title.trim().ifEmpty { DEFAULT_TITLE },
            createdAt = timestamp,
            updatedAt = timestamp,
            target = target,
            messages = emptyList(),
        )
        writeFile(id, conversation)
        return conversation
    }

    /** Loads one conversation, or null when absent/unreadable/unsafe id. */
    @Synchronized
    fun load(id: String): Conversation? {
        val file = conversationFile(id) ?: return null
        if (!file.isFile) return null
        val loaded = readFile(file) ?: return null
        return hydrateCandidates(loaded)
    }

    /** Writes [conversation] as-is (updates its messages/target lineage). */
    @Synchronized
    fun save(conversation: Conversation): Conversation? {
        if (conversationDir(conversation.id) == null) return null
        writeFile(conversation.id, conversation)
        return load(conversation.id)
    }

    @Synchronized
    fun appendMessage(id: String, message: ConversationMessage): Conversation? {
        val current = load(id) ?: return null
        val timestamp = now()
        val resolved = resolveMessageCandidate(message)
        val stamped = if (resolved.createdAt == 0L) resolved.copy(createdAt = timestamp) else resolved
        val updatedMessages = current.messages + stamped
        val hadUser = current.messages.any { it.role == ConversationRole.USER }
        var title = current.title
        if (
            stamped.role == ConversationRole.USER &&
            !hadUser &&
            (title.isBlank() || title == DEFAULT_TITLE)
        ) {
            val auto = autoTitle(stamped.content)
            if (auto.isNotEmpty()) title = auto
        }
        val updated = current.copy(
            title = title,
            updatedAt = timestamp,
            messages = updatedMessages,
        )
        writeFile(id, updated)
        return updated
    }

    fun appendMessage(
        id: String,
        role: ConversationRole,
        content: String,
        thinking: String? = null,
        attachments: List<ConversationAttachment> = emptyList(),
        reasoningMeta: String? = null,
        candidate: ConversationCandidate? = null,
        refusal: ConversationRefusal? = null,
    ): Conversation? = appendMessage(
        id,
        ConversationMessage(
            id = GaugeFiles.newId(),
            role = role,
            content = content,
            thinking = thinking,
            attachments = attachments,
            reasoningMeta = reasoningMeta,
            candidate = candidate,
            candidateChecked = candidate != null,
            refusal = refusal,
            createdAt = now(),
        ),
    )

    @Synchronized
    fun updateMessage(
        id: String,
        messageId: String,
        transform: (ConversationMessage) -> ConversationMessage,
    ): Conversation? {
        val current = load(id) ?: return null
        val index = current.messages.indexOfFirst { it.id == messageId }
        if (index < 0) return null
        val updatedMessages = current.messages.toMutableList()
        updatedMessages[index] = transform(updatedMessages[index])
        val updated = current.copy(updatedAt = now(), messages = updatedMessages)
        writeFile(id, updated)
        return updated
    }

    @Synchronized
    fun rename(id: String, title: String): Conversation? {
        val current = load(id) ?: return null
        val clean = title.trim().take(MAX_TITLE_LENGTH).ifEmpty { DEFAULT_TITLE }
        val updated = current.copy(title = clean, updatedAt = now())
        writeFile(id, updated)
        return updated
    }

    /**
     * Atomically moves conversation [id]'s whole folder (transcript, lineage and
     * `images/` photos) into an internal temporary trash slot
     * `<root>/.trash/<token>/<id>/` for Undo (#158). The conversation disappears
     * from [list] and [load]; on any storage failure the folder is moved back and
     * the slot removed. Missing or unsafe ids are rejected without touching disk.
     */
    @Synchronized
    fun deleteForUndo(id: String): ConversationDeleteResult {
        val dir = conversationDir(id)
            ?: return ConversationDeleteResult.Failed("That conversation id is not valid.")
        if (!dir.isDirectory || !File(dir, "conversation.json").isFile) {
            return ConversationDeleteResult.Failed("That conversation is not saved on this device.")
        }
        val token = newTrashToken()
        val slot = trashSlot(token)
        if (slot.exists() || !slot.mkdirs()) {
            return ConversationDeleteResult.Failed(
                "The conversation could not be deleted: the temporary trash could not be created.",
            )
        }
        val target = File(slot, id)
        return try {
            movePath(dir, target)
            ConversationDeleteResult.Ok(token)
        } catch (e: Exception) {
            val recovered = recoverFailedMove(dir, target, targetComplete = e is PartialMoveException)
            if (recovered) runCatching { slot.deleteRecursively() }
            val reason = e.message ?: "storage failed"
            val message = if (recovered) {
                "The conversation could not be deleted: $reason"
            } else {
                "The conversation could not be deleted: $reason " +
                    "The complete copy was kept in the temporary trash."
            }
            ConversationDeleteResult.Failed(message)
        }
    }

    /**
     * Moves a conversation from the temporary trash back under [root] with the
     * same id and all photos (#158). Unknown or malformed tokens fail cleanly; if
     * a live conversation with that id already exists the restore refuses
     * without overwriting it and leaves the trash slot intact.
     */
    @Synchronized
    fun restoreDeleted(token: String): ConversationRestoreResult {
        if (!ID_PATTERN.matches(token)) {
            return ConversationRestoreResult.Failed("That deleted conversation could not be found.")
        }
        val slot = trashSlot(token)
        if (!slot.isDirectory) {
            return ConversationRestoreResult.Failed("That deleted conversation could not be found.")
        }
        val trashed = slot.listFiles { file -> file.isDirectory }
            ?.firstOrNull { file ->
                ID_PATTERN.matches(file.name) && File(file, "conversation.json").isFile
            }
            ?: return ConversationRestoreResult.Failed("That deleted conversation could not be found.")
        val id = trashed.name
        val dir = File(root, id)
        if (dir.exists()) {
            return ConversationRestoreResult.Failed(
                "A conversation with that id already exists; the deleted copy was left in the trash.",
            )
        }
        try {
            movePath(trashed, dir)
        } catch (e: Exception) {
            val recovered = recoverFailedMove(
                trashed,
                dir,
                targetComplete = e is PartialMoveException,
            )
            val reason = e.message ?: "storage failed"
            val message = if (recovered) {
                "The conversation could not be restored: $reason"
            } else {
                "The conversation could not be restored: $reason " +
                    "The complete copy was kept in the temporary trash."
            }
            return ConversationRestoreResult.Failed(message)
        }
        runCatching { slot.deleteRecursively() }
        return ConversationRestoreResult.Ok(id)
    }

    /** Permanently deletes one temporary trash slot and everything inside it (#158). */
    @Synchronized
    fun purgeDeleted(token: String): Boolean {
        if (!ID_PATTERN.matches(token)) return false
        val slot = trashSlot(token)
        if (!slot.exists()) return false
        return runCatching { slot.deleteRecursively() }.getOrDefault(false)
    }

    /**
     * Deletes every leftover temporary trash slot under `<root>/.trash` (#158),
     * called at launch so a process death after a delete never leaves restorable
     * conversation data behind. Returns how many slots were removed.
     */
    @Synchronized
    fun sweepTrash(): Int {
        val slots = trashRoot().listFiles() ?: return 0
        var removed = 0
        for (slot in slots) {
            val existed = slot.exists()
            val deleted = runCatching { slot.deleteRecursively() }.getOrDefault(false)
            if (existed && deleted) removed += 1
        }
        return removed
    }

    /**
     * Stores compressed image [bytes] under the conversation's `images/`
     * folder and returns the attachment reference to record on the message.
     */
    @Synchronized
    fun storeImage(
        conversationId: String,
        bytes: ByteArray,
        mimeType: String,
        fileName: String = "",
        thumbnailPath: String? = null,
    ): ConversationAttachment? {
        if (conversationDir(conversationId) == null || load(conversationId) == null) return null
        val dir = imagesDir(conversationId) ?: return null
        val ext = extensionFor(mimeType, fileName)
        val storedName = "att-${GaugeFiles.newId()}.$ext"
        val target = File(dir, storedName)
        writeAtomically(target, bytes)
        val cleanMime = mimeType.trim().ifEmpty { "image/jpeg" }
        return ConversationAttachment(
            fileName = storedName,
            mimeType = cleanMime,
            thumbnailPath = thumbnailPath,
            originalName = fileName.trim().ifEmpty { storedName },
        )
    }

    /** Resolves an attachment to its stored file under the conversation folder. */
    fun imageFile(conversationId: String, attachment: ConversationAttachment): File? {
        if (!FILE_NAME_PATTERN.matches(attachment.fileName)) return null
        if (attachment.fileName.contains("..")) return null
        val dir = imagesDir(conversationId) ?: return null
        return File(dir, attachment.fileName).takeIf { it.isFile }
    }

    /** Reads the stored compressed bytes for one attachment, or null. */
    fun readImage(conversationId: String, attachment: ConversationAttachment): ByteArray? =
        imageFile(conversationId, attachment)?.let { file ->
            runCatching { file.readBytes() }.getOrNull()
        }

    /** Reads stored image bytes into provider-layer base64 attachments. */
    fun readLlmAttachments(
        conversationId: String,
        attachments: List<ConversationAttachment>,
    ): List<LlmAttachment> =
        attachments.mapNotNull { attachment ->
            val bytes = readImage(conversationId, attachment) ?: return@mapNotNull null
            LlmAttachment(
                mimeType = attachment.mimeType,
                base64 = Base64.getEncoder().encodeToString(bytes),
            )
        }

    /**
     * Rebuilds provider-agnostic conversation history for continuing a stored
     * conversation: notice rows are skipped and stored photos are read back as
     * base64 attachments.
     */
    fun llmHistory(conversationId: String, conversation: Conversation): List<LlmMessage> =
        conversation.messages.mapNotNull { message ->
            when (message.role) {
                ConversationRole.USER -> LlmMessage.user(
                    content = message.content,
                    attachments = readLlmAttachments(conversationId, message.attachments),
                )
                ConversationRole.ASSISTANT -> LlmMessage.assistant(
                    content = message.content,
                    thinking = message.thinking,
                    reasoningMeta = message.reasoningMeta,
                )
                ConversationRole.NOTICE -> null
            }
        }

    // -- internals -------------------------------------------------------------

    private fun trashRoot(): File = File(root, TRASH_DIR)

    private fun trashSlot(token: String): File = File(trashRoot(), token)

    private fun newTrashToken(): String {
        var token = UUID.randomUUID().toString().replace("-", "")
        while (trashSlot(token).exists()) token = UUID.randomUUID().toString().replace("-", "")
        return token
    }

    /** Moves a file or directory, falling back to copy-then-delete across stores. */
    private fun movePath(source: File, target: File) {
        val parent = target.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs()) {
            throw IOException("could not create $parent")
        }
        if (target.exists() && !fileOps.delete(target)) {
            throw IOException("could not replace ${target.name}")
        }
        if (fileOps.rename(source, target)) return
        try {
            fileOps.copy(source, target)
        } catch (e: Exception) {
            // The source is still complete; discard the incomplete target copy.
            runCatching { fileOps.delete(target) }
            throw IOException("could not copy ${source.name}", e)
        }
        if (!fileOps.delete(source)) {
            // The copy is complete while the source delete was partial; callers
            // must restore from the complete copy instead of deleting it.
            throw PartialMoveException(source, target, "could not remove ${source.name}")
        }
    }

    /**
     * Undoes a failed move without ever deleting the only complete copy.
     *
     * When [targetComplete] is true the fallback copy finished but the source
     * delete was partial: restore the complete target over the partial source
     * first and drop the target only after that succeeds. Otherwise the source
     * is still complete and the incomplete target copy can be discarded. Returns
     * false if the complete copy could not be restored/removed (callers must
     * keep it intact).
     */
    private fun recoverFailedMove(source: File, target: File, targetComplete: Boolean): Boolean {
        if (!target.exists()) return true
        if (!source.exists()) {
            return runCatching {
                if (!fileOps.rename(target, source)) {
                    fileOps.copy(target, source)
                    if (!fileOps.delete(target)) throw IOException("could not remove ${target.name}")
                }
            }.isSuccess
        }
        if (targetComplete) {
            val restored = runCatching { fileOps.copy(target, source) }.isSuccess
            if (restored) runCatching { fileOps.delete(target) }
            return restored
        }
        runCatching { fileOps.delete(target) }
        return true
    }

    /** Derives a missing candidate for an assistant message and marks it checked. */
    private fun resolveMessageCandidate(message: ConversationMessage): ConversationMessage {
        if (message.role != ConversationRole.ASSISTANT) return message
        if (message.candidate != null) {
            return if (message.candidateChecked) message else message.copy(candidateChecked = true)
        }
        if (message.candidateChecked) return message
        return message.copy(
            candidate = deriveCandidate(message.content),
            candidateChecked = true,
        )
    }

    /**
     * Lazy cached migration for old conversations: derives candidate metadata
     * for assistant messages whose stored JSON omits the key, writes the
     * resolved (including explicit nulls) back once without bumping updatedAt,
     * and returns the hydrated conversation.
     */
    private fun hydrateCandidates(conversation: Conversation): Conversation {
        if (conversation.messages.none {
                it.role == ConversationRole.ASSISTANT && !it.candidateChecked && it.candidate == null
            }
        ) {
            return conversation
        }
        val hydrated = conversation.copy(
            messages = conversation.messages.map(::resolveMessageCandidate),
        )
        writeFile(conversation.id, hydrated)
        return hydrated
    }

    private fun writeFile(id: String, conversation: Conversation) {
        val file = conversationFile(id) ?: return
        writeAtomically(file, encode(conversation).toString())
    }

    private fun encode(conversation: Conversation): JsonObject =
        buildJsonObject {
            put("version", 1)
            put("id", conversation.id)
            put("title", conversation.title)
            put("createdAt", conversation.createdAt)
            put("updatedAt", conversation.updatedAt)
            put(
                "target",
                buildJsonObject {
                    put("kind", conversation.target.kind.wire)
                    putIfNotNull("linkedEntryId", conversation.target.linkedEntryId)
                    putIfNotNull("linkedName", conversation.target.linkedName)
                    putIfNotNull("currentDesignJson", conversation.target.currentDesignJson)
                },
            )
            put(
                "messages",
                buildJsonArray {
                    for (message in conversation.messages) {
                        add(
                            buildJsonObject {
                                put("id", message.id)
                                put("role", message.role.wire)
                                put("content", message.content)
                                putIfNotNull("thinking", message.thinking)
                                putIfNotNull("reasoningMeta", message.reasoningMeta)
                                val candidate = message.candidate
                                when {
                                    candidate != null -> put(
                                        "candidate",
                                        buildJsonObject {
                                            put("kind", candidate.kind.wire)
                                            put("name", candidate.name)
                                        },
                                    )
                                    // Explicit null marks a checked prose/refused
                                    // reply; absent means an old file to hydrate.
                                    message.candidateChecked -> put("candidate", JsonNull)
                                }
                                val refusal = message.refusal
                                if (refusal != null) {
                                    put(
                                        "refusal",
                                        buildJsonObject {
                                            put("error", refusal.error)
                                            put("kind", refusal.kind.wire)
                                        },
                                    )
                                }
                                put("createdAt", message.createdAt)
                                put(
                                    "attachments",
                                    buildJsonArray {
                                        for (attachment in message.attachments) {
                                            add(
                                                buildJsonObject {
                                                    put("fileName", attachment.fileName)
                                                    put("mimeType", attachment.mimeType)
                                                    putIfNotNull("thumbnailPath", attachment.thumbnailPath)
                                                    put("originalName", attachment.originalName)
                                                },
                                            )
                                        }
                                    },
                                )
                            },
                        )
                    }
                },
            )
        }

    private fun readFile(file: File): Conversation? = runCatching {
        val root = json.parseToJsonElement(file.readText()) as? JsonObject ?: return@runCatching null
        val id = root.str("id") ?: return@runCatching null
        if (!ID_PATTERN.matches(id)) return@runCatching null
        val targetObj = root["target"] as? JsonObject
        val target = ConversationTarget(
            kind = ConversationTargetKind.fromWire(targetObj?.str("kind")),
            linkedEntryId = targetObj?.str("linkedEntryId"),
            linkedName = targetObj?.str("linkedName"),
            currentDesignJson = targetObj?.str("currentDesignJson"),
        )
        val messages = (root["messages"] as? JsonArray).orEmpty().mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val attachments = (obj["attachments"] as? JsonArray).orEmpty().mapNotNull { att ->
                val a = att as? JsonObject ?: return@mapNotNull null
                val fileName = a.str("fileName") ?: return@mapNotNull null
                ConversationAttachment(
                    fileName = fileName,
                    mimeType = a.str("mimeType") ?: "image/jpeg",
                    thumbnailPath = a.str("thumbnailPath"),
                    originalName = a.str("originalName") ?: fileName,
                )
            }
            val candidateChecked = obj.containsKey("candidate")
            val candidate = if (candidateChecked) parseCandidate(obj["candidate"]) else null
            ConversationMessage(
                id = obj.str("id") ?: GaugeFiles.newId(),
                role = ConversationRole.fromWire(obj.str("role")),
                content = obj.str("content") ?: "",
                thinking = obj.str("thinking"),
                attachments = attachments,
                reasoningMeta = obj.str("reasoningMeta"),
                candidate = candidate,
                candidateChecked = candidateChecked,
                refusal = parseRefusal(obj["refusal"]),
                createdAt = obj.long("createdAt"),
            )
        }
        Conversation(
            id = id,
            title = root.str("title")?.ifEmpty { DEFAULT_TITLE } ?: DEFAULT_TITLE,
            createdAt = root.long("createdAt"),
            updatedAt = root.long("updatedAt"),
            target = target,
            messages = messages,
        )
    }.getOrNull()

    private fun extensionFor(mimeType: String, fileName: String): String {
        val byMime = when (mimeType.trim().lowercase()) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/heic" -> "heic"
            "image/heif" -> "heif"
            else -> null
        }
        if (byMime != null) return byMime
        val fromName = fileName.substringAfterLast('.', "").trim().lowercase()
        if (fromName.isNotEmpty() && fromName.all { it.isLetterOrDigit() } && fromName.length <= 5) {
            return fromName
        }
        return "bin"
    }

    private fun JsonObjectBuilder.putIfNotNull(key: String, value: String?) {
        if (value != null) put(key, value)
    }

    private fun parseCandidate(element: kotlinx.serialization.json.JsonElement?): ConversationCandidate? {
        val obj = element as? JsonObject ?: return null
        val kind = ConversationTargetKind.fromWire(obj.str("kind"))
        if (kind != ConversationTargetKind.GAUGE && kind != ConversationTargetKind.DASHBOARD) return null
        val name = obj.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return ConversationCandidate(kind, name.take(GaugeFiles.MAX_NAME_LENGTH).trim())
    }

    /**
     * Parses persisted refusal metadata defensively: malformed, unknown or
     * incomplete data degrades to null so the conversation still loads.
     */
    private fun parseRefusal(element: kotlinx.serialization.json.JsonElement?): ConversationRefusal? {
        val obj = element as? JsonObject ?: return null
        val errorPrimitive = obj["error"] as? JsonPrimitive ?: return null
        if (!errorPrimitive.isString) return null
        val error = errorPrimitive.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val kindPrimitive = obj["kind"] as? JsonPrimitive ?: return null
        if (!kindPrimitive.isString) return null
        val kind = ConversationTargetKind.fromWire(kindPrimitive.contentOrNull)
        if (kind != ConversationTargetKind.GAUGE && kind != ConversationTargetKind.DASHBOARD) return null
        return ConversationRefusal(error = error, kind = kind)
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.long(key: String): Long =
        (this[key] as? JsonPrimitive)?.longOrNull ?: 0L

    companion object {
        const val DEFAULT_TITLE = "New chat"
        const val AUTO_TITLE_LENGTH = 40
        const val MAX_TITLE_LENGTH = 80
        private const val IMAGES_DIR = "images"
        private const val TRASH_DIR = ".trash"

        private val ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val FILE_NAME_PATTERN = Regex("^[A-Za-z0-9._-]{1,128}$")

        /** Trims and collapses the first user prompt to about 40 characters. */
        fun autoTitle(prompt: String): String {
            val collapsed = prompt.trim().replace(Regex("\\s+"), " ")
            if (collapsed.isEmpty()) return ""
            if (collapsed.length <= AUTO_TITLE_LENGTH) return collapsed
            return collapsed.take(AUTO_TITLE_LENGTH - 1).trimEnd() + "…"
        }

        /**
         * Suggested/default name helper: preferred candidate document name,
         * else conversation title/context fallback, capped to the library's
         * 64-character name limit.
         */
        fun suggestedName(
            candidateName: String?,
            fallback: String? = null,
            default: String = "Design",
        ): String {
            val chosen = candidateName?.trim()?.takeIf { it.isNotEmpty() }
                ?: fallback?.trim()?.takeIf { it.isNotEmpty() }
                ?: default
            return chosen.take(GaugeFiles.MAX_NAME_LENGTH).trim()
        }
    }
}
