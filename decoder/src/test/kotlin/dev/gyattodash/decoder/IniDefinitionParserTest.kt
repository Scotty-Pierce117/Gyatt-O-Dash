package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The pure `.ini` parser (Spec #98, Ticket A item 2). It takes text only — no
 * file IO and no network — and must agree with the reference parser
 * `docs/spec/fixtures/build-fixture.mjs` on `[OutputChannels]`, offsets by
 * type, scale/translate/units, bits spans, expressions, signature, endianness,
 * `ochBlockSize` and the status byte.
 */
class IniDefinitionParserTest {

    private fun fixtureFile(name: String): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures").resolve(name)

    private fun parseError(text: String, expected: IniParseError): IniDefinitionException {
        val error = assertFailsWith<IniDefinitionException> { IniDefinitionParser.parse(text) }
        assertEquals(expected, error.reason, error.message)
        return error
    }

    private fun minimal(
        signature: String = "speeduino 202501",
        body: String = "ochBlockSize = 8\nrpm = scalar, U16, 0, \"RPM\", 1, 0",
    ): String = """
        [MegaTune]
            signature = "$signature"

        [OutputChannels]
        $body

        [Other]
            ignored = scalar, U08, 0
    """.trimIndent()

    @Test
    fun `the rusEFI demo ini matches the format fixture catalogue`() {
        val parsed = IniDefinitionParser.parse(fixtureFile("demo.ini").readText())
        val fixture = Bundle.parse(fixtureFile("format-fixture.gdash").readText())
        val expected = fixture.channels

        assertEquals("rusEFI 2025062409.2025.06.26.epicECU.2089451084", parsed.signature)
        assertEquals(EcuFamily.RUSEFI, parsed.family)
        assertEquals("msEnvelope_1.0", parsed.manifest.envelope)
        assertEquals(ByteOrder.little, parsed.manifest.byteOrder)
        assertEquals(2268, parsed.manifest.blockSize)
        assertEquals(true, parsed.manifest.hasStatusByte)
        assertEquals("crc32-ieee", parsed.manifest.crc)

        // 1,126 raw channels + the two expressible expressions; `time = { timeNow }`
        // is omitted from the catalogue and reported instead (spec catalogue rules).
        assertEquals(1128, parsed.manifest.catalogue.size)
        assertEquals(1128, parsed.channelCount)
        assertEquals(parsed.manifest.catalogue, parsed.manifest.entries)
        assertEquals(listOf("time"), parsed.skippedChannels)

        // Every raw channel matches build-fixture.mjs: same order, offsets, type
        // names, scales, translates and units. The reference script misreads the
        // one multi-bit demo entry `[0:2]` as msb:lsb and records position 2/count
        // -1; the parser reads INI `[start:end]` correctly as position 0/count 3.
        val fixtureIdle = expected.catalogue.first { it.name == "idleState" }
        assertEquals(BitsSpec(position = 2, count = -1), fixtureIdle.bits)
        val expectedRaw = expected.catalogue.take(1126).map { entry ->
            if (entry.name == "idleState") entry.copy(bits = BitsSpec(position = 0, count = 3)) else entry
        }
        assertEquals(expectedRaw, parsed.manifest.catalogue.take(1126))
        assertEquals(BitsSpec(position = 0, count = 3), parsed.manifest.catalogue.first { it.name == "idleState" }.bits)

        // The expressions follow the raw channels in dependency order.
        val ego = parsed.manifest.catalogue[1126]
        assertEquals("egoCorrectionForVeAnalyze", ego.name)
        assertEquals(EntrySource.expression, ego.source)
        assertEquals(
            Expr.Bin("+", Expr.Num(100.0), Expr.Var("stftCorrection1")),
            ego.expression,
        )
        // The fixture's hand-written `%` unit is not in the INI; the parser keeps
        // only what the file actually declares.
        assertNull(ego.units)

        val wb = parsed.manifest.catalogue[1127]
        assertEquals("wbo0_hasFault", wb.name)
        assertEquals(EntrySource.expression, wb.source)
        assertEquals(
            Expr.Bin(
                "&&",
                Expr.Var("enableAemXSeries"),
                Expr.Bin(
                    "||",
                    Expr.Bin(">=", Expr.Var("wb1faultCode"), Expr.Num(1.0)),
                    Expr.Un("!", Expr.Var("wb1isValid")),
                ),
            ),
            wb.expression,
        )
        // build-fixture froze the tune constant to its export-time value; a
        // definition parsed without a tune keeps the constant as a variable.
        assertEquals(
            Expr.Bin(
                "&&",
                Expr.Num(1.0),
                Expr.Bin(
                    "||",
                    Expr.Bin(">=", Expr.Var("wb1faultCode"), Expr.Num(1.0)),
                    Expr.Un("!", Expr.Var("wb1isValid")),
                ),
            ),
            expected.catalogue[1127].expression,
        )
    }

    @Test
    fun `an MS3-style signature parses big-endian with a 512-byte block and catalogue`() {
        val parsed = IniDefinitionParser.parse(fixtureFile("ms3-style.ini").readText())

        assertEquals("MS3 Format 0601.16P", parsed.signature)
        assertEquals(EcuFamily.MS3, parsed.family)
        assertEquals(ByteOrder.big, parsed.manifest.byteOrder)
        assertEquals(512, parsed.manifest.blockSize)
        assertEquals(true, parsed.manifest.hasStatusByte)
        assertEquals(listOf("rpm", "map", "adv", "flags", "doubleRpm"), parsed.manifest.catalogue.map { it.name })
        assertEquals(listOf("clock"), parsed.skippedChannels)
        assertEquals(5, parsed.channelCount)

        val rpm = parsed.manifest.catalogue[0]
        assertEquals(EntrySource.raw, rpm.source)
        assertEquals(RawSpec(0, "u16"), rpm.raw)
        assertNull(rpm.bits)
        assertEquals(1.0, rpm.scale)
        assertEquals(0.0, rpm.translate)
        assertEquals("RPM", rpm.units)

        val map = parsed.manifest.catalogue[1]
        assertEquals(RawSpec(2, "u16"), map.raw)
        assertEquals(0.1, map.scale)
        assertEquals(0.0, map.translate)
        assertEquals("kPa", map.units)

        val adv = parsed.manifest.catalogue[2]
        assertEquals(RawSpec(4, "i16"), adv.raw)
        assertEquals(0.1, adv.scale)
        assertEquals(-40.0, adv.translate)
        assertEquals("deg", adv.units)

        val flags = parsed.manifest.catalogue[3]
        assertEquals(RawSpec(8, "u32"), flags.raw)
        assertEquals(BitsSpec(position = 3, count = 3), flags.bits) // [3:5] inclusive = 3 bits
        assertEquals(1.0, flags.scale)
        assertEquals(0.0, flags.translate)
        assertNull(flags.units)

        val doubleRpm = parsed.manifest.catalogue[4]
        assertEquals(EntrySource.expression, doubleRpm.source)
        assertEquals(Expr.Bin("*", Expr.Var("rpm"), Expr.Num(2.0)), doubleRpm.expression)
        assertEquals("RPM", doubleRpm.units)
    }

    @Test
    fun `scalar defaults and bit spans match the reference parser`() {
        val parsed = IniDefinitionParser.parse(
            minimal(
                body = """
                    ochBlockSize = 16
                    bare = scalar, U08, 7
                    low = bits, S16, 8, [0:2]
                    high = bits, S16, 8, [5:7]
                """.trimIndent(),
            ),
        )
        val byName = parsed.manifest.catalogue.associateBy { it.name }

        val bare = byName.getValue("bare")
        assertNull(bare.units)
        assertEquals(1.0, bare.scale)
        assertEquals(0.0, bare.translate)

        val low = byName.getValue("low")
        assertEquals("i16", low.raw?.type)
        assertEquals(BitsSpec(position = 0, count = 3), low.bits) // [0:2] inclusive
        val high = byName.getValue("high")
        assertEquals(BitsSpec(position = 5, count = 3), high.bits) // [5:7] inclusive
    }

    @Test
    fun `expressions cover ternaries, comparisons, bitwise and math functions`() {
        val parsed = IniDefinitionParser.parse(
            minimal(
                body = """
                    ochBlockSize = 8
                    rpm = scalar, U16, 0, "RPM", 1, 0
                    flags = bits, U08, 2, [0:0]
                    picked = { rpm > 1000 ? rpm / 2 : 0 }
                    masked = { flags & 0x1 }
                    rounded = { round(rpm / 10) }
                    negated = { -rpm + !flags }
                """.trimIndent(),
            ),
        )
        val byName = parsed.manifest.catalogue.associateBy { it.name }

        assertEquals(
            Expr.Tern(
                Expr.Bin(">", Expr.Var("rpm"), Expr.Num(1000.0)),
                Expr.Bin("/", Expr.Var("rpm"), Expr.Num(2.0)),
                Expr.Num(0.0),
            ),
            byName.getValue("picked").expression,
        )
        assertEquals(
            Expr.Bin("&", Expr.Var("flags"), Expr.Num(1.0)),
            byName.getValue("masked").expression,
        )
        assertEquals(
            Expr.Call("round", listOf(Expr.Bin("/", Expr.Var("rpm"), Expr.Num(10.0)))),
            byName.getValue("rounded").expression,
        )
        assertEquals(
            Expr.Bin(
                "+",
                Expr.Un("-", Expr.Var("rpm")),
                Expr.Un("!", Expr.Var("flags")),
            ),
            byName.getValue("negated").expression,
        )
    }

    @Test
    fun `expressions are ordered after their dependencies and skipped when they read one`() {
        val parsed = IniDefinitionParser.parse(
            minimal(
                body = """
                    ochBlockSize = 8
                    rpm = scalar, U16, 0, "RPM", 1, 0
                    b = { a + 1 }
                    a = { rpm + 1 }
                    clock = { timeNow }
                    later = { clock + 1 }
                """.trimIndent(),
            ),
        )
        assertEquals(listOf("rpm", "a", "b"), parsed.manifest.catalogue.map { it.name })
        assertEquals(listOf("clock", "later"), parsed.skippedChannels)
    }

    @Test
    fun `tune constants that differ only in case from an expression channel are not self cycles`() {
        // Real MS3 INIs declare `Stoich = { stoich }` and `lambda1 = { afr1 / stoich }`,
        // where `stoich` is a [Constants] entry, not the output channel `Stoich`.
        val parsed = IniDefinitionParser.parse(
            minimal(
                signature = "MS3 Format 0601.16P",
                body = """
                    ochBlockSize = 512
                    status9 = bits, U08, 2, [0:0]
                    lambda1 = { 14.7 / stoich }
                    Stoich = { (status9 & 8) ? stoich_alt : stoich }
                """.trimIndent(),
            ) + """

                [Constants]
                stoich = scalar, S16, 433, "AFR", 0.1, 0
                stoich_alt = scalar, S16, 818, "AFR", 0.1, 0
            """.trimIndent(),
        )
        assertEquals(
            listOf("status9", "lambda1", "Stoich"),
            parsed.manifest.catalogue.map { it.name },
        )
        assertEquals(
            Expr.Tern(
                Expr.Bin("&", Expr.Var("status9"), Expr.Num(8.0)),
                Expr.Var("stoich_alt"),
                Expr.Var("stoich"),
            ),
            parsed.manifest.catalogue.first { it.name == "Stoich" }.expression,
        )
        assertEquals(emptyList(), parsed.skippedChannels)
    }

    @Test
    fun `preprocessor selects the active conditional branch instead of leaking every arm`() {
        val ini = """
            [MegaTune]
                signature = "MS3 Format 0601.16P"

            [OutputChannels]
                ochBlockSize = 512
            #if CELSIUS
                coolant = scalar, S16, 0, "°C", 0.05555, -320
            #else
                coolant = scalar, S16, 0, "°F", 0.1, 0
            #endif
            #if NARROW_BAND_EGO
                afrtgt1 = scalar, U08, 2, "Volts", 0.00489, 0
            #elif LAMBDA
                afrtgt1raw = scalar, U08, 2, "Lambda", 0.1, 0
            #else
                afrtgt1 = scalar, U08, 2, "AFR", 0.1, 0
            #endif
        """.trimIndent()

        val imperial = IniDefinitionParser.parse(ini)
        assertEquals(listOf("coolant", "afrtgt1"), imperial.manifest.catalogue.map { it.name })
        assertEquals("°F", imperial.manifest.catalogue[0].units)
        assertEquals(0.1, imperial.manifest.catalogue[0].scale)
        assertEquals("AFR", imperial.manifest.catalogue[1].units)

        val metric = IniDefinitionParser.parse(ini, symbols = setOf("CELSIUS"))
        assertEquals("°C", metric.manifest.catalogue[0].units)
        assertEquals(0.05555, metric.manifest.catalogue[0].scale)

        val lambda = IniDefinitionParser.parse(ini, symbols = setOf("LAMBDA"))
        assertEquals(listOf("coolant", "afrtgt1raw"), lambda.manifest.catalogue.map { it.name })
        assertEquals("Lambda", lambda.manifest.catalogue[1].units)
    }

    @Test
    fun `case-only duplicate channel names keep one raw entry so the catalogue matches the bundle contract`() {
        val parsed = IniDefinitionParser.parse(
            minimal(
                signature = "MS3 Format 0601.16P",
                body = """
                    ochBlockSize = 512
                    TPSdot = scalar, S16, 0, "%/s", 0.1, 0
                    tpsDOT = { TPSdot }
                    egoV2 = scalar, S16, 2, "V", 0.01, 0
                    egov2 = scalar, U16, 4, "V", 0.00489, 0
                """.trimIndent(),
            ),
        )

        assertEquals(listOf("TPSdot", "egoV2"), parsed.manifest.catalogue.map { it.name })
        assertEquals(
            parsed.manifest.catalogue.size,
            parsed.manifest.catalogue.map { it.name.lowercase() }.distinct().size,
        )
        assertEquals("TPSdot", parsed.manifest.catalogue.first { it.name.equals("tpsdot", ignoreCase = true) }.name)
    }

    @Test
    fun `decodeBytes reads legacy Latin-1 degree units without replacement characters`() {
        val text = "[MegaTune]\n" +
            "signature = \"MS3 Format 0601.16P\"\n" +
            "[OutputChannels]\n" +
            "ochBlockSize = 8\n" +
            "coolant = scalar, S16, 0, \"°F\", 0.1, 0\n"
        val bytes = text.toByteArray(Charsets.ISO_8859_1)

        val parsed = IniDefinitionParser.parse(IniDefinitionParser.decodeBytes(bytes))

        assertEquals("°F", parsed.manifest.catalogue.single().units)
    }

    @Test
    fun `malformed or unsupported input fails with named errors`() {
        val missingSignature = parseError(
            "[OutputChannels]\nochBlockSize = 8\nrpm = scalar, U16, 0\n",
            IniParseError.MISSING_SIGNATURE,
        )
        assertTrue(missingSignature.message.orEmpty().contains("signature"), missingSignature.message)

        val missingSection = parseError(
            "[MegaTune]\nsignature = \"speeduino 202501\"\n",
            IniParseError.MISSING_OUTPUT_CHANNELS,
        )
        assertTrue(missingSection.message.orEmpty().contains("OutputChannels"), missingSection.message)

        val missingBlock = parseError(
            minimal(body = "rpm = scalar, U16, 0, \"RPM\", 1, 0"),
            IniParseError.MISSING_BLOCK_SIZE,
        )
        assertTrue(missingBlock.message.orEmpty().contains("ochBlockSize"), missingBlock.message)

        parseError(
            minimal(body = "ochBlockSize = 8\nendianness = middle\nrpm = scalar, U16, 0"),
            IniParseError.UNKNOWN_ENDIANNESS,
        )

        val badType = parseError(
            minimal(body = "ochBlockSize = 8\nrpm = scalar, U99, 0"),
            IniParseError.UNSUPPORTED_TYPE,
        )
        assertTrue(badType.message.orEmpty().contains("U99"), badType.message)

        val badOffset = parseError(
            minimal(body = "ochBlockSize = 8\nrpm = scalar, U16, nope"),
            IniParseError.MALFORMED_ENTRY,
        )
        assertTrue(badOffset.message.orEmpty().contains("rpm"), badOffset.message)

        val badBits = parseError(
            minimal(body = "ochBlockSize = 8\nflag = bits, U08, 0"),
            IniParseError.MALFORMED_BITS,
        )
        assertTrue(badBits.message.orEmpty().contains("flag"), badBits.message)

        val badExpression = parseError(
            minimal(body = "ochBlockSize = 8\nbroken = { 1 + }"),
            IniParseError.MALFORMED_EXPRESSION,
        )
        assertTrue(badExpression.message.orEmpty().contains("broken"), badExpression.message)

        parseError(
            minimal(body = "ochBlockSize = 8\na = { b }\nb = { a }"),
            IniParseError.EXPRESSION_CYCLE,
        )
    }

    @Test
    fun `peekSignature reads the trimmed signature without parsing channels`() {
        val headerOnly = """
            [MegaTune]
                signature = "  MS3 Format 0601.16P  "
            [OutputChannels]
                this is not a valid channel line
        """.trimIndent()

        assertEquals("MS3 Format 0601.16P", IniDefinitionParser.peekSignature(headerOnly))
        assertEquals(
            "MS3 Format 0601.16P",
            IniDefinitionParser.parse(fixtureFile("ms3-style.ini").readText()).signature,
        )
        assertEquals(
            IniDefinitionParser.parse(fixtureFile("ms3-style.ini").readText()).signature,
            IniDefinitionParser.peekSignature(fixtureFile("ms3-style.ini").readText()),
        )
        assertEquals(
            "rusEFI 2025062409.2025.06.26.epicECU.2089451084",
            IniDefinitionParser.peekSignature(fixtureFile("demo.ini").readText()),
        )
    }

    @Test
    fun `peekSignature respects the preprocessor and returns null when absent or blank`() {
        assertNull(IniDefinitionParser.peekSignature(""))
        assertNull(IniDefinitionParser.peekSignature("[MegaTune]\n; nothing\n"))
        assertNull(IniDefinitionParser.peekSignature("[MegaTune]\nsignature = \"\"\n"))
        assertNull(IniDefinitionParser.peekSignature("[MegaTune]\nsignature = \"   \"\n"))
        assertNull(IniDefinitionParser.peekSignature("[MegaTune]\nsignature = "))

        val conditional = """
            [MegaTune]
            #if CELSIUS
                signature = "MS3 Format metric"
            #else
                signature = "MS3 Format imperial"
            #endif
        """.trimIndent()
        assertEquals("MS3 Format imperial", IniDefinitionParser.peekSignature(conditional))
    }
}
