package com.example.chat.ui.role.config.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * 角色配置界面的 Material3 主题
 */
private val PersonalityColorScheme = lightColorScheme(
    primary = MorandiColors.Primary,
    onPrimary = Color.White,
    primaryContainer = MorandiColors.PrimaryLight,
    onPrimaryContainer = MorandiColors.TextPrimary,
    secondary = MorandiColors.Secondary,
    onSecondary = Color.White,
    background = MorandiColors.Background,
    onBackground = MorandiColors.TextPrimary,
    surface = MorandiColors.Surface,
    onSurface = MorandiColors.TextPrimary,
    surfaceVariant = MorandiColors.SurfaceVariant,
    onSurfaceVariant = MorandiColors.TextSecondary,
    outline = MorandiColors.Divider,
    outlineVariant = MorandiColors.ChipUnselectedBorder,
)

@Composable
fun PersonalityTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PersonalityColorScheme,
        content = content
    )
}
