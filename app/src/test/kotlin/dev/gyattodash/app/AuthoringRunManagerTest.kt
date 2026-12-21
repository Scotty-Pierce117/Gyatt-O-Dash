package dev.gyattodash.app

import dev.gyattodash.decoder.HttpRequest
import dev.gyattodash.decoder.HttpResponse
import dev.gyattodash.decoder.HttpTransport
import dev.gyattodash.decoder.LlmMessage
import dev.gyattodash.decoder.LlmProviderConfig
import dev.gyattodash.decoder.LlmStreamEvent
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Issue #92: the app-scoped authoring run manager survives UI detach,
 * persists completed turns once, stops the foreground-service host once, and
 * exposes reattachable live/completed state.
 */
class AuthoringRunManagerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class RecordingHost : AuthoringRunHost {
        val started = CopyOnWriteArrayList<AuthoringRun>()
        val finished = CopyOnWriteArrayList<AuthoringRun>()

        override fun onRunStarted(run: AuthoringRun) {
            started += run
        }

        override fun onRunFinished(run: AuthoringRun) {
            finished += run
        }
    }

    private class FakeConfigStore(var config: LlmProviderConfig) : AuthoringConfigStore {
        override fun load(): LlmProviderConfig = config
        override fun save(config: LlmProviderConfig) {
            this.config = config
        }
    }

    private class FakeTransport(
        private val reply: (HttpRequest) -> HttpResponse,
    ) : HttpTransport {
        val requests = CopyOnWriteArrayList<HttpRequest>()
        override fun execute(request: HttpRequest): HttpResponse {
            requests += request
            return reply(request)
        }
    }

    private class GatedSender(
        private val result: AuthoringChat.SendResult,
    ) : AuthoringTurnSender {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        @Volatile var receivedHistory: List<LlmMessage> = emptyList()
        @Volatile var receivedOptions: AuthoringChat.StreamOptions? = null

        override fun send(
            history: List<LlmMessage>,
            userText: String,
            options: AuthoringChat.StreamOptions,
            onEvent: (LlmStreamEvent) -> Unit,
        ): AuthoringChat.SendResult {
            receivedHistory = history
            receivedOptions = options
            onEvent(LlmStreamEvent.ThinkingDelta("plan "))
            Thread.sleep(90)
            onEvent(LlmStreamEvent.TextDelta("streamed reply"))
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
            if (options.cancellation?.isCancelled == true) {
                return AuthoringChat.SendResult.Cancelled()
            }
            return result
        }
    }

    private fun conversations(): AuthoringConversations =
        AuthoringConversations(temp.newFolder())

    private fun request(
        conversationId: String? = null,
        token: Int = 1,
        host: String = "main",
        text: String = "Make an oil pressure dial",
        target: ConversationTarget = ConversationTarget(),
        photos: List<PreparedPhoto> = emptyList(),
        returnToEditor: Boolean = false,
        reasoningEffort: String? = null,
    ) = AuthoringRunRequest(
        host = host,
        conversationId = conversationId,
        newChatToken = token,
        target = target,
        existingTitle = null,
        userText = text,
        photos = photos,
        returnToEditor = returnToEditor,
        reasoningEffort = reasoningEffort,
    )

    private fun ids(): () -> String {
        val counter = AtomicInteger(0)
        return { "run-${counter.incrementAndGet()}" }
    }

    private fun waitUntil(message: String, timeoutMs: Long = 4_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(5)
        }
        assertTrue(message, condition())
    }

    private fun completed(manager: AuthoringRunManager): AuthoringRun {
        waitUntil("run should complete") {
            manager.run.value?.status == AuthoringRunStatus.Completed
        }
        return manager.run.value!!
    }

    @Test
    fun `run survives UI detach completes once and reattaches to reply and candidate`() {
        val store = conversations()
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        val sender = GatedSender(
            AuthoringChat.SendResult.Candidate(
                reply = "Here is your gauge.",
                gaugeJson = """{"name":"Oil Pressure Dial"}""",
                gaugeName = "Oil Pressure Dial",
            ),
        )
        val photo = PreparedPhoto(bytes = byteArrayOf(1, 2, 3), name = "ref.jpg")
        val started = manager.start(request(photos = listOf(photo)), sender)
        assertTrue(started is AuthoringRunStart.Started)
        assertEquals("run-1", (started as AuthoringRunStart.Started).runId)
        assertTrue(manager.isRunning())
        assertTrue(sender.started.await(4, TimeUnit.SECONDS))

        // Conversation record is created at send start so a recreated host can
        // discover the in-flight chat; nothing is lost if the UI detaches.
        val live = manager.run.value!!
        assertEquals(AuthoringRunStatus.Running, live.status)
        val conversationId = live.conversationId
        assertNotNull(conversationId)
        assertNotNull(store.load(conversationId!!))
        waitUntil("live streaming state should be visible") {
            val run = manager.run.value
            run?.streamingThinking == "plan " && run.streamingText == "streamed reply"
        }
        assertEquals(1, host.started.size)
        assertTrue(host.finished.isEmpty())

        // The composable/UI may detach here; releasing the provider finishes
        // the application-scoped run in the background.
        sender.release.countDown()
        val done = completed(manager)
        assertEquals("run-1", done.id)
        assertEquals(1, host.started.size)
        assertEquals(1, host.finished.size)
        assertFalse(manager.isRunning())
        assertEquals(conversationId, manager.discoverableConversationId("main"))
        assertNull(manager.discoverableConversationId("standalone"))

        val completion = done.completion!!
        val conv = completion.conversation!!
        assertEquals(conversationId, conv.id)
        assertEquals("Make an oil pressure dial", conv.messages[0].content)
        assertEquals(ConversationRole.USER, conv.messages[0].role)
        assertEquals("Here is your gauge.", conv.messages[1].content)
        assertEquals(ConversationRole.ASSISTANT, conv.messages[1].role)
        assertEquals("plan ", conv.messages[1].thinking)
        assertEquals(
            ConversationCandidate(ConversationTargetKind.GAUGE, "Oil Pressure Dial"),
            conv.messages[1].candidate,
        )
        assertTrue(conv.messages[1].candidateChecked)
        assertEquals(ConversationRole.NOTICE, conv.messages[2].role)
        assertTrue(conv.messages[2].content.contains("Validated \"Oil Pressure Dial\""))
        assertTrue(conv.messages[2].content.contains("Add to library"))
        assertFalse(conv.messages[2].content.contains("Use in editor"))
        // The completed reply maps to exactly one design card in the
        // transcript; there is no separate legacy pending card/item.
        val cards = conv.messages.mapNotNull(DesignCardMapper::forMessage)
        assertEquals(1, cards.size)
        assertEquals(
            DesignCard(
                kind = ConversationTargetKind.GAUGE,
                name = "Oil Pressure Dial",
                kindLabel = "Gauge",
            ),
            cards.single(),
        )
        val candidate = completion.candidateGauge!!
        assertEquals("""{"name":"Oil Pressure Dial"}""", candidate.gaugeJson)
        assertEquals("Oil Pressure Dial", candidate.prefillName)
        assertFalse(completion.restoreDraft)

        // Persisted once; re-reading/reattaching does not duplicate messages.
        val stored = store.load(conversationId)!!
        assertEquals(3, stored.messages.size)
        repeat(3) {
            assertEquals(AuthoringRunStatus.Completed, manager.run.value?.status)
            assertEquals(3, store.load(conversationId)!!.messages.size)
        }
        val taken = manager.takeGaugeCandidate("run-1")
        assertEquals(candidate, taken)
        assertNull(manager.takeGaugeCandidate("run-1"))
        // Duplicate cancel/finish paths never stop the host a second time.
        manager.cancel("run-1")
        assertEquals(1, host.finished.size)
        assertEquals(3, store.load(conversationId)!!.messages.size)
    }

    @Test
    fun `request reasoning effort override flows into stream options including explicit Auto`() {
        val store = conversations()
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        val noJson = AuthoringChat.SendResult.NoJson(reply = "ok", message = "No JSON.")

        val autoSender = GatedSender(noJson)
        manager.start(request(token = 1, reasoningEffort = ""), autoSender)
        assertTrue(autoSender.started.await(4, TimeUnit.SECONDS))
        assertEquals("", autoSender.receivedOptions?.reasoningEffort)
        autoSender.release.countDown()
        completed(manager)

        val overrideSender = GatedSender(noJson)
        manager.start(request(token = 2, text = "next", reasoningEffort = "xhigh"), overrideSender)
        assertTrue(overrideSender.started.await(4, TimeUnit.SECONDS))
        assertEquals("xhigh", overrideSender.receivedOptions?.reasoningEffort)
        overrideSender.release.countDown()
        waitUntil("second run completes") {
            manager.run.value?.id == "run-2" &&
                manager.run.value?.status == AuthoringRunStatus.Completed
        }

        val defaultSender = GatedSender(noJson)
        manager.start(request(token = 3, text = "third"), defaultSender)
        assertTrue(defaultSender.started.await(4, TimeUnit.SECONDS))
        assertNull(defaultSender.receivedOptions?.reasoningEffort)
        defaultSender.release.countDown()
        waitUntil("third run completes") {
            manager.run.value?.id == "run-3" &&
                manager.run.value?.status == AuthoringRunStatus.Completed
        }
    }

    @Test
    fun `return-to-editor candidate notice uses Use in editor wording`() {
        val store = conversations()
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        manager.start(
            request(returnToEditor = true),
            AuthoringTurnSender { _, _, _, _ ->
                AuthoringChat.SendResult.Candidate(
                    reply = "Here is your gauge.",
                    gaugeJson = """{"name":"Oil Pressure Dial"}""",
                    gaugeName = "Oil Pressure Dial",
                )
            },
        )
        val done = completed(manager)
        assertTrue(done.returnToEditor)
        val conv = done.completion!!.conversation!!
        val notice = conv.messages.first { it.role == ConversationRole.NOTICE }.content
        assertTrue(notice.contains("Validated \"Oil Pressure Dial\""))
        assertTrue(notice.contains("Use in editor"))
        assertTrue(notice.contains("gauge editor"))
        assertFalse(notice.contains("Add to library"))
        assertNotNull(done.completion?.candidateGauge)
        assertEquals(1, host.finished.size)
    }

    @Test
    fun `cancel clears busy restores draft and persists stopped notice once`() {
        val store = conversations()
        val existing = store.create(target = ConversationTarget(kind = ConversationTargetKind.GAUGE))
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        val sender = object : AuthoringTurnSender {
            val started = CountDownLatch(1)
            override fun send(
                history: List<LlmMessage>,
                userText: String,
                options: AuthoringChat.StreamOptions,
                onEvent: (LlmStreamEvent) -> Unit,
            ): AuthoringChat.SendResult {
                onEvent(LlmStreamEvent.TextDelta("partial"))
                started.countDown()
                while (options.cancellation?.isCancelled != true) Thread.sleep(5)
                return AuthoringChat.SendResult.Cancelled()
            }
        }
        val started = manager.start(
            request(conversationId = existing.id, text = "Make it red"),
            sender,
        )
        assertTrue(started is AuthoringRunStart.Started)
        assertTrue(sender.started.await(4, TimeUnit.SECONDS))
        assertTrue(manager.isRunning())

        manager.cancel("run-1")
        val done = completed(manager)
        assertFalse(manager.isRunning())
        assertEquals(1, host.finished.size)
        val completion = done.completion!!
        assertTrue(completion.restoreDraft)
        assertEquals("Make it red", done.userText)
        assertNull(completion.candidateGauge)
        val stored = store.load(existing.id)!!
        assertEquals(1, stored.messages.size)
        assertEquals(ConversationRole.NOTICE, stored.messages[0].role)
        assertEquals("Stopped.", stored.messages[0].content)
        assertNull(stored.messages[0].refusal)
        assertEquals(1, host.finished.size)

        // A cancelled run leaves the manager free for the next send.
        val next = GatedSender(
            AuthoringChat.SendResult.NoJson(reply = "plain reply", message = "No JSON."),
        )
        val restarted = manager.start(request(conversationId = existing.id, text = "next"), next)
        assertTrue(restarted is AuthoringRunStart.Started)
        assertTrue(next.started.await(4, TimeUnit.SECONDS))
        next.release.countDown()
        waitUntil("second run completes") {
            manager.run.value?.id == "run-2" &&
                manager.run.value?.status == AuthoringRunStatus.Completed
        }
        assertEquals(2, host.finished.size)
    }

    @Test
    fun `provider failure persists the failure notice and keeps the draft restorable`() {
        val store = conversations()
        val existing = store.create()
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        val sender = AuthoringTurnSender { _, _, _, _ ->
            AuthoringChat.SendResult.Failed("The provider request failed: offline")
        }
        manager.start(request(conversationId = existing.id, text = "Try again"), sender)
        val done = completed(manager)
        val completion = done.completion!!
        assertTrue(completion.restoreDraft)
        assertNull(completion.ephemeralNotice)
        assertEquals("Try again", done.userText)
        val stored = store.load(existing.id)!!
        assertEquals(1, stored.messages.size)
        assertEquals(ConversationRole.NOTICE, stored.messages[0].role)
        assertEquals("The provider request failed: offline", stored.messages[0].content)
        assertNull(stored.messages[0].refusal)
        assertEquals(1, host.finished.size)
    }

    @Test
    fun `refused gauge run persists the rejected reply and a structured refusal notice outside provider history`() {
        val store = conversations()
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        val rejectedReply = "Here is the bad gauge: {\"schema_version\":2}"
        val sender = AuthoringTurnSender { _, _, _, _ ->
            AuthoringChat.SendResult.Refused(
                reply = rejectedReply,
                message = "warn must be <= range max",
                kind = ConversationTargetKind.GAUGE,
            )
        }
        manager.start(
            request(
                text = "Make an oil pressure dial",
                target = ConversationTarget(kind = ConversationTargetKind.GAUGE),
            ),
            sender,
        )
        val done = completed(manager)
        val completion = done.completion!!
        assertFalse(completion.restoreDraft)
        assertNull(completion.ephemeralNotice)
        assertNull(completion.candidateGauge)
        assertNull(completion.candidateDashboard)

        val conversationId = done.conversationId!!
        val stored = store.load(conversationId)!!
        assertEquals(3, stored.messages.size)
        assertEquals(ConversationRole.USER, stored.messages[0].role)
        assertEquals("Make an oil pressure dial", stored.messages[0].content)
        assertEquals(ConversationRole.ASSISTANT, stored.messages[1].role)
        assertEquals(rejectedReply, stored.messages[1].content)
        assertEquals(ConversationRole.NOTICE, stored.messages[2].role)
        assertEquals(
            "The design was refused: warn must be <= range max",
            stored.messages[2].content,
        )
        assertEquals(
            ConversationRefusal("warn must be <= range max", ConversationTargetKind.GAUGE),
            stored.messages[2].refusal,
        )

        // Reloading from disk keeps the metadata; provider history keeps the
        // rejected assistant reply and excludes the refusal notice.
        val reloaded = store.load(conversationId)!!
        assertEquals(stored.messages[2].refusal, reloaded.messages[2].refusal)
        val history = store.llmHistory(conversationId, reloaded)
        assertEquals(listOf("user", "assistant"), history.map { it.role })
        assertEquals(rejectedReply, history[1].content)
        assertTrue(history.none { it.content.contains("The design was refused") })
        assertEquals(1, host.finished.size)
    }

    @Test
    fun `refused dashboard run records the dashboard kind in the refusal notice`() {
        val store = conversations()
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        val sender = AuthoringTurnSender { _, _, _, _ ->
            AuthoringChat.SendResult.Refused(
                reply = "{\"kind\":\"gdash\"}",
                message = "missing channels map",
                kind = ConversationTargetKind.DASHBOARD,
            )
        }
        manager.start(
            request(
                text = "Make a dashboard",
                target = ConversationTarget(kind = ConversationTargetKind.DASHBOARD),
            ),
            sender,
        )
        val done = completed(manager)
        val stored = store.load(done.conversationId!!)!!
        assertEquals(3, stored.messages.size)
        assertEquals(ConversationRole.NOTICE, stored.messages[2].role)
        assertEquals("The design was refused: missing channels map", stored.messages[2].content)
        assertEquals(
            ConversationRefusal("missing channels map", ConversationTargetKind.DASHBOARD),
            stored.messages[2].refusal,
        )
        assertEquals(1, host.finished.size)
    }

    @Test
    fun `dashboard candidate stays pending across reattach until taken or dismissed`() {
        val store = conversations()
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        val sender = AuthoringTurnSender { _, _, _, _ ->
            AuthoringChat.SendResult.CandidateDashboard(
                reply = "Dashboard ready.",
                dashboardJson = """{"kind":"gdash"}""",
                suggestedName = "Track Dash",
            )
        }
        manager.start(request(text = "Make a dashboard"), sender)
        val done = completed(manager)
        val candidate = done.completion?.candidateDashboard
        assertNotNull(candidate)
        assertEquals("Track Dash", candidate!!.suggestedName)
        assertTrue(done.completion?.restoreDraft == false)
        val cards = done.completion?.conversation?.messages.orEmpty()
            .mapNotNull(DesignCardMapper::forMessage)
        assertEquals(
            listOf(
                DesignCard(
                    kind = ConversationTargetKind.DASHBOARD,
                    name = "Track Dash",
                    kindLabel = "Dashboard",
                ),
            ),
            cards,
        )
        // Reattach/observe repeatedly: the candidate remains discoverable.
        assertEquals(candidate, manager.run.value?.completion?.candidateDashboard)
        assertEquals(candidate, manager.takeDashboardCandidate("run-1"))
        assertNull(manager.run.value?.completion?.candidateDashboard)
        assertNull(manager.takeDashboardCandidate("run-1"))
        assertEquals(1, host.finished.size)
    }

    @Test
    fun `one active run per process blocks a new send and stops the host once`() {
        val store = conversations()
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        val sender = GatedSender(
            AuthoringChat.SendResult.NoJson(reply = "reply", message = "No JSON."),
        )
        manager.start(request(token = 1), sender)
        assertTrue(sender.started.await(4, TimeUnit.SECONDS))

        val second = manager.start(
            request(token = 2, text = "Another chat"),
            AuthoringTurnSender { _, _, _, _ -> error("must not run while busy") },
        )
        assertEquals(AuthoringRunStart.Busy, second)
        assertEquals(1, host.started.size)
        assertEquals("run-1", manager.run.value?.id)

        sender.release.countDown()
        completed(manager)
        assertEquals(1, host.finished.size)
        manager.cancel("run-1")
        assertEquals(1, host.finished.size)

        val next = AuthoringTurnSender { _, _, _, _ ->
            AuthoringChat.SendResult.NoJson(reply = "second", message = "No JSON.")
        }
        val started = manager.start(request(token = 2, text = "Second send"), next)
        assertEquals("run-2", (started as AuthoringRunStart.Started).runId)
        waitUntil("second run completes") {
            manager.run.value?.id == "run-2" &&
                manager.run.value?.status == AuthoringRunStatus.Completed
        }
        assertEquals(2, host.started.size)
        assertEquals(2, host.finished.size)
    }

    @Test
    fun `background completion never auto opens preview and screen keys isolate chats`() {
        assertTrue(AuthoringResultPresentation.shouldAutoOpen(active = true, resumed = true, observedLiveRun = true))
        assertFalse(AuthoringResultPresentation.shouldAutoOpen(active = true, resumed = false, observedLiveRun = true))
        assertFalse(AuthoringResultPresentation.shouldAutoOpen(active = false, resumed = true, observedLiveRun = true))
        assertFalse(AuthoringResultPresentation.shouldAutoOpen(active = true, resumed = true, observedLiveRun = false))

        val run = AuthoringRun(
            id = "run-1",
            host = "main",
            originConversationId = null,
            newChatToken = 2,
            status = AuthoringRunStatus.Completed,
            conversationId = "conv1",
            userText = "hi",
            userPhotos = emptyList(),
        )
        assertTrue(authoringRunMatchesScreen(run, "main", null, 2))
        assertFalse(authoringRunMatchesScreen(run, "main", null, 3))
        assertFalse(authoringRunMatchesScreen(run, "standalone", null, 2))
        assertTrue(authoringRunMatchesScreen(run, "main", "conv1", 99))
        assertFalse(authoringRunMatchesScreen(run, "main", "conv2", 2))

        assertEquals(
            "Authoring a gauge design",
            AuthoringNotificationCopy.inProgressText(ConversationTargetKind.GAUGE),
        )
        assertEquals(
            "Authoring a dashboard design",
            AuthoringNotificationCopy.inProgressText(ConversationTargetKind.DASHBOARD),
        )
        assertEquals(
            "Authoring a gauge or dashboard design",
            AuthoringNotificationCopy.inProgressText(ConversationTargetKind.UNSET),
        )
    }

    @Test
    fun `active conversation detection matches only the running reply conversation`() {
        val store = conversations()
        val existing = store.create(title = "Running chat")
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        assertNull(manager.activeConversationId())
        assertFalse(manager.cancelForDeletion(existing.id))

        val sender = GatedSender(
            AuthoringChat.SendResult.NoJson(reply = "plain reply", message = "No JSON."),
        )
        val started = manager.start(request(conversationId = existing.id, text = "Revise"), sender)
        assertTrue(started is AuthoringRunStart.Started)
        assertTrue(sender.started.await(4, TimeUnit.SECONDS))
        assertEquals(existing.id, manager.activeConversationId())
        assertFalse(manager.cancelForDeletion("some-other-conversation"))
        assertTrue(manager.isRunning())
        assertTrue(manager.cancelForDeletion(existing.id))
        sender.release.countDown()
        waitUntil("cancelled-for-deletion run completes") {
            manager.run.value?.status == AuthoringRunStatus.Completed
        }
        assertFalse(manager.isRunning())
        assertNull(manager.activeConversationId())
        assertFalse(manager.cancelForDeletion(existing.id))
        assertEquals(1, host.finished.size)
    }

    @Test
    fun `cancelled-for-deletion reply never writes late notice or reply into the restored conversation`() {
        val store = conversations()
        val existing = store.create(title = "Keep me")
        store.appendMessage(existing.id, ConversationRole.USER, "Earlier prompt")
        store.appendMessage(existing.id, ConversationRole.ASSISTANT, "Earlier reply")
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val sender = AuthoringTurnSender { _, _, _, onEvent ->
            onEvent(LlmStreamEvent.TextDelta("late reply"))
            started.countDown()
            while (release.count > 0L) {
                try {
                    release.await(5, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    // Simulate a provider that finishes late despite cancellation.
                }
            }
            AuthoringChat.SendResult.Candidate(
                reply = "Late reply.",
                gaugeJson = """{"name":"Late"}""",
                gaugeName = "Late",
            )
        }
        manager.start(request(conversationId = existing.id, text = "Revise it"), sender)
        assertTrue(started.await(4, TimeUnit.SECONDS))
        assertTrue(manager.cancelForDeletion(existing.id))

        val token = (store.deleteForUndo(existing.id) as ConversationDeleteResult.Ok).token
        assertNull(store.load(existing.id))
        assertTrue(store.restoreDeleted(token) is ConversationRestoreResult.Ok)

        release.countDown()
        waitUntil("cancelled-for-deletion run completes") {
            manager.run.value?.status == AuthoringRunStatus.Completed
        }
        assertFalse(manager.isRunning())
        assertEquals(1, host.finished.size)
        assertNull(manager.run.value?.conversationId)
        assertNull(manager.run.value?.completion?.conversation)
        assertNull(manager.run.value?.completion?.candidateGauge)

        val restored = store.load(existing.id)!!
        assertEquals(2, restored.messages.size)
        assertEquals("Earlier prompt", restored.messages[0].content)
        assertEquals("Earlier reply", restored.messages[1].content)
        assertTrue(restored.messages.none { it.role == ConversationRole.NOTICE })
    }

    @Test
    fun `cancelled-for-deletion reply does not write into a trashed conversation or create a new one`() {
        val store = conversations()
        val existing = store.create(title = "Trash me")
        store.appendMessage(existing.id, ConversationRole.USER, "Earlier prompt")
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val sender = AuthoringTurnSender { _, _, options, _ ->
            started.countDown()
            // Ignore cancellation and finish late.
            while (release.count > 0L) {
                try {
                    release.await(5, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    // keep waiting
                }
            }
            if (options.cancellation?.isCancelled == true) {
                AuthoringChat.SendResult.Cancelled()
            } else {
                AuthoringChat.SendResult.NoJson(reply = "Late reply", message = "No JSON.")
            }
        }
        manager.start(request(conversationId = existing.id, text = "Revise it"), sender)
        assertTrue(started.await(4, TimeUnit.SECONDS))
        assertTrue(manager.cancelForDeletion(existing.id))
        val token = (store.deleteForUndo(existing.id) as ConversationDeleteResult.Ok).token
        release.countDown()
        waitUntil("cancelled-for-deletion run completes") {
            manager.run.value?.status == AuthoringRunStatus.Completed
        }
        assertTrue(store.list().isEmpty())
        assertNull(store.load(existing.id))
        assertTrue(store.restoreDeleted(token) is ConversationRestoreResult.Ok)
        val restored = store.load(existing.id)!!
        assertEquals(1, restored.messages.size)
        assertEquals("Earlier prompt", restored.messages.single().content)
        assertEquals(1, host.finished.size)
    }

    @Test
    fun `cancellation for deletion cannot slip between the finish write and completion`() {
        val store = conversations()
        val existing = store.create(title = "Race")
        store.appendMessage(existing.id, ConversationRole.USER, "Earlier prompt")
        val host = RecordingHost()
        val writeCommitted = CountDownLatch(1)
        val releaseFinish = CountDownLatch(1)
        val manager = AuthoringRunManager(
            conversations = store,
            host = host,
            newId = ids(),
            afterFinishWrite = {
                writeCommitted.countDown()
                releaseFinish.await(4, TimeUnit.SECONDS)
            },
        )
        val sender = AuthoringTurnSender { _, _, _, _ ->
            AuthoringChat.SendResult.Candidate(
                reply = "Finished reply.",
                gaugeJson = """{"name":"Late"}""",
                gaugeName = "Late",
            )
        }
        val started = manager.start(request(conversationId = existing.id, text = "Revise"), sender)
        assertTrue(started is AuthoringRunStart.Started)
        assertTrue("finish write should be committed", writeCommitted.await(4, TimeUnit.SECONDS))

        // Race deletion cancellation against the post-write lock: it must block
        // until the write and Completed transition finish together, then see a
        // completed run rather than suppressing an already-persisted reply.
        val cancelAttempted = CountDownLatch(1)
        val cancelled = AtomicBoolean(true)
        val platformThread = Thread {
            cancelAttempted.countDown()
            cancelled.set(manager.cancelForDeletion(existing.id))
        }
        platformThread.start()
        assertTrue(cancelAttempted.await(4, TimeUnit.SECONDS))
        val deadline = System.currentTimeMillis() + 2_000
        while (platformThread.state != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) {
            Thread.sleep(5)
        }
        assertEquals("cancelForDeletion must wait on the finish lock", Thread.State.BLOCKED, platformThread.state)
        releaseFinish.countDown()
        platformThread.join(4_000)
        assertFalse(platformThread.isAlive)
        assertFalse(
            "cancellation after the finish write must see the run already completed",
            cancelled.get(),
        )
        assertEquals(AuthoringRunStatus.Completed, manager.run.value?.status)
        assertEquals(1, host.finished.size)
        assertNotNull(manager.run.value?.completion?.candidateGauge)

        // Because the reply completed before deletion, the trash round-trip
        // restores it consistently with the run state.
        val token = (store.deleteForUndo(existing.id) as ConversationDeleteResult.Ok).token
        assertTrue(store.restoreDeleted(token) is ConversationRestoreResult.Ok)
        val restored = store.load(existing.id)!!
        assertTrue(
            restored.messages.any {
                it.role == ConversationRole.ASSISTANT && it.content == "Finished reply."
            },
        )
    }

    @Test
    fun `production chat sender streams through the manager with persisted history`() {
        val store = conversations()
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        val gauge = """
            {
              "schema_version": 2,
              "id": "01J8DASHGAGE00000000000000",
              "name": "Oil Pressure Dial",
              "data": {
                "channel": "oilPressure",
                "range": {"min": 0, "max": 120}
              },
              "renderer": {"id": "analog-dial"}
            }
        """.trimIndent()
        val content = kotlinx.serialization.json.JsonPrimitive(gauge).toString()
        val sse = "data: {\"choices\":[{\"delta\":{\"content\":$content}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
            "data: [DONE]\n\n"
        val transport = FakeTransport { HttpResponse(200, sse) }
        val config = FakeConfigStore(
            LlmProviderConfig(
                provider = "compatible",
                baseUrl = "http://localhost:11434/v1",
                apiKey = "",
                model = "llama3.1",
            ),
        )
        val sender = AuthoringChatTurnSender(config, "SKILL", transport)
        manager.start(request(token = 1, text = "Make a dial"), sender)
        val done = completed(manager)
        val completion = done.completion!!
        assertEquals(1, transport.requests.size)
        assertTrue(completion.conversation!!.messages.any {
            it.role == ConversationRole.ASSISTANT && it.content.contains("Oil Pressure Dial")
        })
        val candidate = completion.candidateGauge
        assertNotNull(candidate)
        assertEquals("Oil Pressure Dial", candidate!!.prefillName)
        assertEquals(1, host.finished.size)
    }

    @Test
    fun `production chat sender uses the profile snapshot captured at send time`() {
        val store = conversations()
        val host = RecordingHost()
        val manager = AuthoringRunManager(store, host, newId = ids())
        val gauge = """
            {
              "schema_version": 2,
              "id": "01J8DASHGAGE00000000000000",
              "name": "Oil Pressure Dial",
              "data": {
                "channel": "oilPressure",
                "range": {"min": 0, "max": 120}
              },
              "renderer": {"id": "analog-dial"}
            }
        """.trimIndent()
        val content = kotlinx.serialization.json.JsonPrimitive(gauge).toString()
        val sse = "data: {\"choices\":[{\"delta\":{\"content\":$content}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
            "data: [DONE]\n\n"
        val transport = FakeTransport { HttpResponse(200, sse) }
        val storeConfig = FakeConfigStore(
            LlmProviderConfig(
                provider = "openai",
                baseUrl = "",
                apiKey = "store-key",
                model = "store-model",
            ),
        )
        val snapshot = LlmProviderConfig(
            provider = "compatible",
            baseUrl = "http://localhost:11434/v1",
            apiKey = "",
            model = "snap-model",
        )
        val sender = AuthoringChatTurnSender(storeConfig, "SKILL", transport, snapshot)
        manager.start(request(token = 1, text = "Make a dial"), sender)
        val done = completed(manager)
        assertNotNull(done.completion?.candidateGauge)
        val sent = transport.requests.single()
        assertEquals("http://localhost:11434/v1/chat/completions", sent.url)
        assertTrue(sent.body.contains("snap-model"))
        assertEquals("store-model", storeConfig.config.model)
    }
}
