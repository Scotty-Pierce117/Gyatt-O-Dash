package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The frame-aspect setting's words and input (issues #39, #58): the presets it
 * offers, how a ratio is printed, and what a typed aspect may be.
 */
class FrameAspectTest {

    @Test
    fun `the presets are the four the setting offers, in order`() {
        assertEquals(listOf("19.5:9", "16:9", "4:3", "1:1"), ASPECT_PRESETS.map { it.label })
        assertEquals(19.5 / 9.0, ASPECT_PRESETS[0].aspect, 1e-9)
        assertEquals(16.0 / 9.0, ASPECT_PRESETS[1].aspect, 1e-9)
        assertEquals(4.0 / 3.0, ASPECT_PRESETS[2].aspect, 1e-9)
        assertEquals(1.0, ASPECT_PRESETS[3].aspect, 1e-9)
    }

    @Test
    fun `a ratio is printed as the shape it is`() {
        assertEquals("19.5:9", ratioLabel(19.5 / 9.0))
        assertEquals("16:9", ratioLabel(16.0 / 9.0))
        assertEquals("4:3", ratioLabel(4.0 / 3.0))
        assertEquals("1:1", ratioLabel(1.0))
        // A portrait entry's derived frame names the other way round.
        assertEquals("9:19.5", ratioLabel(9.0 / 19.5))
        // Anything else still reads as a ratio.
        assertEquals("2.390:1", ratioLabel(2.39))
        assertEquals("—", ratioLabel(0.0))
        assertEquals("—", ratioLabel(Double.NaN))
    }

    @Test
    fun `the chip says whether the frame matches or is overridden`() {
        assertEquals("Aspect: match", aspectSummary(null, 2.1667))
        assertEquals("Aspect: 16:9", aspectSummary(16.0 / 9.0, 2.1667))
        // The alternate layout has no Baseline; its default names the ratio.
        assertEquals("Default · 9:19.5", aspectSummary(null, 1.0 / 2.1667, isDocumentLayout = false))
        assertEquals("Aspect: 16:9", aspectSummary(16.0 / 9.0, 1.0 / 2.1667, false))
        // A recorded aspect is rounded: 2.1667 is the reference panel's 19.5:9
        // as a bundle stores it, and it still reads as that shape.
        assertEquals("19.5:9", ratioLabel(2.1667))
    }

    @Test
    fun `custom input takes a ratio or a plain number`() {
        assertEquals(21.0 / 9.0, parseAspect("21:9")!!, 1e-9)
        assertEquals(4.0 / 3.0, parseAspect(" 4 : 3 ")!!, 1e-9)
        assertEquals(2.35, parseAspect("2.35")!!, 1e-9)
        assertEquals(16.0 / 9.0, parseAspect("16/9")!!, 1e-9)
    }

    @Test
    fun `an unusable custom aspect is refused rather than guessed`() {
        for (bad in listOf("", "  ", "abc", "0", "-1", "0:9", "9:0", "16:9:1", "16:", ":1")) {
            assertNull("\"$bad\" is not a frame aspect", parseAspect(bad))
        }
    }
}
