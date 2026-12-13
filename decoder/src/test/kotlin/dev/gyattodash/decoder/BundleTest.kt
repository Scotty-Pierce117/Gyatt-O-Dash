package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The bundle-reading rules from `docs/spec/bundle-v2.md`. */
class BundleTest {

    private fun fixtures(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")

    private fun formatFixture(): String =
        fixtures().resolve("format-fixture.gdash").readText()

    @Test
    fun `the committed format fixture parses`() {
        val bundle = Bundle.parse(formatFixture())

        assertEquals(2, bundle.formatVersion)
        assertEquals(2, bundle.minReader)
        assertEquals("format-fixture", bundle.dashboardId)
        assertEquals("landscape", bundle.orientation)
        assertEquals(7, bundle.gaugesJson.size, "fixture carries seven gauges")
        assertNotNull(bundle.dashJson)
        assertNotNull(bundle.iniSignature)

        // Closure, not a dump: ten entries out of an INI with >1,000 channels.
        assertEquals(10, bundle.channels.entries.size)
        assertEquals(2, bundle.channels.entries.count { it.source == EntrySource.expression })
        assertTrue(bundle.channels.blockSize > 0)
    }

    @Test
    fun `an identity that could escape the app's storage is refused`() {
        val missing = formatFixture().replaceFirst("\"dashboard_id\": \"format-fixture\",", "")
        assertFailsWith<BundleException> { Bundle.parse(missing) }

        // The id becomes a file name, so a path separator must never parse.
        for (bad in listOf("a/b", "../x", "", ".hidden", "x".repeat(65))) {
            val text = formatFixture()
                .replaceFirst("\"dashboard_id\": \"format-fixture\"", "\"dashboard_id\": \"$bad\"")
            assertFailsWith<BundleException>("accepted '$bad'") { Bundle.parse(text) }
        }
    }

    @Test
    fun `a gauge id that could escape its directory is refused`() {
        // A gauge's id becomes the file name of its document under the entry,
        // so it is held to the same shape as the dashboard id. A hand-edited
        // bundle must never write "../../x/dash" over another document.
        for (bad in listOf("../../x/dash", "a/b", "..", "", ".hidden", "x".repeat(65))) {
            val text = formatFixture()
                .replaceFirst("\"id\": \"fixture-tach\"", "\"id\": \"$bad\"")
            val error = assertFailsWith<BundleException>("accepted '$bad'") { Bundle.parse(text) }
            assertTrue(error.message!!.contains("gauge"), "for '$bad': ${error.message}")
        }
        // The valid ids the fixture carries still parse.
        assertEquals(7, Bundle.parse(formatFixture()).gaugesJson.size)
    }

    @Test
    fun `plain channels precede the expressions that read them`() {        val entries = Bundle.parse(formatFixture()).channels.entries
        val seen = HashSet<String>()
        for (entry in entries) {
            if (entry.source == EntrySource.expression) {
                val vars = variablesOf(entry.expression!!)
                for (name in vars) {
                    assertTrue(
                        seen.contains(name.lowercase()),
                        "'${entry.name}' reads '$name' before it is defined",
                    )
                }
            }
            seen.add(entry.name.lowercase())
        }
    }

    @Test
    fun `unknown fields are ignored`() {
        // Forward compatibility: a newer desktop's extra keys must not fail.
        val text = formatFixture().replaceFirst(
            "\"kind\": \"gdash\"",
            "\"kind\": \"gdash\", \"something_new\": { \"a\": 1 }",
        )
        val bundle = Bundle.parse(text)
        assertEquals(10, bundle.channels.entries.size)
    }

    @Test
    fun `a newer min_reader is refused by name`() {
        val text = formatFixture().replaceFirst("\"min_reader\": 2", "\"min_reader\": 3")
        val error = assertFailsWith<BundleException> { Bundle.parse(text, readerVersion = 2) }
        assertTrue(error.message!!.contains("format 3"), error.message!!)
    }

    @Test
    fun `a v1 bundle is refused with the re-export message`() {
        val expected =
            "This is a v1 `.gydash` bundle. Re-export it from LibreTune as a `.gdash` v2 bundle."
        val v1Kind = formatFixture().replaceFirst("\"kind\": \"gdash\"", "\"kind\": \"gydash\"")
        val v1Format = formatFixture().replaceFirst("\"format_version\": 2", "\"format_version\": 1")

        for (text in listOf(v1Kind, v1Format)) {
            val error = assertFailsWith<BundleException> { Bundle.parse(text) }
            assertEquals(expected, error.message)
        }
    }

    @Test
    fun `a foreign file is refused`() {
        assertFailsWith<BundleException> {
            Bundle.parse("""{"kind":"ltdashbundle","format_version":2}""")
        }
        assertFailsWith<BundleException> { Bundle.parse("""{"format_version":1}""") }
        assertFailsWith<BundleException> { Bundle.parse("not json") }
    }

    @Test
    fun `a later format version is refused`() {
        val text = formatFixture().replaceFirst("\"format_version\": 2", "\"format_version\": 3")
        assertFailsWith<BundleException> { Bundle.parse(text) }
    }

    private fun variablesOf(expr: Expr): Set<String> = when (expr) {
        is Expr.Num -> emptySet()
        is Expr.Var -> setOf(expr.name)
        is Expr.Un -> variablesOf(expr.a)
        is Expr.Bin -> variablesOf(expr.a) + variablesOf(expr.b)
        is Expr.Tern -> variablesOf(expr.c) + variablesOf(expr.t) + variablesOf(expr.f)
        is Expr.Call -> expr.args.flatMap { variablesOf(it) }.toSet()
    }
}

/** Behaviours the golden vectors pin only indirectly. */
private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

class DecoderBehaviourTest {

    private fun manifest(vararg entries: ChannelEntry, hasStatusByte: Boolean = true) =
        ChannelManifest(
            blockSize = 8,
            hasStatusByte = hasStatusByte,
            byteOrder = ByteOrder.big,
            entries = entries.toList(),
        )

    private fun raw(name: String, offset: Int, type: String, bits: BitsSpec? = null) =
        ChannelEntry(name = name, source = EntrySource.raw, raw = RawSpec(offset, type), bits = bits)

    @Test
    fun `a status byte is stripped from a payload but not from a block`() {
        val decoder = ChannelDecoder(manifest(raw("rpm", 0, "u16")))
        val block = bytes(0x03, 0xE8) + ByteArray(6) // 1000
        val payload = bytes(0x00) + block

        assertEquals(1000.0, decoder.decodeBlock(block).value("rpm"))
        assertEquals(1000.0, decoder.decodePayload(payload).value("rpm"))
        // A short block is a framing bug, not a missing channel: it must not
        // quietly decode to blanks the driver would read as "no data".
        assertFailsWith<IllegalArgumentException> { decoder.decodeBlock(ByteArray(1)) }
    }

    @Test
    fun `channel lookup is case-insensitive like the desktop`() {
        val values = ChannelDecoder(manifest(raw("RPMValue", 0, "u16")))
            .decodeBlock(bytes(0x03, 0xE8) + ByteArray(6))
        assertEquals(1000.0, values.value("rpmvalue"))
        assertEquals(1000.0, values.value("RPMVALUE"))
        assertNull(values.value("rpm"), "an entry that is absent stays absent")
    }

    @Test
    fun `duplicate names are rejected`() {
        assertFailsWith<BundleException> {
            ChannelDecoder(manifest(raw("rpm", 0, "u16"), raw("RPM", 2, "u16")))
        }
    }

    @Test
    fun `a signed backing word keeps its two's-complement bits`() {
        // bits, S16, [14:12] with the word at 0xFFFF reads 7, exactly as the
        // vectors show for vec_bits_signed.
        val entry = raw("f", 0, "i16", BitsSpec(position = 12, count = 3))
        val values = ChannelDecoder(manifest(entry))
            .decodeBlock(bytes(0xFF, 0xFF) + ByteArray(6))
        assertEquals(7.0, values.value("f"))
    }

    @Test
    fun `a failing expression drops the channel instead of inventing a value`() {
        val entries = listOf(
            raw("rpm", 0, "u16"),
            ChannelEntry(
                name = "broken",
                source = EntrySource.expression,
                expression = Expr.Call("frobnicate", listOf(Expr.Var("rpm"))),
            ),
        )
        val values = ChannelDecoder(manifest(*entries.toTypedArray()))
            .decodeBlock(bytes(0x03, 0xE8) + ByteArray(6))
        assertEquals(1000.0, values.value("rpm"))
        assertNull(values.value("broken"))
    }

    @Test
    fun `expression order is the manifest order`() {
        val entries = listOf(
            raw("rpm", 0, "u16"),
            ChannelEntry(
                name = "half",
                source = EntrySource.expression,
                expression = Expr.Bin("/", Expr.Var("rpm"), Expr.Num(2.0)),
            ),
            ChannelEntry(
                name = "halfplus",
                source = EntrySource.expression,
                expression = Expr.Bin("+", Expr.Var("half"), Expr.Num(10.0)),
            ),
        )
        val values = ChannelDecoder(manifest(*entries.toTypedArray()))
            .decodeBlock(bytes(0x03, 0xE8) + ByteArray(6))
        assertEquals(500.0, values.value("half"))
        assertEquals(510.0, values.value("halfplus"))
    }
}

