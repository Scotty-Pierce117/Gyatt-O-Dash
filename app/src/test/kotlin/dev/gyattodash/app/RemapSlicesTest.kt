package dev.gyattodash.app

import dev.gyattodash.app.transport.Slice
import dev.gyattodash.app.transport.Slices
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.ChannelOverride
import dev.gyattodash.decoder.EntrySource
import dev.gyattodash.decoder.Expr
import dev.gyattodash.decoder.effectiveEntries
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A remapped gauge must actually be polled: the slices follow the gauges'
 * effective bindings, so the remap's bytes are fetched and the catalogue is
 * not dumped onto the wire.
 */
class RemapSlicesTest {

    private fun fixture(): Bundle = Bundle.parse(
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText(),
    )

    private fun List<Slice>.coveredBytes(): Set<Int> =
        flatMap { slice -> (slice.offset until slice.offset + slice.count).toList() }.toSet()

    private fun Bundle.withCatalogue(entry: ChannelEntry): Bundle = Bundle(
        formatVersion = formatVersion,
        minReader = minReader,
        dashboardId = dashboardId,
        orientation = orientation,
        channels = channels.copy(catalogue = channels.catalogue + entry),
        dashJson = dashJson,
        gaugesJson = gaugesJson,
        iniSignature = iniSignature,
    )

    @Test
    fun `with no overrides the slices are today's`() {
        val bundle = fixture()
        val authored = Slices.forManifest(bundle.channels.entries)

        assertEquals(authored, Slices.forBundle(bundle))
        assertEquals(authored, Slices.forBundle(bundle, emptyList()))
        assertEquals(bundle.channels.entries, bundle.effectiveEntries())
    }

    @Test
    fun `a remap covers exactly the catalogue channel's bytes`() {
        val bundle = fixture()
        val target = bundle.channels.catalogue.single { it.name == "runningAirmass" }
        val raw = target.raw!!
        val targetBytes = (
            raw.offset until raw.offset + Slices.widthOf(raw.type)!!
            ).toSet()

        val before = Slices.forBundle(bundle).coveredBytes()
        val after = Slices.forBundle(
            bundle,
            listOf(ChannelOverride(gauge = "fixture-tach", channel = target.name)),
        ).coveredBytes()

        assertTrue("the remapped channel is not fetched", after.containsAll(targetBytes))
        // The only new bytes over the no-override case are the remap's own.
        assertEquals(emptySet<Int>(), after - before - targetBytes)
        // And nothing the dash already needed was dropped.
        assertEquals(emptySet<Int>(), before - after)
    }

    @Test
    fun `an expression remap polls the expression's raw dependencies`() {
        val expression = ChannelEntry(
            name = "remappedAirmassTimesTwo",
            source = EntrySource.expression,
            expression = Expr.Bin("*", Expr.Var("runningAirmass"), Expr.Num(2.0)),
        )
        val bundle = fixture().withCatalogue(expression)
        val dependency = bundle.channels.catalogue.single { it.name == "runningAirmass" }
        val raw = dependency.raw!!
        val dependencyBytes = (
            raw.offset until raw.offset + Slices.widthOf(raw.type)!!
            ).toSet()

        val before = Slices.forBundle(bundle).coveredBytes()
        val after = Slices.forBundle(
            bundle,
            listOf(ChannelOverride(gauge = "fixture-tach", channel = expression.name)),
        ).coveredBytes()

        assertTrue(
            "the expression's raw dependency is not fetched",
            after.containsAll(dependencyBytes),
        )
        // The expression itself contributes no bytes, only its inputs.
        assertEquals(emptySet<Int>(), after - before - dependencyBytes)
    }
}
