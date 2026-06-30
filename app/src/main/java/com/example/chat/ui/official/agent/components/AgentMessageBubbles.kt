package com.example.chat.ui.official.agent.components

import android.widget.TextView
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.chat.infra.cag.AgentType
import com.example.chat.ui.chat.adapter.MarkdownRenderer
import com.example.chat.ui.official.agent.model.MessageBlock
import com.example.chat.ui.official.agent.model.TaskState
import com.example.chat.ui.official.agent.theme.AgentColors

private val USER_AVATAR_COLOR = Color(0xFF9B9B9B)

// ===========================================================================
// 用户气泡（右侧：头像 + 气泡）
// ===========================================================================

@Composable
internal fun UserBubble(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.Top,
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
            color = AgentColors.UserBubbleBg,
            shadowElevation = 1.dp,
            modifier = Modifier.widthIn(max = 280.dp),
        ) {
            Text(
                text = text,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = AgentColors.UserBubbleText,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        // 用户头像：灰色圆形 + Person 图标
        Surface(
            shape = CircleShape,
            color = USER_AVATAR_COLOR,
            modifier = Modifier.size(34.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Rounded.Person,
                    contentDescription = "用户头像",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

// ===========================================================================
// Agent 气泡通用布局（左侧头像 + 气泡内容）
// ===========================================================================

@Composable
private fun AgentBubbleLayout(
    agentType: AgentType?,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.Top,
    ) {
        AgentAvatar(
            agentType = agentType,
            size = 34.dp,
        )
        Spacer(Modifier.width(8.dp))
        Box(modifier = Modifier.weight(1f)) {
            content()
        }
    }
}

// ===========================================================================
// 思考气泡
// ===========================================================================

@Composable
internal fun ThinkingBubble(block: MessageBlock.Thinking, agentType: AgentType?) {
    if (block.text.isEmpty() && !block.isStreaming) return
    var expanded by remember(block.id) { mutableStateOf(false) }
    AgentBubbleLayout(agentType = agentType) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = AgentColors.ThinkingBubbleBg,
            modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (block.isStreaming && block.text.isEmpty()) "思考中…" else "💭 思考",
                        fontSize = 12.sp,
                        color = AgentColors.TextSecondary,
                        fontStyle = FontStyle.Italic,
                        modifier = Modifier.weight(1f),
                    )
                    if (block.text.isNotEmpty()) {
                        Icon(
                            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = AgentColors.TextHint,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (expanded && block.text.isNotEmpty()) {
                    Text(
                        text = block.text,
                        fontSize = 12.sp,
                        color = AgentColors.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
    }
}

// ===========================================================================
// 输出气泡（使用 MarkdownRenderer）
// ===========================================================================

@Composable
internal fun OutputBubble(block: MessageBlock.Output, agentType: AgentType?) {
    AgentBubbleLayout(agentType = agentType) {
        Surface(
            shape = RoundedCornerShape(14.dp, 14.dp, 14.dp, 4.dp),
            color = AgentColors.BotBubbleBg,
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                // 流式期间用纯 Text 避免高频 Markdown 重渲染导致卡顿
                if (block.isStreaming) {
                    Text(
                        text = block.text,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = AgentColors.BotBubbleText,
                    )
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .clip(RoundedCornerShape(1.dp)),
                        color = AgentColors.Primary,
                        trackColor = AgentColors.PrimaryLight,
                    )
                } else {
                    // 非流式：Markdown 渲染
                    AndroidView(
                        factory = { ctx ->
                            TextView(ctx).also { tv ->
                                tv.setTextSize(14f)
                                tv.setTextColor(android.graphics.Color.parseColor("#3A3D38"))
                                tv.setLineSpacing(4f, 1f)
                                tv.textAlignment = android.view.View.TEXT_ALIGNMENT_TEXT_START
                            }
                        },
                        update = { tv ->
                            MarkdownRenderer.setMarkdown(tv, block.text)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

// ===========================================================================
// 工具调用气泡
// ===========================================================================

@Composable
internal fun ToolCallBubble(block: MessageBlock.ToolCall, agentType: AgentType?) {
    var expanded by remember(block.id) { mutableStateOf(false) }
    val hasResult = block.result != null
    val inputText = block.toolInput?.toString()?.takeIf { it.isNotBlank() }
    val resultText = block.result?.toString()?.takeIf { it.isNotBlank() }
    val accent = if (hasResult) AgentColors.StatusSuccess else AgentColors.Primary
    AgentBubbleLayout(agentType = agentType) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = AgentColors.ThinkingBubbleBg,
            modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = accent.copy(alpha = 0.15f),
                        modifier = Modifier.size(22.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = if (hasResult) "✓" else "🔧",
                                fontSize = 10.sp,
                                color = accent,
                            )
                        }
                    }
                    Text(
                        text = " ${block.toolName}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = accent,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(start = 6.dp),
                    )
                    if (inputText != null || resultText != null) {
                        Icon(
                            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = AgentColors.TextHint,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (expanded) {
                    inputText?.let {
                        Text(
                            text = "输入",
                            fontSize = 10.sp,
                            color = AgentColors.TextHint,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = AgentColors.SurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        ) {
                            Text(
                                text = it.take(500),
                                fontSize = 11.sp,
                                color = AgentColors.TextSecondary,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                    resultText?.let {
                        Text(
                            text = "结果",
                            fontSize = 10.sp,
                            color = AgentColors.TextHint,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = AgentColors.SurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        ) {
                            Text(
                                text = it.take(500),
                                fontSize = 11.sp,
                                color = AgentColors.TextSecondary,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

// ===========================================================================
// 进度气泡（紧凑型，无头像）
// ===========================================================================

@Composable
internal fun ProgressBubble(block: MessageBlock.Progress) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = AgentColors.ThinkingBubbleBg,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = "${(block.percent * 100).toInt()}%${block.message?.let { " · $it" } ?: ""}",
                fontSize = 11.sp,
                color = AgentColors.TextSecondary,
                fontWeight = FontWeight.Medium,
            )
            LinearProgressIndicator(
                progress = { block.percent },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .padding(top = 6.dp),
                color = AgentColors.Primary,
                trackColor = AgentColors.PrimaryLight,
            )
        }
    }
}

// ===========================================================================
// 任务状态气泡（紧凑型，无头像）
// ===========================================================================

@Composable
internal fun TaskStatusBubble(block: MessageBlock.TaskStatus) {
    val (icon, color, text) = when (block.state) {
        TaskState.Completed -> Triple("✓", AgentColors.StatusSuccess, "已完成")
        TaskState.Failed -> Triple("✗", AgentColors.StatusDanger, "失败：${block.error ?: ""}")
        TaskState.Cancelled -> Triple("⊘", AgentColors.TextHint, "已取消")
        TaskState.Timeout -> Triple("⏱", AgentColors.StatusDanger, "超时")
        TaskState.Running -> Triple("●", AgentColors.Primary, "运行中")
        TaskState.Queued -> Triple("○", AgentColors.TextHint, "排队中")
        TaskState.Created -> Triple("○", AgentColors.TextHint, "已创建")
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = color.copy(alpha = 0.08f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(icon, color = color, fontSize = 12.sp)
            Text(
                text = text,
                fontSize = 12.sp,
                color = color,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}
