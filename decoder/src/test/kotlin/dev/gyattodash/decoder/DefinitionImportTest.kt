package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * Pure `.ini` import validation (Spec #98, Ticket B items 6 and 8): parse on
 * device, detect the family with an override, validate an expected connected
 * signature, and resolve duplicate signatures/revisions without overwriting.
 */
class DefinitionImportTest {

    @TempDir
    lateinit var tmp: File

    private fun newStore(): EcuDefinitionsStore = EcuDefinitionsStore(tmp.resolve("definitions"))

    private fun ini(
        signature: String,
        blockSize: Int = 16,
        body: String = "rpm = scalar, U16, 0, \"RPM\", 1, 0",
    ): String = """
        [MegaTune]
            signature = "$signature"

        [OutputChannels]
            ochBlockSize = $blockSize
            $body
    """.trimIndent()

    private fun reviewOf(result: ImportReviewResult): ImportReview {
        assertIs<ImportReviewResult.Ok>(result)
        return result.review
    }

    @Test
    fun `a valid ini is parsed on device with its family detected`() {
        val text = ini(
            "MS3 Format 0601.16P",
            blockSize = 512,
            body = "rpm = scalar, U16, 0, \"RPM\", 1, 0\nmap = scalar, U16, 2, \"kPa\", 0.1, 0",
        )
        val review = reviewOf(DefinitionImport.review(text, emptyList()))

        assertEquals("MS3 Format 0601.16P", review.signature)
        assertEquals(EcuFamily.MS3, review.detectedFamily)
        assertEquals(2, review.channelCount)
        assertEquals(512, review.blockSize)
        assertEquals(1, review.suggestedRevision)
        assertTrue(review.existingRevisions.isEmpty())
        assertFalse(review.duplicateSignature)
        assertFalse(review.needsFamilyOverride)
        assertFalse(review.signatureMismatch)
        assertTrue(review.canImport)

        val fome = reviewOf(
            DefinitionImport.review(ini("rusEFI (FOME) master.2026.12.15.proteus_f4.982284827"), emptyList()),
        )
        assertEquals(EcuFamily.FOME, fome.detectedFamily)
        val speeduino = reviewOf(DefinitionImport.review(ini("speeduino 202501"), emptyList()))
        assertEquals(EcuFamily.SPEEDUINO, speeduino.detectedFamily)
    }

    @Test
    fun `an unknown family needs an override on the confirm sheet`() {
        val store = newStore()
        val text = ini("CustomECU 1.0")

        val review = reviewOf(DefinitionImport.review(text, emptyList()))
        assertNull(review.detectedFamily)
        assertTrue(review.needsFamilyOverride)

        val refused = DefinitionImport.import(store, text, fileName = "custom.ini")
        assertIs<EcuDefinitionsStore.InstallResult.Refused>(refused)
        assertTrue(refused.message.contains("family"), refused.message)
        assertTrue(store.definitions().isEmpty())

        val imported = DefinitionImport.import(
            store,
            text,
            fileName = "custom.ini",
            familyOverride = EcuFamily.RUSEFI,
        )
        val ok = assertIs<EcuDefinitionsStore.InstallResult.Ok>(imported)
        assertEquals(EcuFamily.RUSEFI, ok.definition.family)
        assertEquals(DefinitionProvenance.IMPORTED, ok.definition.provenance)
        assertEquals(DefinitionAcquisition.LICENCE_RUSEFI, ok.definition.licence)
        assertEquals("custom", ok.definition.name)
        assertEquals(1, ok.definition.revision)
    }

    @Test
    fun `a duplicate signature imports as the next revision and never overwrites`() {
        val store = newStore()
        val text = ini("rusEFI master.2026.12.16.proteus_f4.3987388026")
        val first = assertIs<EcuDefinitionsStore.InstallResult.Ok>(
            DefinitionImport.import(store, text, fileName = "rusefi.ini"),
        ).definition
        val before = File(tmp, "definitions/index.json").readText()

        val review = reviewOf(
            DefinitionImport.review(text, store.definitions(includeHidden = true)),
        )
        assertTrue(review.duplicateSignature)
        assertEquals(listOf(1), review.existingRevisions)
        assertEquals(2, review.suggestedRevision)

        val second = assertIs<EcuDefinitionsStore.InstallResult.Ok>(
            DefinitionImport.import(store, text, fileName = "rusefi.ini"),
        ).definition

        assertTrue(second.id != first.id)
        assertEquals(2, second.revision)
        assertEquals(first.signature, second.signature)
        val all = store.definitions()
        assertEquals(2, all.size)
        assertEquals(listOf(1, 2), all.map { it.revision }.sorted())
        assertTrue(before.contains("\"revision\": 1"))
        // The existing revision is untouched and the newest revision wins matching.
        assertEquals(first, store.definition(first.id))
        val match = DefinitionMatching.match(first.signature, all)
        assertEquals(second, assertIs<SignatureMatch.Match>(match).definition)
    }

    @Test
    fun `an explicit revision keeps coexisting revisions without clobbering`() {
        val store = newStore()
        val text = ini("speeduino 202501", blockSize = 139)
        val first = assertIs<EcuDefinitionsStore.InstallResult.Ok>(
            DefinitionImport.import(store, text, fileName = "speeduino.ini", revision = 1),
        ).definition
        val second = assertIs<EcuDefinitionsStore.InstallResult.Ok>(
            DefinitionImport.import(store, text, fileName = "speeduino.ini", revision = 3),
        ).definition
        assertEquals(1, first.revision)
        assertEquals(3, second.revision)
        assertEquals(listOf("speeduino 202501", "speeduino 202501"), store.definitions().map { it.signature })
    }

    @Test
    fun `a connected expected signature is validated before import`() {
        val store = newStore()
        val text = ini("MS2Extra 3.4.4")
        val mismatch = reviewOf(
            DefinitionImport.review(text, emptyList(), expectedSignature = "MS3 Format 0601.16P"),
        )
        assertTrue(mismatch.signatureMismatch)
        assertFalse(mismatch.canImport)

        val refused = DefinitionImport.import(
            store,
            text,
            fileName = "ms2.ini",
            expectedSignature = "MS3 Format 0601.16P",
        )
        val why = assertIs<EcuDefinitionsStore.InstallResult.Refused>(refused)
        assertTrue(why.message.contains("does not match"), why.message)
        assertTrue(store.definitions().isEmpty())

        // Matching is trimmed and case-insensitive, like signature matching.
        val matching = reviewOf(
            DefinitionImport.review(text, emptyList(), expectedSignature = "  ms2extra 3.4.4 "),
        )
        assertFalse(matching.signatureMismatch)
        val imported = assertIs<EcuDefinitionsStore.InstallResult.Ok>(
            DefinitionImport.import(
                store,
                text,
                fileName = "ms2.ini",
                expectedSignature = "ms2extra 3.4.4",
            ),
        ).definition
        assertEquals(EcuFamily.MS2, imported.family)
        assertEquals(DefinitionAcquisition.LICENCE_PROPRIETARY, imported.licence)
        assertEquals("ms2", imported.name)
    }

    @Test
    fun `an explicit signature mismatch override imports only when requested`() {
        val store = newStore()
        val text = ini("MS2Extra 3.4.4")
        val expected = "MS3 Format 0601.16P"

        val review = reviewOf(DefinitionImport.review(text, emptyList(), expectedSignature = expected))
        assertTrue(review.signatureMismatch)
        assertFalse(review.canImport)

        val refused = DefinitionImport.import(
            store,
            text,
            fileName = "ms2.ini",
            expectedSignature = expected,
        )
        val why = assertIs<EcuDefinitionsStore.InstallResult.Refused>(refused)
        assertEquals(
            "The definition's signature \"MS2Extra 3.4.4\" does not match the " +
                "connected ECU's signature \"MS3 Format 0601.16P\".",
            why.message,
        )
        assertTrue(store.definitions().isEmpty())

        val imported = DefinitionImport.import(
            store,
            text,
            fileName = "ms2.ini",
            expectedSignature = expected,
            allowSignatureMismatch = true,
        )
        val definition = assertIs<EcuDefinitionsStore.InstallResult.Ok>(imported).definition
        assertEquals("MS2Extra 3.4.4", definition.signature)
        assertEquals(EcuFamily.MS2, definition.family)
        assertEquals(DefinitionAcquisition.LICENCE_PROPRIETARY, definition.licence)
        assertEquals(DefinitionProvenance.IMPORTED, definition.provenance)
        assertEquals(1, store.definitions().size)
    }

    @Test
    fun `a malformed ini is refused with its parser message`() {
        val store = newStore()
        val broken = "[MegaTune]\nsignature = \"x\"\n"
        val review = DefinitionImport.review(broken, emptyList())
        val refused = assertIs<ImportReviewResult.Refused>(review)
        assertTrue(refused.message.contains("OutputChannels"), refused.message)

        val imported = DefinitionImport.import(store, broken, fileName = "broken.ini")
        assertIs<EcuDefinitionsStore.InstallResult.Refused>(imported)
        assertTrue(store.definitions().isEmpty())
    }

    @Test
    fun `importing a hidden bundled signature coexists as a new revision`() {
        val store = newStore()
        val text = ini("speeduino 202501", blockSize = 139)
        store.seedBundled(mapOf("speeduino.ini" to text))
        store.hide("bundled-speeduino")

        val review = reviewOf(DefinitionImport.review(text, store.definitions(includeHidden = true)))
        assertTrue(review.duplicateSignature)
        assertEquals(2, review.suggestedRevision)

        val imported = assertIs<EcuDefinitionsStore.InstallResult.Ok>(
            DefinitionImport.import(store, text, fileName = "speeduino.ini"),
        ).definition
        assertEquals(DefinitionProvenance.IMPORTED, imported.provenance)
        assertEquals(2, imported.revision)
        assertEquals(2, store.definitions(includeHidden = true).size)
        assertTrue(store.definition("bundled-speeduino")!!.hidden)
    }
}
