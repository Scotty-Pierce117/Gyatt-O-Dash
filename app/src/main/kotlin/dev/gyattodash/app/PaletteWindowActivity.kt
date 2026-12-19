package dev.gyattodash.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import dev.gyattodash.decoder.PaletteExpansion

/**
 * The **palette window** (issue #71, ADR 0006; issue #115): the add-gauge
 * interface as a dedicated Activity, not a sheet over the edit overlay. Its
 * landscape split carries the catalogue on the left (~40%) and the live
 * preview pane with Edit / Place on the right (~60%); in portrait it stacks
 * the preview pane above the scrolling catalogue. Back is the only exit: no
 * top-bar chrome and no Done button.
 *
 * The window's own preview pane shares the `preview.html` / `preview.js`
 * WebView mount ([PreviewGaugeSurface]) with the in-app authoring accept
 * window ([PreviewActivity]). Placement goes through [PalettePlacement] to the
 * dashboard's existing add-through-session path, and the window stays open
 * with its expansion state intact for the next add.
 *
 * Activity-level window enter/exit transitions are intentionally skipped here
 * to avoid WebView first-paint/edge-to-edge inset flicker and window-transition
 * risk; a clear follow-up candidate is a shared window transition once the
 * preview surface has reported its first paint.
 */
class PaletteWindowActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableGyattEdgeToEdge()
        val store = LibraryStore(applicationContext)
        val settings = SettingsStore(applicationContext).load()
        val dynamicColor = settings.dynamicColor
        applyGyattWindowBackground(dynamicColor)
        setContent {
            GyattTheme(dynamicColor = dynamicColor) {
                PaletteWindowScreen(
                    store = store,
                    expansion = PaletteWindowSession.expansion,
                    activeDefinitionId = settings.activeDefinitionId,
                    warningsEnabled = settings.unmappedWarningsEnabled,
                )
            }
        }
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, PaletteWindowActivity::class.java)
    }
}

/**
 * The palette window's process-lifetime expansion memory: memory only, never
 * written to disk, so closing and reopening the window during the app session
 * remembers which sections were open, while a fresh app start returns every
 * section to collapsed (issue #71).
 */
internal object PaletteWindowSession {
    val expansion = PaletteExpansion()
}
