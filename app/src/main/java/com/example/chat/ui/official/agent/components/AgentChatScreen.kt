@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.example.chat.ui.official.agent.components

import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.chat.R
import com.example.chat.infra.cag.AgentType
import com.example.chat.infra.cag.SessionId
import com.example.chat.ui.chat.adapter.MarkdownRenderer
import com.example.chat.ui.official.agent.model.AgentConnectionState
import com.example.chat.ui.official.agent.model.AgentSession
import com.example.chat.ui.official.agent.model.AgentSettings
import com.example.chat.ui.official.agent.model.MessageBlock
import com.example.chat.ui.official.agent.model.PermissionRequest
import com.example.chat.ui.official.agent.model.TaskState
import com.example.chat.ui.official.agent.theme.AgentColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

private val PERMISSION_MODES = listOf(
    "default" to "默认",
    "acceptEdits" to "允许编辑",
    "plan" to "计划模式",
    "bypassPermissions" to "免确认",
)

@Composable
fun AgentChatScreen(
    sessions: List<AgentSession>,
    activeSession: SessionId?,
    messages: Map<SessionId, List<MessageBlock>>,
    connection: AgentConnectionState,
    permissions: List<PermissionRequest>,
    settings: AgentSettings,
    onBackClick: () -> Unit,
    onCreateSession: (AgentType, String) -> Unit,
    onSelectSession: (SessionId) -> Unit,
    onDeleteSession: (SessionId) -> Unit,
    onSendPrompt: (String, String) -> Unit,
    onCancelTask: () -> Unit,
    onReplyPermission: (PermissionRequest, Boolean) -> Unit,
    onUpdateSettings: (AgentSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showSettings by remember { mutableStateOf(false) }
    var showNewSession by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<SessionId?>(null) }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            SessionDrawerContent(
                sessions = sessions,
                activeSession = activeSession,
                onSelectSession = { id ->
                    onSelectSession(id)
                    scope.launch { drawerState.close() }
                },
                onCreateSession = {
                    showNewSession = true
                    scope.launch { drawerState.close() }
                },
                onDeleteSession = { id -> pendingDelete = id },
                onOpenSettings = {
                    showSettings = true
                    scope.launch { drawerState.close() }
                },
            )
        },
    ) {
        Scaffold(
            modifier = modifier,
            topBar = {
                AgentTopBar(
                    connection = connection,
                    currentSession = sessions.find { it.id == activeSession },
                    onBackClick = onBackClick,
                    onMenuClick = { scope.launch { drawerState.open() } },
                    onSettingsClick = { showSettings = true },
                )
            },
            containerColor = AgentColors.Background,
            contentWindowInsets = WindowInsets.navigationBars
                .union(WindowInsets.ime)
                .only(WindowInsetsSides.Bottom),
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                AgentColors.Background,
                                AgentColors.SurfaceVariant.copy(alpha = 0.3f),
                                AgentColors.Background,
                            )
                        )
                    )
            ) {
                val sessionId = activeSession
                val blocks = sessionId?.let { messages[it] } ?: emptyList()
                MessageList(
                    blocks = blocks,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                AgentPromptInput(
                    enabled = connection == AgentConnectionState.Connected,
                    isRunning = isTaskRunning(blocks),
                    onSend = onSendPrompt,
                    onCancel = onCancelTask,
                )
            }

            permissions.firstOrNull()?.let { permission ->
                PermissionDialog(
                    permission = permission,
                    onReply = { granted -> onReplyPermission(permission, granted) },
                )
            }

            pendingDelete?.let { id ->
                AlertDialog(
                    onDismissRequest = { pendingDelete = null },
                    containerColor = AgentColors.CardBackground,
                    title = {
                        Text("删除会话", fontWeight = FontWeight.Medium, color = AgentColors.TextPrimary)
                    },
                    text = {
                        Text("确定要删除该会话吗？会话内的消息将被清除。", color = AgentColors.TextSecondary)
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            onDeleteSession(id)
                            pendingDelete = null
                        }) { Text("删除", color = AgentColors.StatusDanger) }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingDelete = null }) {
                            Text("取消", color = AgentColors.TextSecondary)
                        }
                    },
                )
            }
        }
    }

    if (showSettings) {
        AgentSettingsSheet(
            settings = settings,
            onDismiss = { showSettings = false },
            onUpdate = onUpdateSettings,
        )
    }

    if (showNewSession) {
        NewSessionSheet(
            recentDirs = settings.recentDirs,
            onDismiss = { showNewSession = false },
            onCreate = { agentType, workingDir ->
                onCreateSession(agentType, workingDir)
                showNewSession = false
            },
        )
    }
}

@Composable
private fun SessionDrawerContent(
    sessions: List<AgentSession>,
    activeSession: SessionId?,
    onSelectSession: (SessionId) -> Unit,
    onCreateSession: () -> Unit,
    onDeleteSession: (SessionId) -> Unit,
    onOpenSettings: () -> Unit,
) {
    ModalDrawerSheet(
        drawerContainerColor = AgentColors.DrawerBg,
        drawerContentColor = AgentColors.TextPrimary,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = AgentColors.PrimaryLight,
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(R.drawable.ic_agent),
                            contentDescription = null,
                            tint = AgentColors.PrimaryDark,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "Agent 会话",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AgentColors.TextPrimary,
                )
            }
            HorizontalDivider(color = AgentColors.Divider, thickness = 1.dp)

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                items(sessions, key = { it.id.value.toString() }) { session ->
                    val isSelected = session.id == activeSession
                    Surface(
                        color = if (isSelected) AgentColors.DrawerItemSelected else Color.Transparent,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectSession(session.id) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = session.title,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = AgentColors.DrawerItemText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${agentTypeLabel(session.agentType)} · ${formatRelativeTime(session.lastActiveAt)}",
                                    fontSize = 11.sp,
                                    color = AgentColors.DrawerItemSubtext,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .clickable { onDeleteSession(session.id) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Delete,
                                    contentDescription = "删除会话",
                                    tint = AgentColors.TextHint,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = AgentColors.Divider, thickness = 1.dp)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DrawerActionChip(
                    icon = Icons.Rounded.Add,
                    label = "新建会话",
                    onClick = onCreateSession,
                    modifier = Modifier.weight(1f),
                )
                DrawerActionChip(
                    icon = Icons.Rounded.Settings,
                    label = "设置",
                    onClick = onOpenSettings,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun DrawerActionChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = AgentColors.SurfaceVariant,
        contentColor = AgentColors.TextPrimary,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = AgentColors.PrimaryDark)
            Spacer(Modifier.width(6.dp))
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun AgentTopBar(
    connection: AgentConnectionState,
    currentSession: AgentSession?,
    onBackClick: () -> Unit,
    onMenuClick: () -> Unit,
    onSettingsClick: () -> Unit,
) {
    Surface(
        color = AgentColors.Background,
        modifier = Modifier.statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TopBarIconButton(Icons.Rounded.Menu, "会话列表", onMenuClick)
            TopBarIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "返回", onBackClick)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = currentSession?.title ?: "Agent 智能体",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AgentColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = agentTypeLabel(currentSession?.agentType),
                    fontSize = 12.sp,
                    color = AgentColors.TextSecondary,
                )
            }
            ConnectionIndicator(connection)
            TopBarIconButton(Icons.Rounded.Settings, "设置", onSettingsClick)
        }
    }
}

@Composable
private fun TopBarIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(10.dp)),
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = AgentColors.TextPrimary,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun ConnectionIndicator(state: AgentConnectionState) {
    val (color, label) = when (state) {
        AgentConnectionState.Connected -> AgentColors.Connected to "已连接"
        AgentConnectionState.Disconnected -> AgentColors.Disconnected to "已断开"
        AgentConnectionState.Reconnecting -> AgentColors.Reconnecting to "重连中"
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = color.copy(alpha = 0.12f),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(color, CircleShape),
            )
            Text(
                text = label,
                fontSize = 10.sp,
                color = color,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

@Composable
private fun MessageList(blocks: List<MessageBlock>, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    LaunchedEffect(blocks.size) {
        if (blocks.isNotEmpty()) {
            listState.animateScrollToItem(blocks.size - 1)
        }
    }
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(
            items = blocks,
            key = { _, block -> block.id },
            contentType = { _, block -> block::class.simpleName ?: "unknown" },
        ) { index, block ->
            if (shouldShowTimestamp(blocks, index)) {
                TimestampLabel(block.timestamp)
            }
            MessageBlockRow(block)
        }
    }
}

private fun shouldShowTimestamp(blocks: List<MessageBlock>, index: Int): Boolean {
    if (index <= 0) return false
    val current = blocks[index]
    val previous = blocks[index - 1]
    return current.timestamp - previous.timestamp > TimeUnit.MINUTES.toMillis(5)
}

@Composable
private fun TimestampLabel(timestamp: Long) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = AgentColors.SurfaceVariant.copy(alpha = 0.6f),
        ) {
            Text(
                text = formatTime(timestamp),
                fontSize = 10.sp,
                color = AgentColors.TextHint,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun MessageBlockRow(block: MessageBlock) {
    when (block) {
        is MessageBlock.User -> UserBubble(block.text)
        is MessageBlock.Thinking -> ThinkingBubble(block)
        is MessageBlock.Output -> OutputBubble(block)
        is MessageBlock.ToolCall -> ToolCallBubble(block)
        is MessageBlock.Progress -> ProgressBubble(block)
        is MessageBlock.TaskStatus -> TaskStatusBubble(block)
    }
}

@Composable
private fun UserBubble(text: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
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
    }
}

@Composable
private fun ThinkingBubble(block: MessageBlock.Thinking) {
    if (block.text.isEmpty() && !block.isStreaming) return
    var expanded by remember(block.id) { mutableStateOf(false) }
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

@Composable
private fun OutputBubble(block: MessageBlock.Output) {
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

@Composable
private fun ToolCallBubble(block: MessageBlock.ToolCall) {
    var expanded by remember(block.id) { mutableStateOf(false) }
    val hasResult = block.result != null
    val inputText = block.toolInput?.toString()?.takeIf { it.isNotBlank() }
    val resultText = block.result?.toString()?.takeIf { it.isNotBlank() }
    val accent = if (hasResult) AgentColors.StatusSuccess else AgentColors.Primary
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
                    overflow = TextOverflow.Ellipsis,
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

@Composable
private fun ProgressBubble(block: MessageBlock.Progress) {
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

@Composable
private fun TaskStatusBubble(block: MessageBlock.TaskStatus) {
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

@Composable
private fun PermissionDialog(
    permission: PermissionRequest,
    onReply: (Boolean) -> Unit,
) {
    AlertDialog(
        onDismissRequest = { onReply(false) },
        containerColor = AgentColors.CardBackground,
        shape = RoundedCornerShape(16.dp),
        title = {
            Text(
                text = when (permission) {
                    is PermissionRequest.Permission -> "权限请求：${permission.toolName}"
                    is PermissionRequest.Confirm -> "需要确认"
                },
                fontWeight = FontWeight.SemiBold,
                color = AgentColors.TextPrimary,
            )
        },
        text = {
            Column {
                Text(text = permission.description, fontSize = 14.sp, color = AgentColors.TextSecondary)
                if (permission is PermissionRequest.Permission) {
                    val riskColor = when (permission.riskLevel.lowercase()) {
                        "low" -> AgentColors.StatusSuccess
                        "medium" -> AgentColors.StatusWarn
                        "high" -> AgentColors.StatusDanger
                        else -> AgentColors.TextSecondary
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = riskColor.copy(alpha = 0.1f),
                        modifier = Modifier.padding(top = 10.dp),
                    ) {
                        Text(
                            text = "风险等级：${permission.riskLevel}",
                            fontSize = 12.sp,
                            color = riskColor,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onReply(true) }) {
                Text("允许", color = AgentColors.StatusSuccess, fontWeight = FontWeight.Medium)
            }
        },
        dismissButton = {
            TextButton(onClick = { onReply(false) }) {
                Text("拒绝", color = AgentColors.StatusDanger, fontWeight = FontWeight.Medium)
            }
        },
    )
}

@Composable
private fun AgentPromptInput(
    enabled: Boolean,
    isRunning: Boolean,
    onSend: (String, String) -> Unit,
    onCancel: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var permissionMode by remember { mutableStateOf("default") }
    Surface(
        color = AgentColors.InputBarBg,
        shadowElevation = 4.dp,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Column {
            // 权限模式选择条
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PERMISSION_MODES.forEach { (mode, label) ->
                    val isSelected = permissionMode == mode
                    Surface(
                        onClick = { permissionMode = mode },
                        shape = RoundedCornerShape(8.dp),
                        color = if (isSelected) AgentColors.Primary.copy(alpha = 0.15f) else Color.Transparent,
                        modifier = Modifier.height(26.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) AgentColors.PrimaryDark else AgentColors.TextHint,
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = AgentColors.Divider.copy(alpha = 0.5f), thickness = 0.5.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isRunning) {
                    IconButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape),
                    ) {
                        Icon(
                            Icons.Rounded.Stop,
                            contentDescription = "停止",
                            tint = AgentColors.StatusDanger,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            if (enabled) "输入消息…" else "等待连接…",
                            color = AgentColors.TextHint,
                        )
                    },
                    enabled = enabled,
                    maxLines = 5,
                    shape = RoundedCornerShape(20.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AgentColors.Primary.copy(alpha = 0.5f),
                        unfocusedBorderColor = AgentColors.Divider,
                        focusedContainerColor = AgentColors.SurfaceVariant.copy(alpha = 0.3f),
                        unfocusedContainerColor = AgentColors.SurfaceVariant.copy(alpha = 0.3f),
                        cursorColor = AgentColors.PrimaryDark,
                    ),
                )
                Spacer(Modifier.width(4.dp))
                Surface(
                    onClick = {
                        if (text.isNotBlank()) {
                            onSend(text, permissionMode)
                            text = ""
                        }
                    },
                    enabled = enabled && text.isNotBlank(),
                    shape = CircleShape,
                    color = if (enabled && text.isNotBlank()) AgentColors.Primary else AgentColors.SurfaceVariant,
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "发送",
                            tint = if (enabled && text.isNotBlank()) AgentColors.UserBubbleText else AgentColors.TextHint,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentSettingsSheet(
    settings: AgentSettings,
    onDismiss: () -> Unit,
    onUpdate: (AgentSettings) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AgentColors.CardBackground,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(
                "设置",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = AgentColors.TextPrimary,
            )
            Spacer(Modifier.height(16.dp))

            if (settings.recentDirs.isNotEmpty()) {
                Text(
                    text = "最近使用的工作目录",
                    fontSize = 13.sp,
                    color = AgentColors.TextSecondary,
                )
                settings.recentDirs.forEach { dir ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_folder),
                            contentDescription = null,
                            tint = AgentColors.Primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = dir,
                            fontSize = 12.sp,
                            color = AgentColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            } else {
                Text(
                    text = "暂无配置项",
                    fontSize = 13.sp,
                    color = AgentColors.TextHint,
                )
            }

            Spacer(Modifier.height(16.dp))
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("关闭", color = AgentColors.TextSecondary, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun AgentTypeBadge(agentType: AgentType?, size: Int = 16) {
    val color = when (agentType) {
        AgentType.Claude -> AgentColors.AgentClaude
        AgentType.Gemini -> AgentColors.AgentGemini
        AgentType.Codex -> AgentColors.AgentCodex
        AgentType.Mcp -> AgentColors.AgentMcp
        AgentType.OpenAI -> AgentColors.AgentOpenAI
        null -> AgentColors.TextHint
    }
    val label = agentTypeLabel(agentType).take(1)
    Surface(
        shape = CircleShape,
        color = color,
        modifier = Modifier.size(size.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontSize = (size * 0.5).sp,
                color = Color.White,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun NewSessionSheet(
    recentDirs: List<String>,
    onDismiss: () -> Unit,
    onCreate: (AgentType, String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedType by remember { mutableStateOf(AgentType.Claude) }
    var workingDir by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AgentColors.CardBackground,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(
                "新建会话",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = AgentColors.TextPrimary,
            )
            Spacer(Modifier.height(16.dp))

            Text("选择 Agent 类型", fontSize = 13.sp, color = AgentColors.TextSecondary)
            Spacer(Modifier.height(8.dp))

            val agentOptions = listOf(
                AgentType.Claude to "Claude" to AgentColors.AgentClaude,
                AgentType.Gemini to "Gemini" to AgentColors.AgentGemini,
                AgentType.Codex to "Codex" to AgentColors.AgentCodex,
                AgentType.Mcp to "MCP" to AgentColors.AgentMcp,
                AgentType.OpenAI to "OpenAI" to AgentColors.AgentOpenAI,
            )

            agentOptions.chunked(3).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    row.forEach { (typeAndLabel, color) ->
                        val (type, label) = typeAndLabel
                        val isSelected = selectedType == type
                        Surface(
                            onClick = { selectedType = type },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) color.copy(alpha = 0.15f) else AgentColors.SurfaceVariant,
                            border = if (isSelected) null else null,
                            modifier = Modifier.weight(1f),
                        ) {
                            Column(
                                modifier = Modifier.padding(vertical = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = color,
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = label.take(1),
                                            fontSize = 14.sp,
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = label,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isSelected) color else AgentColors.TextSecondary,
                                )
                            }
                        }
                    }
                    // 如果最后一行不足3个，补空白占位
                    if (row.size < 3) {
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            Spacer(Modifier.height(8.dp))
            Text("工作目录", fontSize = 13.sp, color = AgentColors.TextSecondary)
            OutlinedTextField(
                value = workingDir,
                onValueChange = { workingDir = it },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                placeholder = { Text("可选，例如 /home/project", color = AgentColors.TextHint) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AgentColors.Primary.copy(alpha = 0.5f),
                    unfocusedBorderColor = AgentColors.Divider,
                    cursorColor = AgentColors.PrimaryDark,
                ),
            )

            if (recentDirs.isNotEmpty()) {
                Text(
                    text = "最近使用",
                    fontSize = 12.sp,
                    color = AgentColors.TextSecondary,
                    modifier = Modifier.padding(top = 10.dp),
                )
                recentDirs.take(3).forEach { dir ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { workingDir = dir }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_folder),
                            contentDescription = null,
                            tint = AgentColors.Primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = dir,
                            fontSize = 12.sp,
                            color = AgentColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { onCreate(selectedType, workingDir.trim()) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AgentColors.Primary,
                    contentColor = AgentColors.UserBubbleText,
                ),
            ) {
                Text("创建", fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

private fun agentTypeLabel(agentType: AgentType?): String = when (agentType) {
    AgentType.Claude -> "Claude"
    AgentType.Gemini -> "Gemini"
    AgentType.Codex -> "Codex"
    AgentType.Mcp -> "MCP"
    AgentType.OpenAI -> "OpenAI"
    null -> "未选择"
}

private fun isTaskRunning(blocks: List<MessageBlock>): Boolean {
    val lastStatus = blocks.lastOrNull { it is MessageBlock.TaskStatus } as? MessageBlock.TaskStatus
    return lastStatus?.state == TaskState.Running
}

private fun formatTime(timestamp: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))

private fun formatRelativeTime(timestamp: Long): String {
    val diff = System.currentTimeMillis() - timestamp
    return when {
        diff < TimeUnit.MINUTES.toMillis(1) -> "刚刚"
        diff < TimeUnit.HOURS.toMillis(1) -> "${diff / TimeUnit.MINUTES.toMillis(1)}分钟前"
        diff < TimeUnit.DAYS.toMillis(1) -> "${diff / TimeUnit.HOURS.toMillis(1)}小时前"
        diff < TimeUnit.DAYS.toMillis(7) -> "${diff / TimeUnit.DAYS.toMillis(1)}天前"
        else -> SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date(timestamp))
    }
}
