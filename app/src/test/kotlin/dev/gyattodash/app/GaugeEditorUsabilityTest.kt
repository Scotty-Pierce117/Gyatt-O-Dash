package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure layout/navigation decisions behind the gauge-editor and edit-menu
 * usability fix (2026-12-19 audit): active-section tracking, compact section
 * navigation, responsive action/field columns, IME-aware Edit bubble bounds,
 * ChannelPicker empty states, and shared number/human-label helpers.
 */
class GaugeEditorUsabilityTest {

    private val analogSections = listOf(
        GaugeEditorSection.Binding,
        GaugeEditorSection.GaugeResponse,
        GaugeEditorSection.Thresholds,
        GaugeEditorSection.Group,
        GaugeEditorSection.StateColours,
        GaugeEditorSection.Palette,
    )

    // -- G-04/G-05/G-06 section navigation -----------------------------------

    @Test
    fun `active section follows the last sticky header at or above the viewport top`() {
        val active = GaugeEditorSections.activeSection(
            sections = analogSections,
            visibleItems = listOf(
                "header:Thresholds" to 0,
                "content:Thresholds" to 120,
                "header:Group" to 420,
            ),
        )
        assertEquals(GaugeEditorSection.Thresholds, active)
    }

    @Test
    fun `active section advances as the next header pushes the sticky one away`() {
        val active = GaugeEditorSections.activeSection(
            sections = analogSections,
            visibleItems = listOf(
                "header:Thresholds" to -24,
                "header:Group" to 0,
                "content:Group" to 80,
            ),
        )
        assertEquals(GaugeEditorSection.Group, active)
    }

    @Test
    fun `trailing short section highlights at the end even if its header cannot reach the top`() {
        // Palette's header cannot reach the top because the list is clamped at
        // the bottom; the tapped/last visible Palette section must win.
        val trailing = listOf(
            "header:Palette" to 140,
            "content:Palette" to 220,
        )
        assertEquals(
            GaugeEditorSection.Palette,
            GaugeEditorSections.activeSection(analogSections, trailing, atEnd = true),
        )
        // The preceding Group header may still sit above the viewport top while
        // the clamped end keeps Palette active.
        val precedingAboveTop = listOf(
            "header:Group" to -24,
            "content:Group" to 60,
            "header:Palette" to 140,
            "content:Palette" to 220,
        )
        assertEquals(
            GaugeEditorSection.Palette,
            GaugeEditorSections.activeSection(analogSections, precedingAboveTop, atEnd = true),
        )
    }

    @Test
    fun `active section ignores hidden sections and falls back to the first`() {
        val transient = GaugeEditorSections.forGauge(
            GaugeInfo("g", "Gauge", "rpm", "rpm", "smooth", "dial"),
            transient = true,
        ).sections
        assertEquals(
            GaugeEditorSection.Binding,
            GaugeEditorSections.activeSection(
                transient,
                listOf(
                    "factory-notice" to 0,
                    "header:Group" to 10,
                    "content:Palette" to 40,
                ),
            ),
        )
        assertEquals(
            GaugeEditorSection.Thresholds,
            GaugeEditorSections.activeSection(
                transient,
                listOf("header:Thresholds" to -4, "header:Group" to 20),
            ),
        )
        assertNull(GaugeEditorSections.activeSection(emptyList(), listOf("header:Binding" to 0)))
    }

    @Test
    fun `compact mode swaps the chip strip for the section menu`() {
        assertEquals(SectionNavMode.CompactMenu, sectionNavModeFor(compact = true))
        assertEquals(SectionNavMode.Chips, sectionNavModeFor(compact = false))
    }

    @Test
    fun `chip titles are concise, non blank, unique and never longer than titles`() {
        val chips = GaugeEditorSection.entries.map { it.chipTitle }
        assertTrue(GaugeEditorSection.entries.all { it.title.isNotBlank() })
        assertTrue(chips.all { it.isNotBlank() })
        assertEquals(chips.size, chips.distinct().size)
        for (section in GaugeEditorSection.entries) {
            assertTrue(
                "${section.name}: chip '${section.chipTitle}' is longer than title '${section.title}'",
                section.chipTitle.length <= section.title.length,
            )
        }
        assertEquals("Response", GaugeEditorSection.GaugeResponse.chipTitle)
        assertEquals("Colours", GaugeEditorSection.StateColours.chipTitle)
        assertEquals("Label", GaugeEditorSection.LabelTypography.chipTitle)
    }

    @Test
    fun `section chip overflow cues mirror scroll state on both edges`() {
        assertEquals(SectionChipCues(back = false, forward = false), sectionChipCues(false, false))
        assertEquals(SectionChipCues(back = true, forward = false), sectionChipCues(true, false))
        assertEquals(SectionChipCues(back = false, forward = true), sectionChipCues(false, true))
        assertEquals(SectionChipCues(back = true, forward = true), sectionChipCues(true, true))
    }

    // -- G-09/G-14 responsive field and action columns ------------------------

    @Test
    fun `paired fields use two columns only on wide rows at normal font scale`() {
        assertEquals(2, denseFieldColumns(availableWidthDp = 371f, fontScale = 1f))
        assertEquals(2, denseFieldColumns(availableWidthDp = 300f, fontScale = 1.3f))
        assertEquals(2, denseFieldColumns(availableWidthDp = 500f, fontScale = 1f))
        assertEquals(1, denseFieldColumns(availableWidthDp = 299.99f, fontScale = 1.3f))
        assertEquals(1, denseFieldColumns(availableWidthDp = 300f, fontScale = 1.3001f))
        assertEquals(1, denseFieldColumns(availableWidthDp = 299f, fontScale = 1f))
        assertEquals(1, denseFieldColumns(availableWidthDp = 280f, fontScale = 1f))
        assertEquals(1, denseFieldColumns(availableWidthDp = 250f, fontScale = 2f))
        assertEquals(1, denseFieldColumns(availableWidthDp = 371f, fontScale = 1.5f))
        assertEquals(1, denseFieldColumns(availableWidthDp = 371f, fontScale = 2f))
        assertEquals(1, denseFieldColumns(availableWidthDp = Float.NaN, fontScale = 1f))
    }

    @Test
    fun `bubble actions stack to one column on narrow panels or large fonts`() {
        // The compact contract: at 240 dp content width, paired actions sit side
        // by side through the 1.3 font-scale breakpoint and stack beyond it.
        assertEquals(2, bubbleActionColumns(contentWidthDp = 240f, fontScale = 1f))
        assertEquals(2, bubbleActionColumns(contentWidthDp = 240f, fontScale = 1.3f))
        assertEquals(1, bubbleActionColumns(contentWidthDp = 240f, fontScale = 1.3001f))
        assertEquals(1, bubbleActionColumns(contentWidthDp = 240f, fontScale = 1.5f))
        assertEquals(1, bubbleActionColumns(contentWidthDp = 240f, fontScale = 2f))
        // The 240 dp preferred panel leaves 224 dp of content after the 8 dp
        // outer padding on each side: two columns at normal/1.3 font, one above.
        assertEquals(
            2,
            bubbleActionColumns(contentWidthDp = editBubblePanelContentWidthDp(240f), fontScale = 1f),
        )
        assertEquals(
            2,
            bubbleActionColumns(contentWidthDp = editBubblePanelContentWidthDp(240f), fontScale = 1.3f),
        )
        assertEquals(
            1,
            bubbleActionColumns(contentWidthDp = editBubblePanelContentWidthDp(240f), fontScale = 1.3001f),
        )
        // Below the 200 dp content threshold (including the 180 dp minimum
        // panel's 164 dp) pairs stack full-width.
        assertEquals(2, bubbleActionColumns(contentWidthDp = 200f, fontScale = 1f))
        assertEquals(1, bubbleActionColumns(contentWidthDp = 199.99f, fontScale = 1f))
        assertEquals(1, bubbleActionColumns(contentWidthDp = 160f, fontScale = 1f))
        assertEquals(
            1,
            bubbleActionColumns(contentWidthDp = editBubblePanelContentWidthDp(180f), fontScale = 1f),
        )
    }

    @Test
    fun `compact edit bubble panel metrics keep preferred width min floor and available clamp`() {
        assertEquals(240f, BUBBLE_PANEL_PREFERRED_WIDTH_DP)
        assertEquals(180f, BUBBLE_PANEL_MIN_WIDTH_DP)
        assertEquals(48f, BUBBLE_TOUCH_TARGET_DP)
        assertEquals(8f, BUBBLE_PANEL_PADDING_DP)
        assertEquals(4f, BUBBLE_PANEL_GAP_DP)
        assertEquals(4f, BUBBLE_ACTION_GAP_DP)
        assertEquals(6f, BUBBLE_ACTION_HORIZONTAL_PADDING_DP)
        assertEquals(4f, BUBBLE_ACTION_VERTICAL_PADDING_DP)

        // Roomy windows stop at the ~240 dp preferred width.
        assertEquals(240f, editBubblePanelWidthDp(availableDp = 500f), 0f)
        assertEquals(240f, editBubblePanelWidthDp(availableDp = 240f), 0f)
        // Narrower rooms shrink the panel to the exact available width.
        assertEquals(220f, editBubblePanelWidthDp(availableDp = 220f), 0f)
        assertEquals(180f, editBubblePanelWidthDp(availableDp = 180f), 0f)
        // A tiny/split-screen room below the nominal floor still shrinks the
        // panel instead of clipping it off-edge (E-11).
        assertEquals(120f, editBubblePanelWidthDp(availableDp = 120f), 0f)
        assertEquals(1f, editBubblePanelWidthDp(availableDp = 0f), 0f)
        assertEquals(1f, editBubblePanelWidthDp(availableDp = -50f), 0f)
        // A preferred width below the floor is lifted to the floor.
        assertEquals(180f, editBubblePanelWidthDp(availableDp = 500f, preferredDp = 100f), 0f)

        // Compact outer padding: 240 dp panel -> 224 dp content, 180 dp -> 164 dp.
        assertEquals(224f, editBubblePanelContentWidthDp(240f), 0f)
        assertEquals(164f, editBubblePanelContentWidthDp(180f), 0f)
        assertEquals(0f, editBubblePanelContentWidthDp(8f), 0f)
        assertEquals(0f, editBubblePanelContentWidthDp(0f), 0f)
    }

    // -- E-01/E-11 Edit bubble IME-aware panel bounds -------------------------

    @Test
    fun `panel bounds keep the old margin-only max height without insets`() {
        val bounds = editBubblePanelBoundsPx(windowHeightPx = 2400f, marginPx = 16f)
        assertEquals(16f, bounds.topPx, 0.001f)
        assertEquals(2384f, bounds.bottomPx, 0.001f)
        assertEquals(2368f, bounds.maxHeightPx, 0.001f)
        assertEquals(2368f, editBubblePanelMaxHeightPx(2400f, 16f), 0.001f)
    }

    @Test
    fun `panel bounds clear top and bottom safe insets`() {
        val bounds = editBubblePanelBoundsPx(
            windowHeightPx = 2400f,
            marginPx = 16f,
            topInsetPx = 90f,
            bottomInsetPx = 60f,
        )
        assertEquals(106f, bounds.topPx, 0.001f)
        assertEquals(2324f, bounds.bottomPx, 0.001f)
        assertEquals(2218f, bounds.maxHeightPx, 0.001f)
    }

    @Test
    fun `panel bounds lift above the keyboard when IME is taller than the bottom inset`() {
        val bounds = editBubblePanelBoundsPx(
            windowHeightPx = 2400f,
            marginPx = 16f,
            topInsetPx = 90f,
            bottomInsetPx = 60f,
            imePx = 900f,
        )
        assertEquals(106f, bounds.topPx, 0.001f)
        assertEquals(1484f, bounds.bottomPx, 0.001f)
        assertEquals(1378f, bounds.maxHeightPx, 0.001f)
    }

    @Test
    fun `panel bounds take the larger of bottom inset and IME`() {
        val bounds = editBubblePanelBoundsPx(
            windowHeightPx = 2400f,
            marginPx = 16f,
            bottomInsetPx = 360f,
            imePx = 300f,
        )
        assertEquals(2400f - 360f - 16f, bounds.bottomPx, 0.001f)
    }

    @Test
    fun `short windows clamp panel bounds to zero height instead of negative`() {
        val bounds = editBubblePanelBoundsPx(windowHeightPx = 10f, marginPx = 16f)
        assertEquals(16f, bounds.topPx, 0.001f)
        assertEquals(16f, bounds.bottomPx, 0.001f)
        assertEquals(0f, bounds.maxHeightPx, 0.001f)
    }

    @Test
    fun `panel top clamps inside bounds and pins to top when the panel is taller`() {
        val bounds = EditBubblePanelBounds(topPx = 100f, bottomPx = 500f, maxHeightPx = 400f)
        assertEquals(300f, editBubblePanelTopPx(340f, 200f, bounds), 0.001f)
        assertEquals(100f, editBubblePanelTopPx(20f, 200f, bounds), 0.001f)
        assertEquals(100f, editBubblePanelTopPx(250f, 500f, bounds), 0.001f)
    }

    // -- E-08/E-09/E-10 ChannelPicker ----------------------------------------

    @Test
    fun `channel picker empty states explain empty catalogue and no matches`() {
        assertEquals("No channels in this catalogue.", channelPickerEmptyMessage(0, ""))
        assertEquals("No channels in this catalogue.", channelPickerEmptyMessage(0, "   "))
        assertEquals("No channels match \"rpm\".", channelPickerEmptyMessage(0, "rpm"))
        assertEquals("No channels match \"rpm\".", channelPickerEmptyMessage(0, "  rpm "))
        assertEquals(
            "No channels match \"air temp\".",
            channelPickerEmptyMessage(4, " air temp "),
        )
        assertEquals("No channels match \"zzz\".", channelPickerEmptyMessage(4, " zzz "))
        assertNull(channelPickerEmptyMessage(4, ""))
        assertNull(channelPickerEmptyMessage(4, " \t "))
        assertNull(channelPickerEmptyMessage(1, ""))
    }

    // -- G-11/G-21/G-23 shared numeric and colour helpers ---------------------

    @Test
    fun `numeric parsing accepts decimal point and comma and rejects invalid or non-finite`() {
        assertEquals(12.5, EditTransform.parse("12.5")!!, 0.0)
        assertEquals(12.5, EditTransform.parse("12,5")!!, 0.0)
        assertEquals(-3.0, EditTransform.parse(" -3 ")!!, 0.0)
        assertEquals(-12.5, EditTransform.parse(" -12,5 ")!!, 0.0)
        assertEquals(3.0, EditTransform.parse("+3")!!, 0.0)
        assertEquals(1500.0, EditTransform.parse("1.5e3")!!, 0.0)
        assertNull(EditTransform.parse(""))
        assertNull(EditTransform.parse("   "))
        assertNull(EditTransform.parse("abc"))
        assertNull(EditTransform.parse("1.2.3"))
        assertNull(EditTransform.parse("1,2,3"))
        assertNull(EditTransform.parse("NaN"))
        assertNull(EditTransform.parse("Infinity"))
        assertNull(EditTransform.parse("-Infinity"))
        assertNull(EditTransform.parse("1e999"))
        assertNull(EditTransform.parse("12%"))
    }

    @Test
    fun `toggle sign flips the current text and keeps comma and dot parsing`() {
        assertEquals("-12.5", EditTransform.toggleSign("12.5"))
        assertEquals("12.5", EditTransform.toggleSign("-12.5"))
        assertEquals("-12,5", EditTransform.toggleSign("12,5"))
        assertEquals("12,5", EditTransform.toggleSign("-12,5"))
        assertEquals("-12", EditTransform.toggleSign(" 12 "))
        assertEquals("-3", EditTransform.toggleSign("+3"))
        assertEquals("3", EditTransform.toggleSign("-3"))
        assertEquals("0", EditTransform.toggleSign("-0"))
        assertEquals("-", EditTransform.toggleSign(""))
        assertEquals("", EditTransform.toggleSign("-"))
        assertEquals(-12.5, EditTransform.parse(EditTransform.toggleSign("12,5"))!!, 0.0)
        assertEquals(
            12.5,
            EditTransform.parse(
                EditTransform.toggleSign(EditTransform.toggleSign("12.5")),
            )!!,
            0.0,
        )
    }

    @Test
    fun `state colour description carries the full value for accessibility and hint`() {
        assertEquals("Low critical colour: #8b5cf6", stateColourDescription("low_crit", "#8b5cf6"))
        assertEquals(
            "Critical colour: rgb(255, 0, 0)",
            stateColourDescription("crit", "rgb(255, 0, 0)"),
        )
        assertEquals("Warning colour: Default", stateColourDescription("warn", null))
        assertEquals("Warning colour: Default", stateColourDescription("warn", "  "))
    }

    @Test
    fun `boundary field inputs follow model order labels values and signedness`() {
        val edits = mutableListOf<Pair<String, String>>()
        val fields = boundaryFieldInputs(
            values = mapOf(
                "low_crit" to "-5",
                "low_warn" to "0",
                "warn" to "50",
                "crit" to "100",
            ),
            allowNegative = true,
            onChange = { boundary, text -> edits += boundary to text },
        )
        assertEquals(
            listOf("Low critical", "Low warning", "Warning", "Critical"),
            fields.map { it.label },
        )
        assertEquals(listOf("-5", "0", "50", "100"), fields.map { it.value })
        assertTrue(fields.all { it.allowNegative })
        fields.forEach { it.onChange(it.value + "!") }
        assertEquals(
            listOf(
                "low_crit" to "-5!",
                "low_warn" to "0!",
                "warn" to "50!",
                "crit" to "100!",
            ),
            edits,
        )

        val jitter = boundaryFieldInputs(
            values = emptyMap(),
            allowNegative = false,
            onChange = { _, _ -> },
        )
        assertEquals(listOf("", "", "", ""), jitter.map { it.value })
        assertFalse(jitter.any { it.allowNegative })
    }

    @Test
    fun `read-only group jitter uses human boundary names not raw tokens`() {
        assertEquals(
            "Low critical 0.5, Low warning 0, Critical 2",
            jitterText(mapOf("crit" to 2.0, "warn" to null, "low_warn" to 0.0, "low_crit" to 0.5)),
        )
        // Unknown tokens are never printed raw.
        assertEquals("1% of range", jitterText(mapOf("unknown" to 3.0)))
        assertEquals("1% of range", jitterText(mapOf("crit" to null)))
        assertEquals("1% of range", jitterText(emptyMap()))
    }

    @Test
    fun `transform display rounds half up to two decimals while full format keeps six`() {
        assertEquals("33.33", EditTransform.formatDisplay(33.3333333))
        assertEquals("12.5", EditTransform.formatDisplay(12.5))
        assertEquals("0", EditTransform.formatDisplay(0.0))
        assertEquals("100", EditTransform.formatDisplay(100.0))
        assertEquals("12.35", EditTransform.formatDisplay(12.345))
        assertEquals("12.34", EditTransform.formatDisplay(12.344))
        assertEquals("-12.35", EditTransform.formatDisplay(-12.345))
        assertEquals("0.01", EditTransform.formatDisplay(0.005))
        assertEquals("0", EditTransform.formatDisplay(0.004))
        assertEquals("0", EditTransform.formatDisplay(-0.004))
        assertEquals("0", EditTransform.formatDisplay(-0.0))
        assertEquals("0", EditTransform.formatDisplay(Double.NaN))
        assertEquals("0", EditTransform.formatDisplay(Double.POSITIVE_INFINITY))
        assertEquals("99.9", EditTransform.formatDisplay(99.9))
        assertEquals("33.333333", EditTransform.format(33.3333333))
        assertEquals("33.333333", EditTransform.format(33.333333))
    }

    // -- E-04 Root disabled reasons ------------------------------------------

    @Test
    fun `root disabled hints explain why align and reset are unavailable`() {
        val empty = EditBubbleUi(selectionCount = 0, canAlign = false, canReset = false)
        assertEquals("Select a gauge to align.", rootAlignHint(empty))
        assertEquals("Nothing to reset.", rootResetHint(empty))

        val locked = EditBubbleUi(
            selectionCount = 1,
            anchorLocked = true,
            canAlign = false,
            canReset = false,
        )
        assertEquals(LOCKED_TRANSFORM_CAPTION, rootAlignHint(locked))
        assertEquals("Nothing to reset.", rootResetHint(locked))

        val lockedResetAllowed = EditBubbleUi(
            selectionCount = 1,
            anchorLocked = true,
            canAlign = false,
            canReset = true,
        )
        assertEquals(LOCKED_TRANSFORM_CAPTION, rootAlignHint(lockedResetAllowed))
        assertNull(rootResetHint(lockedResetAllowed))

        val enabled = EditBubbleUi(selectionCount = 1, canAlign = true, canReset = true)
        assertNull(rootAlignHint(enabled))
        assertNull(rootResetHint(enabled))
    }

    @Test
    fun `refusal message is scoped to its originating section only`() {
        val message = "Every non-blank threshold must be a number."
        for (origin in GaugeEditorSection.entries) {
            for (section in GaugeEditorSection.entries) {
                assertEquals(
                    if (origin == section) message else null,
                    GaugeEditorSections.messageForSection(message, origin, section),
                )
            }
        }
        assertNull(
            GaugeEditorSections.messageForSection(null, GaugeEditorSection.Thresholds, GaugeEditorSection.Thresholds),
        )
        assertNull(
            GaugeEditorSections.messageForSection(message, null, GaugeEditorSection.Thresholds),
        )
    }
}
