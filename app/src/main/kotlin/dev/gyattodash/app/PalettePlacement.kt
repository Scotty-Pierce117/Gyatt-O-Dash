package dev.gyattodash.app

import kotlinx.serialization.json.JsonObject

/**
 * The one live seam between the palette window and the dashboard edit session
 * behind it (ADR 0006).
 *
 * The palette window is a dedicated Activity, so it does not own the
 * dashboard's store or its Compose state. Placement is still the dashboard's
 * own add-through-session path: DashboardScreen registers a placer while its
 * edit session is on screen, and each Place from the window calls that exact
 * path. The callback answers on the main thread with null when the gauge
 * landed in the buffered session, or the refusal message to show in the
 * window. The window stays open across placements and the dashboard stays on
 * the back stack, so the registered placer remains alive for the next add.
 */
internal object PalettePlacement {

    fun interface Placer {
        /**
         * Runs the dashboard's add-through-session path for [document] and
         * reports null on success or a refusal message on failure.
         */
        fun place(document: JsonObject, onResult: (String?) -> Unit)
    }

    @Volatile
    private var placer: Placer? = null

    fun register(placer: Placer) {
        this.placer = placer
    }

    fun unregister(placer: Placer) {
        if (this.placer === placer) this.placer = null
    }

    /**
     * Places [document] through the registered dashboard session. Returns
     * false when no dashboard session is registered, so the window can say so
     * instead of treating it as a successful place.
     */
    fun place(document: JsonObject, onResult: (String?) -> Unit): Boolean {
        val current = placer ?: return false
        current.place(document, onResult)
        return true
    }
}
