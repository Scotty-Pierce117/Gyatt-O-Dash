package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.LlmAttachment
import dev.gyattodash.decoder.LlmMessage
import dev.gyattodash.decoder.writeAtomically
import java.io.File
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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

/**
 * App-private, on-device conversation history for in-app authoring (#77).
 *
 * Pure JVM with an injected root directory so tests use a temp folder. Each
 * conversation is a folder `<root>/<id>/` holding `conversation.json` (written
 * atomically through [writeAtomically]) and `images/` for the compressed photo
 * attachments referenced by messages. Deleting a conversation deletes the whole
 * folder, photos included. Notice messages are persisted transcript entries and
 * are never sent back to the model by [llmHistory].
 */
class AuthoringConversations(
    private val root: File,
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
        }.sortedWith(
            compareByDescending<ConversationSummary> { it.updatedAt }
                .thenBy { it.createdAt }
                .thenBy { it.id },
        )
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
        return readFile(file)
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
        val stamped = if (message.createdAt == 0L) message.copy(createdAt = timestamp) else message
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
    ): Conversation? = appendMessage(
        id,
        ConversationMessage(
            id = GaugeFiles.newId(),
            role = role,
            content = content,
            thinking = thinking,
            attachments = attachments,
            reasoningMeta = reasoningMeta,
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

    /** Deletes a conversation folder, including all stored photos. */
    @Synchronized
    fun delete(id: String): Boolean {
        val dir = conversationDir(id) ?: return false
        if (!dir.isDirectory) return false
        return dir.deleteRecursively()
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
            ConversationMessage(
                id = obj.str("id") ?: GaugeFiles.newId(),
                role = ConversationRole.fromWire(obj.str("role")),
                content = obj.str("content") ?: "",
                thinking = obj.str("thinking"),
                attachments = attachments,
                reasoningMeta = obj.str("reasoningMeta"),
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

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.long(key: String): Long =
        (this[key] as? JsonPrimitive)?.longOrNull ?: 0L

    companion object {
        const val DEFAULT_TITLE = "New chat"
        const val AUTO_TITLE_LENGTH = 40
        const val MAX_TITLE_LENGTH = 80
        private const val IMAGES_DIR = "images"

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
