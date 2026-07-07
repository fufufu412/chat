@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.example.chat.ui.official.agent.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.core.media.MediaController
import com.example.chat.infra.cag.AgentType
import com.example.chat.infra.cag.SessionId
import com.example.chat.ui.components.VoiceRecordingOverlay
import com.example.chat.ui.official.agent.model.AgentConnectionState
import com.example.chat.ui.official.agent.model.AgentSession
import com.example.chat.ui.official.agent.model.AgentSettings
import com.example.chat.ui.official.agent.model.MessageBlock
import com.example.chat.ui.official.agent.model.PermissionRequest
import com.example.chat.ui.official.agent.theme.AgentColors
import kotlinx.coroutines.launch

@Composable
fun AgentChatScreen(
    sessions: List<AgentSession>,
    activeSession: SessionId?,
    messages: Map<SessionId, List<MessageBlock>>,
    connection: AgentConnectionState,
    permissions: List<PermissionRequest>,
    settings: AgentSettings,
    currentModel: String?,
    mediaController: MediaController,
    mqttConnected: Boolean,
    mqttInfo: com.example.chat.infra.mqtt.MqttManager.MqttConnectionInfo?,
    onBackClick: () -> Unit,
    onCreateSession: (AgentType, String) -> Unit,
    onSelectSession: (SessionId) -> Unit,
    onDeleteSession: (SessionId) -> Unit,
    onSendPrompt: (String, String) -> Unit,
    onCancelTask: () -> Unit,
    onReplyPermission: (PermissionRequest, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showSettings by remember { mutableStateOf(false) }
    var showNewSession by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<SessionId?>(null) }

    val currentWorkingDir = sessions.find { it.id == activeSession }?.workingDir.orEmpty()
    val isRecording by mediaController.isRecording.collectAsState()
    val recordingDuration by mediaController.recordingDuration.collectAsState()
    val liveTranscription by mediaController.transcription.collectAsState()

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
        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                modifier = modifier,
                topBar = {
                    AgentTopBar(
                        connection = connection,
                        currentSession = sessions.find { it.id == activeSession },
                        currentModel = currentModel,
                        onBackClick = onBackClick,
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
                    val currentSession = sessions.find { it.id == activeSession }
                    MessageList(
                        blocks = blocks,
                        agentType = currentSession?.agentType,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    AgentPromptInput(
                        enabled = connection == AgentConnectionState.Connected,
                        isRunning = isTaskRunning(blocks),
                        workingDir = currentWorkingDir,
                        mediaController = mediaController,
                        onSend = onSendPrompt,
                        onCancel = onCancelTask,
                    )
                }
            }

            // 录音浮层（全屏覆盖）
            VoiceRecordingOverlay(
                isVisible = isRecording,
                duration = recordingDuration,
                transcriptionText = liveTranscription,
            )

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
        MqttInfoSheet(
            isConnected = mqttConnected,
            info = mqttInfo,
            onDismiss = { showSettings = false },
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
