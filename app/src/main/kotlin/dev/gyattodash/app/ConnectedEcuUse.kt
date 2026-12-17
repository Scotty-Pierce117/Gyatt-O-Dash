package dev.gyattodash.app

import dev.gyattodash.app.transport.SignatureReadResult
import dev.gyattodash.decoder.ConnectedDecision
import dev.gyattodash.decoder.DefinitionAcquisition
import dev.gyattodash.decoder.EcuDefinition

/** Where the signature the manual action acted on came from. */
enum class SignatureOrigin {
    /** The live dashboard link already read it on connect; its port stays held. */
    LIVE_LINK,

    /** The action opened the transport for a brief handshake read. */
    TRANSPORT_READ,
}

/** The outcome of the manual Use connected ECU action (Spec #98, Ticket B item 7). */
sealed interface ConnectedUseOutcome {
    data class Resolved(
        val signature: String,
        val decision: ConnectedDecision,
        val source: SignatureOrigin,
    ) : ConnectedUseOutcome

    data class Failed(val message: String) : ConnectedUseOutcome
}

/**
 * Pure decision/state flow for the manual **Use connected ECU** action.
 *
 * While a live link is open it already read the reported signature through the
 * handshake and holds the transport, so the action uses that real live value
 * and leaves the ECU linked. Otherwise [read] performs an actual transport
 * handshake; its failure is reported, never papered over with a fake success.
 */
object ConnectedEcuAction {

    suspend fun use(
        linkedSignature: String?,
        definitions: List<EcuDefinition>,
        activeDefinitionId: String?,
        read: suspend () -> SignatureReadResult,
    ): ConnectedUseOutcome {
        val live = linkedSignature?.trim()?.takeIf { it.isNotEmpty() }
        val signature: String
        val origin: SignatureOrigin
        if (live != null) {
            signature = live
            origin = SignatureOrigin.LIVE_LINK
        } else {
            when (val result = read()) {
                is SignatureReadResult.Failed -> return ConnectedUseOutcome.Failed(
                    "Could not read the connected ECU: ${result.message}",
                )
                is SignatureReadResult.Ok -> {
                    val clean = result.signature.trim()
                    if (clean.isEmpty()) {
                        return ConnectedUseOutcome.Failed(
                            "Could not read the connected ECU: the ECU reported an empty signature.",
                        )
                    }
                    signature = clean
                    origin = SignatureOrigin.TRANSPORT_READ
                }
            }
        }
        return ConnectedUseOutcome.Resolved(
            signature = signature,
            decision = DefinitionAcquisition.decide(signature, definitions, activeDefinitionId),
            source = origin,
        )
    }

    /** The user-facing summary after a successful signature read. */
    fun message(decision: ConnectedDecision): String = when {
        decision.matchesActive -> "Connected ECU matches the active definition."
        decision.switchTarget != null ->
            "A matching definition is installed; use Switch to matching definition."
        decision.ambiguousCandidates.isNotEmpty() ->
            "Several stored definitions share this signature; choose one."
        decision.canAdd -> "No stored definition matches; add it from the connected ECU card."
        else -> "Connected ECU signature recorded."
    }
}
