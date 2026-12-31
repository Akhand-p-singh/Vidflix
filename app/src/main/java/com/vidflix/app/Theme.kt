package com.vidflix.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Accent = Color(0xFFFF8A00)
val Night = Color(0xFF0F0F0F)
val Card = Color(0xFF1C1C1C)
val CardHigh = Color(0xFF2A2A2A)
val Muted = Color(0xFFA3A3A3)

private val DarkColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF1A0F00),
    primaryContainer = Color(0xFF3A2606),
    onPrimaryContainer = Color(0xFFFFDDB3),
    secondary = Color(0xFFFFB55C),
    onSecondary = Color(0xFF1A0F00),
    secondaryContainer = Color(0xFF3A2606),
    onSecondaryContainer = Accent,
    tertiary = Color(0xFFFF5A4F),
    onTertiary = Color.White,
    error = Color(0xFFFF6B63),
    onError = Color(0xFF1A0000),
    background = Night,
    onBackground = Color(0xFFF1F1F1),
    surface = Night,
    onSurface = Color(0xFFF1F1F1),
    surfaceVariant = Card,
    onSurfaceVariant = Muted,
    surfaceContainerLowest = Night,
    surfaceContainerLow = Color(0xFF161616),
    surfaceContainer = Color(0xFF161616),
    surfaceContainerHigh = Color(0xFF212121),
    surfaceContainerHighest = CardHigh,
    outline = Color(0xFF4A4A4A),
    outlineVariant = CardHigh
)

private val LightColors = lightColorScheme(
    primary = Color(0xFFE07000),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE3C2),
    onPrimaryContainer = Color(0xFF3A1E00),
    secondary = Color(0xFFE07000),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE3C2),
    onSecondaryContainer = Color(0xFF8A4500),
    tertiary = Color(0xFFD93025),
    onTertiary = Color.White,
    error = Color(0xFFD93025),
    onError = Color.White,
    background = Color(0xFFF7F7F7),
    onBackground = Color(0xFF161616),
    surface = Color(0xFFF7F7F7),
    onSurface = Color(0xFF161616),
    surfaceVariant = Color.White,
    onSurfaceVariant = Color(0xFF6B6B6B),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEFEFEF),
    surfaceContainerHighest = Color(0xFFE4E4E4),
    outline = Color(0xFFBDBDBD),
    outlineVariant = Color(0xFFE4E4E4)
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
