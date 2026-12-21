package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure AI Author home contract (Spec #155, ticket #156): the small plus FAB
 * starts a new chat directly, hides while the keyboard covers it, and leaves
 * bottom clearance so scrollable history rows are not obscured behind it.
 */
class AuthoringHomeFabTest {

    @Test
    fun `author home new chat fab hides while the keyboard is visible`() {
        assertTrue(authoringHomeFabVisible(imeVisible = false))
        assertFalse(authoringHomeFabVisible(imeVisible = true))
    }

    @Test
    fun `author home scrollable history clears the bottom end new chat fab`() {
        // Small FAB (40 dp) + its 16 dp bottom spacing + a 16 dp gap above it.
        assertEquals(72, AUTHORING_HOME_FAB_CLEARANCE_DP)
    }
}
