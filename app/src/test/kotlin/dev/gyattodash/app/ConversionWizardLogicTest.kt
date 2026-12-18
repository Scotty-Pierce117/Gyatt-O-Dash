package dev.gyattodash.app

import dev.gyattodash.decoder.BitsSpec
import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.ChannelManifest
import dev.gyattodash.decoder.DefinitionConversion
import dev.gyattodash.decoder.EntrySource
import dev.gyattodash.decoder.RawSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #109 pure wizard seams: explicit-choice gating, Next/Back/jump,
 * confirmation clearing on target change, review ordering, saveable progress,
 * apply assembly, disabled Delete gauges without primary gauges, zero-unmatched
 * review and missing-source diff handling.
 */
class ConversionWizardLogicTest {

    private fun unmatched(
        source: String,
        suggestions: List<String> = emptyList(),
        flaggedTarget: String? = null,
        diff: DefinitionConversion.UnitScaleDiff? = null,
    ): DefinitionConversion.Unmatched = DefinitionConversion.Unmatched(
        source = source,
        suggestions = suggestions,
        flaggedTarget = flaggedTarget,
        diff = diff,
    )

    private fun plan(
        sources: List<String> = emptyList(),
        targets: List<String> = listOf("T1", "T2", "T3"),
        auto: List<DefinitionConversion.AutoMatch> = emptyList(),
        rows: List<DefinitionConversion.Unmatched>? = null,
    ): DefinitionConversion.ConversionPlan = DefinitionConversion.ConversionPlan(
        autoMatched = auto,
        unmatched = rows ?: sources.map { unmatched(it) },
        targetNames = targets,
    )

    private fun channel(
        name: String,
        units: String?,
        scale: Double = 1.2,
        translate: Double = 0.0,
    ): ChannelEntry = ChannelEntry(
        name = name,
        source = EntrySource.raw,
        raw = RawSpec(offset = 0, type = "u16"),
        scale = scale,
        translate = translate,
        units = units,
    )

    private fun manifest(entries: List<ChannelEntry>): ChannelManifest = ChannelManifest(
        blockSize = 32,
        entries = entries,
        catalogue = entries,
    )

    @Test
    fun `no silent default and explicit choice gates Next until valid and confirmed`() {
        val p = plan(
            rows = listOf(unmatched("oldA", suggestions = listOf("T1", "T2"))),
        )
        val initial = ConversionWizardState.EMPTY
        assertFalse("initial page has no implicit choice", ConversionWizardLogic.canProceed(initial, p, { true }))
        assertNull(ConversionWizardLogic.choiceFor(initial, "oldA"))
        assertFalse(ConversionWizardLogic.canProceed(initial, p, { true }) { _, _ -> true })

        val mapped = ConversionWizardLogic.selectMapped(initial, "oldA", "T1")
        assertTrue(ConversionWizardLogic.canProceed(mapped, p, { true }))
        assertFalse(
            "mapped target with a unit/scale diff needs explicit confirmation",
            ConversionWizardLogic.canProceed(mapped, p, { true }) { _, _ -> true },
        )
        val confirmed = ConversionWizardLogic.confirmMapped(mapped, "oldA", "T1")
        assertTrue(
            ConversionWizardLogic.canProceed(confirmed, p, { true }) { _, _ -> true },
        )
        assertEquals(
            "confirming a different target does not count",
            mapped,
            ConversionWizardLogic.confirmMapped(mapped, "oldA", "T2"),
        )

        val invalid = ConversionWizardLogic.selectMapped(initial, "oldA", "NotAChannel")
        assertFalse(ConversionWizardLogic.canProceed(invalid, p, { true }))

        assertTrue(
            ConversionWizardLogic.canProceed(
                ConversionWizardLogic.selectLeftUnmapped(initial, "oldA"),
                p,
                { true },
            ),
        )
        assertTrue(
            ConversionWizardLogic.canProceed(
                ConversionWizardLogic.selectDeleteBinding(initial, "oldA"),
                p,
                { true },
            ),
        )
        assertTrue(
            ConversionWizardLogic.canProceed(
                ConversionWizardLogic.selectDeleteGauges(initial, "oldA", true),
                p,
                { true },
            ),
        )
    }

    @Test
    fun `next back and jump preserve choices and exit only at the first page or empty review`() {
        val p = plan(listOf("a", "b", "c"))
        var state: ConversionWizardState = ConversionWizardState.EMPTY
        assertEquals("a", ConversionWizardLogic.currentRow(state, p)?.source)
        state = ConversionWizardLogic.selectLeftUnmapped(state, "a")
        state = ConversionWizardLogic.moveNext(state, p)
        assertEquals(1, ConversionWizardLogic.pageIndex(state, p))
        assertEquals("b", ConversionWizardLogic.currentRow(state, p)?.source)
        state = ConversionWizardLogic.selectDeleteBinding(state, "b")
        state = ConversionWizardLogic.moveNext(state, p)
        assertEquals(2, ConversionWizardLogic.pageIndex(state, p))
        state = ConversionWizardLogic.selectMapped(state, "c", "T1")
        state = ConversionWizardLogic.confirmMapped(state, "c", "T1")
        state = ConversionWizardLogic.moveNext(state, p)
        assertTrue(ConversionWizardLogic.isReview(state, p))
        assertEquals(3, ConversionWizardLogic.pageIndex(state, p))
        assertEquals(state, ConversionWizardLogic.moveNext(state, p))

        val choices = state.choices
        val confirmed = state.confirmed
        val backToLast = ConversionWizardLogic.back(state, p) as ConversionWizardBack.Moved
        assertEquals(2, ConversionWizardLogic.pageIndex(backToLast.state, p))
        assertEquals("c", ConversionWizardLogic.currentRow(backToLast.state, p)?.source)
        assertEquals(choices, backToLast.state.choices)
        assertEquals(confirmed, backToLast.state.confirmed)

        val backToMiddle = ConversionWizardLogic.back(backToLast.state, p) as ConversionWizardBack.Moved
        assertEquals(1, ConversionWizardLogic.pageIndex(backToMiddle.state, p))
        val backToFirst = ConversionWizardLogic.back(backToMiddle.state, p) as ConversionWizardBack.Moved
        assertEquals(0, ConversionWizardLogic.pageIndex(backToFirst.state, p))
        assertEquals(ConversionWizardBack.Exit, ConversionWizardLogic.back(backToFirst.state, p))

        val jumped = ConversionWizardLogic.jumpTo(state, p, 0)
        assertEquals(0, ConversionWizardLogic.pageIndex(jumped, p))
        assertEquals(choices, jumped.choices)
        assertEquals(confirmed, jumped.confirmed)
        assertEquals(state, ConversionWizardLogic.jumpTo(state, p, -1))
        assertEquals(state, ConversionWizardLogic.jumpTo(state, p, 99))

        val singlePlan = plan(listOf("only"))
        val singleReview = ConversionWizardLogic.moveNext(
            ConversionWizardLogic.selectLeftUnmapped(ConversionWizardState.EMPTY, "only"),
            singlePlan,
        )
        assertTrue(ConversionWizardLogic.isReview(singleReview, singlePlan))
        val singleBack = ConversionWizardLogic.back(singleReview, singlePlan) as ConversionWizardBack.Moved
        assertEquals(0, ConversionWizardLogic.pageIndex(singleBack.state, singlePlan))
        assertEquals(ConversionWizardBack.Exit, ConversionWizardLogic.back(singleBack.state, singlePlan))
    }

    @Test
    fun `changing target or choosing leave delete clears confirmation`() {
        val p = plan(listOf("a"))
        var state = ConversionWizardLogic.selectMapped(ConversionWizardState.EMPTY, "a", "T1")
        state = ConversionWizardLogic.confirmMapped(state, "a", "T1")
        assertTrue("a" in state.confirmed)
        assertEquals(
            "re-selecting the same target keeps a confirmation",
            state,
            ConversionWizardLogic.selectMapped(state, "a", "T1"),
        )
        val changed = ConversionWizardLogic.selectMapped(state, "a", "T2")
        assertEquals(
            DefinitionConversion.ConversionChoice.Mapped("T2"),
            changed.choices["a"],
        )
        assertFalse("changing target clears confirmation", "a" in changed.confirmed)

        assertFalse("a" in ConversionWizardLogic.selectLeftUnmapped(state, "a").confirmed)
        assertFalse("a" in ConversionWizardLogic.selectDeleteBinding(state, "a").confirmed)
        assertFalse("a" in ConversionWizardLogic.selectDeleteGauges(state, "a", true).confirmed)
        assertFalse(ConversionWizardLogic.needsConfirmation(state, "a", "T1") { _, _ -> true })
        assertTrue(ConversionWizardLogic.needsConfirmation(changed, "a", "T2") { _, _ -> true })
        assertTrue(ConversionWizardLogic.canProceed(state, p, { true }) { _, _ -> true })
    }

    @Test
    fun `review decisions and apply assembly follow plan order and exclude auto-matched channels`() {
        val p = ConversionPlanFixture(
            autoMatched = listOf(
                DefinitionConversion.AutoMatch("rpm", "rpm", DefinitionConversion.MatchKind.EXACT),
            ),
            unmatched = listOf(
                DefinitionConversion.Unmatched("z", emptyList()),
                DefinitionConversion.Unmatched("a", emptyList()),
                DefinitionConversion.Unmatched("m", emptyList()),
            ),
            targetNames = listOf("T1", "T2"),
        ).plan()
        var state = ConversionWizardState.EMPTY
        // Insert choices in a different order than the plan's rows.
        state = ConversionWizardLogic.selectDeleteBinding(state, "m")
        state = ConversionWizardLogic.selectLeftUnmapped(state, "a")
        state = ConversionWizardLogic.selectMapped(state, "z", "t1")

        val decisions = ConversionWizardLogic.reviewDecisions(p, state)
        assertEquals(listOf("z", "a", "m"), decisions.map { it.row.source })
        assertEquals(
            listOf(
                DefinitionConversion.ConversionChoice.Mapped("t1"),
                DefinitionConversion.ConversionChoice.LeftUnmapped,
                DefinitionConversion.ConversionChoice.Skipped,
            ),
            decisions.map { it.choice },
        )

        val assembled = ConversionWizardLogic.assembleChoices(state, p)
        assertEquals(listOf("z", "a", "m"), assembled.keys.toList())
        assertEquals(
            DefinitionConversion.ConversionChoice.Mapped("T1"),
            assembled["z"],
        )
        assertEquals(DefinitionConversion.ConversionChoice.LeftUnmapped, assembled["a"])
        assertEquals(DefinitionConversion.ConversionChoice.Skipped, assembled["m"])
        assertFalse("auto-matched channels are not choices", "rpm" in assembled)

        val withStale = state.copy(choices = state.choices + ("stale" to DefinitionConversion.ConversionChoice.Skipped))
        assertEquals(assembled, ConversionWizardLogic.assembleChoices(withStale, p))
    }

    @Test
    fun `progress round-trips through saved form and resets to empty`() {
        val state = ConversionWizardState(
            position = 2,
            choices = linkedMapOf(
                "mapped" to DefinitionConversion.ConversionChoice.Mapped("Target 1"),
                "left" to DefinitionConversion.ConversionChoice.LeftUnmapped,
                "deleted" to DefinitionConversion.ConversionChoice.Skipped,
                "gauges" to DefinitionConversion.ConversionChoice.DeletedGauges,
            ),
            confirmed = setOf("mapped"),
        )
        val saved = state.saved()
        assertTrue(saved.values.all { it is Int || it is String })
        assertEquals(state, ConversionWizardState.fromSaved(saved))
        assertEquals(ConversionWizardState.EMPTY, ConversionWizardState.fromSaved(emptyMap()))
        val malformed = ConversionWizardState.fromSaved(
            mapOf(
                "position" to -4,
                "choices" to "{not json",
                "confirmed" to "not json either",
            ),
        )
        assertEquals(ConversionWizardState.EMPTY, malformed)
        assertEquals(ConversionWizardState.EMPTY, state.reset())
        assertEquals(0, state.reset().position)
        assertTrue(state.reset().choices.isEmpty())
        assertTrue(state.reset().confirmed.isEmpty())
    }

    @Test
    fun `delete gauges is disabled when no gauge binds source primarily`() {
        val p = plan(listOf("orphan", "primary"), targets = listOf("T1"))
        val canDelete: (String) -> Boolean = { it == "primary" }
        assertFalse(
            ConversionWizardLogic.isValidChoice(
                p,
                "orphan",
                DefinitionConversion.ConversionChoice.DeletedGauges,
                canDelete,
            ),
        )
        assertTrue(
            ConversionWizardLogic.isValidChoice(
                p,
                "primary",
                DefinitionConversion.ConversionChoice.DeletedGauges,
                canDelete,
            ),
        )
        val rejected = ConversionWizardLogic.selectDeleteGauges(
            ConversionWizardState.EMPTY,
            "orphan",
            canDelete("orphan"),
        )
        assertEquals(
            "disabled option never stores a choice",
            ConversionWizardState.EMPTY,
            rejected,
        )
        assertFalse(ConversionWizardLogic.canProceed(rejected, p, canDelete))
        val accepted = ConversionWizardLogic.selectDeleteGauges(
            ConversionWizardState.EMPTY,
            "primary",
            canDelete("primary"),
        )
        assertEquals(
            DefinitionConversion.ConversionChoice.DeletedGauges,
            accepted.choices["primary"],
        )

        // Integration with the decoder usage helper: fallback-only is not primary.
        val dash = Json.parseToJsonElement(
            """{"schema_version":2,"name":"Dash","pages":[]}""",
        ).jsonObject
        val primaryGauge = Json.parseToJsonElement(
            """{"schema_version":2,"id":"g1","name":"Primary Gauge","data":{"channel":"oldRpm"}}""",
        ).jsonObject
        val fallbackOnlyGauge = Json.parseToJsonElement(
            """{"schema_version":2,"id":"g2","name":"Fallback Gauge","data":{"channel":"Other","fallbacks":["oldRpm"]}}""",
        ).jsonObject
        val primaryUsage = DefinitionConversion.usage("oldRpm", dash, listOf(primaryGauge))
        assertTrue(primaryUsage.primaryGaugeNames.contains("Primary Gauge"))
        val fallbackUsage = DefinitionConversion.usage("oldRpm", dash, listOf(fallbackOnlyGauge))
        assertTrue(fallbackUsage.gaugeLabels.contains("Fallback Gauge"))
        assertTrue("fallback-only references do not count as primary", fallbackUsage.primaryGaugeNames.isEmpty())
        assertEquals(
            ConversionWizardState.EMPTY,
            ConversionWizardLogic.selectDeleteGauges(
                ConversionWizardState.EMPTY,
                "oldRpm",
                fallbackUsage.primaryGaugeNames.isNotEmpty(),
            ),
        )
    }

    @Test
    fun `zero unmatched channels go straight to review and apply an empty choice map`() {
        val p = plan(
            sources = emptyList(),
            targets = listOf("rpm"),
            auto = listOf(
                DefinitionConversion.AutoMatch("rpm", "rpm", DefinitionConversion.MatchKind.EXACT),
            ),
        )
        val state = ConversionWizardState.EMPTY
        assertTrue(ConversionWizardLogic.isReview(state, p))
        assertEquals(0, ConversionWizardLogic.pageIndex(state, p))
        assertNull(ConversionWizardLogic.currentRow(state, p))
        assertTrue(ConversionWizardLogic.canProceed(state, p, { false }))
        assertEquals(state, ConversionWizardLogic.moveNext(state, p))
        assertEquals(ConversionWizardBack.Exit, ConversionWizardLogic.back(state, p))
        assertTrue(ConversionWizardLogic.reviewDecisions(p, state).isEmpty())
        assertTrue(ConversionWizardLogic.assembleChoices(state, p).isEmpty())
    }

    @Test
    fun `missing source entry never produces a phantom diff and the source kind labels are explicit`() {
        val target = manifest(
            listOf(
                channel("t1", "deg C", scale = 0.1),
                channel("t2", "deg C", scale = 1.0),
            ),
        )
        val source = manifest(
            listOf(
                channel("s1", "deg C", scale = 1.0),
                channel("s2", "deg C", scale = 1.0),
            ),
        )
        assertTrue(ConversionWizardLogic.requiresConfirmation(source, target, "s1", "t1"))
        val diff = ConversionWizardLogic.unitScaleDiff(source, target, "s1", "t1")
        assertNotNull(diff)
        assertTrue(diff!!.reason.contains("scale"))
        assertNull(ConversionWizardLogic.unitScaleDiff(source, target, "s2", "t2"))
        assertNull(
            "absent source entry falls back without a phantom diff",
            ConversionWizardLogic.unitScaleDiff(source, target, "ghost", "t1"),
        )
        assertFalse(ConversionWizardLogic.requiresConfirmation(source, target, "ghost", "t1"))
        assertFalse(ConversionWizardLogic.requiresConfirmation(null, target, "s1", "t1"))

        val raw = channel("raw", "RPM")
        assertEquals("scalar", sourceKindLabel(raw))
        assertEquals("bits", sourceKindLabel(raw.copy(bits = BitsSpec(position = 0, count = 1))))
        assertEquals(
            "expression",
            sourceKindLabel(raw.copy(source = EntrySource.expression, raw = null)),
        )
        assertEquals("not in source definition", sourceKindLabel(null))
    }

    /** Small named helper so the review test reads its literal plan cleanly. */
    private data class ConversionPlanFixture(
        val autoMatched: List<DefinitionConversion.AutoMatch>,
        val unmatched: List<DefinitionConversion.Unmatched>,
        val targetNames: List<String>,
    ) {
        fun plan(): DefinitionConversion.ConversionPlan = DefinitionConversion.ConversionPlan(
            autoMatched = autoMatched,
            unmatched = unmatched,
            targetNames = targetNames,
        )
    }
}
