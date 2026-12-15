package dev.gyattodash.decoder

/**
 * Gauge renderer families (issue #68 re-scope): the palette's Factory section
 * groups its rows by the same archetypes gauge-core's style cascade uses.
 *
 * The mapping and the family order mirror LibreTune's
 * `packages/gauge-core/src/style/families.ts` (read-only reference): the
 * fourteen curated renderers fall into seven families, an unknown/custom
 * renderer id falls back to `circular`, and the section order is the
 * declaration order of the family union there.
 */
enum class GaugeFamily(val id: String, val label: String) {
    Circular("circular", "Circular dials"),
    Bars("bars", "Bars"),
    Readout("readout", "Readouts"),
    TimeSeries("timeseries", "Charts"),
    Indicator("indicator", "Indicators"),
    Label("label", "Labels"),
    Pictogram("pictogram", "Pictograms"),
}

object GaugeFamilies {

    /** The curated families' stable section order (mirrors families.ts). */
    val SECTION_ORDER: List<GaugeFamily> = listOf(
        GaugeFamily.Circular,
        GaugeFamily.Bars,
        GaugeFamily.Readout,
        GaugeFamily.TimeSeries,
        GaugeFamily.Indicator,
        GaugeFamily.Label,
        GaugeFamily.Pictogram,
    )

    /** The renderer id -> family mapping, exactly families.ts's RENDERER_FAMILY. */
    private val RENDERER_FAMILY: Map<String, GaugeFamily> = mapOf(
        "analog-dial" to GaugeFamily.Circular,
        "tach" to GaugeFamily.Circular,
        "arc-sweep" to GaugeFamily.Circular,
        "round" to GaugeFamily.Circular,
        "fuel-meter" to GaugeFamily.Circular,
        "h-bar" to GaugeFamily.Bars,
        "v-bar" to GaugeFamily.Bars,
        "segmented-bar" to GaugeFamily.Bars,
        "digital-readout" to GaugeFamily.Readout,
        "trend" to GaugeFamily.TimeSeries,
        "histogram" to GaugeFamily.TimeSeries,
        "led" to GaugeFamily.Indicator,
        "label" to GaugeFamily.Label,
        "pictogram" to GaugeFamily.Pictogram,
    )

    /** Family for a renderer id; unknown/custom renderers fall back to circular. */
    fun familyOfRenderer(rendererId: String?): GaugeFamily =
        RENDERER_FAMILY[rendererId] ?: GaugeFamily.Circular

    /** One family section: its family and its rows, alphabetically by name. */
    data class Section(
        val family: GaugeFamily,
        val entries: List<GaugeLibrary.Entry>,
    )

    /**
     * The entries grouped into family sections: sections in [SECTION_ORDER],
     * empty families omitted, rows within a family sorted alphabetically by
     * name (case-insensitive, then exact name and id for a stable tie).
     */
    fun sections(entries: List<GaugeLibrary.Entry>): List<Section> =
        SECTION_ORDER.mapNotNull { family ->
            val grouped = entries
                .filter { familyOfRenderer(it.rendererId) == family }
                .sortedWith(
                    compareBy<GaugeLibrary.Entry> { it.name.lowercase() }
                        .thenBy { it.name }
                        .thenBy { it.id },
                )
            if (grouped.isEmpty()) null else Section(family, grouped)
        }
}
