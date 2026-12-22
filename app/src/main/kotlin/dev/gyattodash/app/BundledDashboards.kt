package dev.gyattodash.app

import android.content.Context

/**
 * The dashboards shipped with the app as starter entries (wayfinder bundled
 * dashboard). The bundles live under `assets/bundled-dashboards/` as standard
 * `.gdash` v2 files and are installed through [LibraryStore.seedBundledDashboards]
 * on launch.
 *
 * Seeding is fill-missing only: an existing dashboard with the bundle's
 * `dashboard_id` (including a user's edited copy or re-import) is never
 * overwritten. Like the factory gauges and bundled definitions, seeding runs
 * on every launch, so a deleted bundled dashboard is restored on the next
 * launch.
 */
object BundledDashboards {

    /** The asset directory that carries the bundled `.gdash` documents. */
    const val ASSET_DIR = "bundled-dashboards"

    /** Every bundled `.gdash` asset, keyed by its file name. */
    fun sources(context: Context): Map<String, String> {
        val assets = context.assets
        val names = assets.list(ASSET_DIR)
            ?.filter { it.endsWith(".gdash") }
            ?.sorted()
            .orEmpty()
        val out = LinkedHashMap<String, String>()
        for (name in names) {
            out[name] = assets.open("$ASSET_DIR/$name")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
        }
        return out
    }

    /** Seeds the bundled dashboards into [store] (called on launch). */
    fun seed(context: Context, store: LibraryStore): LibraryStore.BundledSeedReport =
        store.seedBundledDashboards(sources(context))

    /** Pure half for JVM tests: already-read asset text in, seed report out. */
    fun seed(
        store: LibraryStore,
        sources: Map<String, String>,
    ): LibraryStore.BundledSeedReport = store.seedBundledDashboards(sources)
}
