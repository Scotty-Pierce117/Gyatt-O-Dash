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
        assertTrue(editor.contains("fun dismissCreate()"))
        assertTrue(editor.contains("clearCreateError()"))
        assertTrue(editor.contains("if (message != null) onClearMessage()"))
        assertTrue(editor.contains("onGroupLayoutChange()"))
        val cancelCalls = Regex("""onClick = \{ dismissCreate\(\) \}""").findAll(editor).count()
        assertTrue("both Cancel buttons must dismiss the create form", cancelCalls >= 2)
        // Entering the form also starts clean instead of re-showing a stale refusal.
        val createButton = editor.substringAfter("Create a group around this gauge")
        assertTrue(createButton.contains("clearRefusal()") || editor.contains("clearRefusal()"))
        // Creating clears the refusal and clears focus before writing.
        val createBody = editor.substringAfter("fun create()")
        assertTrue(createBody.substringBefore("fun ").contains("focusManager.clearFocus()"))
        assertTrue(createBody.substringBefore("fun ").contains("clearCreateError()"))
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
}
