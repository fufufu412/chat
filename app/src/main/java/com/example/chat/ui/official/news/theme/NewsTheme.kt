package com.example.chat.ui.official.news.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// 浅色主题配色
private val LightColorScheme = lightColorScheme(
    primary = NewsColors.Primary,
    onPrimary = Color.White,
    primaryContainer = NewsColors.PrimaryLight,
    onPrimaryContainer = NewsColors.TextPrimary,
    secondary = NewsColors.Accent,
    onSecondary = Color.White,
    background = NewsColors.Background,
    onBackground = NewsColors.TextPrimary,
    surface = NewsColors.Surface,
    onSurface = NewsColors.TextPrimary,
    surfaceVariant = NewsColors.SurfaceVariant,
    onSurfaceVariant = NewsColors.TextSecondary,
    outline = NewsColors.Divider,
    outlineVariant = NewsColors.CardStroke
)

// 深色主题配色
private val DarkColorScheme = darkColorScheme(
    primary = NewsColors.Primary,
    onPrimary = Color.White,
    primaryContainer = NewsColors.PrimaryDark,
    onPrimaryContainer = NewsColors.DarkTextPrimary,
    secondary = NewsColors.Accent,
    onSecondary = Color.White,
    background = NewsColors.DarkBackground,
    onBackground = NewsColors.DarkTextPrimary,
    surface = NewsColors.DarkSurface,
    onSurface = NewsColors.DarkTextPrimary,
    surfaceVariant = NewsColors.DarkSurfaceVariant,
    onSurfaceVariant = NewsColors.DarkTextSecondary,
    outline = Color(0xFF334155),
    outlineVariant = Color(0xFF475569)
)

@Composable
fun NewsTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = NewsTypography,
        content = content
    )
}
