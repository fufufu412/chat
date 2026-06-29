package com.example.chat.ui.official.agent.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

/**
 * Agent 公众号 Compose 主题
 */
@Composable
fun AgentTheme(content: @Composable () -> Unit) {
    val colorScheme = lightColorScheme(
        primary = AgentColors.Primary,
        onPrimary = AgentColors.Surface,
        primaryContainer = AgentColors.PrimaryLight,
        onPrimaryContainer = AgentColors.PrimaryDark,
        secondary = AgentColors.PrimaryDark,
        onSecondary = AgentColors.Surface,
        background = AgentColors.Background,
        onBackground = AgentColors.TextPrimary,
        surface = AgentColors.Surface,
        onSurface = AgentColors.TextPrimary,
        surfaceVariant = AgentColors.SurfaceVariant,
        onSurfaceVariant = AgentColors.TextSecondary,
        error = AgentColors.StatusDanger,
        outline = AgentColors.Divider,
    )
    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}
