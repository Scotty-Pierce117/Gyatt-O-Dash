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
        val visible = listOf(
            "header:Palette" to 140,
            "content:Palette" to 220,
        )
        assertEquals(
            GaugeEditorSection.Palette,
            GaugeEditorSections.activeSection(analogSections, visible, atEnd = true),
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
                listOf("header:Group" to 0, "content:Palette" to 10),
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
    fun `chip titles are concise and unique`() {
        val chips = GaugeEditorSection.entries.map { it.chipTitle }
        assertTrue(chips.all { it.isNotBlank() })
        assertEquals(chips.size, chips.distinct().size)
        assertEquals("Response", GaugeEditorSection.GaugeResponse.chipTitle)
        assertEquals("Colours", GaugeEditorSection.StateColours.chipTitle)
        assertEquals("Label", GaugeEditorSection.LabelTypography.chipTitle)
    }

    // -- G-09/G-14 responsive field and action columns ------------------------

    @Test
    fun `paired fields use two columns only on wide rows at normal font scale`() {
        assertEquals(2, denseFieldColumns(availableWidthDp = 371f, fontScale = 1f))
        assertEquals(2, denseFieldColumns(availableWidthDp = 300f, fontScale = 1.3f))
        assertEquals(1, denseFieldColumns(availableWidthDp = 299f, fontScale = 1f))
        assertEquals(1, denseFieldColumns(availableWidthDp = 280f, fontScale = 1f))
        assertEquals(1, denseFieldColumns(availableWidthDp = 371f, fontScale = 1.5f))
        assertEquals(1, denseFieldColumns(availableWidthDp = 371f, fontScale = 2f))
    }

    @Test
    fun `bubble actions stack to one column on narrow panels or large fonts`() {
        assertEquals(2, bubbleActionColumns(contentWidthDp = 280f, fontScale = 1f))
        assertEquals(2, bubbleActionColumns(contentWidthDp = 250f, fontScale = 1.3f))
        assertEquals(1, bubbleActionColumns(contentWidthDp = 249f, fontScale = 1f))
        assertEquals(1, bubbleActionColumns(contentWidthDp = 160f, fontScale = 1f))
        assertEquals(1, bubbleActionColumns(contentWidthDp = 280f, fontScale = 1.5f))
        assertEquals(1, bubbleActionColumns(contentWidthDp = 280f, fontScale = 2f))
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
        assertEquals(
            "No channels in this catalogue.",
            channelPickerEmptyMessage(channelCount = 0, query = ""),
        )
        assertEquals(
            "No channels match \"rpm\".",
            channelPickerEmptyMessage(channelCount = 0, query = "rpm"),
        )
        assertNull(channelPickerEmptyMessage(channelCount = 4, query = ""))
        assertNull(channelPickerEmptyMessage(channelCount = 4, query = "   "))
        assertEquals(
            "No channels match \"zzz\".",
            channelPickerEmptyMessage(channelCount = 4, query = " zzz "),
        )
    }

    // -- G-11/G-21/G-23 shared numeric and label helpers ----------------------

    @Test
    fun `numeric parsing accepts decimal point and comma and rejects invalid or non-finite`() {
        assertEquals(12.5, parseNumber("12.5")!!, 0.0)
        assertEquals(12.5, parseNumber("12,5")!!, 0.0)
        assertEquals(-3.0, parseNumber(" -3 ")!!, 0.0)
        assertNull(parseNumber(""))
        assertNull(parseNumber("abc"))
        assertNull(parseNumber("Infinity"))
        assertNull(parseNumber("NaN"))
    }

    @Test
    fun `read-only group jitter uses human boundary names not raw tokens`() {
        assertEquals(
            "Low critical 0.5, Critical 2",
            jitterText(mapOf("low_crit" to 0.5, "crit" to 2.0)),
        )
        assertEquals("1% of range", jitterText(emptyMap()))
        assertEquals("Low warning", stateLabel("low_warn"))
        assertEquals("Warning", stateLabel("warn"))
    }

    @Test
    fun `transform display rounds to two decimals while full format keeps six`() {
        assertEquals("33.33", EditTransform.formatDisplay(33.3333333))
        assertEquals("12.5", EditTransform.formatDisplay(12.5))
        assertEquals("0", EditTransform.formatDisplay(0.0))
        assertEquals("100", EditTransform.formatDisplay(100.0))
        assertEquals("33.333333", EditTransform.format(33.3333333))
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
            canReset = true,
        )
        assertEquals(LOCKED_TRANSFORM_CAPTION, rootAlignHint(locked))
        assertNull(rootResetHint(locked))

        val enabled = EditBubbleUi(selectionCount = 1, canAlign = true, canReset = true)
        assertNull(rootAlignHint(enabled))
        assertNull(rootResetHint(enabled))
    }

    @Test
    fun `refusal message is scoped to its originating section only`() {
        val message = "Every non-blank threshold must be a number."
        val origin = GaugeEditorSection.Thresholds
        assertEquals(
            message,
            GaugeEditorSections.messageForSection(message, origin, GaugeEditorSection.Thresholds),
        )
        for (section in GaugeEditorSection.entries.filter { it != origin }) {
            assertNull(GaugeEditorSections.messageForSection(message, origin, section))
        }
        assertNull(
            GaugeEditorSections.messageForSection(null, origin, GaugeEditorSection.Thresholds),
        )
        assertNull(
            GaugeEditorSections.messageForSection(message, null, GaugeEditorSection.Thresholds),
        )
    }
}
