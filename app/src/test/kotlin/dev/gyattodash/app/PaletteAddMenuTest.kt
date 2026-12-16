package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The palette catalogue's + popup (issue #72): it offers exactly the two
 * catalogue entry paths and each routes only to its own flow. The Compose
 * wiring around it (the compact + in the upper-left corner of the catalogue
 * column, the anchored popup) is review-verified.
 */
class PaletteAddMenuTest {

    @Test
    fun `the + popup offers exactly Import ltgauge and Paste gauge JSON`() {
        assertEquals(
            listOf("Import .ltgauge", "Paste gauge JSON"),
            PaletteAddOption.entries.map { it.label },
        )
    }

    @Test
    fun `Import ltgauge routes to the document picker and only it`() {
        var imported = 0
        var pasted = 0
        routePaletteAddOption(
            PaletteAddOption.ImportLtgauge,
            importFile = { imported += 1 },
            pasteJson = { pasted += 1 },
        )
        assertEquals(1, imported)
        assertEquals(0, pasted)
    }

    @Test
    fun `Paste gauge JSON routes to the paste dialog and only it`() {
        var imported = 0
        var pasted = 0
        routePaletteAddOption(
            PaletteAddOption.PasteJson,
            importFile = { imported += 1 },
            pasteJson = { pasted += 1 },
        )
        assertEquals(0, imported)
        assertEquals(1, pasted)
    }
}
