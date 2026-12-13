package dev.gyattodash.decoder

import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * Every persisted file lands through [writeAtomically]: a temp file in the
 * same directory, then a rename. The point is that an interrupted write can
 * never leave a half-written document where the last good one was.
 */
class AtomicWriteTest {

    @TempDir
    lateinit var tmp: File

    private fun target(name: String = "dash.json"): File = File(tmp, name)

    @Test
    fun `a new file lands whole and leaves no temp behind`() {
        val file = target()

        writeAtomically(file, """{"name":"Mine"}""")

        assertEquals("""{"name":"Mine"}""", file.readText())
        assertEquals(listOf("dash.json"), tmp.list()!!.toList())
    }

    @Test
    fun `an existing file is replaced, not appended to`() {
        val file = target()
        writeAtomically(file, "old contents")
        writeAtomically(file, "new")

        assertEquals("new", file.readText())
        assertFalse(File(tmp, "dash.json.tmp").exists())
    }

    @Test
    fun `the byte form keeps the imported bytes verbatim`() {
        val file = target("id.baseline.gdash")
        // Not valid UTF-8: a Baseline must not take a charset round trip.
        val bytes = byteArrayOf(0x00, 0x7f, 0xFF.toByte(), 0x80.toByte(), 0x0a)

        writeAtomically(file, bytes)

        assertTrue(file.readBytes().contentEquals(bytes))
    }

    @Test
    fun `parent directories are created`() {
        val file = File(tmp, "dashboards/id/dash.json")

        writeAtomically(file, "{}")

        assertEquals("{}", file.readText())
    }

    @Test
    fun `a failed write leaves the old file exactly as it was`() {
        val file = target()
        writeAtomically(file, "the good copy")
        // The temp path is occupied by a directory: the new bytes cannot be
        // staged, so the write fails before anything touches the target.
        assertTrue(File(tmp, "dash.json.tmp").mkdirs())

        assertFailsWith<IOException> { writeAtomically(file, "never lands") }

        assertEquals("the good copy", file.readText())
    }
}
