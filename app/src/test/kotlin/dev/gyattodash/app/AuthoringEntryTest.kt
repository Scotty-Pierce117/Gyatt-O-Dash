package dev.gyattodash.app

import dev.gyattodash.decoder.LlmProviderConfig
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #171: the pure AI entry decision and setup prompt contract shared by
 * the shell AI icon and the standalone AuthoringActivity, the entry latch, and
 * the config sync coordinator's FIFO / stale-edit / degraded-storage rules.
 */
class AuthoringEntryTest {

    private fun profile(
        id: String,
        name: String = id,
        provider: String = "openai",
        baseUrl: String = "",
        apiKey: String = "key",
        model: String = "gpt-5-mini",
        supportsImages: Boolean = true,
        supportsThinking: Boolean = true,
    ) = AiProfile(
        id = id,
        name = name,
        provider = provider,
        baseUrl = baseUrl,
        apiKey = apiKey,
        model = model,
        supportsImages = supportsImages,
        supportsThinking = supportsThinking,
    )

    private fun sampleState() = AuthoringProfilesState(
        profiles = listOf(
            profile(
                id = "p1",
                name = "Home",
                provider = "openai",
                apiKey = "k1",
                model = "gpt-4o",
            ),
            profile(
                id = "p2",
                name = "Local",
                provider = "compatible",
                baseUrl = "http://localhost:11434/v1",
                apiKey = "",
                model = "llama3",
            ),
        ),
        activeId = "p1",
        reasoningEffort = "",
    )

    @Test
    fun `entry opens normally when the active profile is usable`() {
        val state = AuthoringProfilesState(
            profiles = listOf(
                profile("p1", provider = "openai", apiKey = "", model = "gpt-5-mini"),
                profile("p2", provider = "compatible", baseUrl = "http://localhost:11434/v1", apiKey = "", model = "llama3"),
            ),
            activeId = "p2",
        )
        assertEquals(AuthoringEntryDecision.Open, AuthoringEntryDecision.forState(state))
    }

    @Test
    fun `entry selects the earliest usable profile when the active one is unusable`() {
        val state = AuthoringProfilesState(
            profiles = listOf(
                profile("p1", model = ""),
                profile("p2", apiKey = "  "),
                profile("p3", provider = "google", apiKey = "g", model = "gemini-2.5-pro"),
                profile("p4", provider = "anthropic", apiKey = "a", model = "claude-sonnet"),
            ),
            activeId = "p2",
        )
        assertEquals(
            AuthoringEntryDecision.SelectFirstUsable("p3"),
            AuthoringEntryDecision.forState(state),
        )
    }

    @Test
    fun `entry ignores capability toggles during the decision`() {
        val state = AuthoringProfilesState(
            profiles = listOf(
                profile(
                    "p1",
                    provider = "compatible",
                    baseUrl = "http://localhost:11434/v1",
                    apiKey = "",
                    model = "llama3",
                    supportsImages = false,
                    supportsThinking = false,
                ),
            ),
            activeId = "p1",
        )
        assertEquals(AuthoringEntryDecision.Open, AuthoringEntryDecision.forState(state))
    }

    @Test
    fun `entry shows the setup prompt when no saved profile is usable`() {
        val noneUsable = AuthoringProfilesState(
            profiles = listOf(
                profile("p1", provider = "openai", apiKey = "", model = "gpt-5-mini"),
                profile("p2", provider = "compatible", baseUrl = "  ", apiKey = "", model = "llama3"),
                profile("p3", provider = "claude", apiKey = "k", model = " "),
            ),
            activeId = "p1",
        )
        assertEquals(AuthoringEntryDecision.ShowSetupPrompt, AuthoringEntryDecision.forState(noneUsable))
        assertEquals(
            AuthoringEntryDecision.ShowSetupPrompt,
            AuthoringEntryDecision.forState(AuthoringProfilesState()),
        )
    }

    @Test
    fun `entry defers while loading and treats unavailable storage as no usable profile`() {
        assertNull(AuthoringEntryDecision.whenLoaded(profiles = null, unavailable = false))
        assertEquals(
            AuthoringEntryDecision.ShowSetupPrompt,
            AuthoringEntryDecision.whenLoaded(profiles = null, unavailable = true),
        )
        val usable = AuthoringProfilesState(profiles = listOf(profile("p1")), activeId = "p1")
        assertEquals(
            AuthoringEntryDecision.Open,
            AuthoringEntryDecision.whenLoaded(profiles = usable, unavailable = false),
        )
    }

    @Test
    fun `entry decides from non-null profiles even when unavailable flag is set`() {
        val usable = AuthoringProfilesState(profiles = listOf(profile("p1")), activeId = "p1")
        assertEquals(
            AuthoringEntryDecision.Open,
            AuthoringEntryDecision.whenLoaded(profiles = usable, unavailable = true),
        )
        val unusable = AuthoringProfilesState(
            profiles = listOf(profile("p1", apiKey = "")),
            activeId = "p1",
        )
        assertEquals(
            AuthoringEntryDecision.ShowSetupPrompt,
            AuthoringEntryDecision.whenLoaded(profiles = unusable, unavailable = true),
        )
    }

    @Test
    fun `setup prompt copy matches the settled Material 3 dialog contract`() {
        assertEquals("AI authoring isn't set up", AuthoringSetupPrompt.TITLE)
        assertTrue(AuthoringSetupPrompt.BODY.contains("Settings → AI authoring"))
        assertEquals("Open AI authoring", AuthoringSetupPrompt.OPEN)
        assertEquals("Not now", AuthoringSetupPrompt.NOT_NOW)
    }

    // -- Entry latch ----------------------------------------------------------

    @Test
    fun `entry gate waits for loading and latches open even after later hiccups`() {
        val gate = AuthoringEntryGate()
        assertEquals(AuthoringEntryGateState.Waiting, gate.resolve(null))
        assertEquals(AuthoringEntryGateState.Open, gate.resolve(AuthoringEntryDecision.Open))
        // Returning from a file picker or Definitions with unavailable storage
        // must not tear down the already-open authoring host.
        assertEquals(AuthoringEntryGateState.Open, gate.resolve(null))
        assertEquals(AuthoringEntryGateState.Open, gate.resolve(AuthoringEntryDecision.ShowSetupPrompt))
        assertEquals(AuthoringEntryGateState.Open, gate.current)
    }

    @Test
    fun `entry gate requests the first-usable auto-switch only once then latches open`() {
        val gate = AuthoringEntryGate()
        assertEquals(
            AuthoringEntryGateState.SelectAndOpen("p2"),
            gate.resolve(AuthoringEntryDecision.SelectFirstUsable("p2")),
        )
        assertTrue(gate.markSelectionRequested("p2"))
        assertEquals(AuthoringEntryGateState.Open, gate.current)
        assertFalse(gate.markSelectionRequested("p2"))
        assertFalse(gate.markSelectionRequested("p1"))
        assertEquals(AuthoringEntryGateState.Open, gate.resolve(null))
        assertEquals(AuthoringEntryGateState.Open, gate.resolve(AuthoringEntryDecision.ShowSetupPrompt))
    }

    @Test
    fun `entry gate prompts before opening and stays latched to the prompt`() {
        val gate = AuthoringEntryGate()
        assertEquals(
            AuthoringEntryGateState.SetupPrompt,
            gate.resolve(AuthoringEntryDecision.ShowSetupPrompt),
        )
        assertEquals(AuthoringEntryGateState.SetupPrompt, gate.resolve(AuthoringEntryDecision.Open))
        assertFalse(gate.markSelectionRequested("p1"))
    }

    // -- Config sync coordinator ---------------------------------------------

    private class ManualExecutor {
        val tasks = ArrayDeque<() -> Unit>()
        val pending: Int get() = tasks.size

        fun submit(task: () -> Unit) {
            tasks.addLast(task)
        }

        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().invoke()
        }
    }

    private class FakeProfileStore(
        var state: AuthoringProfilesState,
        var healthy: Boolean = true,
    ) : AuthoringConfigStore {
        var reads = 0
        var writes = 0

        override fun load(): LlmProviderConfig =
            state.activeConfig ?: LlmProviderConfig(provider = "")

        override fun save(config: LlmProviderConfig) {
            saveProfiles(AuthoringProfiles.updateActiveConfig(state, config))
        }

        override fun loadProfiles(): AuthoringProfilesState = state

        override fun saveProfiles(state: AuthoringProfilesState) {
            if (!healthy) return
            writes += 1
            this.state = state
        }

        override fun loadProfilesOutcome(): AuthoringProfilesLoad {
            reads += 1
            return if (healthy) {
                AuthoringProfilesLoad.Healthy(state)
            } else {
                AuthoringProfilesLoad.Unavailable("storage unreadable")
            }
        }
    }

    private class CoordinatorHarness(
        initial: AuthoringProfilesState,
        healthy: Boolean = true,
    ) {
        val store = FakeProfileStore(initial, healthy)
        val executor = ManualExecutor()
        val published = mutableListOf<AuthoringConfigSnapshot>()
        val coordinator = AuthoringConfigCoordinator(
            store = store,
            executor = { task -> executor.submit(task) },
            post = { action -> action() },
            onSnapshot = { next -> published += next },
        )
    }

    @Test
    fun `coordinator skips a duplicate cold-start resume refresh then refreshes on later resume`() {
        val harness = CoordinatorHarness(sampleState())
        harness.coordinator.start()
        assertEquals(1, harness.executor.pending)
        harness.coordinator.refreshOnResume()
        assertEquals(1, harness.executor.pending)
        harness.executor.runAll()
        assertEquals(sampleState(), harness.coordinator.snapshot.profiles)
        assertFalse(harness.coordinator.snapshot.unavailable)
        assertEquals(1, harness.store.reads)

        harness.coordinator.refreshOnResume()
        assertEquals(1, harness.executor.pending)
        harness.executor.runAll()
        assertEquals(2, harness.store.reads)
        assertEquals(0, harness.store.writes)
    }

    @Test
    fun `coordinator keeps standalone switch and applies shell edit queued before refresh completes`() {
        val harness = CoordinatorHarness(sampleState())
        harness.coordinator.start()
        harness.executor.runAll()
        assertEquals(sampleState(), harness.coordinator.snapshot.profiles)

        // A standalone window switches active to p2 and edits it.
        harness.store.state = sampleState().copy(
            profiles = sampleState().profiles.map { profile ->
                if (profile.id == "p2") profile.copy(model = "llama3.2") else profile
            },
            activeId = "p2",
            reasoningEffort = "high",
        )
        val staleConfig = harness.coordinator.snapshot.profiles!!.activeConfig!!
        assertEquals("p1", harness.coordinator.snapshot.profiles!!.activeId)

        // Resume refresh starts first; the shell edit is queued behind it on
        // the FIFO worker before the refresh result can publish.
        harness.coordinator.refreshOnResume()
        harness.coordinator.update(staleConfig.copy(reasoningEffort = "low"))
        assertEquals(2, harness.executor.pending)
        harness.executor.runAll()

        val stored = harness.store.state
        assertEquals("p2", stored.activeId)
        assertEquals("llama3.2", stored.profiles.first { it.id == "p2" }.model)
        assertEquals("low", stored.reasoningEffort)
        assertEquals(stored, harness.coordinator.snapshot.profiles)
        assertEquals(1, harness.store.writes)
    }

    @Test
    fun `coordinator select queued before refresh completes preserves standalone profile changes`() {
        val harness = CoordinatorHarness(sampleState())
        harness.coordinator.start()
        harness.executor.runAll()

        // Standalone adds a third profile while the shell still shows two.
        harness.store.state = sampleState().copy(
            profiles = sampleState().profiles + profile(
                id = "p3",
                name = "New",
                provider = "google",
                apiKey = "g",
                model = "gemini-2.5-pro",
            ),
            activeId = "p1",
        )
        harness.coordinator.refreshOnResume()
        harness.coordinator.select("p2")
        harness.executor.runAll()

        val stored = harness.store.state
        assertEquals(listOf("p1", "p2", "p3"), stored.profiles.map { it.id })
        assertEquals("p2", stored.activeId)
        assertEquals(stored, harness.coordinator.snapshot.profiles)
    }

    @Test
    fun `coordinator selecting the already-active profile is a true no-op`() {
        val harness = CoordinatorHarness(sampleState())
        harness.coordinator.start()
        harness.executor.runAll()
        val publishedBefore = harness.published.size

        harness.coordinator.select("p1")
        assertEquals(0, harness.executor.pending)
        assertEquals(0, harness.store.writes)
        assertEquals(publishedBefore, harness.published.size)
        assertEquals(sampleState(), harness.coordinator.snapshot.profiles)
    }

    @Test
    fun `coordinator refuses writes while unavailable and recovers on reload`() {
        val harness = CoordinatorHarness(sampleState(), healthy = false)
        harness.coordinator.start()
        harness.executor.runAll()
        assertNull(harness.coordinator.snapshot.profiles)
        assertTrue(harness.coordinator.snapshot.unavailable)
        assertEquals(0, harness.store.writes)

        val staleConfig = sampleState().activeConfig!!
        harness.coordinator.select("p2")
        harness.coordinator.update(staleConfig.copy(model = "gpt-5"))
        assertEquals(0, harness.executor.pending)
        assertEquals(0, harness.store.writes)

        harness.store.healthy = true
        harness.coordinator.reload()
        assertNull(harness.coordinator.snapshot.profiles)
        assertFalse(harness.coordinator.snapshot.unavailable)
        assertEquals(1, harness.executor.pending)
        harness.executor.runAll()
        assertEquals(sampleState(), harness.coordinator.snapshot.profiles)
        assertFalse(harness.coordinator.snapshot.unavailable)

        harness.coordinator.select("p2")
        harness.executor.runAll()
        assertEquals("p2", harness.store.state.activeId)
        assertEquals(1, harness.store.writes)
    }

    @Test
    fun `config persistence serializes queued work in FIFO order`() {
        val events = CopyOnWriteArrayList<String>()
        AuthoringConfigPersistence.submit {
            events += "first-start"
            Thread.sleep(30)
            events += "first-end"
        }
        AuthoringConfigPersistence.submit { events += "second" }
        val seen = runBlocking {
            AuthoringConfigPersistence.onWorker {
                events += "read"
                events.toList()
            }
        }
        assertEquals(listOf("first-start", "first-end", "second", "read"), seen)
    }
}
