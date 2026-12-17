package dev.gyattodash.app

import android.content.Context
import dev.gyattodash.decoder.EcuDefinitionsStore

/**
 * The definitions shipped with the app (ADR 0009): Speeduino's
 * `speeduino.ini` (GPL-2.0, compatible with this GPL-2.0-only app). The asset
 * lives at `assets/definitions/speeduino.ini`; seeding hands it to
 * [EcuDefinitionsStore.seedBundled], which fills only what is missing and
 * never overwrites an import, download or derived definition.
 *
 * rusEFI and FOME are fetched from upstream at runtime and MegaSquirt MS2/MS3
 * definitions are imported from the user's own firmware package — neither is
 * bundled here (Ticket B provides the catalogue UI).
 */
object BundledDefinitions {

    /** The asset directory that carries the bundled `.ini` definitions. */
    const val ASSET_DIR = "definitions"

    /** Every bundled `.ini` asset, keyed by its file name. */
    fun sources(context: Context): Map<String, String> {
        val assets = context.assets
        val names = assets.list(ASSET_DIR)
            ?.filter { it.endsWith(".ini") }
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

    /** Seeds the bundled definitions into [store] (called on launch). */
    fun seed(context: Context, store: EcuDefinitionsStore): EcuDefinitionsStore.SeedReport =
        store.seedBundled(sources(context))

    /** Pure half for JVM tests: already-read asset text in, seed report out. */
    fun seed(
        store: EcuDefinitionsStore,
        sources: Map<String, String>,
    ): EcuDefinitionsStore.SeedReport = store.seedBundled(sources)
}
