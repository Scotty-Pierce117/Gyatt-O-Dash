package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.Thresholds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The full-screen gauge editor's pure adaptive layout and live-preview control
 * model (issue #146): portrait stacking, wide-landscape split, compact
 * preview strip for IME/short heights, narrow split-screen stacking, large
 * font top-bar overflow, and the Play/Pause, Restart, Step control transitions.
 */
class GaugeEditorLivePreviewTest {

    // -- adaptive layout breakpoints ------------------------------------------

    @Test
    fun `portrait pins a full preview above the sections with inline AI on a phone`() {
        val layout = gaugeEditorLayoutFor(
            widthDp = 411f,
            heightDp = 800f,
            imeVisible = false,
            fontScale = 1f,
        )
        assertEquals(GaugeEditorArrangement.Stacked, layout.arrangement)
        assertFalse(layout.compactPreview)
        assertFalse(layout.compactChrome)
        assertEquals(260f, layout.previewHeightDp, 0f)
        assertEquals(GAUGE_EDITOR_SPLIT_PREVIEW_WEIGHT, layout.previewWeight, 0f)
        assertFalse(layout.editWithAiInOverflow)
    }

    @Test
    fun `portrait preview height scales with the window inside its clamp`() {
        assertEquals(204f, gaugeEditorLayoutFor(411f, 600f, false, 1f).previewHeightDp, 0.01f)
        assertEquals(168f, gaugeEditorLayoutFor(411f, 480f, false, 1f).previewHeightDp, 0.01f)
        assertEquals(170f, gaugeEditorLayoutFor(411f, 500f, false, 1f).previewHeightDp, 0.01f)
    }

    @Test
    fun `wide landscape splits sections and preview`() {
        val layout = gaugeEditorLayoutFor(
            widthDp = 891f,
            heightDp = 411f,
            imeVisible = false,
            fontScale = 1f,
        )
        assertEquals(GaugeEditorArrangement.Split, layout.arrangement)
        assertFalse(layout.compactPreview)
        assertFalse(layout.compactChrome)
        assertEquals(GAUGE_EDITOR_SPLIT_PREVIEW_WEIGHT, layout.previewWeight, 0f)
        assertFalse(layout.editWithAiInOverflow)
    }

    @Test
    fun `wide landscape split requires both landscape and the width floor`() {
        assertEquals(
            GaugeEditorArrangement.Split,
            gaugeEditorLayoutFor(GAUGE_EDITOR_SPLIT_MIN_WIDTH_DP, 300f, false, 1f).arrangement,
        )
        assertEquals(
            GaugeEditorArrangement.Stacked,
            gaugeEditorLayoutFor(GAUGE_EDITOR_SPLIT_MIN_WIDTH_DP - 0.1f, 300f, false, 1f).arrangement,
        )
        assertEquals(
            GaugeEditorArrangement.Stacked,
            gaugeEditorLayoutFor(GAUGE_EDITOR_SPLIT_MIN_WIDTH_DP, GAUGE_EDITOR_SPLIT_MIN_WIDTH_DP, false, 1f).arrangement,
        )
        // Narrow landscape split-screen (e.g. 520x300) stacks instead of splitting.
        val narrow = gaugeEditorLayoutFor(520f, 300f, false, 1f)
        assertEquals(GaugeEditorArrangement.Stacked, narrow.arrangement)
        assertTrue(narrow.compactPreview)
        assertTrue(narrow.compactChrome)
    }

    @Test
    fun `ime open shrinks the preview to a compact strip in portrait and a narrow pane in split`() {
        val portrait = gaugeEditorLayoutFor(411f, 600f, imeVisible = true, fontScale = 1f)
        assertEquals(GaugeEditorArrangement.Stacked, portrait.arrangement)
        assertTrue(portrait.compactPreview)
        assertEquals(GAUGE_EDITOR_COMPACT_PREVIEW_HEIGHT_DP, portrait.previewHeightDp, 0f)
        // Portrait with a keyboard keeps full header chrome per the existing rule.
        assertFalse(portrait.compactChrome)

        val landscape = gaugeEditorLayoutFor(891f, 411f, imeVisible = true, fontScale = 1f)
        assertEquals(GaugeEditorArrangement.Split, landscape.arrangement)
        assertTrue(landscape.compactPreview)
        assertTrue(landscape.compactChrome)
        assertEquals(GAUGE_EDITOR_SPLIT_COMPACT_PREVIEW_WEIGHT, landscape.previewWeight, 0f)
    }

    @Test
    fun `very short heights use the compact preview and compact chrome`() {
        val short = gaugeEditorLayoutFor(411f, 300f, imeVisible = false, fontScale = 1f)
        assertEquals(GaugeEditorArrangement.Stacked, short.arrangement)
        assertTrue(short.compactPreview)
        assertTrue(short.compactChrome)
        assertEquals(GAUGE_EDITOR_COMPACT_PREVIEW_HEIGHT_DP, short.previewHeightDp, 0f)

        val exact = gaugeEditorLayoutFor(411f, GAUGE_EDITOR_SHORT_HEIGHT_DP, false, 1f)
        assertFalse(exact.compactPreview)
        assertFalse(exact.compactChrome)
    }

    @Test
    fun `narrow windows and large font scales move Edit with AI to the overflow menu`() {
        assertEquals(
            true,
            gaugeEditorEditWithAiOverflowFor(
                GAUGE_EDITOR_AI_INLINE_MIN_WIDTH_DP - 0.1f,
                1f,
            ),
        )
        assertFalse(gaugeEditorEditWithAiOverflowFor(GAUGE_EDITOR_AI_INLINE_MIN_WIDTH_DP, 1f))
        assertFalse(
            gaugeEditorEditWithAiOverflowFor(
                GAUGE_EDITOR_AI_INLINE_MIN_WIDTH_DP,
                GAUGE_EDITOR_AI_INLINE_MAX_FONT_SCALE,
            ),
        )
        assertTrue(
            gaugeEditorEditWithAiOverflowFor(
                GAUGE_EDITOR_AI_INLINE_MIN_WIDTH_DP,
                GAUGE_EDITOR_AI_INLINE_MAX_FONT_SCALE + 0.0001f,
            ),
        )
        val narrow = gaugeEditorLayoutFor(320f, 640f, false, 1f)
        assertTrue(narrow.editWithAiInOverflow)
        val largeFont = gaugeEditorLayoutFor(411f, 800f, false, 1.6f)
        assertTrue(largeFont.editWithAiInOverflow)
        val landscapeLargeFont = gaugeEditorLayoutFor(891f, 411f, false, 1.5f)
        assertTrue(landscapeLargeFont.editWithAiInOverflow)
        // Large font does not change the section/preview arrangement.
        assertEquals(GaugeEditorArrangement.Split, landscapeLargeFont.arrangement)
    }

    // -- live preview control state helpers ------------------------------------

    @Test
    fun `play pause toggles the sweep and the button label`() {
        val initial = PreviewControlUi()
        assertTrue(initial.playing)
        assertEquals("Pause", initial.playPauseLabel)

        val paused = previewPlayPauseTransition(initial)
        assertEquals(PreviewControlAction.Pause, paused.action)
        assertFalse(paused.ui.playing)
        assertEquals("Play", paused.ui.playPauseLabel)

        val resumed = previewPlayPauseTransition(paused.ui)
        assertEquals(PreviewControlAction.Play, resumed.action)
        assertTrue(resumed.ui.playing)
        assertEquals("Pause", resumed.ui.playPauseLabel)
    }

    @Test
    fun `restart resets to playing and step holds a paused endpoint`() {
        val playing = PreviewControlUi(playing = true)
        val stepped = previewStepTransition(playing)
        assertEquals(PreviewControlAction.Step, stepped.action)
        assertFalse(stepped.ui.playing)

        val restarted = previewRestartTransition()
        assertEquals(PreviewControlAction.Restart, restarted.action)
        assertTrue(restarted.ui.playing)

        val pausedThenRestart = previewRestartTransition()
        assertTrue(pausedThenRestart.ui.playing)
    }

    // -- live preview document derivation --------------------------------------

    @Test
    fun `standalone and pending previews keep their working document verbatim`() {
        val doc = """{"schema_version":2,"id":"g","name":"G","data":{"channel":"rpm","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"}}"""
        assertEquals(doc, GaugeEditorPreview.documentJson(doc, group = null, stateColours = emptyMap()))
        assertNull(GaugeEditorPreview.documentJson(null, group = null, stateColours = emptyMap()))
        assertEquals("not json", GaugeEditorPreview.documentJson("not json", group = null, stateColours = emptyMap()))

        // A placement-level state-colour override folds onto the display copy only.
        val coloured = GaugeEditorPreview.documentJson(
            doc,
            group = null,
            stateColours = mapOf("warn" to "#ff0000"),
        )!!
        val colouredObj = Json.parseToJsonElement(coloured) as JsonObject
        assertEquals("#ff0000", GaugeEdits.facts(colouredObj).palette["warn"])
        val raw = Json.parseToJsonElement(doc) as JsonObject
        assertEquals(null, GaugeEdits.facts(raw).palette["warn"])
    }

    @Test
    fun `a group member preview folds the shared thresholds fade and placement colours`() {
        val doc = """{"schema_version":2,"id":"g","name":"G","data":{"channel":"rpm","range":{"min":0,"max":100},"warn":50},"renderer":{"id":"analog-dial"},"style":{"palette":{"needle":"#ffffff"}}}"""
        val group = GroupEdits.Facts(
            id = "coolant",
            channel = "rpm",
            thresholds = Thresholds.Values(
                lowCrit = 5.0,
                lowWarn = 15.0,
                warn = 55.0,
                crit = 85.0,
            ),
            jitter = mapOf("warn" to 1.0),
            fadeMs = 200.0,
            members = listOf(GroupEdits.Member("page-main", "g")),
        )
        val folded = GaugeEditorPreview.documentJson(
            workingDocumentJson = doc,
            group = group,
            stateColours = mapOf("warn" to "#f59e0b", "crit" to "#ef4444"),
        )!!
        val obj = Json.parseToJsonElement(folded) as JsonObject
        val facts = GaugeEdits.facts(obj)
        assertEquals(5.0, facts.thresholds.lowCrit!!, 0.0)
        assertEquals(15.0, facts.thresholds.lowWarn!!, 0.0)
        assertEquals(55.0, facts.thresholds.warn!!, 0.0)
        assertEquals(85.0, facts.thresholds.crit!!, 0.0)
        assertEquals(200.0, facts.zoneFadeMs!!, 0.0)
        assertEquals("#f59e0b", facts.palette["warn"])
        assertEquals("#ef4444", facts.palette["crit"])
        assertNotEquals(doc, folded)
        // The working document itself is never mutated.
        val raw = Json.parseToJsonElement(doc) as JsonObject
        assertEquals(50.0, GaugeEdits.facts(raw).thresholds.warn!!, 0.0)
    }

    @Test
    fun `control actions map to the preview protocol wire names and mount urls`() {
        assertEquals("play", PreviewControlAction.Play.wire)
        assertEquals("pause", PreviewControlAction.Pause.wire)
        assertEquals("restart", PreviewControlAction.Restart.wire)
        assertEquals("step", PreviewControlAction.Step.wire)
        assertEquals(PREVIEW_URL, previewMountUrl(controls = false))
        assertFalse(previewMountUrl(controls = false).contains("controls=1"))
        assertEquals("$PREVIEW_URL?controls=1", previewMountUrl(controls = true))
        assertFalse(PREVIEW_URL.contains("?"))
    }
}
