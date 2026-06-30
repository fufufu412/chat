package com.example.chat.ui.official.agent.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.chat.infra.cag.AgentType
import com.example.chat.ui.official.agent.theme.AgentColors

/**
 * Agent 头像：简笔画风格 + 莫兰迪底色。
 *
 * 每种 Agent 类型使用不同的莫兰迪色和几何图形：
 * - Claude (暖橙)  → 抽象花朵/太阳
 * - Gemini (靛蓝)  → 菱形星星
 * - Codex (墨绿)   → 代码尖括号 </>
 * - MCP (灰紫)     → 插件/电源插头
 * - OpenAI (青绿)  → 环/无限
 */
@Composable
internal fun AgentAvatar(
    agentType: AgentType?,
    size: Dp = 36.dp,
    modifier: Modifier = Modifier,
) {
    val bgColor = when (agentType) {
        AgentType.Claude -> AgentColors.AgentClaude
        AgentType.Gemini -> AgentColors.AgentGemini
        AgentType.Codex -> AgentColors.AgentCodex
        AgentType.Mcp -> AgentColors.AgentMcp
        AgentType.OpenAI -> AgentColors.AgentOpenAI
        null -> AgentColors.TextHint
    }
    val fgColor = Color.White

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        // 底层：背景圆
        Canvas(modifier = Modifier.size(size)) {
            drawCircle(color = bgColor)
        }
        // 上层：简笔画图形
        Canvas(modifier = Modifier.size(size * 0.55f)) {
            when (agentType) {
                AgentType.Claude -> drawClaude(fgColor)
                AgentType.Gemini -> drawGemini(fgColor)
                AgentType.Codex -> drawCodex(fgColor)
                AgentType.Mcp -> drawMcp(fgColor)
                AgentType.OpenAI -> drawOpenAI(fgColor)
                null -> {}
            }
        }
    }
}

/** Claude：抽象四瓣花 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawClaude(color: Color) {
    val cx = size.width / 2
    val cy = size.height / 2
    val r = size.width * 0.28f
    val stroke = Stroke(width = 2.5f, cap = StrokeCap.Round)

    // 四个方向的花瓣
    for (angle in listOf(0f, 90f, 180f, 270f)) {
        val rad = Math.toRadians(angle.toDouble())
        val dx = (cx + r * Math.cos(rad).toFloat())
        val dy = (cy + r * Math.sin(rad).toFloat())
        drawArc(
            color = color,
            startAngle = angle - 30f,
            sweepAngle = 60f,
            useCenter = false,
            topLeft = Offset(dx - r * 0.5f, dy - r * 0.5f),
            size = Size(r, r),
            style = stroke,
        )
    }
    // 中心点
    drawCircle(color = color, radius = 2.5f, center = Offset(cx, cy))
}

/** Gemini：菱形/星星 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGemini(color: Color) {
    val cx = size.width / 2
    val cy = size.height / 2
    val r = size.width * 0.35f
    val stroke = Stroke(width = 2.5f, cap = StrokeCap.Round)

    // 菱形
    val path = Path().apply {
        moveTo(cx, cy - r)
        lineTo(cx + r * 0.6f, cy)
        lineTo(cx, cy + r)
        lineTo(cx - r * 0.6f, cy)
        close()
    }
    drawPath(path, color = color, style = stroke)
    // 内部小菱形
    val innerR = r * 0.4f
    val innerPath = Path().apply {
        moveTo(cx, cy - innerR)
        lineTo(cx + innerR * 0.6f, cy)
        lineTo(cx, cy + innerR)
        lineTo(cx - innerR * 0.6f, cy)
        close()
    }
    drawPath(innerPath, color = color, style = stroke)
}

/** Codex：尖括号 </> */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCodex(color: Color) {
    val cx = size.width / 2
    val cy = size.height / 2
    val r = size.width * 0.32f
    val stroke = Stroke(width = 2.5f, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)

    // <
    val path1 = Path().apply {
        moveTo(cx + r * 0.15f, cy - r)
        lineTo(cx - r * 0.5f, cy)
        lineTo(cx + r * 0.15f, cy + r)
    }
    drawPath(path1, color = color, style = stroke)

    // />
    val path2 = Path().apply {
        moveTo(cx - r * 0.15f, cy - r)
        lineTo(cx + r * 0.5f, cy)
        lineTo(cx - r * 0.15f, cy + r)
    }
    drawPath(path2, color = color, style = stroke)
}

/** MCP：插头/闪电 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMcp(color: Color) {
    val cx = size.width / 2
    val cy = size.height / 2
    val r = size.width * 0.32f
    val stroke = Stroke(width = 2.5f, cap = StrokeCap.Round)

    // 闪电形状
    val path = Path().apply {
        moveTo(cx + r * 0.1f, cy - r)
        lineTo(cx - r * 0.3f, cy + r * 0.1f)
        lineTo(cx + r * 0.05f, cy + r * 0.1f)
        lineTo(cx - r * 0.1f, cy + r)
        lineTo(cx + r * 0.3f, cy - r * 0.1f)
        lineTo(cx - r * 0.05f, cy - r * 0.1f)
        close()
    }
    drawPath(path, color = color, style = stroke)
}

/** OpenAI：环/∞ */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawOpenAI(color: Color) {
    val cx = size.width / 2
    val cy = size.height / 2
    val r = size.width * 0.32f
    val stroke = Stroke(width = 2.5f, cap = StrokeCap.Round)

    // 两个环
    drawArc(
        color = color,
        startAngle = 30f,
        sweepAngle = 300f,
        useCenter = false,
        topLeft = Offset(cx - r, cy - r * 0.65f),
        size = Size(r * 1.2f, r * 1.3f),
        style = stroke,
    )
    drawArc(
        color = color,
        startAngle = 210f,
        sweepAngle = 300f,
        useCenter = false,
        topLeft = Offset(cx - r * 0.2f, cy - r * 0.65f),
        size = Size(r * 1.2f, r * 1.3f),
        style = stroke,
    )
}
