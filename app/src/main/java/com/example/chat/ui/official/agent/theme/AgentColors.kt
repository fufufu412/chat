package com.example.chat.ui.official.agent.theme

import androidx.compose.ui.graphics.Color

/**
 * Agent 公众号主题色 - 莫兰迪紫蓝
 * 区别于 FitnessColors（莫兰迪绿）和 NewsColors（莫兰迪蓝）
 */
object AgentColors {
    // 主色调 - 莫兰迪紫
    val Primary = Color(0xFF8B7DA8)
    val PrimaryDark = Color(0xFF6B5D88)
    val PrimaryLight = Color(0xFFB8AEC9)

    // 背景
    val Background = Color(0xFFF7F6FA)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceVariant = Color(0xFFF0EEF4)

    // 文字
    val TextPrimary = Color(0xFF2D2A38)
    val TextSecondary = Color(0xFF7A7A8C)
    val TextHint = Color(0xFFB0B0C0)

    // Agent 类型徽章色
    val AgentClaude = Color(0xFFD97757)  // 橘色
    val AgentGemini = Color(0xFF4285F4)  // 蓝色
    val AgentCodex = Color(0xFF10A37F)   // 绿色
    val AgentMcp = Color(0xFF9B59B6)     // 紫色
    val AgentOpenAI = Color(0xFF74AA9C)  // teal

    // 状态色
    val StatusSuccess = Color(0xFF52C41A)
    val StatusDanger = Color(0xFFFF4D4F)
    val StatusWarn = Color(0xFFFAAD14)

    // 卡片
    val CardBackground = Color(0xFFFFFFFF)
    val CardStroke = Color(0x1A000000)

    // 分割线
    val Divider = Color(0xFFE8E6EE)

    // 连接状态指示
    val Connected = Color(0xFF52C41A)
    val Disconnected = Color(0xFFFF4D4F)
    val Reconnecting = Color(0xFFFAAD14)
}
