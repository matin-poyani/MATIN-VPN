package com.example.matinvpn.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val AppShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp)
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF63E6BE),
    onPrimary = Color(0xFF062C27),
    secondary = Color(0xFF9FB8C7),
    tertiary = Color(0xFFB7A1FF),
    background = Color(0xFF080D18),
    surface = Color(0xFF101827),
    surfaceContainerLow = Color(0xFF121D2C),
    surfaceContainerHigh = Color(0xFF1A2738),
    onSurface = Color(0xFFF0F5FA),
    onSurfaceVariant = Color(0xFFA2B1C2),
    secondaryContainer = Color(0xFF153D37),
    onSecondaryContainer = Color(0xFFC5F8E9),
    error = Color(0xFFFF6B78),
    outline = Color(0xFF344358)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF087F68),
    onPrimary = Color.White,
    secondary = Color(0xFF426477),
    tertiary = Color(0xFF6950B5),
    background = Color(0xFFF5F8FC),
    surface = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEDF2F7),
    surfaceContainerHigh = Color(0xFFE3EAF2),
    onSurface = Color(0xFF101C2A),
    onSurfaceVariant = Color(0xFF526274),
    secondaryContainer = Color(0xFFDDF5ED),
    onSecondaryContainer = Color(0xFF123B32),
    error = Color(0xFFBA1A31),
    outline = Color(0xFFD2DBE5)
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
        shapes = AppShapes,
        content = content
    )
}