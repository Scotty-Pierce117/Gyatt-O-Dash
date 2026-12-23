package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.Thresholds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The full-screen gauge editor's pure adaptive layout, live-preview control
 * model and effective working-document derivation (issue #146 and follow-up):
 * portrait stacking, wide-landscape split, post-IME/short compact preview
 * sizing that keeps sections usable, narrow split-screen stacking, large-font
 * top-bar overflow/wrapping, Play/Pause/Restart/Step transitions and mount
 * reconciliation, and folding placement/group/state-colour overrides into the
 * one preview + Edit with AI prefill working document (with per-boundary jitter
 * carried to the engine via the group payload).
 */
class GaugeEditorLivePreviewTest {

    private val baseDoc =
        """{"schema_version":2,"id":"g1","name":"G","data":{"channel":"rpm","range":{"min":0,"max":100},"warn":50},"renderer":{"id":"analog-dial"},"style":{"palette":{"needle":"#ffffff"}}}"""

    private fun docObject(json: String): JsonObject =
        Json.parseToJsonElement(json) as JsonObject

    private fun group(
        jitter: Map<String, Double?> = mapOf(
            "low_crit" to 1.5,
            "warn" to 0.25,
            "crit" to 2.0,
        ),
        thresholds: Thresholds.Values = Thresholds.Values(
            lowCrit = 5.0,
            lowWarn = 15.0,
            warn = 55.0,
            crit = 85.0,
        ),
        fadeMs: Double? = 200.0,
    ) = GroupEdits.Facts(
        id = "coolant",
        channel = "rpm",
        thresholds = thresholds,
        jitter = jitter,
        fadeMs = fadeMs,
        members = listOf(GroupEdits.Member("page-main", "g1")),
        fallbacks = listOf("clt", "CLT"),
        range = GroupEdits.Range(0.0, 100.0),
    )

    // -- adaptive layout breakpoints ------------------------------------------

    @Test
    fun `portrait pins the preview above the sections and moves the top-bar actions to overflow on a phone`() {
        val layout = gaugeEditorLayoutFor(
            widthDp = 411f,
            heightDp = 800f,
            imeVisible = false,
            fontScale = 1f,
        )
        assertEquals(GaugeEditorArrangement.Stacked, layout.arrangement)
        assertFalse(layout.compactPreview)
        assertFalse(layout.compactChrome)
        assertFalse(layout.sectionNavInPreview)
        assertTrue(layout.previewControlsFit)
        assertEquals(1, layout.previewControlsRows)
        assertEquals(48f, layout.previewControlsHeightDp, 0f)
        assertTrue(layout.previewBoxHeightDp >= GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP)
        assertEquals(GAUGE_EDITOR_NORMAL_PREVIEW_MAX_DP, layout.previewHeightDp, 0f)
        assertEquals(GAUGE_EDITOR_SPLIT_PREVIEW_WEIGHT, layout.previewWeight, 0f)
        assertEquals(456f, layout.sectionsAreaHeightDp, 0f)
        assertTrue(layout.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)
        assertTrue(
            "Edit with AI and the Basic/Advanced toggle share the top-bar overflow on a 411 dp phone",
            layout.editWithAiInOverflow,
        )
    }

    @Test
    fun `portrait preview height scales with the window and leaves usable sections`() {
        val at600 = gaugeEditorLayoutFor(411f, 600f, false, 1f)
        assertEquals(192f, at600.previewHeightDp, 0.01f)
        assertEquals(304f, at600.sectionsAreaHeightDp, 0.01f)

        val at500 = gaugeEditorLayoutFor(411f, 500f, false, 1f)
        assertEquals(160f, at500.previewHeightDp, 0.01f)
        assertEquals(236f, at500.sectionsAreaHeightDp, 0.01f)

        val at360 = gaugeEditorLayoutFor(411f, GAUGE_EDITOR_SHORT_HEIGHT_DP, false, 1f)
        assertFalse(at360.compactPreview)
        assertFalse(at360.compactChrome)
        assertEquals(GAUGE_EDITOR_NORMAL_PREVIEW_MIN_DP, at360.previewHeightDp, 0.01f)
        assertTrue(at360.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)

        val short = gaugeEditorLayoutFor(411f, GAUGE_EDITOR_SHORT_HEIGHT_DP - 0.1f, false, 1f)
        assertTrue(short.compactPreview)
        assertTrue(short.previewControlsFit)
        assertTrue(short.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)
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
        assertFalse(layout.sectionNavInPreview)
        assertEquals(GAUGE_EDITOR_SPLIT_PREVIEW_WEIGHT, layout.previewWeight, 0f)
        assertTrue(layout.previewControlsFit)
        assertEquals(1, layout.previewControlsRows)
        assertTrue(layout.previewBoxHeightDp >= GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP)
        assertEquals(307f, layout.sectionsAreaHeightDp, 0f)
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
            gaugeEditorLayoutFor(
                GAUGE_EDITOR_SPLIT_MIN_WIDTH_DP,
                GAUGE_EDITOR_SPLIT_MIN_WIDTH_DP,
                false,
                1f,
            ).arrangement,
        )
        // Narrow landscape split-screen (e.g. 520x300) stacks instead of splitting.
        val narrow = gaugeEditorLayoutFor(520f, 300f, false, 1f)
        assertEquals(GaugeEditorArrangement.Stacked, narrow.arrangement)
        assertTrue(narrow.compactPreview)
        assertTrue(narrow.compactChrome)
        assertTrue(narrow.sectionNavInPreview)
        assertTrue(narrow.previewControlsFit)
        assertTrue(narrow.previewBoxHeightDp >= GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP)
        assertTrue(narrow.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)
    }

    @Test
    fun `ime open shrinks the preview adaptively and leaves usable sections`() {
        // Portrait post-IME space still taller than it is wide keeps full header chrome.
        val portrait = gaugeEditorLayoutFor(411f, 520f, imeVisible = true, fontScale = 1f)
        assertEquals(GaugeEditorArrangement.Stacked, portrait.arrangement)
        assertTrue(portrait.compactPreview)
        assertFalse(portrait.compactChrome)
        assertFalse(portrait.sectionNavInPreview)
        assertTrue(portrait.previewControlsFit)
        assertEquals(GAUGE_EDITOR_COMPACT_PREVIEW_MAX_DP, portrait.previewHeightDp, 0.01f)
        assertEquals(280f, portrait.sectionsAreaHeightDp, 0.01f)
        assertTrue(portrait.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)

        val landscape = gaugeEditorLayoutFor(891f, 411f, imeVisible = true, fontScale = 1f)
        assertEquals(GaugeEditorArrangement.Split, landscape.arrangement)
        assertTrue(landscape.compactPreview)
        assertTrue(landscape.compactChrome)
        assertTrue(landscape.sectionNavInPreview)
        assertTrue(landscape.previewControlsFit)
        assertTrue(landscape.previewBoxHeightDp >= GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP)
        assertEquals(GAUGE_EDITOR_SPLIT_COMPACT_PREVIEW_WEIGHT, landscape.previewWeight, 0f)
        assertEquals(355f, landscape.sectionsAreaHeightDp, 0f)
        assertTrue(landscape.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)
    }

    @Test
    fun `very short heights scale the compact preview and keep sections scrollable`() {
        val short = gaugeEditorLayoutFor(411f, 300f, imeVisible = false, fontScale = 1f)
        assertEquals(GaugeEditorArrangement.Stacked, short.arrangement)
        assertTrue(short.compactPreview)
        assertTrue(short.compactChrome)
        assertTrue(short.sectionNavInPreview)
        assertTrue(short.previewControlsFit)
        assertEquals(GAUGE_EDITOR_COMPACT_PREVIEW_MAX_DP, short.previewHeightDp, 0.01f)
        assertEquals(108f, short.sectionsAreaHeightDp, 0.01f)
        assertTrue(short.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)

        // Even shorter post-IME heights shrink the preview instead of starving sections.
        val shorter = gaugeEditorLayoutFor(411f, 240f, imeVisible = true, fontScale = 1f)
        assertTrue(shorter.previewControlsFit)
        assertTrue(shorter.previewHeightDp < short.previewHeightDp)
        assertEquals(88f, shorter.previewHeightDp, 0.01f)
        assertEquals(96f, shorter.sectionsAreaHeightDp, 0.01f)
        assertTrue(shorter.previewBoxHeightDp >= GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP)
        assertTrue(shorter.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)

        val mid = gaugeEditorLayoutFor(411f, 260f, imeVisible = true, fontScale = 1f)
        assertEquals(108f, mid.previewHeightDp, 0.01f)
        assertTrue(mid.previewHeightDp > shorter.previewHeightDp)
        assertTrue(mid.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)

        // Short landscape keeps the wide split pane with compact chrome.
        val landscapeShort = gaugeEditorLayoutFor(891f, 300f, false, 1f)
        assertEquals(GaugeEditorArrangement.Split, landscapeShort.arrangement)
        assertTrue(landscapeShort.compactPreview)
        assertTrue(landscapeShort.compactChrome)
        assertTrue(landscapeShort.sectionNavInPreview)
        assertTrue(landscapeShort.previewControlsFit)
        assertEquals(244f, landscapeShort.sectionsAreaHeightDp, 0f)
    }

    @Test
    fun `large font compact layouts wrap controls and still leave usable sections`() {
        val largeCompact = gaugeEditorLayoutFor(411f, 520f, imeVisible = true, fontScale = 1.5f)
        assertTrue(largeCompact.compactPreview)
        assertFalse(largeCompact.compactChrome)
        assertTrue(largeCompact.previewControlsFit)
        assertTrue(largeCompact.editWithAiInOverflow)
        assertEquals(176f, largeCompact.previewHeightDp, 0.01f)
        assertEquals(240f, largeCompact.sectionsAreaHeightDp, 0.01f)
        assertTrue(largeCompact.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)

        // Compact large font + long title wraps to two rows and reserves their
        // full height instead of clipping the menu row.
        val wrapped = gaugeEditorLayoutFor(
            widthDp = 411f,
            heightDp = 300f,
            imeVisible = true,
            fontScale = 1.6f,
            sectionTitle = "Label typography",
        )
        assertTrue(wrapped.compactChrome)
        assertTrue(wrapped.previewControlsFit)
        assertEquals(2, wrapped.previewControlsRows)
        assertEquals(104f, wrapped.previewControlsHeightDp, 0.01f)
        assertEquals(148f, wrapped.previewHeightDp, 0.01f)
        assertEquals(96f, wrapped.sectionsAreaHeightDp, 0.01f)
        assertTrue(wrapped.previewBoxHeightDp >= GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP)
    }

    @Test
    fun `compact preview controls fit at tiny heights narrow widths and long titles`() {
        // 411x240: previously the horizontal strip gave controls ~58% width and
        // clipped the wrapped rows. Full-width controls fit one row and sections
        // keep the 96 dp usable minimum.
        for (title in listOf("Binding", "Label typography")) {
            val short = gaugeEditorLayoutFor(
                widthDp = 411f,
                heightDp = 240f,
                imeVisible = true,
                fontScale = 1f,
                sectionTitle = title,
            )
            assertEquals(GaugeEditorArrangement.Stacked, short.arrangement)
            assertTrue("$title fit", short.previewControlsFit)
            assertEquals(1, short.previewControlsRows)
            assertEquals(48f, short.previewControlsHeightDp, 0f)
            assertEquals(88f, short.previewHeightDp, 0.01f)
            assertTrue(short.previewBoxHeightDp >= GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP)
            assertEquals(96f, short.sectionsAreaHeightDp, 0.01f)
            assertTrue(short.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)
            assertTrue(short.previewControlsWidthDp >= 360f)
        }

        // 411x300 with a long section title keeps full-width controls and
        // reserves height for the wrapped rows; sections stay above 96 dp.
        val longTitle = gaugeEditorLayoutFor(
            widthDp = 411f,
            heightDp = 300f,
            imeVisible = false,
            fontScale = 1f,
            sectionTitle = "Label typography",
        )
        assertTrue(longTitle.compactChrome)
        assertTrue(longTitle.previewControlsFit)
        assertEquals(1, longTitle.previewControlsRows)
        assertEquals(136f, longTitle.previewHeightDp, 0.01f)
        assertTrue(longTitle.previewBoxHeightDp >= GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP)
        assertTrue(longTitle.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)

        // 320-360 dp widths wrap the Section menu onto a second full-width row;
        // the pane reserves both rows and still leaves 96 dp+ for sections.
        for (width in listOf(320f, 340f, 360f)) {
            val narrow = gaugeEditorLayoutFor(
                widthDp = width,
                heightDp = 300f,
                imeVisible = false,
                fontScale = 1f,
                sectionTitle = "Label typography",
            )
            assertEquals(GaugeEditorArrangement.Stacked, narrow.arrangement)
            assertTrue("width $width controls fit", narrow.previewControlsFit)
            assertEquals(2, narrow.previewControlsRows)
            assertEquals(100f, narrow.previewControlsHeightDp, 0.01f)
            assertEquals(140f, narrow.previewHeightDp, 0.01f)
            assertEquals(104f, narrow.sectionsAreaHeightDp, 0.01f)
            assertTrue(narrow.previewBoxHeightDp >= GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP)
            assertTrue(narrow.previewControlsWidthDp <= width - 32f)
        }

        // Even at 320x240 (physically too short for 96 dp sections plus two
        // control rows) controls still fit and sections keep a scrollable area.
        val veryShort = gaugeEditorLayoutFor(
            widthDp = 320f,
            heightDp = 240f,
            imeVisible = true,
            fontScale = 1f,
            sectionTitle = "Label typography",
        )
        assertTrue(veryShort.previewControlsFit)
        assertEquals(2, veryShort.previewControlsRows)
        assertEquals(140f, veryShort.previewHeightDp, 0.01f)
        assertTrue(veryShort.previewBoxHeightDp >= GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP)
        assertTrue(veryShort.sectionsAreaHeightDp > 0f)
        assertEquals(44f, veryShort.sectionsAreaHeightDp, 0.01f)
    }

    @Test
    fun `short landscape and IME splits grow the preview weight only when needed for controls`() {
        // 891x411 landscape + IME keeps the base compact split weight; its pane
        // is wide enough for two wrapped control rows.
        val landscapeIme = gaugeEditorLayoutFor(
            widthDp = 891f,
            heightDp = 411f,
            imeVisible = true,
            fontScale = 1f,
            sectionTitle = "Label typography",
        )
        assertEquals(GaugeEditorArrangement.Split, landscapeIme.arrangement)
        assertEquals(GAUGE_EDITOR_SPLIT_COMPACT_PREVIEW_WEIGHT, landscapeIme.previewWeight, 0f)
        assertTrue(landscapeIme.previewControlsFit)
        assertTrue(landscapeIme.previewBoxHeightDp >= GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP)
        assertTrue(landscapeIme.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)

        // 600x240 is too narrow at the base weight for a usable wrapped pane;
        // the layout grows the preview weight until the controls fit.
        val tightSplit = gaugeEditorLayoutFor(
            widthDp = 600f,
            heightDp = 240f,
            imeVisible = true,
            fontScale = 1f,
            sectionTitle = "Label typography",
        )
        assertEquals(GaugeEditorArrangement.Split, tightSplit.arrangement)
        assertTrue(tightSplit.previewWeight > GAUGE_EDITOR_SPLIT_COMPACT_PREVIEW_WEIGHT)
        assertTrue(tightSplit.previewWeight <= GAUGE_EDITOR_SPLIT_MAX_PREVIEW_WEIGHT)
        assertTrue(tightSplit.previewControlsFit)
        assertTrue(tightSplit.previewBoxHeightDp >= GAUGE_EDITOR_PREVIEW_MIN_VISIBLE_DP)
        assertTrue(tightSplit.sectionsAreaHeightDp >= GAUGE_EDITOR_SECTIONS_MIN_USABLE_HEIGHT_DP)
    }

    @Test
    fun `wrapped control rows use conservative 48 dp targets and cap the menu width`() {
        val compactOne = gaugeEditorControlWidthsDp(
            compact = true,
            includeSectionMenu = true,
            sectionTitle = "Label typography",
            fontScale = 1f,
        )
        assertEquals(4, compactOne.size)
        assertTrue(compactOne.take(3).all { it >= 48f })
        assertEquals(GAUGE_EDITOR_SECTION_MENU_MAX_WIDTH_DP, compactOne.last(), 0f)
        assertEquals(
            1,
            gaugeEditorWrappedRowCount(379f, compactOne, GAUGE_EDITOR_CONTROL_COMPACT_SPACING_DP),
        )
        assertEquals(
            2,
            gaugeEditorWrappedRowCount(288f, compactOne, GAUGE_EDITOR_CONTROL_COMPACT_SPACING_DP),
        )
        assertTrue(gaugeEditorControlRowHeightDp(1f) >= GAUGE_EDITOR_CONTROL_HEIGHT_DP)
        assertTrue(
            gaugeEditorControlRowHeightDp(2f) > GAUGE_EDITOR_CONTROL_HEIGHT_DP,
        )
        assertEquals(
            100f,
            gaugeEditorControlsHeightDp(2, 1f),
            0f,
        )
    }

    @Test
    fun `narrow windows and large font scales move Edit with AI to the overflow menu`() {
        assertTrue(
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
        val stepped = previewStepTransition(PreviewControlUi(playing = true))
        assertEquals(PreviewControlAction.Step, stepped.action)
        assertFalse(stepped.ui.playing)

        val restarted = previewRestartTransition()
        assertEquals(PreviewControlAction.Restart, restarted.action)
        assertTrue(restarted.ui.playing)
    }

    @Test
    fun `a recreated or reloaded preview waits for controls ready then resets to playing`() {
        // Mount/reload starts with the Compose controls disabled so a tap can
        // never race a still-loading or reloading WebView page.
        val waiting = previewControlsAwaitingReady()
        assertFalse(waiting.ready)
        assertTrue(waiting.playing)
        assertEquals("Pause", waiting.playPauseLabel)
        assertNull(previewControlTap(waiting, PreviewControlAction.Pause))
        assertNull(previewControlTap(waiting, PreviewControlAction.Restart))
        assertNull(previewControlTap(waiting, PreviewControlAction.Step))

        // The page's controls-ready handshake resets the UI to its playing
        // state even if the old UI had been paused before the reload.
        val paused = previewPlayPauseTransition(PreviewControlUi()).ui
        assertFalse(paused.playing)
        val ready = previewControlsOnReady()
        assertTrue(ready.ready)
        assertTrue(ready.playing)
        assertEquals("Pause", ready.playPauseLabel)
        val tap = previewControlTap(ready, PreviewControlAction.Pause)
        assertNotNull(tap)
        assertEquals(PreviewControlAction.Pause, tap!!.action)
        assertFalse(tap.ui.playing)
        assertTrue(previewControlTap(ready, PreviewControlAction.Restart)!!.ui.playing)
        assertFalse(previewControlTap(ready, PreviewControlAction.Step)!!.ui.playing)
    }

    @Test
    fun `analog field edits settle before writing`() {
        // Typed numbers/text wait for a quiet period so one edit writes once
        // (one undo step, one preview reload) rather than once per keystroke.
        assertTrue(ANALOG_EDIT_SETTLE_MS in 300L..1200L)
    }

    @Test
    fun `preview reloads coalesce rapid document changes behind a short quiet period`() {
        // Per-keystroke analog edits must not reload the preview WebView once
        // per keystroke; the settle delay coalesces them into one reload.
        assertTrue(
            "preview reload settle should stay short but cover rapid typing",
            PREVIEW_RELOAD_SETTLE_MS in 100L..500L,
        )
    }

    @Test
    fun `control actions map to the preview protocol wire names and mount urls`() {
        assertEquals("play", PreviewControlAction.Play.wire)
        assertEquals("pause", PreviewControlAction.Pause.wire)
        assertEquals("restart", PreviewControlAction.Restart.wire)
        assertEquals("step", PreviewControlAction.Step.wire)
        assertEquals("controls: ready", PREVIEW_CONTROLS_READY_REPORT)
        assertEquals(PREVIEW_URL, previewMountUrl(controls = false))
        assertFalse(previewMountUrl(controls = false).contains("controls=1"))
        assertEquals("$PREVIEW_URL?controls=1", previewMountUrl(controls = true))
        assertEquals("$PREVIEW_URL?group=1", previewMountUrl(controls = false, groupOverrides = true))
        assertEquals(
            "$PREVIEW_URL?controls=1&group=1",
            previewMountUrl(controls = true, groupOverrides = true),
        )
        assertFalse(PREVIEW_URL.contains("?"))
    }

    // -- effective working document derivation ---------------------------------

    @Test
    fun `no overrides keeps the working document verbatim and rejects unreadable input cleanly`() {
        val effective = GaugeEditorPreview.derive(baseDoc)!!
        assertEquals(baseDoc, effective.documentJson)
        assertNull(effective.previewGroupJson)
        assertNull(GaugeEditorPreview.derive(null))

        val unreadable = GaugeEditorPreview.derive("not json", channelOverride = "map")!!
        assertEquals("not json", unreadable.documentJson)
        assertNull(unreadable.previewGroupJson)
        assertEquals(
            baseDoc,
            GaugeEditorPreview.derive(baseDoc, channelOverride = "  ", motionPresetOverride = "")!!
                .documentJson,
        )
    }

    @Test
    fun `a placement state colour applies only to a group member and is ignored standalone`() {
        // Standalone placements use the gauge's base palette; a leftover
        // placement state colour must not change the preview/prefill.
        val standalone = GaugeEditorPreview.derive(
            workingDocumentJson = baseDoc,
            stateColours = mapOf("warn" to "#f59e0b"),
        )!!
        assertEquals(baseDoc, standalone.documentJson)
        assertNull(standalone.previewGroupJson)

        // For a group member the per-placement colour folds in.
        val member = GaugeEditorPreview.derive(
            workingDocumentJson = baseDoc,
            group = group(),
            stateColours = mapOf("warn" to "#f59e0b"),
        )!!
        val facts = GaugeEdits.facts(docObject(member.documentJson))
        assertEquals("#f59e0b", facts.palette["warn"])
        assertNotNull(member.previewGroupJson)
        assertNotEquals(baseDoc, member.documentJson)
        assertNull(GaugeEdits.facts(docObject(baseDoc)).palette["warn"])
    }

    @Test
    fun `a group member with no placement fade previews the gauge's own fade`() {
        val fadedDoc =
            """{"schema_version":2,"id":"g1","name":"G","data":{"channel":"rpm","range":{"min":0,"max":100},"warn":50},"renderer":{"id":"analog-dial"},"motion":{"preset":"smooth","elements":{"zone":{"fade_ms":80.0}}}}"""
        val faded = GaugeEditorPreview.derive(
            workingDocumentJson = fadedDoc,
            group = group(fadeMs = null),
        )!!
        val facts = GaugeEdits.facts(docObject(faded.documentJson))
        assertEquals(80.0, facts.zoneFadeMs!!, 0.0)
        assertEquals("smooth", docObject(faded.documentJson)["motion"]!!.jsonObject["preset"]!!.jsonPrimitive.contentOrNull)

        val overridden = GaugeEditorPreview.derive(
            workingDocumentJson = fadedDoc,
            group = group(fadeMs = 200.0),
        )!!
        assertEquals(200.0, GaugeEdits.facts(docObject(overridden.documentJson)).zoneFadeMs!!, 0.0)
    }

    @Test
    fun `a member with no placement fade falls back to the gauge fade while a sibling keeps its own`() {
        val fadedDoc =
            """{"schema_version":2,"id":"g1","name":"G","data":{"channel":"rpm","range":{"min":0,"max":100},"warn":50},"renderer":{"id":"analog-dial"},"motion":{"preset":"smooth","elements":{"zone":{"fade_ms":80.0}}}}"""
        val dash = Json.parseToJsonElement(
            """{"pages":[{"id":"page-main","items":[
                {"gauge_ref":"g1","group":"coolant"},
                {"gauge_ref":"g2","group":"coolant","motion_overrides":{"elements":{"zone":{"fade_ms":120.0}}}}
            ]}],"groups":[{"id":"coolant","channel":"rpm","warn":50,"members":[
                {"page_id":"page-main","gauge_ref":"g1"},
                {"page_id":"page-main","gauge_ref":"g2"}
            ]}]}""",
        ).jsonObject
        val g1 = GroupEdits.section(dash, "page-main", "g1")!!
        val g2 = GroupEdits.section(dash, "page-main", "g2")!!
        assertNull("the placement's own missing fade is reported as null", g1.group?.fadeMs)
        assertEquals("the sibling keeps its own fade", 120.0, g2.group?.fadeMs!!, 0.0)

        val effective = GaugeEditorPreview.derive(
            workingDocumentJson = fadedDoc,
            group = g1.group,
            stateColours = previewStateColours(g1),
        )!!
        assertEquals(
            "no placement or group fade falls back to the gauge document fade",
            80.0,
            GaugeEdits.facts(docObject(effective.documentJson)).zoneFadeMs!!,
            0.0,
        )
    }

    @Test
    fun `placement channel and motion preset overrides fold into the working and prefill document`() {
        val effective = GaugeEditorPreview.derive(
            workingDocumentJson = baseDoc,
            channelOverride = "map",
            motionPresetOverride = "racing",
        )!!
        val folded = docObject(effective.documentJson)
        assertEquals(
            "map",
            folded["data"]!!.jsonObject["channel"]!!.jsonPrimitive.contentOrNull,
        )
        assertEquals(
            "racing",
            folded["motion"]!!.jsonObject["preset"]!!.jsonPrimitive.contentOrNull,
        )
        assertEquals("g1", GaugeFiles.id(folded))
        assertEquals("G", GaugeFiles.name(folded))
        assertNull(effective.previewGroupJson)
        // The stored working document is never mutated.
        val raw = docObject(baseDoc)
        assertEquals("rpm", raw["data"]!!.jsonObject["channel"]!!.jsonPrimitive.contentOrNull)
        assertNull(raw["motion"])

        // Changing either override changes the derived preview/prefill JSON.
        val otherChannel = GaugeEditorPreview.derive(baseDoc, channelOverride = "speed")!!
        val otherPreset = GaugeEditorPreview.derive(baseDoc, motionPresetOverride = "smooth")!!
        assertNotEquals(effective.documentJson, otherChannel.documentJson)
        assertNotEquals(effective.documentJson, otherPreset.documentJson)
        assertNotEquals(effective.documentJson, baseDoc)
    }

    @Test
    fun `group thresholds fade jitter and placement colours fold into the preview contract`() {
        val effective = GaugeEditorPreview.derive(
            workingDocumentJson = baseDoc,
            group = group(),
            stateColours = mapOf("warn" to "#f59e0b", "crit" to "#ef4444"),
        )!!
        val folded = docObject(effective.documentJson)
        val facts = GaugeEdits.facts(folded)
        assertEquals(5.0, facts.thresholds.lowCrit!!, 0.0)
        assertEquals(15.0, facts.thresholds.lowWarn!!, 0.0)
        assertEquals(55.0, facts.thresholds.warn!!, 0.0)
        assertEquals(85.0, facts.thresholds.crit!!, 0.0)
        assertEquals(200.0, facts.zoneFadeMs!!, 0.0)
        assertEquals("#f59e0b", facts.palette["warn"])
        assertEquals("#ef4444", facts.palette["crit"])
        assertNotEquals(baseDoc, effective.documentJson)
        // The stored working document is never mutated.
        val rawFacts = GaugeEdits.facts(docObject(baseDoc))
        assertEquals(50.0, rawFacts.thresholds.warn!!, 0.0)
        assertNull(rawFacts.zoneFadeMs)
        assertNull(rawFacts.palette["warn"])

        val groupPayload = effective.previewGroupJson
        assertNotNull(groupPayload)
        val payload = docObject(groupPayload!!)
        assertEquals("coolant", payload["id"]!!.jsonPrimitive.content)
        assertEquals("rpm", payload["channel"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("clt", "CLT"),
            payload["fallbacks"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(0.0, payload["range"]!!.jsonObject["min"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(100.0, payload["range"]!!.jsonObject["max"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(5.0, payload["low_crit"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(85.0, payload["crit"]!!.jsonPrimitive.doubleOrNull)
        val jitter = payload["jitter"]!!.jsonObject
        assertEquals(1.5, jitter["low_crit"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(0.25, jitter["warn"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(2.0, jitter["crit"]!!.jsonPrimitive.doubleOrNull)
        assertFalse("null jitter stays absent for the engine's default", "low_warn" in jitter)
        val members = payload["members"]!!.jsonArray
        assertEquals(1, members.size)
        val member = members.single().jsonObject
        assertEquals(GaugeEditorPreview.PREVIEW_PAGE_ID, member["page_id"]!!.jsonPrimitive.content)
        assertEquals("g1", member["gauge_ref"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a group member keeps the gauge's own zone-wide jitter in the folded document`() {
        val jitteredDoc =
            """{"schema_version":2,"id":"g1","name":"G","data":{"channel":"rpm","range":{"min":0,"max":100},"warn":50},"renderer":{"id":"analog-dial"},"motion":{"elements":{"zone":{"jitter":12.5,"fade_ms":80.0}}}}"""
        val effective = GaugeEditorPreview.derive(
            workingDocumentJson = jitteredDoc,
            group = group(),
        )!!
        val facts = GaugeEdits.facts(docObject(effective.documentJson))
        assertEquals("gauge zone jitter must not be deleted by a group fold", 12.5, facts.zoneJitter!!, 0.0)
        assertEquals(85.0, facts.thresholds.crit!!, 0.0)
        assertEquals(200.0, facts.zoneFadeMs!!, 0.0)
        val payload = docObject(effective.previewGroupJson!!)
        val jitter = payload["jitter"]!!.jsonObject
        assertEquals(1.5, jitter["low_crit"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(0.25, jitter["warn"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(2.0, jitter["crit"]!!.jsonPrimitive.doubleOrNull)
    }

    @Test
    fun `a jitter-only change changes the derived preview contract even with the same document`() {
        val first = GaugeEditorPreview.derive(baseDoc, group = group())!!
        val second = GaugeEditorPreview.derive(
            baseDoc,
            group = group(
                jitter = mapOf(
                    "low_crit" to 7.0,
                    "warn" to 0.25,
                    "crit" to 2.0,
                ),
            ),
        )!!
        assertEquals("document text is unchanged by jitter-only edits", first.documentJson, second.documentJson)
        assertNotEquals(first.previewGroupJson, second.previewGroupJson)
        val jitter = docObject(second.previewGroupJson!!)["jitter"]!!.jsonObject
        assertEquals(7.0, jitter["low_crit"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(1.5, docObject(first.previewGroupJson!!)["jitter"]!!.jsonObject["low_crit"]!!.jsonPrimitive.doubleOrNull)
    }

    @Test
    fun `preview group payload is omitted for standalone gauges and blank identities`() {
        assertNull(GaugeEditorPreview.previewGroupJson(" ", group()))
        assertNull(GaugeEditorPreview.previewGroupJson("g1", null))
        assertNull(GaugeEditorPreview.derive(baseDoc, group = null)!!.previewGroupJson)
        // A group payload with no jitter entries omits the jitter object so the
        // engine applies its 1% default, matching the dash.
        val payload = docObject(
            GaugeEditorPreview.previewGroupJson("g1", group(jitter = emptyMap()))!!,
        )
        assertFalse("jitter" in payload)
        assertTrue(payload["members"] is JsonArray)
    }
}
