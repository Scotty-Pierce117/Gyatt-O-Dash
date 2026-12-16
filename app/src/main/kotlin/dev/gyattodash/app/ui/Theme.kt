package dev.gyattodash.app

import android.content.Context
import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The fixed dark scheme. Material You / dynamic colour is on unless the user
 * turns it off in the settings screen; this is the fallback the dash keeps when
 * it is off, and the only scheme on devices too old to offer system colours.
 *
 * The tonal roles are enumerated rather than derived so surfaces, outlines and
 * containers read as current Material 3 instead of legacy two-tone dark.
 */
private val FixedDarkScheme = darkColorScheme(
    primary = Color(0xFF8BFFB9),
    onPrimary = Color(0xFF00210F),
    primaryContainer = Color(0xFF0F3D24),
    onPrimaryContainer = Color(0xFFB8FFD0),

    secondary = Color(0xFFB6CCB9),
    onSecondary = Color(0xFF213528),
    secondaryContainer = Color(0xFF32483A),
    onSecondaryContainer = Color(0xFFD2E8D5),

    tertiary = Color(0xFFFFD180),
    onTertiary = Color(0xFF3E2E00),
    tertiaryContainer = Color(0xFF5A4300),
    onTertiaryContainer = Color(0xFFFFDF9E),

    background = Color(0xFF0B0F0C),
    onBackground = Color(0xFFE0E8E1),

    surface = Color(0xFF0F1410),
    onSurface = Color(0xFFE0E8E1),
    surfaceVariant = Color(0xFF3F4942),
    onSurfaceVariant = Color(0xFFBFC9C1),
    surfaceTint = Color(0xFF8BFFB9),

    surfaceDim = Color(0xFF0B0F0C),
    surfaceBright = Color(0xFF353B36),
    surfaceContainerLowest = Color(0xFF060907),
    surfaceContainerLow = Color(0xFF131814),
    surfaceContainer = Color(0xFF171C18),
    surfaceContainerHigh = Color(0xFF212722),
    surfaceContainerHighest = Color(0xFF2C322D),

    inverseSurface = Color(0xFFE0E8E1),
    inverseOnSurface = Color(0xFF2C322D),
    inversePrimary = Color(0xFF1F6B40),

    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),

    outline = Color(0xFF8A938C),
    outlineVariant = Color(0xFF3F4942),
    scrim = Color(0xFF000000),
)

/**
 * Material 3 shape tokens for the Google-style shell: Gmail-like list sheets,
 * tonal cards and pill buttons read from the same rounded scale instead of
 * each screen inventing corner radii.
 */
private val GyattShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * Material 3 typography with the display/headline/title scale kept for page
 * headings (dashboards, settings, AI authoring) and a slightly tighter body
 * scale for compact list rows.
 */
private val GyattTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 36.sp,
        letterSpacing = 0.sp,
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        letterSpacing = 0.sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.15.sp,
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.5.sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.25.sp,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
)

/**
 * The resolved Material 3 scheme for a window: Material You's dark colours
 * when [dynamicColor] is on and the platform supports it, else the fixed dark
 * scheme. Shared by [GyattTheme] and the runtime window-background setup so a
 * launch, preview or staged reveal never flashes a mismatched hard-coded dark.
 */
internal fun gyattColorScheme(context: Context, dynamicColor: Boolean): ColorScheme =
    if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        dynamicDarkColorScheme(context)
    } else {
        FixedDarkScheme
    }

/** The resolved background token as an ARGB int for window/WebView setup. */
internal fun gyattBackgroundArgb(context: Context, dynamicColor: Boolean): Int =
    gyattColorScheme(context, dynamicColor).background.toArgb()

/**
 * The dash theme. With [dynamicColor] on and the system able to supply colours,
 * the M3 scheme comes from Material You; it is always the *dark* one, because
 * a car dash has one mode. Otherwise the fixed dark scheme above applies.
 * [dynamicColor] matches the settings' default; the app always passes the
 * stored value explicitly.
 */
@Composable
fun GyattTheme(dynamicColor: Boolean = true, content: @Composable () -> Unit) {
    val context = LocalContext.current
    MaterialTheme(
        colorScheme = gyattColorScheme(context, dynamicColor),
        shapes = GyattShapes,
        typography = GyattTypography,
        content = content,
    )
}
