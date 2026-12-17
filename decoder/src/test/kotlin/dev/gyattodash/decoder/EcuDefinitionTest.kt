package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

/**
 * The first-class ECU definition model (Spec #98, Ticket A): stable ids with
 * revisions coexisting, backward-compatible persistence, family detection from
 * the signature, and signature matching with a defined ambiguity outcome.
 */
class EcuDefinitionTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "k"
    }

    private fun manifest(): ChannelManifest = ChannelManifest(
        byteOrder = ByteOrder.little,
        blockSize = 139,
        entries = listOf(
            ChannelEntry(
                name = "rpm",
                source = EntrySource.raw,
                raw = RawSpec(offset = 14, type = "u16"),
                scale = 1.0,
                translate = 0.0,
                units = "RPM",
            ),
            ChannelEntry(
                name = "doubleRpm",
                source = EntrySource.expression,
                expression = Expr.Bin("+", Expr.Var("rpm"), Expr.Num(1.0)),
                units = "RPM",
            ),
        ),
        catalogue = listOf(
            ChannelEntry(
                name = "rpm",
                source = EntrySource.raw,
                raw = RawSpec(offset = 14, type = "u16"),
                units = "RPM",
            ),
        ),
    )

    private fun definition(
        id: String = "def-1",
        signature: String = "speeduino 202501",
        revision: Int = 1,
        family: EcuFamily = EcuFamily.SPEEDUINO,
        provenance: DefinitionProvenance = DefinitionProvenance.IMPORTED,
    ): EcuDefinition = EcuDefinition(
        id = id,
        family = family,
        name = "Speeduino 202501",
        signature = signature,
        revision = revision,
        provenance = provenance,
        sourceUrl = "https://example.com/speeduino.ini",
        licence = "GPL-2.0",
        channels = manifest(),
        channelCount = 2,
        addedAt = "2026-12-17T00:00:00Z",
        hidden = false,
    )

    @Test
    fun `a definition survives a JSON round trip with its channels block`() {
        val original = definition()
        val text = json.encodeToString(EcuDefinition.serializer(), original)
        val decoded = json.decodeFromString(EcuDefinition.serializer(), text)

        assertEquals(original, decoded)
        assertEquals(original.channels, decoded.channels)
        assertEquals("GPL-2.0", decoded.licence)
        assertEquals("https://example.com/speeduino.ini", decoded.sourceUrl)
        assertEquals(DefinitionProvenance.IMPORTED, decoded.provenance)
        assertFalse(decoded.hidden)
    }

    @Test
    fun `the family serializes by its display label`() {
        val text = json.encodeToString(EcuDefinition.serializer(), definition(family = EcuFamily.MS3))
        assertTrue(text.contains("\"family\":\"MegaSquirt MS3\""), text)
    }

    @Test
    fun `an older definition JSON fills the later fields with defaults`() {
        // The minimum a pre-revision record carried: identity, family, name,
        // signature and the channels block. Revision, provenance, provenance
        // URL, licence, count, added time and the hidden flag are defaults.
        val old = """
            {
              "id": "old-speeduino",
              "family": "Speeduino",
              "name": "speeduino",
              "signature": "speeduino 202501",
              "channels": {
                "envelope": "msEnvelope_1.0",
                "byte_order": "little",
                "block_size": 139,
                "has_status_byte": true,
                "crc": "crc32-ieee",
                "entries": [],
                "catalogue": []
              }
            }
        """.trimIndent()

        val decoded = json.decodeFromString(EcuDefinition.serializer(), old)

        assertEquals("old-speeduino", decoded.id)
        assertEquals(1, decoded.revision)
        assertEquals(DefinitionProvenance.IMPORTED, decoded.provenance)
        assertNull(decoded.sourceUrl)
        assertNull(decoded.licence)
        assertEquals(0, decoded.channelCount)
        assertEquals("", decoded.addedAt)
        assertFalse(decoded.hidden)
    }

    @Test
    fun `an empty or old index decodes with no definitions`() {
        val empty = json.decodeFromString(EcuDefinitionsIndex.serializer(), "{}")
        assertEquals(emptyList(), empty.definitions)

        val index = EcuDefinitionsIndex(definitions = listOf(definition()))
        val decoded = json.decodeFromString(
            EcuDefinitionsIndex.serializer(),
            json.encodeToString(EcuDefinitionsIndex.serializer(), index),
        )
        assertEquals(index, decoded)
    }

    @Test
    fun `family detection checks FOME before rusEFI and matches the documented prefixes`() {
        assertEquals(
            EcuFamily.FOME,
            DefinitionMatching.detectFamily("rusEFI (FOME) 20260101.2026.01.01.board.123456"),
        )
        assertEquals(
            EcuFamily.FOME,
            DefinitionMatching.detectFamily("  rusEFI (FOME) 20260101  "),
        )
        assertEquals(
            EcuFamily.RUSEFI,
            DefinitionMatching.detectFamily("rusEFI 2025062409.2025.06.26.epicECU.2089451084"),
        )
        assertEquals(EcuFamily.MS3, DefinitionMatching.detectFamily("MS3 Format 0601.16P"))
        assertEquals(EcuFamily.MS3, DefinitionMatching.detectFamily("ms3 release 1.5.2"))
        assertEquals(EcuFamily.MS2, DefinitionMatching.detectFamily("MS2Extra 3.4.4"))
        assertEquals(EcuFamily.MS2, DefinitionMatching.detectFamily("ms2extra serial 321"))
        assertEquals(EcuFamily.SPEEDUINO, DefinitionMatching.detectFamily("speeduino 202501"))
        assertEquals(EcuFamily.SPEEDUINO, DefinitionMatching.detectFamily("SPEEDUINO 202504-dev"))
        assertNull(DefinitionMatching.detectFamily("UnknownECU 1.0"))
        assertNull(DefinitionMatching.detectFamily("   "))
    }

    @Test
    fun `matching prefers exact over trimmed over case-insensitive`() {
        val exact = definition(id = "exact", signature = "Speeduino 202501")
        val trimmed = definition(id = "trimmed", signature = "Speeduino 202501 ")
        val folded = definition(id = "folded", signature = "speeduino 202501")
        val defs = listOf(folded, trimmed, exact)

        assertEquals(
            SignatureMatch.Match(exact),
            DefinitionMatching.match("Speeduino 202501", defs),
        )
        // With no exact match, surrounding whitespace is forgiven before case.
        assertEquals(
            SignatureMatch.Match(trimmed),
            DefinitionMatching.match(" Speeduino 202501 ", listOf(folded, trimmed)),
        )
        assertEquals(
            SignatureMatch.Match(folded),
            DefinitionMatching.match(" SPEEDUINO 202501 ", listOf(folded)),
        )
    }

    @Test
    fun `the highest revision of a signature wins and an equal top revision is ambiguous`() {
        val rev1 = definition(id = "rev-1", revision = 1)
        val rev2a = definition(id = "rev-2a", revision = 2)
        val rev2b = definition(id = "rev-2b", revision = 2)

        assertEquals(
            SignatureMatch.Match(rev2a),
            DefinitionMatching.match("speeduino 202501", listOf(rev1, rev2a)),
        )
        val ambiguous = DefinitionMatching.match(
            "speeduino 202501",
            listOf(rev2b, rev1, rev2a),
        )
        assertTrue(ambiguous is SignatureMatch.Ambiguous)
        assertEquals(setOf("rev-2a", "rev-2b"), (ambiguous as SignatureMatch.Ambiguous).candidates.map { it.id }.toSet())
        assertEquals(SignatureMatch.None, DefinitionMatching.match("missing", listOf(rev1)))
        assertEquals(SignatureMatch.None, DefinitionMatching.match("   ", listOf(rev1)))
    }

    @Test
    fun `a definition displays family and signature`() {
        val def = definition(family = EcuFamily.RUSEFI, signature = "rusEFI 2025062409")
        assertEquals("rusEFI", def.family.label)
        assertEquals("rusEFI · rusEFI 2025062409", def.label)
    }
}
