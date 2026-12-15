package dev.gyattodash.app

import android.content.Context
import dev.gyattodash.decoder.GaugeLibrary

/**
 * The shipped **factory gauge** set (issue #68): the curated, tuned, read-only
 * gauges seeded into the palette on launch.
 *
 * The documents live as Android assets under `assets/factory-gauges/` — plain
 * `.ltgauge` files a desktop can read — and [seed] hands them to
 * [GaugeLibrary.seedFactory], which copies only the files that are missing
 * into `gauges/factory/`. Seeding runs on every launch and is cheap (one
 * directory listing plus one existence check per asset); it never overwrites
 * a factory file or anything the user created or duplicated.
 */
object FactoryGauges {

    /** The asset directory that carries the `.ltgauge` factory documents. */
    const val ASSET_DIR = "factory-gauges"

    /** Every factory `.ltgauge` asset, keyed by its file name. */
    fun sources(context: Context): Map<String, String> {
        val assets = context.assets
        val names = assets.list(ASSET_DIR)
            ?.filter { it.endsWith(".ltgauge") }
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

    /** Seeds the factory set into [library] (or a [LibraryStore]'s palette). */
    fun seed(context: Context, store: LibraryStore): GaugeLibrary.SeedReport =
        store.seedFactoryGauges(sources(context))

    /** Seeds an already-read asset map; the JVM tests exercise this half. */
    fun seed(store: LibraryStore, sources: Map<String, String>): GaugeLibrary.SeedReport =
        store.seedFactoryGauges(sources)
}
