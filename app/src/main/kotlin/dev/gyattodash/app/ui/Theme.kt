package dev.gyattodash.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * The fixed dark scheme. Material You / dynamic colour is deliberately absent:
 * it lands with the settings build as an opt-in.
 *
 * The tonal roles are enumerated rather than derived so surfaces, outlines and
 * containers read as current Material 3 instead of legacy two-tone dark.
 */
@Composable
fun GyattTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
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
        ),
        content = content,
    )
}
