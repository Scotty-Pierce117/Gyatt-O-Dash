package dev.gyattodash.app

import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.EcuDefinitionsStore

/**
 * Non-composable actions behind the conversion warning (Spec #98, Ticket D
 * item 6), kept out of composables so the no-silent-active-change rule tests
 * on the JVM.
 */
object DefinitionConversionActions {

    /** What Create definition from this dashboard did, and the settings it leaves. */
    data class DerivedOutcome(
        val definition: EcuDefinition?,
        /** Always the caller's settings unchanged: creating a definition is not switching. */
        val settings: Settings,
        val message: String,
    )

    /**
     * Creates a Derived definition from dashboard [entryId]'s stored manifest.
     * The active definition never changes automatically (ADR 0008): the
     * returned [DerivedOutcome.settings] keep the caller's active definition,
     * and the message tells the user they can set the new one active in
     * Settings → Definitions.
     */
    fun createDerivedFromDashboard(
        entryId: String,
        store: LibraryStore,
        settings: Settings,
    ): DerivedOutcome = when (val result = store.deriveDefinition(entryId)) {
        is EcuDefinitionsStore.InstallResult.Ok -> DerivedOutcome(
            definition = result.definition,
            settings = settings,
            message = "Created definition ${result.definition.name}. " +
                "Set it active in Settings → Definitions when you want to use it.",
        )
        is EcuDefinitionsStore.InstallResult.Refused -> DerivedOutcome(
            definition = null,
            settings = settings,
            message = result.message,
        )
    }
}
