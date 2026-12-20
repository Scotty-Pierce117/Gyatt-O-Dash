package dev.gyattodash.app

import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.Thresholds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gauge editor's extracted Thresholds form helpers (issue #146): a group
 * member's inline fields seed from the group model (number formatting), Apply
 * validates with the same messages the removed Group editor used, and the
 * standalone form keeps its messages unchanged.
 */
class GaugeEditorThresholdsTest {

    private fun groupFacts(
        memberCount: Int = 3,
        thresholds: Thresholds.Values = Thresholds.Values(
            lowCrit = 0.0,
            lowWarn = 10.5,
            warn = 50.0,
            crit = 100.0,
        ),
        jitter: Map<String, Double?> = mapOf(
            "low_crit" to 0.5,
            "low_warn" to 0.0,
            "warn" to null,
            "crit" to 2.5,
        ),
        fadeMs: Double? = 120.0,
    ) = GroupEdits.Facts(
        id = "coolant",
        channel = "coolant",
        thresholds = thresholds,
        jitter = jitter,
        fadeMs = fadeMs,
        members = List(memberCount) { GroupEdits.Member("page-main", "g$it") },
    )

    @Test
    fun `group threshold fields seed from the group model with number formatting`() {
        val fields = GaugeEditorThresholds.fieldsFor(groupFacts())
        assertEquals(
            mapOf(
                "low_crit" to "0",
                "low_warn" to "10.5",
                "warn" to "50",
                "crit" to "100",
            ),
            fields.boundaries,
        )
        assertEquals(
            mapOf(
                "low_crit" to "0.5",
                "low_warn" to "0",
                "warn" to "",
                "crit" to "2.5",
            ),
            fields.jitter,
        )
        assertEquals("120", fields.fade)

        val blank = GaugeEditorThresholds.fieldsFor(
            groupFacts(
                thresholds = Thresholds.Values(),
                jitter = emptyMap(),
                fadeMs = null,
            ),
        )
        assertEquals(listOf("", "", "", ""), Thresholds.BOUNDARIES.map { blank.boundaries[it] })
        assertEquals(listOf("", "", "", ""), Thresholds.BOUNDARIES.map { blank.jitter[it] })
        assertEquals("", blank.fade)
    }

    @Test
    fun `group caption names how many members share the thresholds`() {
        assertEquals(
            "All 3 members share these thresholds.",
            GaugeEditorThresholds.groupCaption(3),
        )
        assertEquals(
            "The group's thresholds are shared by its 1 member.",
            GaugeEditorThresholds.groupCaption(1),
        )
        assertEquals(
            "All 0 members share these thresholds.",
            GaugeEditorThresholds.groupCaption(0),
        )
        assertEquals(
            "All 0 members share these thresholds.",
            GaugeEditorThresholds.groupCaption(-2),
        )
    }

    @Test
    fun `a valid group threshold form parses all boundaries jitter and fade`() {
        val outcome = GaugeEditorThresholds.parseGroup(
            GroupThresholdInputs(
                boundaries = mapOf(
                    "low_crit" to "-5",
                    "low_warn" to "0",
                    "warn" to "50",
                    "crit" to "100",
                ),
                jitter = mapOf(
                    "low_crit" to "0.5",
                    "low_warn" to "0",
                    "warn" to "",
                    "crit" to "2",
                ),
                fade = "180",
            ),
        )
        assertTrue("got $outcome", outcome is GroupThresholdsOutcome.Ok)
        outcome as GroupThresholdsOutcome.Ok
        assertEquals(
            Thresholds.Values(lowCrit = -5.0, lowWarn = 0.0, warn = 50.0, crit = 100.0),
            outcome.thresholds,
        )
        assertEquals(
            mapOf("low_crit" to 0.5, "low_warn" to 0.0, "warn" to null, "crit" to 2.0),
            outcome.jitter,
        )
        assertEquals(180.0, outcome.fadeMs!!, 0.0)
    }

    @Test
    fun `blank boundaries and fade are allowed and blank fade clears the override`() {
        val outcome = GaugeEditorThresholds.parseGroup(
            GroupThresholdInputs(
                boundaries = emptyMap(),
                jitter = emptyMap(),
                fade = "",
            ),
        ) as GroupThresholdsOutcome.Ok
        assertEquals(Thresholds.Values(), outcome.thresholds)
        assertEquals(Thresholds.BOUNDARIES.associateWith { null }, outcome.jitter)
        assertNull(outcome.fadeMs)

        val partial = GaugeEditorThresholds.parseGroup(
            GroupThresholdInputs(
                boundaries = mapOf("warn" to "50", "crit" to "100"),
                jitter = emptyMap(),
                fade = "0",
            ),
        ) as GroupThresholdsOutcome.Ok
        assertNull(partial.thresholds.lowCrit)
        assertNull(partial.thresholds.lowWarn)
        assertEquals(50.0, partial.thresholds.warn!!, 0.0)
        assertEquals(100.0, partial.thresholds.crit!!, 0.0)
        assertEquals(0.0, partial.fadeMs!!, 0.0)
    }

    @Test
    fun `group form rejects non-numeric threshold jitter and fade with the shared group threshold messages`() {
        fun base(
            boundaries: Map<String, String> = mapOf("warn" to "50"),
            jitter: Map<String, String> = emptyMap(),
            fade: String = "",
        ) = GroupThresholdInputs(boundaries, jitter, fade)

        assertEquals(
            GaugeEditorThresholds.NON_NUMERIC_THRESHOLD,
            (GaugeEditorThresholds.parseGroup(base(boundaries = mapOf("warn" to "abc"))) as GroupThresholdsOutcome.Invalid).message,
        )
        assertEquals(
            GaugeEditorThresholds.NON_NUMERIC_JITTER,
            (GaugeEditorThresholds.parseGroup(base(jitter = mapOf("crit" to "x"))) as GroupThresholdsOutcome.Invalid).message,
        )
        assertEquals(
            GaugeEditorThresholds.NON_NUMERIC_FADE,
            (GaugeEditorThresholds.parseGroup(base(fade = "fast")) as GroupThresholdsOutcome.Invalid).message,
        )
        assertEquals("Every non-blank threshold must be a number.", GaugeEditorThresholds.NON_NUMERIC_THRESHOLD)
        assertEquals("Every non-blank jitter must be a number.", GaugeEditorThresholds.NON_NUMERIC_JITTER)
        assertEquals("The fade must be a number of milliseconds.", GaugeEditorThresholds.NON_NUMERIC_FADE)
    }

    @Test
    fun `group form enforces ordering negative jitter and negative fade through the shared rules`() {
        val ordered = GaugeEditorThresholds.parseGroup(
            GroupThresholdInputs(
                boundaries = mapOf("warn" to "7000", "crit" to "6500"),
                jitter = emptyMap(),
                fade = "",
            ),
        ) as GroupThresholdsOutcome.Invalid
        assertTrue(ordered.message.contains("thresholds must ascend"))
        assertTrue(ordered.message.contains("crit (6500) must be above warn (7000)"))

        val equal = GaugeEditorThresholds.parseGroup(
            GroupThresholdInputs(
                boundaries = mapOf("low_warn" to "100", "warn" to "100"),
                jitter = emptyMap(),
                fade = "",
            ),
        ) as GroupThresholdsOutcome.Invalid
        assertTrue(equal.message.contains("must be above"))

        val negativeJitter = GaugeEditorThresholds.parseGroup(
            GroupThresholdInputs(
                boundaries = mapOf("warn" to "50"),
                jitter = mapOf("low_crit" to "-1"),
                fade = "",
            ),
        ) as GroupThresholdsOutcome.Invalid
        assertEquals(
            "Low critical jitter must be a finite, non-negative margin.",
            negativeJitter.message,
        )

        val negativeFade = GaugeEditorThresholds.parseGroup(
            GroupThresholdInputs(
                boundaries = mapOf("warn" to "50"),
                jitter = emptyMap(),
                fade = "-5",
            ),
        ) as GroupThresholdsOutcome.Invalid
        assertEquals(
            Thresholds.fadeProblem(-5.0),
            negativeFade.message,
        )
    }

    @Test
    fun `standalone threshold parsing keeps its existing validation messages`() {
        val invalidThreshold = GaugeEditorThresholds.parseStandalone(
            lowCrit = "",
            lowWarn = "",
            warn = "abc",
            crit = "",
            jitter = "",
            fade = "",
        ) as StandaloneThresholdsOutcome.Invalid
        assertEquals("Every non-blank threshold must be a number.", invalidThreshold.message)

        val invalidJitter = GaugeEditorThresholds.parseStandalone(
            "", "", "50", "", jitter = "x", fade = "",
        ) as StandaloneThresholdsOutcome.Invalid
        assertEquals("Jitter must be a number of channel units.", invalidJitter.message)

        val invalidFade = GaugeEditorThresholds.parseStandalone(
            "", "", "50", "", jitter = "", fade = "slow",
        ) as StandaloneThresholdsOutcome.Invalid
        assertEquals("The fade must be a number of milliseconds.", invalidFade.message)

        val negativeJitter = GaugeEditorThresholds.parseStandalone(
            "", "", "50", "", jitter = "-1", fade = "",
        ) as StandaloneThresholdsOutcome.Invalid
        assertEquals(Thresholds.marginProblem(-1.0, "Jitter"), negativeJitter.message)

        val ok = GaugeEditorThresholds.parseStandalone(
            lowCrit = "0",
            lowWarn = "10",
            warn = "50",
            crit = "100",
            jitter = "2",
            fade = "",
        ) as StandaloneThresholdsOutcome.Ok
        assertEquals(Thresholds.Values(0.0, 10.0, 50.0, 100.0), ok.thresholds)
        assertEquals(2.0, ok.jitter!!, 0.0)
        assertNull(ok.fadeMs)
    }
}
