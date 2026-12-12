package dev.gyattodash.app

import dev.gyattodash.app.transport.Slice
import dev.gyattodash.app.transport.Slices
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.DocumentStore
import dev.gyattodash.decoder.EntrySource
import dev.gyattodash.decoder.Expr
import dev.gyattodash.decoder.effectiveEntries
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The whole seam: an edit in the store becomes a [ChannelOverride], changes
 * the effective bindings, and therefore the bytes the link polls.
 */
class OverridesSlicesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun List<Slice>.coveredBytes(): Set<Int> =
        flatMap { slice -> (slice.offset until slice.offset + slice.count).toList() }.toSet()

    @Test
    fun `a stored remap changes the effective entries and the polled bytes`() {
        val store = LibraryStore(tmp.newFolder("library"))
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.patchDash(
            entry.id,
            Overrides().with(
                "page-main",
                "fixture-tach",
                InstanceOverride(channel = "fuelTankLevel"),
            ).toJson(),
        )

        val bundle = store.load(entry)!!
        val overrides = DocumentStore.channelOverridesOf(
            Json.parseToJsonElement(store.dashJson(entry.id)!!).jsonObject,
        )
        val effective = bundle.effectiveEntries(overrides)
        val after = Slices.forBundle(bundle, overrides).coveredBytes()
        val before = Slices.forBundle(bundle).coveredBytes()

        assertEquals(listOf("fixture-tach" to "fuelTankLevel"), overrides.map { it.gauge to it.channel })
        assertTrue(effective.any { it.name == "fuelTankLevel" })
        assertFalse(effective.any { it.name == "RPMValue" })
        // fuelTankLevel is an i16 at offset 66; nothing else needs those bytes.
        assertTrue("the remapped channel is not polled", after.containsAll(setOf(66, 67)))
        assertEquals(emptySet<Int>(), setOf(66, 67).intersect(before))
    }

    @Test
    fun `a stored remap to an expression polls its raw dependency`() {
        val store = LibraryStore(tmp.newFolder("library"))
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val bundle = store.load(entry)!!
        val expression = ChannelEntry(
            name = "remappedAirmassTimesTwo",
            source = EntrySource.expression,
            expression = Expr.Bin("*", Expr.Var("runningAirmass"), Expr.Num(2.0)),
        )
        val extended = Bundle(
            formatVersion = bundle.formatVersion,
            minReader = bundle.minReader,
            dashboardId = bundle.dashboardId,
            orientation = bundle.orientation,
            channels = bundle.channels.copy(catalogue = bundle.channels.catalogue + expression),
            dashJson = bundle.dashJson,
            gaugesJson = bundle.gaugesJson,
            iniSignature = bundle.iniSignature,
        )

        store.patchDash(
            entry.id,
            Overrides().with(
                "page-main",
                "fixture-tach",
                InstanceOverride(channel = expression.name),
            ).toJson(),
        )
        val overrides = DocumentStore.channelOverridesOf(
            Json.parseToJsonElement(store.dashJson(entry.id)!!).jsonObject,
        )
        val dependency = extended.channels.catalogue.single { it.name == "runningAirmass" }
        val raw = dependency.raw!!
        val dependencyBytes = (
            raw.offset until raw.offset + Slices.widthOf(raw.type)!!
            ).toSet()

        val effective = extended.effectiveEntries(overrides)
        val after = Slices.forBundle(extended, overrides).coveredBytes()

        assertTrue(effective.any { it.name == expression.name })
        assertTrue(effective.any { it.name == "runningAirmass" })
        assertTrue(
            "the expression's raw dependency is not polled",
            after.containsAll(dependencyBytes),
        )
    }
}
