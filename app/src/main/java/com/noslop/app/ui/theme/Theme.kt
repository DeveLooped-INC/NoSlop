package com.noslop.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

// NoSlop has one look: this dark scheme. (The project template's light scheme and dynamic-colour
// switch were never used and are gone.)
private val DarkColorScheme = darkColorScheme(
    primary = AccentGreen,
    onPrimary = PrimaryBlack,
    secondary = TextMuted,
    onSecondary = TextLight,
    tertiary = DestructiveRed,
    onTertiary = TextLight,
    background = PrimaryBlack,
    onBackground = TextLight,
    surface = SurfaceDark,
    onSurface = TextLight,
    surfaceVariant = SurfaceDark,
    onSurfaceVariant = TextMuted,
    outline = BorderSubtle
)

@Composable
fun NoSlopTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColorScheme,
        typography = Typography,
        content = content
    )
}
