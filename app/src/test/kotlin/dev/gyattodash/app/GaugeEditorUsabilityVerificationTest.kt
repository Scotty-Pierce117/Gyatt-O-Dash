package dev.gyattodash.app

import dev.gyattodash.decoder.GroupEdits
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Independent adversarial/regression verification of the 2026-12-19 gauge
 * editor / Edit-menu usability fix (d884626). Pins the extracted pure helpers
 * at their boundaries plus a source-level audit that the Compose wiring really
 * uses the fixes (not only the helper tests).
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
    fun `at the end a short trailing section wins over a preceding header still above the top`() {
        // Palette's header cannot reach the top because the list is clamped at
        // the bottom; the Group header is still partially visible above the
        // viewport top. The tapped/last visible Palette section must win.
        val visible = listOf(
            "header:Group" to -24,
            "content:Group" to 60,
            "header:Palette" to 140,
            "content:Palette" to 220,
        )
        assertEquals(
            GaugeEditorSection.Palette,
            GaugeEditorSections.activeSection(analogSections, visible, atEnd = true),
        )
    }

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
            "header:Typography" to -300,
            "content:Typography" to -240,
            "header:Palette" to 120,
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
            "header:Thresholds" to -50,
            "content:Thresholds" to 10,
            "header:Group" to -10,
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
            "header:${section.name}" to index * 120
        }
        assertEquals(
            GaugeEditorSection.Binding,
            GaugeEditorSections.activeSection(analogSections, visible, atEnd = false),
        )
    }

    @Test
    fun `unknown leading keys and hidden sections never become active`() {
        val transient = GaugeEditorSections.forGauge(
            GaugeInfo("g", "Gauge", "rpm", "rpm", "smooth", "dial"),
            transient = true,
        ).sections
        val visible = listOf(
            "factory-notice" to 0,
            "header:Group" to 10,
            "content:Palette" to 40,
        )
        assertEquals(
            GaugeEditorSection.Binding,
            GaugeEditorSections.activeSection(transient, visible),
        )
        assertEquals(
            GaugeEditorSection.Thresholds,
            GaugeEditorSections.activeSection(
                transient,
                listOf("header:Thresholds" to -4, "header:Group" to 20),
            ),
        )
    }

    @Test
    fun `chip titles are short enough for a narrow chip strip and never blank`() {
        for (section in GaugeEditorSection.entries) {
            assertTrue(section.title.isNotBlank())
            assertTrue(section.chipTitle.isNotBlank())
            assertTrue(
                "${section.name}: chip '${section.chipTitle}' is longer than title '${section.title}'",
                section.chipTitle.length <= section.title.length,
            )
        }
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

    @Test
    fun `dense field columns switch exactly at the width and font scale boundaries`() {
        assertEquals(2, denseFieldColumns(300f, 1.3f))
        assertEquals(1, denseFieldColumns(299.99f, 1.3f))
        assertEquals(1, denseFieldColumns(300f, 1.3001f))
        assertEquals(1, denseFieldColumns(250f, 2f))
        assertEquals(2, denseFieldColumns(500f, 1f))
        assertEquals(1, denseFieldColumns(Float.NaN, 1f))
    }

    @Test
    fun `bubble action columns use the panel content width and font cap`() {
        // Panel width minus its 20 dp horizontal padding is the content width.
        assertEquals(2, bubbleActionColumns(contentWidthDp = 300f - 20f, fontScale = 1f))
        assertEquals(1, bubbleActionColumns(contentWidthDp = 269f - 20f, fontScale = 1f))
        assertEquals(2, bubbleActionColumns(contentWidthDp = 250f, fontScale = 1.3f))
        assertEquals(1, bubbleActionColumns(contentWidthDp = 250f, fontScale = 1.3001f))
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

    @Test
    fun `panel top clamps a tall panel to the top of the keyboard band`() {
        val bounds = editBubblePanelBoundsPx(
            windowHeightPx = 2400f,
            marginPx = 16f,
            topInsetPx = 90f,
            bottomInsetPx = 60f,
            imePx = 900f,
        )
        // Band is 106..1484; a 600 px panel centered at 1800 wants top 1500,
        // which would cross the keyboard, so it pins to 1484 - 600 = 884.
        assertEquals(884f, editBubblePanelTopPx(1500f, 600f, bounds), 0f)
        assertEquals(106f, editBubblePanelTopPx(0f, 600f, bounds), 0f)
        assertEquals(106f, editBubblePanelTopPx(1200f, 1400f, bounds), 0f)
    }

    // -- E-06 transform formatting/parsing/apply ------------------------------

    @Test
    fun `transform display rounds half up to two decimals without negative zero`() {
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
        assertEquals("33.333333", EditTransform.format(33.333333))
    }

    @Test
    fun `transform parse normalises comma decimals and rejects malformed or non-finite input`() {
        assertEquals(12.5, EditTransform.parse("12,5")!!, 0.0)
        assertEquals(-12.5, EditTransform.parse(" -12,5 ")!!, 0.0)
        assertEquals(3.0, EditTransform.parse("+3")!!, 0.0)
        assertEquals(1500.0, EditTransform.parse("1.5e3")!!, 0.0)
        assertNull(EditTransform.parse(""))
        assertNull(EditTransform.parse("   "))
        assertNull(EditTransform.parse("1.2.3"))
        assertNull(EditTransform.parse("1,2,3"))
        assertNull(EditTransform.parse("NaN"))
        assertNull(EditTransform.parse("Infinity"))
        assertNull(EditTransform.parse("-Infinity"))
        assertNull(EditTransform.parse("1e999"))
        assertNull(EditTransform.parse("12%"))
    }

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
    fun `channel picker empty message trims queries and covers every blank combination`() {
        assertEquals("No channels in this catalogue.", channelPickerEmptyMessage(0, ""))
        assertEquals("No channels in this catalogue.", channelPickerEmptyMessage(0, "   "))
        assertEquals("No channels match \"rpm\".", channelPickerEmptyMessage(0, "  rpm "))
        assertEquals("No channels match \"air temp\".", channelPickerEmptyMessage(4, " air temp "))
        assertNull(channelPickerEmptyMessage(4, ""))
        assertNull(channelPickerEmptyMessage(4, " \t "))
        assertNull(channelPickerEmptyMessage(1, ""))
    }

    @Test
    fun `empty catalogue note and detail are present and distinct`() {
        assertTrue(NO_CHANNEL_CATALOGUE_NOTE.isNotBlank())
        assertTrue(CHANNEL_CATALOGUE_EMPTY_DETAIL.isNotBlank())
        assertTrue(NO_CHANNEL_CATALOGUE_NOTE != CHANNEL_CATALOGUE_EMPTY_DETAIL)
    }

    // -- G-07/G-11/G-23 message + label helpers --------------------------------

    @Test
    fun `message scoping shows only on the exact originating section`() {
        val message = "refused"
        for (origin in GaugeEditorSection.entries) {
            for (section in GaugeEditorSection.entries) {
                assertEquals(
                    if (origin == section) message else null,
                    GaugeEditorSections.messageForSection(message, origin, section),
                )
            }
        }
        assertNull(GaugeEditorSections.messageForSection(null, GaugeEditorSection.Thresholds, GaugeEditorSection.Thresholds))
        assertNull(GaugeEditorSections.messageForSection(message, null, GaugeEditorSection.Thresholds))
    }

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
    fun `jitter text follows boundary order skips nulls and formats whole numbers`() {
        assertEquals(
            "Low critical 0.5, Low warning 0, Critical 2",
            jitterText(mapOf("crit" to 2.0, "warn" to null, "low_warn" to 0.0, "low_crit" to 0.5)),
        )
        // Unknown tokens are never printed raw.
        assertEquals("1% of range", jitterText(mapOf("unknown" to 3.0)))
        assertEquals("1% of range", jitterText(mapOf("crit" to null)))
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

    @Test
    fun `root disabled hints cover every reachable disabled state`() {
        val none = EditBubbleUi(selectionCount = 0, canAlign = false, canReset = false)
        assertEquals("Select a gauge to align.", rootAlignHint(none))
        assertEquals("Nothing to reset.", rootResetHint(none))
        val locked = EditBubbleUi(
            selectionCount = 1,
            anchorLocked = true,
            canAlign = false,
            canReset = false,
        )
        assertEquals(LOCKED_TRANSFORM_CAPTION, rootAlignHint(locked))
        assertEquals("Nothing to reset.", rootResetHint(locked))
        val reset = EditBubbleUi(selectionCount = 1, anchorLocked = true, canAlign = false, canReset = true)
        assertNull(rootResetHint(reset))
        val enabled = EditBubbleUi(selectionCount = 1, canAlign = true, canReset = true)
        assertNull(rootAlignHint(enabled))
        assertNull(rootResetHint(enabled))
    }

    // -- source-level audit: Compose wiring, not just pure helpers -------------

    private fun source(path: String): String {
        val relative = "src/main/kotlin/dev/gyattodash/app/$path"
        val candidates = listOf(
            File(relative),
            File("app/$relative"),
            File("../app/$relative"),
            File("../$relative"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error(
                "cannot locate $relative from ${File("").absolutePath}; looked in " +
                    candidates.joinToString { it.path },
            )
        return file.readText()
    }

    private fun String.normalized(): String = replace("\r\n", "\n")

    @Test
    fun `gauge editor section content is a column and fields use adaptive grids`() {
        val editor = source("ui/GaugeEditor.kt").normalized()
        val sectionItem = Regex(
            """item\(key = "content:\$\{section\.name\}"\)[\s\S]*?when \(section\)""",
        ).find(editor)
        assertNotNull("section content item must exist", sectionItem)
        val snippet = sectionItem!!.value
        assertTrue("section content must be a Column", snippet.contains("Column("))
        assertFalse("section content must not be wrapped in a Box", snippet.contains("Box("))
        assertTrue("paired fields must use AdaptiveFieldPair", editor.contains("AdaptiveFieldPair("))
        assertTrue("boundary fields must use BoundaryFieldGrid", editor.contains("BoundaryFieldGrid("))
        assertFalse("fixed 150 dp field width must be gone", editor.contains("width(150.dp)"))
        assertFalse("fixed 160 dp field width must be gone", editor.contains("width(160.dp)"))
        // G-04 compact navigation is a Section dropdown, G-05 chip strip follows active section.
        assertTrue(editor.contains("SectionNavMode.CompactMenu"))
        assertTrue(editor.contains("DropdownMenuItem("))
        assertTrue(editor.contains("chipListState.animateScrollToItem(index)"))
        assertTrue(
            "a non-scrollable short list must not be treated as clamped at the end",
            editor.contains("atEnd = !listState.canScrollForward && listState.canScrollBackward"),
        )
        assertTrue(editor.contains("item(key = \"bottom-filler\")"))
        assertTrue(editor.contains("contentDescription = \"More sections\""))
        // G-22 custom presets are explained, G-16 reset asks before resetting.
        assertTrue(editor.contains("Custom preset: "))
        assertTrue(editor.contains("Reset to Baseline?"))
        assertTrue(editor.contains("resetConfirm = true"))
        // G-20 missing document is one sheet-level notice; Palette save is disabled without facts.
        assertTrue(editor.contains("MissingDocumentNotice()"))
        val paletteSection = editor.substringAfter("GaugeEditorSection.Palette ->")
            .substringBefore("// Bottom filler")
        assertTrue(paletteSection.contains("enabled = facts != null"))
    }

    @Test
    fun `group editor uses saveable drafts animated dismiss and compact footer`() {
        val editor = source("ui/GaugeEditor.kt").normalized()
        val groupSheet = editor.substringAfter("internal fun GroupEditorSheet(")
            .substringBefore("// -- thresholds")
        assertTrue(groupSheet.contains("by rememberSaveable(group)"))
        assertTrue(groupSheet.contains("onBack = dismiss"))
        assertTrue(groupSheet.contains("if (compactSheet)"))
        assertTrue(groupSheet.contains("GroupEditorActionRow("))
        assertTrue(editor.contains("ChannelPicker(\n            gaugeName = \"Group channel\""))
        assertTrue(
            Regex("""deviceNote\s*=\s*if \(channels\.isEmpty\(\)\) NO_CHANNEL_CATALOGUE_NOTE else null""")
                .containsMatchIn(editor),
        )
        // G-15 pictogram keeps the full asset id behind the InfoHint.
        val pictogram = editor.substringAfter("private fun PictogramArtSection(")
            .substringBefore("private fun <T> TypographyChoice(")
        assertTrue(pictogram.contains("Art set: "))
        assertTrue(pictogram.contains("if (imageId != null) \"Art set\" else \"No art set\""))
    }

    @Test
    fun `shared sheets picker and edit bubble consume ime and side safe insets`() {
        val sheet = source("ui/AppBottomSheet.kt").normalized()
        assertTrue(sheet.contains("imePadding()"))
        assertTrue(sheet.contains("WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal"))
        val mode = source("ui/EditMode.kt").normalized()
        assertTrue(mode.contains(".imePadding()"))
        assertTrue(mode.contains("contentPadding = PaddingValues(bottom = 24.dp)"))
        assertTrue(mode.contains("channelPickerEmptyMessage(channels.size, query)"))
        assertTrue(mode.contains("Search channels · \$gaugeName"))
        val bubble = source("ui/EditBubble.kt").normalized()
        assertTrue(bubble.contains("WindowInsets.ime.getBottom(density)"))
        assertTrue(bubble.contains("editBubblePanelBoundsPx("))
        assertTrue(bubble.contains("editBubblePanelTopPx("))
        assertTrue(bubble.contains("BubbleActionPair("))
        // E-02: bubble labels are no longer clamped with ellipsis.
        assertFalse(bubble.contains("maxLines ="))
        assertFalse(source("ui/EditBubblePages.kt").normalized().contains("maxLines ="))
    }

    @Test
    fun `bubble pages rename the copy section wrap transform fields and explain root hints`() {
        val pages = source("ui/EditBubblePages.kt").normalized()
        assertTrue(pages.contains("BubbleSection(\"Copy & paste\")"))
        assertFalse(pages.contains("BubbleSection(\"Attributes\")"))
        assertTrue(pages.contains("formatDisplay(percent.x)"))
        assertTrue(pages.contains("if (xDirty) xText else \"\""))
        assertTrue(pages.contains("TextRange(0, fieldValue.text.length)"))
        assertTrue(pages.contains("FlowRow("))
        assertTrue(pages.contains("\"Applied\""))
        val bubble = source("ui/EditBubble.kt").normalized()
        assertTrue(bubble.contains("rootAlignHint(ui)?.let { BubbleCaption(it) }"))
        assertTrue(bubble.contains("rootResetHint(ui)?.let { BubbleCaption(it) }"))
        assertTrue(bubble.contains("Icons.Filled.Check"))
    }

    @Test
    fun `group editor state is preserved across group swap and cleared when the editor closes`() {
        val screen = source("ui/DashboardScreen.kt").normalized()
        assertTrue(screen.contains("rememberSaveableStateHolder()"))
        assertTrue(screen.contains("editorStateHolder.SaveableStateProvider("))
        // Closing the sheet must not leak drafts/dialog state into the next opening.
        assertTrue(
            "closed gauge editor must remove its saved state",
            screen.contains("editorStateHolder.removeState("),
        )
        val transient = source("ui/PaletteTransientEditor.kt").normalized()
        assertTrue(Regex("""var pickerOpen by rememberSaveable""").containsMatchIn(transient))
        assertTrue(transient.contains("NO_CHANNEL_CATALOGUE_NOTE"))
    }

    @Test
    fun `dialogs colour picker and palette actions meet touch and accessibility rules`() {
        val mode = source("ui/EditMode.kt").normalized()
        val unsaved = mode.substringAfter("internal fun UnsavedChangesDialog(")
            .substringBefore("internal fun AlignItem(")
        assertTrue(Regex("""dismissButton = \{\s*FlowRow\(""").containsMatchIn(unsaved))
        assertFalse(Regex("""dismissButton = \{\s*Row\s*\{""").containsMatchIn(unsaved))
        val editor = source("ui/GaugeEditor.kt").normalized()
        val swatches = editor.substringAfter("private fun ColourPickerDialog(")
            .substringBefore("private fun parseColour(")
        assertTrue(swatches.contains(".size(48.dp)"))
        assertTrue(swatches.contains("this.selected = selected"))
        assertTrue(swatches.contains("contentDescription = \"Colour \$swatch\""))
        assertTrue(swatches.contains("Icons.Filled.Check"))
        val stateRow = editor.substringAfter("private fun StateColourRow(")
            .substringBefore("private fun ColourPickerDialog(")
        assertTrue(stateRow.contains(".heightIn(min = 48.dp)"))
        assertTrue(stateRow.contains("MaterialTheme.typography.labelLarge"))
        val palette = source("ui/PaletteWindow.kt").normalized()
        val actions = palette.substringAfter("private fun PaletteActionsSheet(")
            .substringBefore("private fun PaletteSheetAction(")
        assertFalse("palette actions title must wrap instead of ellipsizing", actions.contains("maxLines"))
        assertTrue(
            palette.substringAfter("private fun PaletteSheetAction(").contains(".heightIn(min = 48.dp)"),
        )
    }
}
