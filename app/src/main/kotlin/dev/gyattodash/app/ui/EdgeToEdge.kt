package dev.gyattodash.app

import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge

/**
 * Edge-to-edge for every window in the app (overhaul phase 1B).
 *
 * The app is always dark, so both system-bar styles explicitly report "dark
 * mode" instead of using the default `SystemBarStyle.auto` detector, which
 * reads the *system* night mode and would draw dark icons on our dark UI when
 * the phone is in light mode. The status bar is transparent; the navigation
 * bar keeps the platform's dark scrim so three-button navigation stays legible
 * on API 26–29 while gesture navigation is transparent on newer releases.
 */
internal fun ComponentActivity.enableGyattEdgeToEdge() {
    val transparent = android.graphics.Color.TRANSPARENT
    val darkNavigationScrim = android.graphics.Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.auto(
            lightScrim = transparent,
            darkScrim = transparent,
        ) { true },
        navigationBarStyle = SystemBarStyle.auto(
            lightScrim = darkNavigationScrim,
            darkScrim = darkNavigationScrim,
        ) { true },
    )
}

/**
 * Sets the Activity window background to the resolved Gyatt theme background
 * (dynamic dark scheme or the fixed fallback) instead of relying on the
 * launch-only XML fallback. Called before the first Compose frame and again
 * when [dynamicColor] changes in MainActivity.
 */
internal fun ComponentActivity.applyGyattWindowBackground(dynamicColor: Boolean) {
    window.setBackgroundDrawable(
        ColorDrawable(gyattBackgroundArgb(applicationContext, dynamicColor)),
    )
}
