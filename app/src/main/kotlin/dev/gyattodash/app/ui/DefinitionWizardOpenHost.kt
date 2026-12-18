package dev.gyattodash.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.gyattodash.decoder.CatalogueDownloadState
import dev.gyattodash.decoder.DefinitionDownloads
import dev.gyattodash.decoder.DefinitionFetchResult
import dev.gyattodash.decoder.DefinitionFetcher
import dev.gyattodash.decoder.DefinitionVerifyResult
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.EcuDefinitionsStore
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface OpenLoadOutcome {
    data class Ready(val bytes: ByteArray?, val review: OpenDefinitionReview) : OpenLoadOutcome
    data class Failed(val message: String) : OpenLoadOutcome
    data object Cancelled : OpenLoadOutcome
}

/**
 * Host-side in-memory state for the open-family definition wizard (issue
 * #111): fetches bytes off the main thread, verifies them with the shared
 * decoder helper, resolves Speeduino's stored bundled definition and applies
 * Finish decisions. Heavy bytes stay in memory here, never in saved wizard
 * state; a restored Review re-fetches from its saved source descriptor.
 */
internal class OpenDefinitionFlowHost(
    private val scope: CoroutineScope,
    private val fetcher: DefinitionFetcher,
    private val store: EcuDefinitionsStore,
) {
    var bytes by mutableStateOf<ByteArray?>(null)
        private set
    var review by mutableStateOf<OpenDefinitionReview?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var progress by mutableStateOf<CatalogueDownloadState?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var finishBusy by mutableStateOf(false)
        private set
    var finishError by mutableStateOf<String?>(null)
        private set

    private var token: AtomicBoolean? = null
    private var job: Job? = null

    /** Aborts an in-flight fetch/resolve; nothing is stored on cancel. */
    fun cancel() {
        token?.set(true)
        job?.cancel()
        job = null
        token = null
        busy = false
        progress = null
    }

    /** Clears fetched bytes/review/errors when the wizard's open input changed. */
    fun invalidate() {
        if (busy) cancel()
        bytes = null
        review = null
        error = null
        progress = null
        finishError = null
    }

    /**
     * Loads the open-family review. From Step 1 Next this advances through
     * [DefinitionWizardLogic.openFetchSucceeded]; from a restored Review this
     * only repopulates the review without moving state.
     */
    fun loadOpenReview(
        state: DefinitionWizardState,
        advanceToReview: Boolean,
        onAdvance: (DefinitionWizardState) -> Unit,
    ) {
        if (busy || finishBusy) return
        val source = state.source ?: run {
            error = "Choose a definition source first."
            return
        }
        val activeToken = AtomicBoolean(false)
        token = activeToken
        busy = true
        error = null
        finishError = null
        bytes = null
        review = null
        progress = if (source.isBundled) null else CatalogueDownloadState.Downloading(0, null)
        job = scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                loadOpenSource(state, source, activeToken)
            }
            if (token !== activeToken) return@launch
            busy = false
            progress = null
            job = null
            token = null
            when (outcome) {
                OpenLoadOutcome.Cancelled -> Unit
                is OpenLoadOutcome.Failed -> {
                    error = outcome.message
                    if (advanceToReview) {
                        val reset = DefinitionWizardLogic.openFetchFailed(state)
                        if (reset != state) onAdvance(reset)
                    }
                }
                is OpenLoadOutcome.Ready -> {
                    bytes = outcome.bytes
                    review = outcome.review
                    error = null
                    if (advanceToReview) {
                        val next = DefinitionWizardLogic.openFetchSucceeded(state)
                        if (next.step == DefinitionWizardStep.REVIEW) onAdvance(next)
                    }
                }
            }
        }
    }

    private fun loadOpenSource(
        state: DefinitionWizardState,
        source: WizardSource,
        cancelToken: AtomicBoolean,
    ): OpenLoadOutcome {
        if (source.isBundled) {
            val all = runCatching { store.definitions(includeHidden = true) }.getOrElse { failure ->
                return OpenLoadOutcome.Failed(
                    failure.message ?: "The bundled Speeduino definition could not be read.",
                )
            }
            val resolved = DefinitionWizardLogic.buildOpenBundledReview(state, all)
                ?: return OpenLoadOutcome.Failed(
                    "The bundled Speeduino definition is unavailable. Reinstall the app or " +
                        "import a Speeduino .ini from storage.",
                )
            return OpenLoadOutcome.Ready(null, resolved)
        }
        val url = source.url?.takeIf { it.isNotBlank() }
            ?: return OpenLoadOutcome.Failed("This definition source has no URL to fetch.")
        if (cancelToken.get()) return OpenLoadOutcome.Cancelled
        val fetched = fetcher.fetch(
            url,
            { received, total ->
                if (!cancelToken.get()) {
                    scope.launch {
                        if (this@OpenDefinitionFlowHost.token === cancelToken && !cancelToken.get()) {
                            progress = CatalogueDownloadState.Downloading(
                                received,
                                total.takeIf { it > 0 },
                            )
                        }
                    }
                }
            },
            { cancelToken.get() },
        )
        if (fetched is DefinitionFetchResult.Cancelled || cancelToken.get()) {
            return OpenLoadOutcome.Cancelled
        }
        if (fetched is DefinitionFetchResult.Failed) return OpenLoadOutcome.Failed(fetched.message)
        val ok = fetched as DefinitionFetchResult.Ok
        scope.launch {
            if (this@OpenDefinitionFlowHost.token === cancelToken && !cancelToken.get()) {
                progress = CatalogueDownloadState.Verifying
            }
        }
        val verified = try {
            DefinitionDownloads.verify(
                bytes = ok.bytes,
                family = source.family,
                expectedSignature = source.expectedSignature,
                sha256 = source.sha256,
            )
        } catch (e: Exception) {
            DefinitionVerifyResult.Failed(
                "The downloaded file could not be verified: ${e.message ?: "verification failed"}",
            )
        }
        if (cancelToken.get()) return OpenLoadOutcome.Cancelled
        return when (verified) {
            is DefinitionVerifyResult.Failed -> OpenLoadOutcome.Failed(verified.message)
            is DefinitionVerifyResult.Ok -> {
                val all = runCatching { store.definitions(includeHidden = true) }.getOrElse { failure ->
                    return OpenLoadOutcome.Failed(
                        failure.message ?: "The ECU definitions could not be read.",
                    )
                }
                val parsed = verified.parsed
                val facts = DefinitionWizardLogic.buildOpenFetchedReview(
                    state = state,
                    signature = parsed.signature,
                    channelCount = parsed.channelCount,
                    blockSize = parsed.manifest.blockSize,
                    definitions = all,
                    finalSourceUrl = ok.sourceUrl,
                ) ?: return OpenLoadOutcome.Failed(
                    "The definition source could not be resolved. Go back and choose it again.",
                )
                OpenLoadOutcome.Ready(ok.bytes, facts)
            }
        }
    }

    /** Writes/activates only on Finish; errors stay on Review. */
    fun finishOpen(
        decision: DefinitionWizardFinish,
        bytes: ByteArray?,
        onFinished: (EcuDefinition, Boolean) -> Unit,
    ) {
        if (finishBusy || busy) return
        finishBusy = true
        finishError = null
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                DefinitionWizardLogic.applyOpenFinish(decision, bytes, store)
            }
            finishBusy = false
            when (outcome) {
                is DefinitionWizardFinishOutcome.Imported -> onFinished(outcome.definition, true)
                is DefinitionWizardFinishOutcome.Activated -> onFinished(outcome.definition, false)
                is DefinitionWizardFinishOutcome.Failed -> finishError = outcome.message
            }
        }
    }
}
