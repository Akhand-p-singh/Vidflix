package com.vidflix.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Violet = Color(0xFF8B3DFF)
val Lilac = Color(0xFFB57BFF)
val Magenta = Color(0xFFE04DFF)
val Night = Color(0xFF120A24)
val Card = Color(0xFF1E1338)
val CardHigh = Color(0xFF2A1E48)
val Muted = Color(0xFFA49BB8)

private val DarkColors = darkColorScheme(
    primary = Violet,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF3A1F7A),
    onPrimaryContainer = Color(0xFFF5F2FF),
    secondary = Lilac,
    onSecondary = Night,
    secondaryContainer = Color(0xFF3A1F7A),
    onSecondaryContainer = Color(0xFFF5F2FF),
    tertiary = Magenta,
    background = Night,
    onBackground = Color(0xFFF5F2FF),
    surface = Night,
    onSurface = Color(0xFFF5F2FF),
    surfaceVariant = Card,
    onSurfaceVariant = Muted,
    surfaceContainerLowest = Night,
    surfaceContainerLow = Card,
    surfaceContainer = Card,
    surfaceContainerHigh = CardHigh,
    surfaceContainerHighest = CardHigh,
    outline = Color(0xFF5A4A80),
    outlineVariant = CardHigh
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF7B2FF7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEDE3FF),
    onPrimaryContainer = Color(0xFF2A1450),
    secondary = Violet,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEDE3FF),
    onSecondaryContainer = Color(0xFF2A1450),
    tertiary = Color(0xFFC026D3),
    background = Color(0xFFF6F3FC),
    onBackground = Color(0xFF1A1030),
    surface = Color(0xFFF6F3FC),
    onSurface = Color(0xFF1A1030),
    surfaceVariant = Color.White,
    onSurfaceVariant = Color(0xFF6E6488),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEFE9FA),
    surfaceContainerHighest = Color(0xFFE6DFF3),
    outline = Color(0xFFB9AED3),
    outlineVariant = Color(0xFFE6DFF3)
)

@Composable
fun VidflixTheme(content: @Composable () -> Unit) {
    val v = Prefs.version
    val dark = when (Prefs.theme) {
        1 -> true
        2 -> false
        else -> isSystemInDarkTheme()
    }
    MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, content = content)
}
