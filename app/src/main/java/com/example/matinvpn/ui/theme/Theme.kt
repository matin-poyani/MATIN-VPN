package com.example.matinvpn.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF63D8BD),
    onPrimary = Color(0xFF00382F),
    secondary = Color(0xFFB4CFC9),
    tertiary = Color(0xFFFFB68D),
    background = Color(0xFF0B1220),
    surface = Color(0xFF111C2E),
    surfaceContainerLow = Color(0xFF152238),
    surfaceContainerHigh = Color(0xFF1B2A40),
    onSurface = Color(0xFFE3EAF4),
    onSurfaceVariant = Color(0xFFA8B5C8),
    secondaryContainer = Color(0xFF20483F),
    onSecondaryContainer = Color(0xFFB9F2E3)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF087F70),
    onPrimary = Color.White,
    secondary = Color(0xFF456C65),
    tertiary = Color(0xFF99552A),
    background = Color(0xFFF3F7F8),
    surface = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEBF2F1),
    surfaceContainerHigh = Color(0xFFE0ECEA),
    onSurface = Color(0xFF142522),
    onSurfaceVariant = Color(0xFF536662),
    secondaryContainer = Color(0xFFD8EEE8),
    onSecondaryContainer = Color(0xFF123D34)
)

@Composable
/** Applies the application's Material theme while honoring the user's system theme preference. */
fun MATINVPNTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Dynamic color is available on Android 12+
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}