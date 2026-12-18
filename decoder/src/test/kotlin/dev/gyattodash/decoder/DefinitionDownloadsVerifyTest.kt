package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * The shared pure verification seam for fetched definition bytes (Spec #111):
 * checksum -> parse -> expected signature -> family, with the catalogue's
 * exact messages and no storage side effects.
 */
class DefinitionDownloadsVerifyTest {

    @TempDir
    lateinit var tmp: File

    private fun ini(signature: String, blockSize: Int = 16): String = """
        [MegaTune]
            signature = "$signature"

        [OutputChannels]
            ochBlockSize = $blockSize
            rpm = scalar, U16, 0, "RPM", 1, 0
    """.trimIndent()

    private fun assertNothingWritten() {
        assertTrue(tmp.listFiles().isNullOrEmpty(), "verify must not write anything")
    }

    @Test
    fun `verify accepts valid bytes and returns decoded text plus parsed facts`() {
        val text = ini("rusEFI master.2026.12.16.proteus_f4.3987388026", blockSize = 16)
        val bytes = text.toByteArray(Charsets.UTF_8)
        val sha = DefinitionChecksums.sha256Hex(bytes).uppercase()

        val result = DefinitionDownloads.verify(
            bytes = bytes,
            family = EcuFamily.RUSEFI,
            expectedSignature = "rusEFI master.2026.12.16.proteus_f4.3987388026",
            sha256 = sha,
        )

        val ok = assertIs<DefinitionVerifyResult.Ok>(result)
        assertEquals(text, ok.text)
        assertEquals("rusEFI master.2026.12.16.proteus_f4.3987388026", ok.parsed.signature)
        assertEquals(EcuFamily.RUSEFI, ok.parsed.family)
        assertEquals(1, ok.parsed.channelCount)
        assertEquals(16, ok.parsed.manifest.blockSize)
        assertNothingWritten()
    }

    @Test
    fun `verify strips a UTF-8 BOM from the returned text`() {
        val text = ini("speeduino 202501")
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            text.toByteArray(Charsets.UTF_8)

        val ok = assertIs<DefinitionVerifyResult.Ok>(
            DefinitionDownloads.verify(
                bytes = bytes,
                family = EcuFamily.SPEEDUINO,
                expectedSignature = null,
                sha256 = null,
            ),
        )
        assertEquals(text, ok.text)
        assertEquals(EcuFamily.SPEEDUINO, ok.parsed.family)
        assertNothingWritten()
    }

    @Test
    fun `verify reports a checksum mismatch with the catalogue message`() {
        val bytes = ini("rusEFI master.2026.12.16.proteus_f4.3987388026").toByteArray()
        val actual = DefinitionChecksums.sha256Hex(bytes)

        val failed = assertIs<DefinitionVerifyResult.Failed>(
            DefinitionDownloads.verify(
                bytes = bytes,
                family = EcuFamily.RUSEFI,
                expectedSignature = null,
                sha256 = "0000",
            ),
        )
        assertEquals(
            "Checksum mismatch: expected 0000 but the download is $actual.",
            failed.message,
        )
        assertNothingWritten()
    }

    @Test
    fun `verify reports a parse failure with the catalogue message`() {
        val bytes = "[MegaTune]\nsignature = \"x\"\n".toByteArray()

        val failed = assertIs<DefinitionVerifyResult.Failed>(
            DefinitionDownloads.verify(
                bytes = bytes,
                family = EcuFamily.RUSEFI,
                expectedSignature = null,
                sha256 = null,
            ),
        )
        assertEquals(
            "The downloaded file is not a valid ECU definition: " +
                "The definition has no [OutputChannels] section.",
            failed.message,
        )
        assertNothingWritten()
    }

    @Test
    fun `verify reports an expected signature mismatch with the catalogue message`() {
        val bytes = ini("rusEFI master.2026.12.16.proteus_f4.3987388026").toByteArray()

        val failed = assertIs<DefinitionVerifyResult.Failed>(
            DefinitionDownloads.verify(
                bytes = bytes,
                family = EcuFamily.RUSEFI,
                expectedSignature = "rusEFI master.2026.12.16.other.1",
                sha256 = null,
            ),
        )
        assertEquals(
            "Signature mismatch: expected \"rusEFI master.2026.12.16.other.1\" but the file " +
                "reports \"rusEFI master.2026.12.16.proteus_f4.3987388026\".",
            failed.message,
        )
        assertNothingWritten()
    }

    @Test
    fun `verify reports a wrong family mismatch with the catalogue message`() {
        val bytes = ini("rusEFI master.2026.12.16.proteus_f4.3987388026").toByteArray()

        val failed = assertIs<DefinitionVerifyResult.Failed>(
            DefinitionDownloads.verify(
                bytes = bytes,
                family = EcuFamily.FOME,
                expectedSignature = null,
                sha256 = null,
            ),
        )
        assertEquals(
            "Signature mismatch: expected a FOME definition but the file " +
                "reports \"rusEFI master.2026.12.16.proteus_f4.3987388026\" (rusEFI).",
            failed.message,
        )
        assertNothingWritten()
    }

    @Test
    fun `verify checks checksum before parse before signature before family`() {
        // Invalid bytes with wrong checksum report the checksum first.
        val checksumFirst = assertIs<DefinitionVerifyResult.Failed>(
            DefinitionDownloads.verify(
                bytes = "not an ini".toByteArray(),
                family = EcuFamily.FOME,
                expectedSignature = "nope",
                sha256 = "deadbeef",
            ),
        )
        assertTrue(checksumFirst.message.startsWith("Checksum mismatch:"), checksumFirst.message)

        // Parse failure wins over the expected signature and family checks.
        val parseSecond = assertIs<DefinitionVerifyResult.Failed>(
            DefinitionDownloads.verify(
                bytes = "[MegaTune]\nsignature = \"x\"\n".toByteArray(),
                family = EcuFamily.FOME,
                expectedSignature = "nope",
                sha256 = null,
            ),
        )
        assertTrue(
            parseSecond.message.startsWith("The downloaded file is not a valid ECU definition:"),
            parseSecond.message,
        )

        // Expected signature wins over the family check.
        val bytes = ini("rusEFI master.2026.12.16.proteus_f4.3987388026").toByteArray()
        val signatureThird = assertIs<DefinitionVerifyResult.Failed>(
            DefinitionDownloads.verify(
                bytes = bytes,
                family = EcuFamily.FOME,
                expectedSignature = "nope",
                sha256 = null,
            ),
        )
        assertEquals(
            "Signature mismatch: expected \"nope\" but the file " +
                "reports \"rusEFI master.2026.12.16.proteus_f4.3987388026\".",
            signatureThird.message,
        )
    }
}
