package dev.gyattodash.app

import dev.gyattodash.decoder.GroupEdits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Independent adversarial/regression verification of the 2026-12-19 gauge
 * editor / Edit-menu usability fix (d884626). Pins the extracted pure helpers
 * at their boundaries that are not already covered by
 * [GaugeEditorUsabilityTest].
 */
class GaugeEditorUsabilityVerificationTest {

    private val analogSections = listOf(
        GaugeEditorSection.Binding,
        GaugeEditorSection.GaugeResponse,
        GaugeEditorSection.Thresholds,
        GaugeEditorSection.Group,
        GaugeEditorSection.StateColours,
        GaugeEditorSection.Palette,
    )

    // -- G-04/G-05 active section tracking ------------------------------------

    @Test
    fun `at the end with only the bottom filler visible falls back to the last section`() {
        assertEquals(
            GaugeEditorSection.Palette,
            GaugeEditorSections.activeSection(
                analogSections,
                listOf("bottom-filler" to 0),
                atEnd = true,
            ),
        )
    }

    @Test
    fun `at the end with a long trailing section keeps that trailing section active`() {
        val readout = listOf(
            GaugeEditorSection.Binding,
            GaugeEditorSection.GaugeResponse,
            GaugeEditorSection.Thresholds,
            GaugeEditorSection.Group,
            GaugeEditorSection.StateColours,
            GaugeEditorSection.Typography,
            GaugeEditorSection.Palette,
        )
        val visible = listOf(
            "content:Typography" to -300,
            "content:Typography" to -240,
            "content:Palette" to 120,
            "content:Palette" to 200,
        )
        assertEquals(
            GaugeEditorSection.Palette,
            GaugeEditorSections.activeSection(readout, visible, atEnd = true),
        )
    }

    @Test
    fun `viewport start offset decides which header has crossed the top`() {
        val visible = listOf(
            "content:Thresholds" to -50,
            "content:Thresholds" to 10,
            "content:Group" to -10,
        )
        // With a negative viewport start (top content padding), Group has not
        // crossed the viewport top yet.
        assertEquals(
            GaugeEditorSection.Thresholds,
            GaugeEditorSections.activeSection(
                analogSections,
                visible,
                viewportStartOffset = -20,
            ),
        )
        // Without padding Group is at/above the top and wins.
        assertEquals(
            GaugeEditorSection.Group,
            GaugeEditorSections.activeSection(analogSections, visible),
        )
    }

    @Test
    fun `a list that fits without scrolling keeps the top header active`() {
        // Every section visible and not scrolled (atEnd false because the list
        // cannot scroll back): the section at the viewport top wins.
        val visible = analogSections.mapIndexed { index, section ->
            "content:${section.name}" to index * 120
        }
        assertEquals(
            GaugeEditorSection.Binding,
            GaugeEditorSections.activeSection(analogSections, visible, atEnd = false),
        )
    }

    // -- compact surface + responsive field/action decisions ------------------

    @Test
    fun `compact surface uses short height or landscape with ime only`() {
        assertFalse(compactSurfaceFor(widthDp = 360f, heightDp = 320f, imeVisible = false))
        assertTrue(compactSurfaceFor(widthDp = 360f, heightDp = 319.9f, imeVisible = false))
        assertFalse(
            "portrait with a keyboard keeps the full header unless the measured height is short",
            compactSurfaceFor(widthDp = 411f, heightDp = 600f, imeVisible = true),
        )
        assertTrue(compactSurfaceFor(widthDp = 891f, heightDp = 411f, imeVisible = true))
        assertFalse(compactSurfaceFor(widthDp = 411f, heightDp = 411f, imeVisible = true))
        assertFalse(compactSurfaceFor(widthDp = 891f, heightDp = 411f, imeVisible = false))
    }

    // -- E-01/E-11 Edit bubble panel bounds -----------------------------------

    @Test
    fun `panel bounds ignore negative insets and negative ime`() {
        val bounds = editBubblePanelBoundsPx(
            windowHeightPx = 2400f,
            marginPx = 16f,
            topInsetPx = -90f,
            bottomInsetPx = -60f,
            imePx = -900f,
        )
        assertEquals(16f, bounds.topPx, 0f)
        assertEquals(2384f, bounds.bottomPx, 0f)
        assertEquals(2368f, bounds.maxHeightPx, 0f)
    }

    @Test
    fun `panel bounds collapse to zero height when insets exceed the window`() {
        val bounds = editBubblePanelBoundsPx(
            windowHeightPx = 300f,
            marginPx = 16f,
            topInsetPx = 100f,
            bottomInsetPx = 500f,
            imePx = 900f,
        )
        assertEquals(116f, bounds.topPx, 0f)
        assertEquals(116f, bounds.bottomPx, 0f)
        assertEquals(0f, bounds.maxHeightPx, 0f)
        assertEquals(116f, editBubblePanelTopPx(900f, 200f, bounds), 0f)
    }

    // -- E-06 transform formatting/parsing/apply ------------------------------

    @Test
    fun `transform apply keeps untouched sides when only one dirty field is sent`() {
        val current = LayoutRect(0.123456, 0.234567, 0.345678, 0.456789)
        val outcome = EditTransform.apply(
            current = current,
            xText = "50",
            yText = "",
            wText = "",
            hText = "",
            snap = false,
        )
        val rect = (outcome as TransformOutcome.Rect).rect
        assertEquals(0.5, rect.x, 0.0)
        assertEquals(0.234567, rect.y, 0.0)
        assertEquals(0.345678, rect.w, 0.0)
        assertEquals(0.456789, rect.h, 0.0)
    }

    @Test
    fun `transform apply with snap on and no dirty fields returns the exact stored rect`() {
        val current = LayoutRect(0.123456, 0.234567, 0.345678, 0.456789)
        val outcome = EditTransform.apply(current, "", "", "", "", snap = true)
        assertEquals(current, (outcome as TransformOutcome.Rect).rect)
    }

    @Test
    fun `transform apply with snap on snaps the edited side and keeps other stored sides exact`() {
        val current = LayoutRect(0.123456, 0.234567, 0.345678, 0.456789)

        val editedX = EditTransform.apply(
            current = current,
            xText = "12.3456",
            yText = "",
            wText = "",
            hText = "",
            snap = true,
        ) as TransformOutcome.Rect
        assertEquals(0.12, editedX.rect.x, 1e-9)
        assertEquals(0.234567, editedX.rect.y, 0.0)
        assertEquals(0.345678, editedX.rect.w, 0.0)
        assertEquals(0.456789, editedX.rect.h, 0.0)

        val editedY = EditTransform.apply(
            current = current,
            xText = "",
            yText = "33.3333",
            wText = "",
            hText = "",
            snap = true,
        ) as TransformOutcome.Rect
        assertEquals(0.123456, editedY.rect.x, 0.0)
        assertEquals(0.33, editedY.rect.y, 1e-9)
        assertEquals(0.345678, editedY.rect.w, 0.0)
        assertEquals(0.456789, editedY.rect.h, 0.0)
    }

    @Test
    fun `transform apply with all fields blank keeps a snap-off rect intact`() {
        val current = LayoutRect(0.123456, 0.234567, 0.345678, 0.456789)
        val outcome = EditTransform.apply(current, "", "", "", "", snap = false)
        assertEquals(current, (outcome as TransformOutcome.Rect).rect)
    }

    @Test
    fun `transform apply refuses invalid text and non positive dimensions`() {
        val current = LayoutRect(0.1, 0.1, 0.2, 0.2)
        assertTrue(
            EditTransform.apply(current, "abc", "", "", "", snap = false) is TransformOutcome.Refused,
        )
        assertTrue(
            EditTransform.apply(current, "", "", "0", "", snap = false) is TransformOutcome.Refused,
        )
        assertTrue(
            EditTransform.apply(current, "", "", "", "-5", snap = false) is TransformOutcome.Refused,
        )
    }

    // -- E-08/E-09/E-10 ChannelPicker -----------------------------------------

    @Test
    fun `empty catalogue note and detail are present and distinct`() {
        assertTrue(NO_CHANNEL_CATALOGUE_NOTE.isNotBlank())
        assertTrue(CHANNEL_CATALOGUE_EMPTY_DETAIL.isNotBlank())
        assertTrue(NO_CHANNEL_CATALOGUE_NOTE != CHANNEL_CATALOGUE_EMPTY_DETAIL)
    }

    // -- G-07/G-11/G-23 message + label helpers --------------------------------

    @Test
    fun `state labels cover every colour token and fall back to the raw token`() {
        assertEquals("Low critical", stateLabel("low_crit"))
        assertEquals("Low warning", stateLabel("low_warn"))
        assertEquals("Normal", stateLabel("normal"))
        assertEquals("Warning", stateLabel("warn"))
        assertEquals("Critical", stateLabel("crit"))
        assertEquals("custom_state", stateLabel("custom_state"))
    }

    @Test
    fun `number text normalizes null negative zero and integral doubles`() {
        assertEquals("", numberText(null))
        assertEquals("0", numberText(0.0))
        assertEquals("0", numberText(-0.0))
        assertEquals("2", numberText(2.0))
        assertEquals("0.25", numberText(0.25))
        assertEquals("-3.5", numberText(-3.5))
    }

    // -- E-04/E-05 bubble labels + captions ------------------------------------

    @Test
    fun `bubble labels are non blank unique and human readable`() {
        val align = AnchorAlignCommand.entries.map { anchorAlignLabel(it) }
        assertEquals(AnchorAlignCommand.entries.size, align.distinct().size)
        assertTrue(align.all { it.isNotBlank() })
        val match = MatchSize.entries.map { matchSizeLabel(it) }
        assertEquals(MatchSize.entries.size, match.distinct().size)
        val aspect = AspectMode.entries.map { aspectModeTitle(it) }
        assertEquals(AspectMode.entries.size, aspect.distinct().size)
        assertEquals("Edit layout", editBubbleRootTitle(null))
        assertEquals("Editing Coolant", editBubbleRootTitle("Coolant"))
        assertEquals("Paste gauge", pasteRowLabel(1))
        assertEquals("Paste 3 gauges", pasteRowLabel(3))
    }

    @Test
    fun `group caption reflects disabled hint and join state`() {
        assertNull(groupCaption(null))
        assertEquals(
            "Channels differ",
            groupCaption(GroupEdits.SelectionState(canGroup = false, canUngroup = false, hint = "Channels differ")),
        )
        assertEquals(
            "Joins “coolant”",
            groupCaption(
                GroupEdits.SelectionState(
                    canGroup = true,
                    canUngroup = true,
                    anchorGroupId = "coolant",
                ),
            ),
        )
        assertNull(groupCaption(GroupEdits.SelectionState(canGroup = true, canUngroup = false)))
    }
}
