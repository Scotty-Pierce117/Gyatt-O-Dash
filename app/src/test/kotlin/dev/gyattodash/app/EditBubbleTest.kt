package dev.gyattodash.app

import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Edit bubble's geometry (issue #63): the edge magnet's one decision and
 * the fraction a saved spot is stored as. The drag and the glide themselves are
 * Compose wiring that only a device can exercise; this pins the maths they
 * consult, so a release can be reasoned about off the phone.
 */
class EditBubbleTest {

    private val width = 1080f
    private val height = 2400f

    /** The handle's 28 dp radius plus its 8 dp margin, in this surface's px. */
    private val inset = 36f

    private fun magnet(x: Float, y: Float) = magnetTarget(Offset(x, y), width, height, inset)

    @Test
    fun `a release near an edge lands on that edge`() {
        assertEquals("left", Offset(inset, 900f), magnet(40f, 900f))
        assertEquals("right", Offset(width - inset, 700f), magnet(1000f, 700f))
        assertEquals("top", Offset(200f, inset), magnet(200f, 20f))
        assertEquals("bottom", Offset(300f, height - inset), magnet(300f, 2350f))
    }

    @Test
    fun `the other axis keeps its place, clamped to the rail`() {
        // A release near the top-left corner snaps to the left edge and stops
        // at the top margin instead of hanging half off the screen.
        assertEquals(Offset(inset, inset), magnet(10f, 10f))
        // Near the bottom-right it is the right edge and the bottom margin.
        assertEquals(Offset(width - inset, height - inset), magnet(1070f, 2390f))
    }

    @Test
    fun `a release in the exact middle is deterministic`() {
        // All four distances are equal; the tie rule is left first, so the
        // answer never depends on floating-point or device order.
        val target = magnet(width / 2f, height / 2f)
        assertEquals(inset, target.x, 0f)
        assertEquals(height / 2f, target.y, 0f)
    }

    @Test
    fun `every release lands on one of the four edges`() {
        for (x in listOf(0f, 120f, 540f, 900f, 1080f)) {
            for (y in listOf(0f, 300f, 1200f, 2100f, 2400f)) {
                val target = magnet(x, y)
                val onEdge = target.x == inset ||
                    target.x == width - inset ||
                    target.y == inset ||
                    target.y == height - inset
                assertTrue("($x, $y) landed at $target, not on an edge", onEdge)
                assertTrue(target.x in inset..(width - inset))
                assertTrue(target.y in inset..(height - inset))
            }
        }
    }

    @Test
    fun `the saved spot is the fraction of the rail, so a restore is exact`() {
        val resting = Offset(width - inset, 1200f)
        val spot = spotOf(resting, width, height, inset)
        assertEquals(BubbleSpot(1f, 0.5f), spot)
        assertEquals(resting, bubbleCentre(spot, width, height, inset))
    }

    @Test
    fun `a spot keeps its place on a different surface`() {
        // A rotation or a recreation restores the same corner and the same
        // fraction down the rail, not the old pixels.
        val spot = spotOf(Offset(width - inset, 1200f), width, height, inset)
        val elsewhere = bubbleCentre(spot, 720f, 1600f, inset)
        assertEquals(720f - inset, elsewhere.x, 0f)
        assertEquals(inset + (1600f - 2f * inset) * 0.5f, elsewhere.y, 0f)
    }

    @Test
    fun `a magnet target round-trips through its spot`() {
        val target = magnet(35f, 2200f)
        val restored = bubbleCentre(
            spotOf(target, width, height, inset),
            width,
            height,
            inset,
        )
        assertEquals(target.x, restored.x, 0.01f)
        assertEquals(target.y, restored.y, 0.01f)
    }

    @Test
    fun `the session's saved spot restores the same place`() {
        val spot = BubbleSpot(0.25f, 0.8f)
        val saved = with(BubbleSpot.Saver) { SaverScope { true }.save(spot) }
        assertNotNull("the spot must be saveable as it stands", saved)
        assertEquals(spot, BubbleSpot.Saver.restore(checkNotNull(saved)))
    }

    @Test
    fun `the default spot rests against the right edge`() {
        val centre = bubbleCentre(BubbleSpot.DEFAULT, width, height, inset)
        assertEquals(width - inset, centre.x, 0f)
        assertTrue(centre.y > inset && centre.y < height - inset)
    }

    @Test
    fun `the default spot is clear of the readout chip and mid-height corner handles`() {
        val centre = bubbleCentre(BubbleSpot.DEFAULT, width, height, inset)
        // Low on the rail: far below the top-centre readout chip and the
        // right-edge mid-height corner-handle band around y = 0.55.
        assertTrue("default y must sit in the lower rail", BubbleSpot.DEFAULT.y > 0.75f)
        assertTrue(centre.y > height * 0.75f)
        // Still on the right edge magnet rail.
        assertEquals(width - inset, centre.x, 0f)
    }

    @Test
    fun `a surface too small for both margins still answers with its middle`() {
        val target = magnetTarget(Offset(5f, 5f), 40f, 40f, 36f)
        assertEquals(20f, target.x, 0f)
        assertEquals(20f, target.y, 0f)
        assertEquals(Offset(20f, 20f), bubbleCentre(BubbleSpot(0f, 1f), 40f, 40f, 36f))
    }

    // -- the + popup (issue #72) ----------------------------------------------

    @Test
    fun `the + popup offers exactly Browse catalogue and Write with AI`() {
        assertEquals(
            listOf("Browse catalogue", "Write with AI"),
            AddGaugeOption.entries.map { it.label },
        )
    }

    @Test
    fun `Browse catalogue routes to the palette window and only it`() {
        var browsed = 0
        var authored = 0
        routeAddGaugeOption(
            AddGaugeOption.BrowseCatalogue,
            browseCatalogue = { browsed += 1 },
            writeWithAi = { authored += 1 },
        )
        assertEquals(1, browsed)
        assertEquals(0, authored)
    }

    @Test
    fun `Write with AI routes to the authoring conversation and only it`() {
        var browsed = 0
        var authored = 0
        routeAddGaugeOption(
            AddGaugeOption.WriteWithAi,
            browseCatalogue = { browsed += 1 },
            writeWithAi = { authored += 1 },
        )
        assertEquals(0, browsed)
        assertEquals(1, authored)
    }
}
