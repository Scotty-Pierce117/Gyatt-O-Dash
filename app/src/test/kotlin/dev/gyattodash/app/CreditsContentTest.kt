package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Credits popup's researched tribute and clickable sources (spec #155).
 * The facts and the six URLs come from the shared research note; these pins
 * keep the dialog copy from drifting into unverified personal claims.
 */
class CreditsContentTest {

    @Test
    fun `credits popup carries the fan-made tribute and three accurate cluster credits`() {
        assertEquals("Credits", CreditsContent.title)
        assertTrue(CreditsContent.intro.contains("fan-made tribute", ignoreCase = true))
        assertEquals(3, CreditsContent.entries.size)

        val z31 = CreditsContent.entries.first { it.heading.contains("300ZX Z31") }
        assertTrue(z31.heading.contains("1984"))
        assertTrue(z31.body.contains("Nissan's design and engineering teams"))
        assertTrue(z31.body.contains("could not verify", ignoreCase = true))
        assertFalse(z31.body.contains("Stanley", ignoreCase = true))
        assertFalse(z31.body.contains("NEC", ignoreCase = true))
        assertFalse(z31.body.contains("Futaba", ignoreCase = true))

        val fd = CreditsContent.entries.first { it.heading.contains("RX-7 FD") }
        assertTrue(fd.body.contains("factory FD cluster was analog", ignoreCase = true))
        assertTrue(fd.body.contains("large central tachometer", ignoreCase = true))
        assertTrue(fd.body.contains("Yasushi Nakamuta"))
        assertTrue(fd.body.contains("exterior and interior design"))
        assertTrue(fd.body.contains("Yoichi Sato"))
        assertTrue(fd.body.contains("chief designer"))
        assertTrue(fd.body.contains("no separate credit for the gauge faces", ignoreCase = true))
        assertFalse("the FD had no factory digital dash", fd.body.contains("digital", ignoreCase = true))

        val s2000 = CreditsContent.entries.first { it.heading.contains("S2000 AP1") }
        assertTrue(s2000.heading.contains("AP2"))
        assertTrue(s2000.body.contains("Formula 1-inspired", ignoreCase = true))
        assertTrue(s2000.body.contains("Shigeru Uehara"))
        assertTrue(s2000.body.contains("chief engineer", ignoreCase = true))
        assertTrue(s2000.body.contains("Yoshinori Asahi"))
        assertTrue(s2000.body.contains("interior development led", ignoreCase = true))
        assertTrue(s2000.body.contains("Daisuke Sawai"))
        assertTrue(s2000.body.contains("exterior design", ignoreCase = true))
        assertFalse("no claim the named people drew the gauge faces", s2000.body.contains("designed the cluster", ignoreCase = true))
        assertFalse(s2000.body.contains("Senna", ignoreCase = true))
        assertFalse(s2000.body.contains("MP4/6", ignoreCase = true))

        assertTrue(
            CreditsContent.closing.contains("designers, engineers, artists and craftspeople"),
        )
    }

    @Test
    fun `credits popup lists the six researched source links with accessible labels`() {
        assertEquals(
            listOf(
                "https://global.nissannews.com/en/releases/z-special-edition-anniversary-models-a-look-back",
                "https://newsroom.mazda.com/apis/download?asset_id=9196&lang_kbn=en",
                "https://newsroom.mazda.com/en/publicity/release/1998/9812/981215be.html",
                "https://hondanews.com/en-US/releases/release-93eda47264d90c039ec7f8004c34c4ab-2004-honda-s2000-interior",
                "https://hondanews.eu/eu/en/cars/media/pressreleases/34329/honda-s2000-99",
                "https://www.mikipress.com/wp/wp-content/uploads/2025/03/832.pdf",
            ),
            CreditsContent.sources.map { it.url },
        )
        assertEquals(CreditsContent.sources.size, CreditsContent.sources.map { it.url }.distinct().size)
        for (source in CreditsContent.sources) {
            assertTrue("source label names its publisher", source.label.length > 12)
            assertTrue("source links open a secure page", source.url.startsWith("https://"))
        }
        assertTrue(CreditsContent.sources[0].label.contains("Nissan Global Newsroom"))
        assertTrue(CreditsContent.sources[1].label.contains("Mazda Design Workshop 2010"))
        assertTrue(CreditsContent.sources[2].label.contains("280 PS Rotary Engine"))
        assertTrue(CreditsContent.sources[3].label.contains("2004 Honda S2000"))
        assertTrue(CreditsContent.sources[4].label.contains("Honda S2000 99"))
        assertTrue(CreditsContent.sources[5].label.contains("Miki Press"))
    }
}
