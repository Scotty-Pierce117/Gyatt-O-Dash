package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.LlmBaseUrlEntry
import dev.gyattodash.decoder.LlmModels
import dev.gyattodash.decoder.LlmProviderConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Pure routing/helper logic for the #76 authoring UI. Kept out of Compose and
 * Android types so every rule tests on the plain JVM.
 */

/**
 * What an [AuthoringActivity] launch asks for:
 *  - [openChat] false: land on the authoring home (new chat + history).
 *  - [openChat] true with a [conversationId]: reopen that stored conversation.
 *  - [openChat] true with a null [conversationId]: start a new conversation,
 *    possibly already bound to a [target] ("Revise with AI…").
 */
data class AuthoringLaunch(
    val openChat: Boolean,
    val conversationId: String?,
    val target: ConversationTarget,
    /** True when launched by the gauge editor's Edit with AI; confirm reads "Use in editor". */
    val returnToEditor: Boolean = false,
)

/** Parses the raw intent extras into an [AuthoringLaunch]. */
fun parseAuthoringLaunch(
    conversationId: String?,
    targetKindWire: String?,
    entryId: String?,
    entryName: String?,
    currentDesignJson: String?,
    startNewChat: Boolean,
    returnToEditor: Boolean = false,
): AuthoringLaunch {
    val conversation = conversationId?.trim()?.takeIf { it.isNotEmpty() }
    if (startNewChat) {
        return AuthoringLaunch(
            openChat = true,
            conversationId = null,
            target = ConversationTarget(),
            returnToEditor = returnToEditor,
        )
    }
    if (conversation != null) {
        return AuthoringLaunch(
            openChat = true,
            conversationId = conversation,
            target = ConversationTarget(),
            returnToEditor = returnToEditor,
        )
    }
    val kind = ConversationTargetKind.fromWire(targetKindWire)
    val id = entryId?.trim()?.takeIf { it.isNotEmpty() }
    val name = entryName?.trim()?.takeIf { it.isNotEmpty() }
    val design = currentDesignJson?.takeIf { it.isNotBlank() }
    val hasContext = kind != ConversationTargetKind.UNSET ||
        id != null ||
        name != null ||
        design != null
    if (!hasContext) {
        return AuthoringLaunch(
            openChat = false,
            conversationId = null,
            target = ConversationTarget(),
            returnToEditor = returnToEditor,
        )
    }
    return AuthoringLaunch(
        openChat = true,
        conversationId = null,
        target = ConversationTarget(
            kind = kind,
            linkedEntryId = id,
            linkedName = name,
            currentDesignJson = design,
        ),
        returnToEditor = returnToEditor,
    )
}

/** One conversation = one design lineage; binding it on accept. */
object AuthoringLineage {
    /**
     * Updates the conversation's target after a gauge or dashboard is accepted:
     * the conversation now revises that new library entry on later turns.
     * Every accept creates a new entry, so the target moves to it.
     */
    fun bindAccepted(
        existing: ConversationTarget,
        kind: ConversationTargetKind,
        entryId: String,
        entryName: String?,
        designJson: String?,
    ): ConversationTarget = existing.copy(
        kind = kind,
        linkedEntryId = entryId.takeIf { it.isNotBlank() } ?: existing.linkedEntryId,
        linkedName = entryName?.trim()?.takeIf { it.isNotEmpty() } ?: existing.linkedName,
        currentDesignJson = designJson?.takeIf { it.isNotBlank() } ?: existing.currentDesignJson,
    )

    /**
     * Records a return-to-editor revision (issue #146): the conversation's
     * current design moves to the confirmed document without creating a palette
     * entry or binding it to a new entry id. An existing linked entry id, when
     * the conversation had one, stays untouched.
     */
    fun reviseInEditor(
        existing: ConversationTarget,
        kind: ConversationTargetKind,
        designJson: String?,
        name: String? = null,
    ): ConversationTarget = existing.copy(
        kind = kind,
        linkedName = name?.trim()?.takeIf { it.isNotEmpty() } ?: existing.linkedName,
        currentDesignJson = designJson?.takeIf { it.isNotBlank() } ?: existing.currentDesignJson,
    )
}

/** The validated gauge document returned to the gauge editor as a pending draft. */
data class AuthoringEditorReturn(
    val gaugeJson: String,
    /** The preview-confirmed name, when the preview returned one. */
    val chosenName: String? = null,
)

/** How the authoring chat's preview confirm resolves for the current launch mode. */
internal enum class AuthoringPreviewOutcome {
    Cancelled,
    AddToLibrary,
    UseInEditor,
}

/**
 * Pure routing/contract helpers for the gauge editor's Edit with AI return mode
 * (issue #146): normal palette/chat launches keep "Add to library" and add a
 * palette entry; a return-to-editor launch labels the confirm "Use in editor",
 * validates through the same gates, records the conversation's revised current
 * design and returns the document to the gauge editor without writing a palette
 * entry.
 */
internal object AuthoringReturn {
    const val USE_IN_EDITOR_LABEL = "Use in editor"
    const val USE_IN_EDITOR_ACTION = "use_in_editor"
    const val EXTRA_GAUGE_JSON = "dev.gyattodash.app.AUTHORING_RETURN_GAUGE_JSON"
    const val EXTRA_CHOSEN_NAME = "dev.gyattodash.app.AUTHORING_RETURN_CHOSEN_NAME"

    data class PreviewContract(val confirmLabel: String, val action: String)

    /** The preview window's label/action pair for the current launch mode. */
    fun previewContract(returnToEditor: Boolean): PreviewContract =
        if (returnToEditor) {
            PreviewContract(USE_IN_EDITOR_LABEL, USE_IN_EDITOR_ACTION)
        } else {
            PreviewContract(
                AuthoringChat.PREVIEW_CONFIRM_LABEL,
                AuthoringChat.PREVIEW_ACTION_ADD_TO_LIBRARY,
            )
        }

    /** Routes the preview window's result without conflating the two confirm contracts. */
    fun outcomeFor(
        resultOk: Boolean,
        returnedAction: String?,
        returnToEditor: Boolean,
    ): AuthoringPreviewOutcome {
        if (!resultOk) return AuthoringPreviewOutcome.Cancelled
        val expected = previewContract(returnToEditor)
        return when {
            returnedAction != expected.action -> AuthoringPreviewOutcome.Cancelled
            returnToEditor -> AuthoringPreviewOutcome.UseInEditor
            else -> AuthoringPreviewOutcome.AddToLibrary
        }
    }

    fun cancelledNotice(returnToEditor: Boolean): String =
        if (returnToEditor) {
            "Preview cancelled — the gauge editor is unchanged."
        } else {
            "Preview cancelled — nothing was added."
        }

    fun acceptedNotice(name: String, returnToEditor: Boolean): String =
        if (returnToEditor) {
            "Returned \"$name\" to the gauge editor."
        } else {
            "Added \"$name\" to Your gauges."
        }

    /**
     * The run's validated-candidate notice: the confirm label and consequence
     * match the launch mode (Use in editor returns to the gauge editor; Add to
     * library adds a palette entry).
     */
    fun previewPromptNotice(gaugeName: String, returnToEditor: Boolean): String =
        if (returnToEditor) {
            "Validated \"$gaugeName\". Opening the preview — " +
                "confirm \"$USE_IN_EDITOR_LABEL\" to return it to the gauge editor, or Back to cancel."
        } else {
            "Validated \"$gaugeName\". Opening the preview — " +
                "confirm \"${AuthoringChat.PREVIEW_CONFIRM_LABEL}\" to add it, or Back to cancel."
        }

    /** Reads a return-to-editor Activity result, null for cancel/blank. */
    fun parseResult(ok: Boolean, gaugeJson: String?, chosenName: String?): AuthoringEditorReturn? {
        if (!ok) return null
        val json = gaugeJson?.takeIf { it.isNotBlank() } ?: return null
        val name = chosenName?.trim()?.takeIf { it.isNotEmpty() }
        return AuthoringEditorReturn(json, name)
    }
}

/** Pure Accept-screen naming helpers. */
object AuthoringAccept {
    /**
     * The confirmed name: the user's typed name when non-blank, else the
     * prefilled suggestion, else the default. Blank never produces an empty
     * name; the 64-character gauge/library cap is applied.
     */
    fun effectiveName(entered: String?, fallback: String?, default: String = "Design"): String {
        val chosen = entered?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallback?.trim()?.takeIf { it.isNotEmpty() }
            ?: default.trim().ifEmpty { "Design" }
        return chosen.take(GaugeFiles.MAX_NAME_LENGTH).trim().ifEmpty { default.trim().ifEmpty { "Design" } }
    }

    /**
     * Rewrites the candidate gauge document's `name` field, preserving the rest
     * of the document verbatim. A blank name or unparseable document is
     * returned unchanged so the caller's validation gate still sees it.
     */
    fun renameGaugeJson(gaugeJson: String, name: String): String {
        val clean = name.trim().take(GaugeFiles.MAX_NAME_LENGTH).trim()
        if (clean.isEmpty()) return gaugeJson
        val obj = runCatching {
            Json.parseToJsonElement(gaugeJson) as? JsonObject
        }.getOrNull() ?: return gaugeJson
        return JsonObject(obj + ("name" to JsonPrimitive(clean))).toString()
    }
}

/** Model-dropdown and reasoning-effort mapping for Settings → AI authoring. */
object AuthoringSettingsLogic {

    data class ReasoningOption(val label: String, val value: String)

    /** Auto ("") means provider default; the rest map straight to `reasoningEffort`. */
    val reasoningOptions: List<ReasoningOption> = listOf(
        ReasoningOption("Auto", ""),
        ReasoningOption("Low", "low"),
        ReasoningOption("Medium", "medium"),
        ReasoningOption("High", "high"),
    )

    /** Provider id normalized from aliases; blank means OpenAI. */
    fun normalizeProvider(raw: String): String =
        when (raw.trim().lowercase()) {
            "", "openai" -> "openai"
            "anthropic", "claude" -> "anthropic"
            "google", "gemini" -> "google"
            "compatible", "openai-compatible" -> "compatible"
            else -> raw.trim().lowercase()
        }

    /** Display label for a provider id or alias. */
    fun providerLabel(raw: String): String = when (normalizeProvider(raw)) {
        "openai" -> "OpenAI"
        "anthropic" -> "Anthropic"
        "google" -> "Google"
        "compatible" -> "OpenAI-compatible"
        else -> raw.trim().ifEmpty { "OpenAI" }
    }

    /**
     * The Settings AI authoring row's functional status: `Provider · model`
     * when a model is configured, else `Not configured`.
     */
    fun providerSummary(config: LlmProviderConfig): String {
        val model = config.model.trim()
        if (model.isEmpty()) return "Not configured"
        return "${providerLabel(config.provider)} · $model"
    }

    /**
     * A manual provider-chip switch always clears the base URL so a stale
     * wrong-protocol endpoint cannot redirect the newly chosen provider.
     */
    fun switchProvider(config: LlmProviderConfig, providerId: String): LlmProviderConfig =
        config.copy(provider = providerId, baseUrl = "")

    /**
     * Picking a base-URL catalogue entry sets provider and base URL together
     * (not via [switchProvider], which would clear the URL).
     */
    fun applyBaseUrlEntry(config: LlmProviderConfig, entry: LlmBaseUrlEntry): LlmProviderConfig =
        config.copy(provider = entry.provider, baseUrl = entry.baseUrl)

    /** Curated defaults for [provider] followed by fetched ids, de-duplicated in order. */
    fun modelOptions(provider: String, fetched: List<String>): List<String> =
        (LlmModels.curatedDefaults(provider) + fetched)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    /** Coerces a stored effort to the one of the four offered values. */
    fun normalizeEffort(raw: String?): String {
        val value = raw?.trim()?.lowercase() ?: return ""
        return if (reasoningOptions.any { it.value == value }) value else ""
    }
}

/** Client-side photo attachment policy (pure half; Android decoding lives in AuthoringImages.kt). */
object AuthoringImagePolicy {
    const val MAX_PHOTOS: Int = 4
    const val TARGET_LONG_EDGE: Int = 1568
    const val JPEG_QUALITY: Int = 85
    const val MAX_SOURCE_BYTES: Long = 25L * 1024 * 1024

    fun remainingSlots(current: Int, max: Int = MAX_PHOTOS): Int =
        (max - current).coerceAtLeast(0)

    fun capNotice(max: Int = MAX_PHOTOS): String =
        "You can attach up to $max photos per message."

    fun tooLargeMessage(name: String): String =
        "\"$name\" is too large to attach (limit 25 MB)."

    fun unreadableMessage(name: String): String =
        "\"$name\" could not be read as an image."

    /**
     * A power-of-two `inSampleSize` that brings the longer decoded edge down
     * toward [maxEdge] without dropping below it first (exact scaling happens
     * after decode).
     */
    fun sampleSizeFor(width: Int, height: Int, maxEdge: Int = TARGET_LONG_EDGE): Int {
        if (width <= 0 || height <= 0 || maxEdge <= 0) return 1
        val longest = maxOf(width, height)
        var sample = 1
        while (longest / (sample * 2) >= maxEdge) sample *= 2
        return sample
    }

    /** Final dimensions with the longer edge capped at [maxEdge], aspect preserved. */
    fun scaledDimensions(width: Int, height: Int, maxEdge: Int = TARGET_LONG_EDGE): Pair<Int, Int> {
        if (width <= 0 || height <= 0 || maxEdge <= 0) return 1 to 1
        val longest = maxOf(width, height)
        if (longest <= maxEdge) return width to height
        val scale = maxEdge.toDouble() / longest.toDouble()
        val scaledW = (width * scale).toInt().coerceAtLeast(1)
        val scaledH = (height * scale).toInt().coerceAtLeast(1)
        return scaledW to scaledH
    }
}
