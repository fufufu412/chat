package com.example.chat.ui.official.fitness.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// 浅色主题配色
private val LightColorScheme = lightColorScheme(
    primary = FitnessColors.Primary,
    onPrimary = Color.White,
    primaryContainer = FitnessColors.PrimaryLight,
    onPrimaryContainer = FitnessColors.TextPrimary,
    secondary = FitnessColors.Accent,
    onSecondary = Color.White,
    background = FitnessColors.Background,
    onBackground = FitnessColors.TextPrimary,
    surface = FitnessColors.Surface,
    onSurface = FitnessColors.TextPrimary,
    surfaceVariant = FitnessColors.SurfaceVariant,
    onSurfaceVariant = FitnessColors.TextSecondary,
    outline = FitnessColors.Divider,
    outlineVariant = FitnessColors.CardStroke
)

// 深色主题配色
private val DarkColorScheme = darkColorScheme(
    primary = FitnessColors.Primary,
    onPrimary = Color.White,
    primaryContainer = FitnessColors.PrimaryDark,
    onPrimaryContainer = FitnessColors.DarkTextPrimary,
    secondary = FitnessColors.Accent,
    onSecondary = Color.White,
    background = FitnessColors.DarkBackground,
    onBackground = FitnessColors.DarkTextPrimary,
    surface = FitnessColors.DarkSurface,
    onSurface = FitnessColors.DarkTextPrimary,
    surfaceVariant = FitnessColors.DarkSurfaceVariant,
    onSurfaceVariant = FitnessColors.DarkTextSecondary,
    outline = Color(0xFF3A3C3A),
    outlineVariant = Color(0xFF4A4C4A)
)

@Composable
fun FitnessTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = FitnessTypography,
        content = content
    )
}
