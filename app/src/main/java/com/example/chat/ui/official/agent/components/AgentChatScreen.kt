package com.example.chat.ui.official.agent.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.infra.cag.AgentType
import com.example.chat.infra.cag.SessionId
import com.example.chat.ui.official.agent.model.AgentConnectionState
import com.example.chat.ui.official.agent.model.AgentSession
import com.example.chat.ui.official.agent.model.MessageBlock
import com.example.chat.ui.official.agent.model.PermissionRequest
import com.example.chat.ui.official.agent.theme.AgentColors

/**
 * Agent 公众号主屏幕
 */
@Composable
fun AgentChatScreen(
    sessions: List<AgentSession>,
    activeSession: SessionId?,
    messages: Map<SessionId, List<MessageBlock>>,
    connection: AgentConnectionState,
    permissions: List<PermissionRequest>,
    onBackClick: () -> Unit,
    onCreateSession: (AgentType) -> Unit,
    onSelectSession: (SessionId) -> Unit,
    onSendPrompt: (String) -> Unit,
    onCancelTask: () -> Unit,
    onReplyPermission: (PermissionRequest, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.background(AgentColors.Background)) {
        AgentTopBar(
            connection = connection,
            currentSession = sessions.find { it.id == activeSession },
            onBackClick = onBackClick,
        )
        SessionSwitcher(
            sessions = sessions,
            activeSession = activeSession,
            onSelectSession = onSelectSession,
            onCreateSession = { onCreateSession(AgentType.Claude) },
        )

        // 消息列表
        val blocks = activeSession?.let { messages[it] } ?: emptyList()
        val listState = rememberLazyListState()
        LaunchedEffect(blocks.size) {
            if (blocks.isNotEmpty()) {
                listState.animateScrollToItem(blocks.size - 1)
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp),
        ) {
            items(blocks, key = { it.id }) { block ->
                MessageBlockRow(block)
            }
        }

        // 权限弹窗
        permissions.firstOrNull()?.let { permission ->
            PermissionDialog(
                permission = permission,
                onReply = { granted -> onReplyPermission(permission, granted) },
            )
        }

        // 输入区
        AgentPromptInput(
            enabled = connection == AgentConnectionState.Connected,
            onSend = { text -> onSendPrompt(text) },
            onCancel = onCancelTask,
        )
    }
}

@Composable
private fun AgentTopBar(
    connection: AgentConnectionState,
    currentSession: AgentSession?,
    onBackClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = AgentColors.Surface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBackClick) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = currentSession?.title ?: "Agent 智能体",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = AgentColors.TextPrimary,
                )
                Text(
                    text = when (currentSession?.agentType) {
                        AgentType.Claude -> "Claude"
                        AgentType.Gemini -> "Gemini"
                        AgentType.Codex -> "Codex"
                        AgentType.Mcp -> "MCP"
                        AgentType.OpenAI -> "OpenAI"
                        null -> "未选择"
                    },
                    fontSize = 12.sp,
                    color = AgentColors.TextSecondary,
                )
            }
            ConnectionIndicator(connection)
        }
    }
}

@Composable
private fun ConnectionIndicator(state: AgentConnectionState) {
    val (color, label) = when (state) {
        AgentConnectionState.Connected -> AgentColors.Connected to "已连接"
        AgentConnectionState.Disconnected -> AgentColors.Disconnected to "已断开"
        AgentConnectionState.Reconnecting -> AgentColors.Reconnecting to "重连中"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(color, CircleShape),
        )
        Text(
            text = label,
            fontSize = 12.sp,
            color = AgentColors.TextSecondary,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

@Composable
private fun SessionSwitcher(
    sessions: List<AgentSession>,
    activeSession: SessionId?,
    onSelectSession: (SessionId) -> Unit,
    onCreateSession: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(AgentColors.SurfaceVariant)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.Start,
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sessions.forEach { s ->
                        SessionChip(
                            session = s,
                            isActive = s.id == activeSession,
                            onClick = { onSelectSession(s.id) },
                        )
                    }
                    NewSessionChip(onClick = onCreateSession)
                }
            }
        }
    }
}

@Composable
private fun SessionChip(
    session: AgentSession,
    isActive: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (isActive) AgentColors.Primary else AgentColors.Surface,
        contentColor = if (isActive) AgentColors.Surface else AgentColors.TextPrimary,
    ) {
        Text(
            text = session.title,
            fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun NewSessionChip(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = AgentColors.Surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, AgentColors.Primary),
    ) {
        Text(
            text = "+ 新会话",
            fontSize = 13.sp,
            color = AgentColors.Primary,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun MessageBlockRow(block: MessageBlock) {
    when (block) {
        is MessageBlock.User -> UserBubble(block.text)
        is MessageBlock.Thinking -> ThinkingBubble(block)
        is MessageBlock.Output -> OutputBubble(block)
        is MessageBlock.ToolCall -> ToolCallBubble(block)
        is MessageBlock.ToolResult -> ToolResultBubble(block)
        is MessageBlock.Progress -> ProgressBubble(block)
        is MessageBlock.TaskStatus -> TaskStatusBubble(block)
    }
}

@Composable
private fun UserBubble(text: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
            color = AgentColors.Primary,
            contentColor = AgentColors.Surface,
        ) {
            Text(
                text = text,
                fontSize = 14.sp,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
}

@Composable
private fun ThinkingBubble(block: MessageBlock.Thinking) {
    if (block.text.isEmpty() && !block.isStreaming) return
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = AgentColors.SurfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = block.text.ifEmpty { "思考中..." },
            fontSize = 13.sp,
            color = AgentColors.TextSecondary,
            modifier = Modifier.padding(12.dp),
        )
    }
}

@Composable
private fun OutputBubble(block: MessageBlock.Output) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = AgentColors.Surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = block.text,
            fontSize = 14.sp,
            color = AgentColors.TextPrimary,
            modifier = Modifier.padding(12.dp),
        )
    }
}

@Composable
private fun ToolCallBubble(block: MessageBlock.ToolCall) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = AgentColors.SurfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                text = "🔧 ${block.toolName}",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = AgentColors.Primary,
            )
            block.toolInput?.toString()?.takeIf { it.isNotBlank() }?.let { input ->
                Text(
                    text = input.take(200),
                    fontSize = 11.sp,
                    color = AgentColors.TextSecondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun ToolResultBubble(block: MessageBlock.ToolResult) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = AgentColors.Surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                text = "✓ ${block.toolName}",
                fontSize = 12.sp,
                color = AgentColors.StatusSuccess,
            )
            block.result?.toString()?.takeIf { it.isNotBlank() }?.let { result ->
                Text(
                    text = result.take(200),
                    fontSize = 11.sp,
                    color = AgentColors.TextSecondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun ProgressBubble(block: MessageBlock.Progress) {
    Column(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
        Text(
            text = "${(block.percent * 100).toInt()}%${block.message?.let { " · $it" } ?: ""}",
            fontSize = 12.sp,
            color = AgentColors.TextSecondary,
        )
        androidx.compose.material3.LinearProgressIndicator(
            progress = { block.percent },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .padding(top = 4.dp),
        )
    }
}

@Composable
private fun TaskStatusBubble(block: MessageBlock.TaskStatus) {
    val (icon, color, text) = when (block.state) {
        com.example.chat.ui.official.agent.model.TaskState.Completed ->
            Triple("✓", AgentColors.StatusSuccess, "已完成")
        com.example.chat.ui.official.agent.model.TaskState.Failed ->
            Triple("✗", AgentColors.StatusDanger, "失败: ${block.error ?: ""}")
        com.example.chat.ui.official.agent.model.TaskState.Cancelled ->
            Triple("⊘", AgentColors.TextHint, "已取消")
        com.example.chat.ui.official.agent.model.TaskState.Timeout ->
            Triple("⏱", AgentColors.StatusDanger, "超时")
        com.example.chat.ui.official.agent.model.TaskState.Running ->
            Triple("●", AgentColors.Primary, "运行中")
        com.example.chat.ui.official.agent.model.TaskState.Queued ->
            Triple("○", AgentColors.TextHint, "排队中")
        com.example.chat.ui.official.agent.model.TaskState.Created ->
            Triple("○", AgentColors.TextHint, "已创建")
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
        Text(icon, color = color, fontSize = 14.sp)
        Text(
            text = text,
            fontSize = 12.sp,
            color = color,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

@Composable
private fun PermissionDialog(
    permission: PermissionRequest,
    onReply: (Boolean) -> Unit,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { onReply(false) },
        title = {
            Text(
                text = when (permission) {
                    is PermissionRequest.Permission -> "权限请求: ${permission.toolName}"
                    is PermissionRequest.Confirm -> "需要确认"
                },
                fontWeight = FontWeight.Medium,
            )
        },
        text = {
            Column {
                Text(text = permission.description, fontSize = 14.sp)
                if (permission is PermissionRequest.Permission) {
                    val riskColor = when (permission.riskLevel.lowercase()) {
                        "low" -> AgentColors.StatusSuccess
                        "medium" -> AgentColors.StatusWarn
                        "high" -> AgentColors.StatusDanger
                        else -> AgentColors.TextSecondary
                    }
                    Text(
                        text = "风险等级: ${permission.riskLevel}",
                        fontSize = 12.sp,
                        color = riskColor,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = { onReply(true) }) {
                Text("允许", color = AgentColors.StatusSuccess)
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = { onReply(false) }) {
                Text("拒绝", color = AgentColors.StatusDanger)
            }
        },
    )
}

@Composable
private fun AgentPromptInput(
    enabled: Boolean,
    onSend: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = AgentColors.Surface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text(if (enabled) "输入消息..." else "等待连接...") },
                enabled = enabled,
            )
            IconButton(
                onClick = {
                    if (text.isNotBlank()) {
                        onSend(text)
                        text = ""
                    }
                },
                enabled = enabled && text.isNotBlank(),
            ) {
                Icon(Icons.Filled.Send, contentDescription = "发送", tint = AgentColors.Primary)
            }
        }
    }
}
