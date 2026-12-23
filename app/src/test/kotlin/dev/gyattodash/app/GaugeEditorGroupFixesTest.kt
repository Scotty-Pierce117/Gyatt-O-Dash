package dev.gyattodash.app

import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.Thresholds
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression pins for the analog-editor QA group fixes (2026-12-23):
 * B1 fade/override cleanup contract helpers, B2 standalone state colours,
 * B7/B8 group form cancel/anchor wiring, and the non-numeric range message.
 */
class GaugeEditorGroupFixesTest {

    private val tach = GaugeInfo(
        id = "g",
        name = "Gauge",
        channel = "rpm",
        units = "rpm",
        motionPreset = "smooth",
        rendererId = "tach",
    )

    private fun groupFacts(): GroupEdits.Facts {
        val member = GroupEdits.Member("page-main", "g")
        return GroupEdits.Facts(
            id = "coolant",
            channel = "rpm",
            thresholds = Thresholds.Values(warn = 70.0),
            jitter = emptyMap(),
            fadeMs = 120.0,
            members = listOf(member),
        )
    }

    private fun source(path: String): String {
        val file = File(System.getProperty("user.dir"), path)
        assertTrue("missing source file $file", file.isFile)
        return file.readText()
    }

    // -- B2: standalone state colours never read stale placement state_style ---

    @Test
    fun `standalone state colours use the gauge base palette and ignore stale placement colours`() {
        val stale = GroupEdits.Section(
            group = null,
            dangling = null,
            groups = emptyList(),
            stateColours = mapOf("low_crit" to "#abc"),
        )
        assertTrue(previewStateColours(stale).isEmpty())
        assertEquals("#123456", stateColourFor(stale, mapOf("low_crit" to "#123456"), "low_crit"))
        assertNull(stateColourFor(stale, emptyMap(), "low_crit"))

        val member = GroupEdits.Section(
            group = groupFacts(),
            dangling = null,
            groups = listOf(groupFacts()),
            stateColours = mapOf("low_crit" to "#abc"),
        )
        assertEquals(mapOf("low_crit" to "#abc"), previewStateColours(member))
        assertEquals("#abc", stateColourFor(member, mapOf("low_crit" to "#123456"), "low_crit"))
        assertEquals("#123456", stateColourFor(member, mapOf("warn" to "#123456"), "warn"))
    }

    // -- B8: accurate non-numeric range message --------------------------------

    @Test
    fun `range input distinguishes blanks from non-numeric text`() {
        assertEquals(RANGE_NEEDS_BOTH, rangeInputProblem("", ""))
        assertEquals(RANGE_NEEDS_BOTH, rangeInputProblem("0", " "))
        assertEquals(RANGE_NEEDS_BOTH, rangeInputProblem(" -1 ", ""))
        assertEquals(RANGE_MIN_NOT_NUMBER, rangeInputProblem("abc", "100"))
        assertEquals(RANGE_MAX_NOT_NUMBER, rangeInputProblem("0", "abc"))
        assertEquals(RANGE_BOTH_NOT_NUMBERS, rangeInputProblem("a", "b"))
        assertNull(rangeInputProblem("0", "100"))
        assertNull(rangeInputProblem("-10,5", "250"))
        assertFalse(RANGE_MIN_NOT_NUMBER == RANGE_NEEDS_BOTH)
    }

    // -- B8: group section anchoring stays on Group ----------------------------

    @Test
    fun `group section anchor index resolves the Group item in every layout variant`() {
        val basic = GaugeEditorSections.forGauge(tach, mode = GaugeEditorMode.Basic)
        val advanced = GaugeEditorSections.forGauge(tach, mode = GaugeEditorMode.Advanced)
        assertEquals(3, groupSectionAnchorIndex(basic, hasMissingDocument = false))
        assertEquals(
            advanced.sections.indexOf(GaugeEditorSection.Group),
            groupSectionAnchorIndex(advanced, hasMissingDocument = false),
        )
        assertEquals(
            GaugeEditorSections.itemIndexForSection(
                advanced.sections,
                hasMissingDocument = true,
                showFactoryNotice = advanced.showFactoryNotice,
                section = GaugeEditorSection.Group,
            ),
            groupSectionAnchorIndex(advanced, hasMissingDocument = true),
        )
        assertNull(groupSectionAnchorIndex(GaugeEditorSections.forGauge(tach, transient = true), false))
    }

    // -- B7/B8: UI wiring pins --------------------------------------------------

    @Test
    fun `group cancel clears both message layers and the form requests an anchor`() {
        val editor = source("src/main/kotlin/dev/gyattodash/app/ui/GaugeEditor.kt")
        val group = editor.substringAfter("internal fun GroupSection(").substringBefore("// -- state colours")
        val form = group.substringAfter("val nameFocus = remember")
        assertTrue(
            "clearRefusal must clear the parent refusal only when one is shown",
            Regex("""fun clearRefusal\(\) \{\s*if \(message != null\) onClearMessage\(\)\s*\}""")
                .containsMatchIn(group),
        )
        assertTrue(
            "clearCreateError must clear both local and parent errors",
            Regex("""fun clearCreateError\(\) \{\s*localError = null\s*clearRefusal\(\)\s*\}""")
                .containsMatchIn(group),
        )
        // Entering the form clears any stale refusal before showing the form.
        assertTrue(
            "Create button must clear a stale refusal before opening the form",
            Regex("""onClick = \{\s*clearRefusal\(\)\s*creating = true\s*onGroupLayoutChange\(\)\s*\}""")
                .containsMatchIn(form),
        )
        val cancelCalls = Regex("""onClick = \{ dismissCreate\(\) \}""").findAll(form).count()
        assertTrue("both Cancel buttons must dismiss the create form", cancelCalls >= 2)
        // Every form edit clears both error layers so a refusal cannot linger.
        assertTrue(
            Regex("""onValueChange = \{\s*name = it\s*clearCreateError\(\)\s*\}""").containsMatchIn(form),
        )
        assertTrue(
            Regex("""onPick = \{\s*channel = it\.name\s*picking = false\s*clearCreateError\(\)\s*\}""")
                .containsMatchIn(form),
        )
        assertTrue(Regex("""onError = \{ clearCreateError\(\) \}""").containsMatchIn(form))
        assertTrue(
            Regex("""onValueChange = \{\s*fade = it\s*clearCreateError\(\)\s*\}""").containsMatchIn(form),
        )
        val editClears = Regex("""clearCreateError\(\)""").findAll(form).count()
        assertTrue("every group form edit must clear errors; found $editClears", editClears >= 8)
        // Creating clears the refusal and clears focus before writing.
        val createBody = form.substringAfter("fun create()").substringBefore("Row(")
        assertTrue(createBody.contains("focusManager.clearFocus()"))
        assertTrue(createBody.contains("clearCreateError()"))
    }

    @Test
    fun `surface anchors on Group during group writes and wires message clearing`() {
        val surface = source("src/main/kotlin/dev/gyattodash/app/ui/GaugeEditorSurface.kt")
        assertTrue(surface.contains("pendingGroupAnchor"))
        assertTrue(surface.contains("listState.scrollToItem(target)"))
        assertTrue(surface.contains("onGroupLayoutChange = ::requestGroupAnchor"))
        assertTrue(surface.contains("onClearMessage = {"))
        assertTrue(surface.contains("requestGroupAnchor()"))
        assertTrue(surface.contains("GaugeEditorPreview.derive("))
        assertTrue(surface.contains("stateColours = effectiveStateColours"))
        val screen = source("src/main/kotlin/dev/gyattodash/app/ui/DashboardScreen.kt")
        assertTrue(screen.contains("onClearMessage = { onEditorMessageChange(null) }"))
    }

    // -- B15/B17/B18/B19: reset gating, copy, filler and fork state -------------

    @Test
    fun `reset dialog copy names placement overrides and keeps shared gauge edits`() {
        assertTrue(RESET_PLACEMENT_DIALOG_COPY.contains("placement overrides"))
        assertTrue(RESET_PLACEMENT_DIALOG_COPY.contains("Shared gauge tuning edits stay"))
        assertFalse(RESET_PLACEMENT_DIALOG_COPY.contains("appearance"))
        val surface = source("src/main/kotlin/dev/gyattodash/app/ui/GaugeEditorSurface.kt")
        assertTrue(surface.contains("Text(RESET_PLACEMENT_DIALOG_COPY)"))
        val screen = source("src/main/kotlin/dev/gyattodash/app/ui/DashboardScreen.kt")
        assertTrue(screen.contains("store.canResetInstance("))
        assertTrue(screen.contains("canReset = placementCanReset"))
        assertTrue(screen.contains("RESET_PLACEMENT_UNAVAILABLE"))
        assertTrue(screen.contains("if (onResetGauge(sheetInstanceValue.pageId"))
    }

    @Test
    fun `bottom filler height does not shrink when the IME opens`() {
        assertEquals(600.0, editorBottomFillerHeightDp(800f, 800f).toDouble(), 0.0)
        assertEquals(
            "opening the IME (smaller visible maxHeight) must not shorten the filler",
            editorBottomFillerHeightDp(800f, 800f).toDouble(),
            editorBottomFillerHeightDp(320f, 800f).toDouble(),
            0.0,
        )
        assertEquals(675.0, editorBottomFillerHeightDp(400f, 900f).toDouble(), 0.0)
        val surface = source("src/main/kotlin/dev/gyattodash/app/ui/GaugeEditorSurface.kt")
        assertTrue(surface.contains("editorBottomFillerHeightDp("))
        assertTrue(surface.contains("LocalConfiguration.current.screenHeightDp"))
    }

    @Test
    fun `forking keeps the open editor visit composed and moves selection to the copy`() {
        val screen = source("src/main/kotlin/dev/gyattodash/app/ui/DashboardScreen.kt")
        assertTrue(screen.contains("LastNonNull<PlacedInstance>()"))
        assertTrue(screen.contains("LastNonNull<GaugeInfo>()"))
        assertTrue(screen.contains("retainedInstance.retain(sheetInstance)"))
        assertTrue(screen.contains("retainedGauge.retain(sheetGauge)"))
        assertTrue(
            screen.contains("if (editorOpen && sheetInstanceValue != null && sheetGaugeValue != null)"),
        )
        assertTrue(screen.contains("onRunGaugeEditorWrite(sheetGaugeValue.id)"))
        assertFalse("no interactive callback may fork in its own action", screen.contains("onEditableGaugeId"))
        // LastNonNull keeps the last value through a transient null frame.
        val retained = LastNonNull<String>()
        assertNull(retained.retain(null))
        assertEquals("one", retained.retain("one"))
        assertEquals("one", retained.retain(null))
        assertEquals("two", retained.retain("two"))
        assertEquals("two", retained.retain(null))
    }
}
