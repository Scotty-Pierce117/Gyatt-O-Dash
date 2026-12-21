package dev.gyattodash.app

import dev.gyattodash.decoder.HttpTransport
import dev.gyattodash.decoder.LlmMessage
import dev.gyattodash.decoder.LlmProviderConfig
import dev.gyattodash.decoder.LlmStreamEvent
import dev.gyattodash.decoder.StreamCancellation
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A validated gauge candidate awaiting the preview/accept step. */
internal data class PendingGauge(val gaugeJson: String, val prefillName: String)

/** A validated dashboard candidate awaiting staging against the active ECU definition. */
internal data class PendingDashboard(val dashboardJson: String, val suggestedName: String)

/** Pure foreground-service snapshot copy; never includes provider/key/model details. */
internal object AuthoringNotificationCopy {
    const val TITLE = "AI authoring in progress"

    fun inProgressText(kind: ConversationTargetKind): String = when (kind) {
        ConversationTargetKind.GAUGE -> "Authoring a gauge design"
        ConversationTargetKind.DASHBOARD -> "Authoring a dashboard design"
        ConversationTargetKind.UNSET -> "Authoring a gauge or dashboard design"
    }
}

/** Pure UI policy for presenting a completed candidate safely. */
internal object AuthoringResultPresentation {
    /**
     * Auto-opening the preview window or staging a dashboard candidate is only
     * allowed when the chat is visible, the Activity is resumed, and this
     * composition observed the run live (foreground completion). Background
     * completions and fresh reattaches leave the candidate pending for an
     * explicit card action.
     */
    fun shouldAutoOpen(active: Boolean, resumed: Boolean, observedLiveRun: Boolean): Boolean =
        active && resumed && observedLiveRun
}

/** One transcript NOTICE to persist, with optional structured refusal metadata. */
private data class PersistedNotice(
    val text: String,
    val refusal: ConversationRefusal? = null,
)

/** Process-host hook (foreground service/notification) driven by the manager. */
internal interface AuthoringRunHost {
    fun onRunStarted(run: AuthoringRun)
    fun onRunFinished(run: AuthoringRun)

    companion object {
        val None: AuthoringRunHost = object : AuthoringRunHost {
            override fun onRunStarted(run: AuthoringRun) = Unit
            override fun onRunFinished(run: AuthoringRun) = Unit
        }
    }
}

/**
 * The one streaming turn seam. Production builds [AuthoringChat] over the
 * stored history; tests inject a fake sender without Android dependencies.
 */
internal fun interface AuthoringTurnSender {
    fun send(
        history: List<LlmMessage>,
        userText: String,
        options: AuthoringChat.StreamOptions,
        onEvent: (LlmStreamEvent) -> Unit,
    ): AuthoringChat.SendResult
}

/** Production sender: a fresh [AuthoringChat] over the conversation's persisted history. */
internal class AuthoringChatTurnSender(
    private val configStore: AuthoringConfigStore,
    private val skillPrompt: String,
    private val transport: HttpTransport,
    /** Active profile config captured at send time; null keeps the store read. */
    private val configSnapshot: LlmProviderConfig? = null,
) : AuthoringTurnSender {
    override fun send(
        history: List<LlmMessage>,
        userText: String,
        options: AuthoringChat.StreamOptions,
        onEvent: (LlmStreamEvent) -> Unit,
    ): AuthoringChat.SendResult {
        val chat = AuthoringChat(
            configStore = configStore,
            skillPrompt = skillPrompt,
            transport = transport,
            configOverride = configSnapshot,
        )
        chat.setHistory(history)
        return chat.sendStreaming(userText, options, onEvent)
    }
}

internal enum class AuthoringRunStatus { Running, Completed }

internal data class AuthoringRunCompletion(
    /** Latest persisted conversation after the turn (or notice); null if none could be stored. */
    val conversation: Conversation?,
    val ephemeralNotice: String? = null,
    val restoreDraft: Boolean = false,
    val candidateGauge: PendingGauge? = null,
    val candidateDashboard: PendingDashboard? = null,
)

internal data class AuthoringRun(
    val id: String,
    val host: String,
    val originConversationId: String?,
    val newChatToken: Int,
    val status: AuthoringRunStatus,
    val conversationId: String?,
    val userText: String,
    val userPhotos: List<PreparedPhoto>,
    val targetKind: ConversationTargetKind = ConversationTargetKind.UNSET,
    /** True when launched from the gauge editor's Edit with AI (Use in editor confirm). */
    val returnToEditor: Boolean = false,
    val streamingText: String = "",
    val streamingThinking: String = "",
    val startedAtMillis: Long = 0L,
    val completion: AuthoringRunCompletion? = null,
)

internal data class AuthoringRunRequest(
    val host: String,
    val conversationId: String?,
    val newChatToken: Int,
    val target: ConversationTarget,
    val existingTitle: String?,
    val userText: String,
    val photos: List<PreparedPhoto>,
    /** True when launched from the gauge editor's Edit with AI (Use in editor confirm). */
    val returnToEditor: Boolean = false,
    /**
     * Displayed normalized reasoning effort at send time: `""` is explicit Auto
     * (suppresses configured effort), non-empty overrides config, and `null`
     * keeps the legacy fallback to the stored provider config.
     */
    val reasoningEffort: String? = null,
)

internal sealed interface AuthoringRunStart {
    data class Started(val runId: String) : AuthoringRunStart
    data object Busy : AuthoringRunStart
}

/** Pure owner-key matching: a run only ever attaches to the chat that started it. */
internal fun authoringRunMatchesScreen(
    run: AuthoringRun,
    host: String,
    screenConversationId: String?,
    screenNewChatToken: Int,
): Boolean {
    if (run.host != host) return false
    if (screenConversationId != null) return run.conversationId == screenConversationId
    return run.newChatToken == screenNewChatToken
}

/**
 * Application-scoped owner of the one in-flight AI authoring turn (issue #92).
 *
 * The composable no longer owns the send coroutine or streaming state: this
 * manager does, on a process-lifetime [SupervisorJob] scope, so leaving the
 * Activity/backgrounding cannot cancel it. It creates the conversation record
 * at send start, streams into observable immutable snapshots, persists the
 * completed turn/notices exactly once on IO, and invokes the injected
 * [AuthoringRunHost] once on start and once on completion/cancel/failure so the
 * foreground service never leaks. When a conversation is deleted while its reply
 * is active (#158), [cancelForDeletion] cancels the run and suppresses all
 * finish write-back so the trashed or later-restored conversation is untouched.
 */
internal class AuthoringRunManager(
    val conversations: AuthoringConversations,
    private val host: AuthoringRunHost = AuthoringRunHost.None,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
    scope: CoroutineScope? = null,
    /**
     * Deterministic test hook that runs under the finish lock after persistence
     * and before the Completed transition; production leaves it null.
     */
    private val afterFinishWrite: (() -> Unit)? = null,
) {
    private val lock = Any()
    private val scope: CoroutineScope = scope ?: CoroutineScope(SupervisorJob() + dispatcher)
    private val _run = MutableStateFlow<AuthoringRun?>(null)
    val run: StateFlow<AuthoringRun?> = _run.asStateFlow()

    private var activeJob: Job? = null
    private var activeCancellation: StreamCancellation? = null
    private var activeRunId: String? = null

    /**
     * Runs cancelled because their conversation is being deleted (#158); their
     * finish path must not write a cancelled notice, reply or candidate back into
     * the trashed or later-restored conversation.
     */
    private val suppressedRunIds = HashSet<String>()

    fun isRunning(): Boolean = _run.value?.status == AuthoringRunStatus.Running

    /**
     * The conversation id of the reply currently streaming, if any (#158). Used
     * by the AI home to warn before deleting a conversation with an active reply.
     */
    fun activeConversationId(): String? = synchronized(lock) {
        val current = _run.value
        if (current != null && current.status == AuthoringRunStatus.Running) {
            current.conversationId
        } else {
            null
        }
    }

    /** The conversation id a recreated host should reopen to reattach, if any. */
    fun discoverableConversationId(host: String): String? {
        val current = _run.value ?: return null
        if (current.host != host) return null
        return current.conversationId
    }

    fun start(request: AuthoringRunRequest, sender: AuthoringTurnSender): AuthoringRunStart {
        val cancellation = StreamCancellation()
        val accepted: Pair<AuthoringRun, Job> = synchronized(lock) {
            val current = _run.value
            if (current != null && current.status == AuthoringRunStatus.Running) {
                return AuthoringRunStart.Busy
            }
            val id = newId()
            val created = AuthoringRun(
                id = id,
                host = request.host,
                originConversationId = request.conversationId,
                newChatToken = request.newChatToken,
                status = AuthoringRunStatus.Running,
                conversationId = request.conversationId,
                userText = request.userText,
                userPhotos = request.photos,
                targetKind = request.target.kind,
                returnToEditor = request.returnToEditor,
                startedAtMillis = now(),
            )
            _run.value = created
            activeRunId = id
            activeCancellation = cancellation
            val job = scope.launch(dispatcher, start = CoroutineStart.LAZY) {
                executeRun(id, request, sender, cancellation)
            }
            activeJob = job
            created to job
        }
        runCatching { host.onRunStarted(accepted.first) }
        accepted.second.start()
        return AuthoringRunStart.Started(accepted.first.id)
    }

    fun cancel(runId: String? = null) {
        val handles: Pair<StreamCancellation?, Job?> = synchronized(lock) {
            val current = _run.value ?: return
            if (current.status != AuthoringRunStatus.Running) return
            if (runId != null && current.id != runId) return
            activeCancellation to activeJob
        }
        handles.first?.cancel()
        handles.second?.cancel()
    }

    /**
     * Cancels the active reply for [conversationId] because its conversation is
     * being deleted (#158) and suppresses the run's finish write-back entirely, so
     * no cancelled notice, reply or candidate appears in the trashed or restored
     * conversation. Returns false when no running reply belongs to that
     * conversation.
     */
    fun cancelForDeletion(conversationId: String): Boolean {
        val handles: Pair<StreamCancellation?, Job?> = synchronized(lock) {
            val current = _run.value ?: return false
            if (current.status != AuthoringRunStatus.Running) return false
            if (current.conversationId != conversationId) return false
            suppressedRunIds += current.id
            activeCancellation to activeJob
        }
        handles.first?.cancel()
        handles.second?.cancel()
        return true
    }

    fun takeGaugeCandidate(runId: String): PendingGauge? = synchronized(lock) {
        val current = _run.value ?: return null
        if (current.id != runId) return null
        val completion = current.completion ?: return null
        val candidate = completion.candidateGauge ?: return null
        _run.value = current.copy(completion = completion.copy(candidateGauge = null))
        candidate
    }

    fun takeDashboardCandidate(runId: String): PendingDashboard? = synchronized(lock) {
        val current = _run.value ?: return null
        if (current.id != runId) return null
        val completion = current.completion ?: return null
        val candidate = completion.candidateDashboard ?: return null
        _run.value = current.copy(completion = completion.copy(candidateDashboard = null))
        candidate
    }

    private suspend fun executeRun(
        runId: String,
        request: AuthoringRunRequest,
        sender: AuthoringTurnSender,
        cancellation: StreamCancellation,
    ) {
        val thinkingAcc = StringBuilder()
        val textAcc = StringBuilder()
        var lastPostNanos = 0L
        fun publish(force: Boolean) {
            val nowNanos = System.nanoTime()
            if (!force && nowNanos - lastPostNanos < 80_000_000L) return
            lastPostNanos = nowNanos
            val thinkingSnapshot = thinkingAcc.toString()
            val textSnapshot = textAcc.toString()
            synchronized(lock) {
                val current = _run.value
                if (current != null && current.id == runId && current.status == AuthoringRunStatus.Running) {
                    _run.value = current.copy(
                        streamingThinking = thinkingSnapshot,
                        streamingText = textSnapshot,
                    )
                }
            }
        }

        var result: AuthoringChat.SendResult? = null
        var conversationId: String? = request.conversationId
        try {
            val conv = materializeConversation(request, conversationId)
            conversationId = conv.id
            synchronized(lock) {
                val current = _run.value
                if (current != null && current.id == runId && current.status == AuthoringRunStatus.Running) {
                    _run.value = current.copy(conversationId = conv.id)
                }
            }
            val history = conversations.llmHistory(conv.id, conv)
            val options = AuthoringChat.StreamOptions(
                attachments = request.photos.map { it.toLlmAttachment() },
                currentDesignJson = request.target.currentDesignJson,
                currentDesignKind = if (request.target.kind == ConversationTargetKind.UNSET) {
                    ""
                } else {
                    request.target.kind.wire
                },
                fallbackName = request.target.linkedName ?: request.existingTitle,
                cancellation = cancellation,
                reasoningEffort = request.reasoningEffort,
            )
            result = sender.send(history, request.userText, options) { event ->
                when (event) {
                    is LlmStreamEvent.ThinkingDelta -> {
                        thinkingAcc.append(event.text)
                        publish(false)
                    }
                    is LlmStreamEvent.TextDelta -> {
                        textAcc.append(event.text)
                        publish(false)
                    }
                }
            }
            publish(true)
        } catch (e: CancellationException) {
            result = AuthoringChat.SendResult.Cancelled()
        } catch (e: Exception) {
            result = AuthoringChat.SendResult.Failed(
                "The provider request failed: ${e.message ?: e.javaClass.simpleName}",
            )
        }
        finishRun(
            runId = runId,
            request = request,
            finalResult = result ?: AuthoringChat.SendResult.Cancelled(),
            streamThinking = thinkingAcc.toString().ifBlank { null },
            conversationId = conversationId,
        )
    }

    private fun materializeConversation(
        request: AuthoringRunRequest,
        conversationId: String?,
    ): Conversation {
        if (conversationId != null) {
            conversations.load(conversationId)?.let { return it }
        }
        return conversations.create(target = request.target)
    }

    private suspend fun finishRun(
        runId: String,
        request: AuthoringRunRequest,
        finalResult: AuthoringChat.SendResult,
        streamThinking: String?,
        conversationId: String?,
    ) {
        var resolvedId = conversationId
        val suppressedAtEntry = synchronized(lock) { runId in suppressedRunIds }
        var finished: AuthoringRun? = null
        fun notifyFinished() {
            val done = finished ?: return
            finished = null
            // The host stops the foreground service exactly once for this run.
            runCatching { host.onRunFinished(done) }
        }
        if (suppressedAtEntry) {
            synchronized(lock) {
                finished = finalizeRunLocked(runId, resolvedId, completion = null, suppressed = true)
            }
            notifyFinished()
        } else {
            val replyText = replyTextOf(finalResult)
            val resultThinking = thinkingOf(finalResult) ?: streamThinking
            val reasoningMeta = reasoningMetaOf(finalResult)
            val notices = mutableListOf<PersistedNotice>()
            var candidateGauge: PendingGauge? = null
            var candidateDashboard: PendingDashboard? = null
            var candidateMeta: ConversationCandidate? = null
            var restoreDraft = false
            when (finalResult) {
                is AuthoringChat.SendResult.NotConfigured -> {
                    notices += PersistedNotice(finalResult.message)
                    restoreDraft = true
                }
                is AuthoringChat.SendResult.Failed -> {
                    notices += PersistedNotice(finalResult.message)
                    restoreDraft = true
                }
                is AuthoringChat.SendResult.Cancelled -> {
                    notices += PersistedNotice(finalResult.message)
                    restoreDraft = true
                }
                is AuthoringChat.SendResult.NoJson -> notices += PersistedNotice(finalResult.message)
                is AuthoringChat.SendResult.Refused -> notices += PersistedNotice(
                    text = AuthoringRefusal.noticeText(finalResult.message),
                    refusal = AuthoringRefusal.refusalOf(finalResult),
                )
                is AuthoringChat.SendResult.Candidate -> {
                    val fallbackName = request.target.linkedName ?: request.existingTitle
                    val suggested = AuthoringConversations.suggestedName(
                        candidateName = finalResult.gaugeName,
                        fallback = fallbackName,
                        default = "Gauge",
                    )
                    notices += PersistedNotice(
                        AuthoringReturn.previewPromptNotice(
                            gaugeName = finalResult.gaugeName,
                            returnToEditor = request.returnToEditor,
                        ),
                    )
                    candidateGauge = PendingGauge(finalResult.gaugeJson, suggested)
                    candidateMeta = ConversationCandidate(ConversationTargetKind.GAUGE, suggested)
                }
                is AuthoringChat.SendResult.CandidateDashboard -> {
                    notices += PersistedNotice(
                        "Validated dashboard \"${finalResult.suggestedName}\". " +
                            "Opening the preview — Accept to add it, or Discard to cancel.",
                    )
                    candidateDashboard = PendingDashboard(
                        dashboardJson = finalResult.dashboardJson,
                        suggestedName = finalResult.suggestedName,
                    )
                    candidateMeta = ConversationCandidate(
                        ConversationTargetKind.DASHBOARD,
                        finalResult.suggestedName,
                    )
                }
                else -> notices += PersistedNotice("The provider returned an unexpected result.")
            }

            withContext(NonCancellable + dispatcher) {
                // Serialize with cancelForDeletion: once deletion marks the run
                // suppressed, no notice, reply or candidate may be written. The
                // write and the Completed transition share this one critical
                // section, so a reply can never be persisted while the run is
                // still cancellable for deletion (and later restored by Undo).
                synchronized(lock) {
                    if (runId in suppressedRunIds) {
                        finished = finalizeRunLocked(
                            runId,
                            resolvedId,
                            completion = null,
                            suppressed = true,
                        )
                    } else {
                        var persisted: Conversation? = null
                        var ephemeral: String? = null
                        if (replyText != null) {
                            val conv0 = resolvedId?.let { conversations.load(it) }
                                ?: conversations.create(target = request.target)
                            resolvedId = conv0.id
                            val attachments = request.photos.mapNotNull { photo ->
                                conversations.storeImage(
                                    conv0.id,
                                    photo.bytes,
                                    photo.mimeType,
                                    photo.name,
                                )
                            }
                            var conv = conversations.appendMessage(
                                conv0.id,
                                ConversationRole.USER,
                                request.userText,
                                attachments = attachments,
                            ) ?: conv0
                            conv = conversations.appendMessage(
                                conv.id,
                                ConversationRole.ASSISTANT,
                                replyText,
                                thinking = resultThinking,
                                reasoningMeta = reasoningMeta,
                                candidate = candidateMeta,
                            ) ?: conv
                            for (notice in notices) {
                                conv = conversations.appendMessage(
                                    conv.id,
                                    ConversationRole.NOTICE,
                                    notice.text,
                                    refusal = notice.refusal,
                                ) ?: conv
                            }
                            persisted = conv
                        } else {
                            val notice = notices.firstOrNull()
                            val existingId = resolvedId
                            if (existingId != null && notice != null) {
                                persisted = conversations.appendMessage(
                                    existingId,
                                    ConversationRole.NOTICE,
                                    notice.text,
                                    refusal = notice.refusal,
                                )
                            } else if (notice != null) {
                                ephemeral = notice.text
                            }
                        }
                        val completion = AuthoringRunCompletion(
                            conversation = persisted,
                            ephemeralNotice = ephemeral,
                            restoreDraft = restoreDraft,
                            candidateGauge = candidateGauge,
                            candidateDashboard = candidateDashboard,
                        )
                        afterFinishWrite?.invoke()
                        finished = finalizeRunLocked(
                            runId,
                            resolvedId,
                            completion = completion,
                            suppressed = false,
                        )
                    }
                }
                notifyFinished()
            }
        }
    }

    /** Finishes [runId] under [lock], clearing its active handles exactly once. */
    private fun finalizeRunLocked(
        runId: String,
        resolvedId: String?,
        completion: AuthoringRunCompletion?,
        suppressed: Boolean,
    ): AuthoringRun? {
        if (suppressed) suppressedRunIds.remove(runId)
        val current = _run.value
        if (current == null || current.id != runId || current.status != AuthoringRunStatus.Running) {
            return null
        }
        val done = current.copy(
            status = AuthoringRunStatus.Completed,
            conversationId = if (suppressed) null else (resolvedId ?: current.conversationId),
            streamingText = "",
            streamingThinking = "",
            completion = if (suppressed) {
                AuthoringRunCompletion(conversation = null)
            } else {
                completion ?: AuthoringRunCompletion(conversation = null)
            },
        )
        _run.value = done
        if (activeRunId == runId) {
            activeRunId = null
            activeCancellation = null
            activeJob = null
        }
        return done
    }
}

private fun replyTextOf(result: AuthoringChat.SendResult): String? = when (result) {
    is AuthoringChat.SendResult.NoJson -> result.reply
    is AuthoringChat.SendResult.Refused -> result.reply
    is AuthoringChat.SendResult.Candidate -> result.reply
    is AuthoringChat.SendResult.CandidateDashboard -> result.reply
    else -> null
}

private fun thinkingOf(result: AuthoringChat.SendResult): String? = when (result) {
    is AuthoringChat.SendResult.NoJson -> result.thinking
    is AuthoringChat.SendResult.Refused -> result.thinking
    is AuthoringChat.SendResult.Candidate -> result.thinking
    is AuthoringChat.SendResult.CandidateDashboard -> result.thinking
    else -> null
}

private fun reasoningMetaOf(result: AuthoringChat.SendResult): String? = when (result) {
    is AuthoringChat.SendResult.NoJson -> result.reasoningMeta
    is AuthoringChat.SendResult.Refused -> result.reasoningMeta
    is AuthoringChat.SendResult.Candidate -> result.reasoningMeta
    is AuthoringChat.SendResult.CandidateDashboard -> result.reasoningMeta
    else -> null
}
