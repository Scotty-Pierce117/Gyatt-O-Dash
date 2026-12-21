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
    fun `fab clearances keep content and snackbars above the small plus fab`() {
        // Worked from Material's small FAB (40 dp) plus the 16 dp edge margin:
        // 16 dp content gap = 72 dp; 28 dp snackbar gap = 84 dp.
        assertEquals(72, AUTHORING_HOME_FAB_CLEARANCE_DP)
        assertEquals(84, HOME_SNACKBAR_FAB_CLEARANCE_DP)
        assertEquals(
            AUTHORING_HOME_FAB_CLEARANCE_DP,
            SMALL_FAB_SIZE_DP + FAB_BOTTOM_MARGIN_DP + FAB_CONTENT_GAP_DP,
        )
        assertTrue(HOME_SNACKBAR_FAB_CLEARANCE_DP > AUTHORING_HOME_FAB_CLEARANCE_DP)
    }
}
