package dev.gyattodash.app

import dev.gyattodash.decoder.UnresolvedBinding

/**
 * The pure routing and summary logic behind whole-dashboard authoring's
 * Compose surfaces (issue #73): the channels-source picker state, the warning
 * summary shown on the preview, and the refusal wording. Kept out of the
 * composables so it tests on the JVM.
 */
object DashboardPasteUi {

    /** What the channels-source picker shows for the Baseline-bearing entries. */
    sealed interface SourceChoice {
        data object None : SourceChoice
        data class Single(val entry: LibraryEntry) : SourceChoice
        data class Many(val entries: List<LibraryEntry>) : SourceChoice
    }

    fun sourceChoice(sources: List<LibraryEntry>): SourceChoice = when (sources.size) {
        0 -> SourceChoice.None
        1 -> SourceChoice.Single(sources[0])
        else -> SourceChoice.Many(sources)
    }

    /**
     * The one-line warning summary for the accept screen: distinct unresolved
     * channels, case-insensitive, in first-seen order. Null when every binding
     * resolved.
     */
    fun warningSummary(warnings: List<UnresolvedBinding>): String? {
        val names = warnings
            .map { it.channel.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
        if (names.isEmpty()) return null
        return if (names.size == 1) {
            "Unresolved channel: ${names.single()}"
        } else {
            "Unresolved channels: ${names.joinToString(", ")}"
        }
    }

    /** The distinct unresolved channel names, for a compact count or detail line. */
    fun unresolvedChannels(warnings: List<UnresolvedBinding>): List<String> =
        warnings
            .map { it.channel.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
}
