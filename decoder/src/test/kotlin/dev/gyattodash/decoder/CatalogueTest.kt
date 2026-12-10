package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The catalogue rules from `docs/spec/bundle-v2.md`. */
class CatalogueTest {

    private fun fixtures(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")

    private fun fixture(): Bundle =
        Bundle.parse(fixtures().resolve("format-fixture.gdash").readText())

    /** The fixture is little-endian; write `bytes` at `offset` in a full block. */
    private fun blockWith(offset: Int, vararg bytes: Int): ByteArray {
        val block = ByteArray(fixture().channels.blockSize)
        bytes.forEachIndexed { i, value -> block[offset + i] = value.toByte() }
        return block
    }

    @Test
    fun `the catalogue parses as a superset of the closure, same schemas`() {
        val bundle = fixture()

        assertEquals(1128, bundle.channels.catalogue.size)
        assertEquals(10, bundle.channels.entries.size)

        val names = bundle.channels.catalogue.map { it.name.lowercase() }.toSet()
        for (entry in bundle.channels.entries) {
            assertTrue(entry.name.lowercase() in names, "'${entry.name}' is not in the catalogue")
        }

        // Both arrays use the same entry schema: expressions carry their AST.
        val expressions = bundle.channels.catalogue.filter { it.source == EntrySource.expression }
        assertEquals(2, expressions.size)
        assertTrue(expressions.all { it.expression != null })
    }

    @Test
    fun `an absent catalogue is an empty list, not an error`() {
        val text = """
            {
              "kind": "gdash",
              "format_version": 2,
              "min_reader": 2,
              "dashboard_id": "no-catalogue",
              "channels": {
                "block_size": 8,
                "has_status_byte": false,
                "entries": [
                  { "name": "rpm", "source": "raw", "raw": { "offset": 0, "type": "u16" } }
                ]
              }
            }
        """.trimIndent()

        val bundle = Bundle.parse(text)
        assertTrue(bundle.channels.catalogue.isEmpty())
        // The dash still renders (and decodes) from the authored closure.
        assertEquals(bundle.channels.entries, bundle.effectiveEntries())
        val block = byteArrayOf(0x03, 0xE8.toByte()) + ByteArray(6)
        assertEquals(1000.0, ChannelDecoder(bundle.channels).decodeBlock(block).value("rpm"))
    }

    @Test
    fun `with no overrides the effective entries decode exactly as today`() {
        val bundle = fixture()
        val decoder = ChannelDecoder(bundle.channels)
        val block = ByteArray(bundle.channels.blockSize)

        val authored = decoder.decodeBlock(block)
        val effective = decoder.decodeBlock(block, bundle.effectiveEntries())

        assertEquals(authored.names(), effective.names())
        for (name in authored.names()) {
            assertEquals(authored.value(name), effective.value(name), "channel '$name'")
        }
    }

    @Test
    fun `a gauge remapped outside the closure decodes`() {
        val bundle = fixture()
        val target = bundle.channels.catalogue.single { it.name == "runningAirmass" }
        assertTrue(bundle.channels.entries.none { it.name == target.name })

        val entries = bundle.effectiveEntries(
            listOf(ChannelOverride(gauge = "fixture-tach", channel = target.name)),
        )
        assertTrue(entries.any { it.name == target.name })
        // The replaced authored binding is no longer effective.
        assertTrue(entries.none { it.name == "RPMValue" })

        // 12.5f, little-endian, at the catalogue entry's offset.
        val block = blockWith(908, 0x00, 0x00, 0x48, 0x41)
        val decoder = ChannelDecoder(bundle.channels)

        assertEquals(12.5, decoder.decodeBlock(block, entries).value("runningAirmass"))
        assertEquals(12.5, decoder.decodeCatalogueEntry("runningAirmass", block))
        assertEquals(12.5, decoder.decodeCatalogueEntry("RUNNINGAIRMASS", block))
    }

    @Test
    fun `a remap to an expression channel decodes through its raw dependency`() {
        val base = fixture()
        val expression = ChannelEntry(
            name = "remappedAirmassTimesTwo",
            source = EntrySource.expression,
            expression = Expr.Bin("*", Expr.Var("runningAirmass"), Expr.Num(2.0)),
        )
        val bundle = Bundle(
            formatVersion = base.formatVersion,
            minReader = base.minReader,
            dashboardId = base.dashboardId,
            orientation = base.orientation,
            channels = base.channels.copy(catalogue = base.channels.catalogue + expression),
            dashJson = base.dashJson,
            gaugesJson = base.gaugesJson,
            iniSignature = base.iniSignature,
        )

        val entries = bundle.effectiveEntries(
            listOf(ChannelOverride(gauge = "fixture-tach", channel = expression.name)),
        )
        assertTrue(entries.any { it.name == "runningAirmass" })
        assertTrue(entries.any { it.name == expression.name })
        assertTrue(
            entries.indexOfFirst { it.name == "runningAirmass" } <
                entries.indexOfFirst { it.name == expression.name },
            "the expression must follow the channel it reads",
        )

        val block = blockWith(908, 0x00, 0x00, 0x48, 0x41)
        val decoder = ChannelDecoder(bundle.channels)

        assertEquals(25.0, decoder.decodeBlock(block, entries).value(expression.name))
        assertEquals(25.0, decoder.decodeCatalogueEntry(expression.name, block))
    }
}
