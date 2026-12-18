package dev.gyattodash.decoder

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The pure-JVM firmware-package reader and candidate auto-selection rules
 * (issue #110): bounded streaming reads of user-picked `.zip` bytes, friendly
 * failures, and never guessing on ambiguous matches.
 */
class FirmwarePackageTest {

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun zipOfText(vararg entries: Pair<String, String>): ByteArray =
        zipOf(*entries.map { (name, text) -> name to text.toByteArray(Charsets.UTF_8) }.toTypedArray())

    private fun ini(signature: String): String = """
        [MegaTune]
            signature = "$signature"

        [OutputChannels]
            ochBlockSize = 8
            rpm = scalar, U16, 0, "RPM", 1, 0
    """.trimIndent()

    private fun scanOk(bytes: ByteArray, limits: PackageLimits = PackageLimits()): List<PackageIniCandidate> {
        val result = FirmwarePackage.scan(bytes, limits)
        return assertIs<PackageScanResult.Ok>(result, "expected scan Ok, got $result").candidates
    }

    private fun scanFailed(bytes: ByteArray, limits: PackageLimits = PackageLimits()): String {
        val result = FirmwarePackage.scan(bytes, limits)
        return assertIs<PackageScanResult.Failed>(result, "expected scan Failed, got $result").message
    }

    private fun candidate(
        entryPath: String,
        signature: String? = null,
        error: String? = null,
    ): PackageIniCandidate = PackageIniCandidate(
        entryPath = entryPath,
        fileName = entryPath.substringAfterLast('/').substringAfterLast('\\'),
        signature = signature,
        family = signature?.let(DefinitionMatching::detectFamily),
        error = error,
    )

    @Test
    fun `zip detection requires non-empty bytes starting with the PK magic`() {
        assertTrue(FirmwarePackage.looksLikeZip(zipOfText("a.txt" to "x")))
        assertTrue(FirmwarePackage.looksLikeZip(byteArrayOf(0x50, 0x4B)))
        assertFalse(FirmwarePackage.looksLikeZip(ByteArray(0)))
        assertFalse(FirmwarePackage.looksLikeZip(byteArrayOf(0x50)))
        assertFalse(FirmwarePackage.looksLikeZip("not a zip".toByteArray()))
    }

    @Test
    fun `scan lists nested ini entries in zip order and ignores non-ini and resource forks`() {
        val zip = zipOfText(
            "docs/readme.txt" to "not a definition",
            "firmware/MS3/MS3.INI" to ini("MS3 Format 0601.16P"),
            "firmware/ms2.ini" to ini("MS2Extra 3.4.4"),
            "__MACOSX/firmware/._ms3.ini" to ini("MS3 Format 0601.16P"),
            "firmware/._ms3.ini" to ini("MS3 Format 0601.16P"),
            "__MACOSX/firmware/ms3.ini" to ini("MS3 Format 0601.16P"),
            "firmware/no-sig.ini" to "[MegaTune]\n; no signature here\n",
            "firmware/notes.txt" to "ignored",
        )

        val candidates = scanOk(zip)

        assertEquals(
            listOf("firmware/MS3/MS3.INI", "firmware/ms2.ini", "firmware/no-sig.ini"),
            candidates.map { it.entryPath },
        )
        assertEquals(
            listOf("MS3.INI", "ms2.ini", "no-sig.ini"),
            candidates.map { it.fileName },
        )

        val ms3 = candidates[0]
        assertEquals("MS3 Format 0601.16P", ms3.signature)
        assertEquals(EcuFamily.MS3, ms3.family)
        assertNull(ms3.error)

        val ms2 = candidates[1]
        assertEquals("MS2Extra 3.4.4", ms2.signature)
        assertEquals(EcuFamily.MS2, ms2.family)
        assertNull(ms2.error)

        val missing = candidates[2]
        assertNull(missing.signature)
        assertNull(missing.family)
        assertEquals("No [MegaTune] signature line.", missing.error)
    }

    @Test
    fun `scan trims signatures, handles backslash basenames and unknown signatures`() {
        val zip = zipOfText(
            "weird\\dir\\thing.ini" to "[MegaTune]\n signature = \"  MS3 Format 0601.16P  \"\n",
            "blank.ini" to "[MegaTune]\n signature = \"   \"\n",
            "custom.ini" to "[MegaTune]\n signature = \"CustomECU 1.0\"\n",
        )

        val candidates = scanOk(zip)

        assertEquals(listOf("thing.ini", "blank.ini", "custom.ini"), candidates.map { it.fileName })
        assertEquals("MS3 Format 0601.16P", candidates[0].signature)
        assertEquals(EcuFamily.MS3, candidates[0].family)
        assertNull(candidates[0].error)

        assertNull(candidates[1].signature)
        assertNull(candidates[1].family)
        assertEquals("No [MegaTune] signature line.", candidates[1].error)

        assertEquals("CustomECU 1.0", candidates[2].signature)
        assertNull(candidates[2].family)
        assertNull(candidates[2].error)
    }

    @Test
    fun `readIni returns the exact decoded text of an entry`() {
        val text = ini("MS3 Format 0601.16P")
        val latin = "[MegaTune]\nsignature = \"speeduino 202501\"\n; 40\u00b0C\n"
        val zip = zipOf(
            "pkg/ms3.ini" to text.toByteArray(Charsets.UTF_8),
            "pkg/latin.ini" to latin.toByteArray(Charsets.ISO_8859_1),
            "pkg/readme.txt" to "ignored".toByteArray(),
        )

        val ok = assertIs<PackageReadResult.Ok>(FirmwarePackage.readIni(zip, "pkg/ms3.ini"))
        assertEquals(text, ok.text)

        val decoded = assertIs<PackageReadResult.Ok>(FirmwarePackage.readIni(zip, "pkg/latin.ini"))
        assertTrue(decoded.text.contains("40\u00b0C"), decoded.text)

        val missing = assertIs<PackageReadResult.Failed>(
            FirmwarePackage.readIni(zip, "pkg/missing.ini"),
        )
        assertTrue(missing.message.contains("does not contain"), missing.message)

        val wrongPath = assertIs<PackageReadResult.Failed>(
            FirmwarePackage.readIni(zip, "ms3.ini"),
        )
        assertTrue(wrongPath.message.contains("does not contain"), wrongPath.message)
    }

    @Test
    fun `readIni applies archive, per-ini and corrupt checks`() {
        val text = ini("MS3 Format 0601.16P")
        val zip = zipOfText("pkg/ms3.ini" to text)

        val tooLargeArchive = assertIs<PackageReadResult.Failed>(
            FirmwarePackage.readIni(zip, "pkg/ms3.ini", PackageLimits(maxArchiveBytes = zip.size - 1)),
        )
        assertTrue(tooLargeArchive.message.contains("too large"), tooLargeArchive.message)

        val tooLargeIni = assertIs<PackageReadResult.Failed>(
            FirmwarePackage.readIni(zip, "pkg/ms3.ini", PackageLimits(maxIniBytes = 8)),
        )
        assertTrue(tooLargeIni.message.contains("too large"), tooLargeIni.message)

        val notZip = assertIs<PackageReadResult.Failed>(
            FirmwarePackage.readIni("not a zip".toByteArray(), "pkg/ms3.ini"),
        )
        assertTrue(notZip.message.contains("ZIP", ignoreCase = true), notZip.message)

        val corrupt = assertIs<PackageReadResult.Failed>(
            FirmwarePackage.readIni(
                byteArrayOf(0x50, 0x4B, 0x03, 0x04) + "garbage".toByteArray(),
                "pkg/ms3.ini",
            ),
        )
        assertTrue(corrupt.message.contains("corrupt", ignoreCase = true), corrupt.message)
    }

    @Test
    fun `scan rejects empty, non-zip, no-ini and corrupt archives with friendly messages`() {
        assertTrue(scanFailed(ByteArray(0)).contains("empty", ignoreCase = true))

        val nonZip = scanFailed("this is not a zip".toByteArray())
        assertTrue(nonZip.contains("not a ZIP", ignoreCase = true), nonZip)

        val noIni = scanFailed(zipOfText("docs/readme.txt" to "hello", "firmware.bin" to "bytes"))
        assertTrue(noIni.contains("no .ini", ignoreCase = true), noIni)

        val corrupt = scanFailed(
            byteArrayOf(0x50, 0x4B, 0x03, 0x04) + "garbage after the local header".toByteArray(),
        )
        assertTrue(corrupt.contains("corrupt", ignoreCase = true), corrupt)
    }

    @Test
    fun `scan detects encrypted zip entries`() {
        val message = scanFailed(encryptedZipBytes())
        assertTrue(message.contains("encrypted", ignoreCase = true), message)
    }

    private fun encryptedZipBytes(): ByteArray {
        val name = "secret.ini"
        val header = ByteBuffer.allocate(30 + name.length).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(0x04034b50) // local file header signature
        header.putShort(20) // version needed
        header.putShort(1) // general purpose bit flag: encrypted
        header.putShort(0) // stored
        header.putShort(0) // time
        header.putShort(0) // date
        header.putInt(0) // crc
        header.putInt(0) // compressed size
        header.putInt(0) // uncompressed size
        header.putShort(name.length.toShort())
        header.putShort(0) // extra length
        header.put(name.toByteArray(Charsets.US_ASCII))
        return header.array()
    }

    @Test
    fun `scan enforces archive, per-ini, candidate and total-uncompressed limits`() {
        val text = ini("MS3 Format 0601.16P")
        val zip = zipOfText("firmware/ms3.ini" to text)

        val archiveTooLarge = scanFailed(zip, PackageLimits(maxArchiveBytes = zip.size - 1))
        assertTrue(archiveTooLarge.contains("too large", ignoreCase = true), archiveTooLarge)
        assertTrue(archiveTooLarge.contains("${zip.size}"), archiveTooLarge)

        val iniTooLarge = scanFailed(zip, PackageLimits(maxIniBytes = 8))
        assertTrue(iniTooLarge.contains("too large", ignoreCase = true), iniTooLarge)

        val manyIni = zipOfText(
            "a.ini" to "[MegaTune]\nsignature = \"speeduino 1\"\n",
            "b.ini" to "[MegaTune]\nsignature = \"speeduino 2\"\n",
            "c.ini" to "[MegaTune]\nsignature = \"speeduino 3\"\n",
        )
        val tooMany = scanFailed(manyIni, PackageLimits(maxCandidates = 2))
        assertTrue(tooMany.contains("more than 2 .ini", ignoreCase = true), tooMany)

        val bomb = zipOfText(
            "firmware/ms3.ini" to "x".repeat(15),
            "firmware/notes.txt" to "y".repeat(15),
        )
        val tooBig = scanFailed(
            bomb,
            PackageLimits(maxTotalUncompressedBytes = 20L),
        )
        assertTrue(tooBig.contains("expands", ignoreCase = true), tooBig)
        assertTrue(tooBig.contains("20"), tooBig)
    }

    @Test
    fun `autoSelect guided mode requires a unique expected filename and ignores connected signature`() {
        val candidates = listOf(
            candidate("firmware/ms3pro.ini", "MS3 Format 0601.16P"),
            candidate("firmware/MS3.INI", "MS3 Format 0569.00P"),
        )

        assertEquals(
            "firmware/MS3.INI",
            PackageSelection.autoSelect(
                candidates,
                expectedIniNames = listOf("ms3.ini"),
                connectedSignature = "MS3 Format 0601.16P",
            ),
        )

        assertEquals(
            "firmware/ms3pro.ini",
            PackageSelection.autoSelect(
                listOf(candidate("firmware/ms3pro.ini", "MS3 Format 0601.16P")),
                expectedIniNames = listOf("MS3PRO.INI"),
            ),
        )

        val missing = listOf(
            candidate("firmware/ms3.ini", "MS3 Format 0569.00P"),
            candidate("firmware/other.ini", "MS3 Format 0601.16P"),
        )
        assertNull(
            PackageSelection.autoSelect(
                missing,
                expectedIniNames = listOf("ms3pro.ini"),
                connectedSignature = "MS3 Format 0601.16P",
            ),
        )
    }

    @Test
    fun `autoSelect guided mode never auto-picks an unreadable expected entry`() {
        val expectedButBroken = listOf(
            candidate("firmware/ms3.ini", null, error = "No [MegaTune] signature line."),
            candidate("firmware/ms3pro.ini", "MS3 Format 0601.16P"),
        )
        assertNull(
            PackageSelection.autoSelect(expectedButBroken, expectedIniNames = listOf("ms3.ini")),
        )
    }

    @Test
    fun `autoSelect guided mode returns null on ambiguous filename matches`() {
        val duplicates = listOf(
            candidate("one/ms3.ini", "MS3 Format 0601.16P"),
            candidate("two/ms3.ini", "MS3 Format 0601.16P"),
        )
        assertNull(PackageSelection.autoSelect(duplicates, expectedIniNames = listOf("ms3.ini")))

        val bothExpected = listOf(
            candidate("mspnp2.ini", "MS2Extra 3.4.4"),
            candidate("ms2pnp.ini", "MS2Extra 3.4.4"),
        )
        assertNull(
            PackageSelection.autoSelect(bothExpected, expectedIniNames = listOf("mspnp2.ini", "ms2pnp.ini")),
        )
    }

    @Test
    fun `autoSelect storage shortcut uses a unique connected-signature match only`() {
        val candidates = listOf(
            candidate("a.ini", "MS3 Format 0569.00P"),
            candidate("b.ini", "MS3 Format 0601.16P"),
            candidate("c.ini", null, error = "No [MegaTune] signature line."),
        )

        assertEquals(
            "b.ini",
            PackageSelection.autoSelect(
                candidates,
                expectedIniNames = emptyList(),
                connectedSignature = "MS3 Format 0601.16P",
            ),
        )
        assertEquals(
            "b.ini",
            PackageSelection.autoSelect(
                candidates,
                expectedIniNames = emptyList(),
                connectedSignature = "  ms3 format 0601.16p ",
            ),
        )

        val tie = listOf(
            candidate("a.ini", "MS3 Format 0601.16P"),
            candidate("b.ini", "MS3 Format 0601.16P"),
        )
        assertNull(
            PackageSelection.autoSelect(
                tie,
                expectedIniNames = emptyList(),
                connectedSignature = "MS3 Format 0601.16P",
            ),
        )

        assertNull(
            PackageSelection.autoSelect(
                candidates,
                expectedIniNames = emptyList(),
                connectedSignature = "MS3 Format 9999.99P",
            ),
        )
        assertNull(
            PackageSelection.autoSelect(candidates, expectedIniNames = emptyList(), connectedSignature = null),
        )
        assertNull(
            PackageSelection.autoSelect(candidates, expectedIniNames = emptyList(), connectedSignature = "   "),
        )
        assertNull(
            PackageSelection.autoSelect(
                emptyList(),
                expectedIniNames = emptyList(),
                connectedSignature = "MS3 Format 0601.16P",
            ),
        )
    }
}
