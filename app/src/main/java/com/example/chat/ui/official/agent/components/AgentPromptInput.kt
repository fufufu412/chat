package com.example.chat.ui.official.agent.components

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.chat.core.media.MediaController
import com.example.chat.ui.official.agent.theme.AgentColors
import kotlinx.coroutines.launch

internal data class PermissionModeOption(
    val value: String,
    val label: String,
    val tip: String,
)

internal val PERMISSION_MODES = listOf(
    PermissionModeOption(
        "default",
        "默认",
        "每次写文件/跑命令都会弹窗请你确认，最安全。",
    ),
    PermissionModeOption(
        "acceptEdits",
        "允许编辑",
        "自动放行文件编辑，仍会在执行危险命令前询问。",
    ),
    PermissionModeOption(
        "plan",
        "计划模式",
        "先给出方案，确认后再执行，适合不确定的改动。",
    ),
    PermissionModeOption(
        "bypassPermissions",
        "免确认",
        "全程不再询问，仅推荐在受信任的项目里使用。",
    ),
)

@Composable
internal fun AgentPromptInput(
    enabled: Boolean,
    isRunning: Boolean,
    workingDir: String,
    mediaController: MediaController,
    onSend: (String, String) -> Unit,
    onCancel: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var permissionMode by remember { mutableStateOf("default") }
    var menuOpen by remember { mutableStateOf(false) }
    var isVoiceInputMode by remember { mutableStateOf(false) }
    val current = PERMISSION_MODES.firstOrNull { it.value == permissionMode } ?: PERMISSION_MODES.first()
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val isRecording by mediaController.isRecording.collectAsState()
    val recordingDuration by mediaController.recordingDuration.collectAsState()

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { }

    Surface(
        color = AgentColors.InputBarBg,
        shadowElevation = 4.dp,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Column {
            // 极简模式选择 + 工作目录显示
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModeChip(current = current, expanded = menuOpen, onClick = {
                    focusManager.clearFocus()
                    menuOpen = true
                })
                Spacer(Modifier.weight(1f))
                WorkingDirHint(workingDir = workingDir)
            }
            ModeDropdown(
                expanded = menuOpen,
                currentValue = permissionMode,
                onDismiss = { menuOpen = false },
                onSelect = {
                    permissionMode = it
                    menuOpen = false
                },
            )
            HorizontalDivider(color = AgentColors.Divider.copy(alpha = 0.4f), thickness = 0.5.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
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

                if (isVoiceInputMode) {
                    // 语音输入区域
                    VoiceInputArea(
                        isRecording = isRecording,
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                        onStartRecording = {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                                == PackageManager.PERMISSION_GRANTED
                            ) {
                                scope.launch { mediaController.startRecording() }
                            } else {
                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        onStopRecording = {
                            val resultText = mediaController.stopRecording()
                            text = resultText
                            isVoiceInputMode = false
                        },
                    )
                } else {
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
                }

                Spacer(Modifier.width(4.dp))

                if (isVoiceInputMode) {
                    // 语音模式：键盘按钮切换回文本
                    Surface(
                        onClick = {
                            isVoiceInputMode = false
                            if (isRecording) {
                                mediaController.cancelRecording()
                            }
                        },
                        shape = CircleShape,
                        color = AgentColors.SurfaceVariant,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.Keyboard,
                                contentDescription = "文字输入",
                                tint = AgentColors.TextHint,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else {
                    // 文本模式：无文字时显示麦克风，有文字时显示发送
                    if (text.isBlank()) {
                        Surface(
                            onClick = { isVoiceInputMode = true },
                            shape = CircleShape,
                            color = AgentColors.SurfaceVariant,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.Mic,
                                    contentDescription = "语音输入",
                                    tint = AgentColors.TextHint,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    } else {
                        Surface(
                            onClick = {
                                if (text.isNotBlank()) {
                                    focusManager.clearFocus()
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
    }
}

// ---------------------------------------------------------------------------
// 语音输入区域（按住说话）
// ---------------------------------------------------------------------------

@Composable
private fun VoiceInputArea(
    isRecording: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (isRecording) AgentColors.Primary.copy(alpha = 0.1f) else AgentColors.SurfaceVariant.copy(alpha = 0.3f),
        border = BorderStroke(
            0.5.dp,
            if (isRecording) AgentColors.Primary.copy(alpha = 0.5f) else AgentColors.Divider,
        ),
        modifier = modifier
            .height(48.dp)
            .then(
                if (enabled) Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        onStartRecording()
                        try {
                            // 等待所有指针抬起（允许滑动，不因超出 slop 取消）
                            do {
                                val event = awaitPointerEvent()
                            } while (event.changes.any { it.pressed })
                        } finally {
                            onStopRecording()
                        }
                    }
                } else Modifier
            ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    Icons.Rounded.Mic,
                    contentDescription = null,
                    tint = if (isRecording) AgentColors.PrimaryDark else AgentColors.TextHint,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (isRecording) "松开发送" else "按住说话",
                    fontSize = 14.sp,
                    color = if (isRecording) AgentColors.PrimaryDark else AgentColors.TextHint,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 模式选择 chip + 下拉（统一主题：与卡片一致的圆角、配色）
// ---------------------------------------------------------------------------

@Composable
private fun ModeChip(current: PermissionModeOption, expanded: Boolean, onClick: () -> Unit) {
    val chipBg = if (expanded) AgentColors.Primary.copy(alpha = 0.18f) else AgentColors.SurfaceVariant.copy(alpha = 0.45f)
    val chipBorder = if (expanded) AgentColors.Primary.copy(alpha = 0.5f) else AgentColors.Divider
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = chipBg,
        border = BorderStroke(0.5.dp, chipBorder),
        modifier = Modifier.height(26.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp),
        ) {
            Text(
                text = "模式：",
                fontSize = 10.sp,
                color = AgentColors.TextHint,
                maxLines = 1,
            )
            Text(
                text = current.label,
                fontSize = 11.sp,
                color = AgentColors.TextPrimary,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            Icon(
                Icons.Rounded.ArrowDropDown,
                contentDescription = "选择模式",
                tint = AgentColors.TextHint,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun ModeDropdown(
    expanded: Boolean,
    currentValue: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = {
            onDismiss()
        },
        modifier = Modifier
            .widthIn(min = 260.dp)
            .background(AgentColors.CardBackground),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(vertical = 6.dp)) {
            Text(
                text = "选择执行模式",
                fontSize = 12.sp,
                color = AgentColors.TextSecondary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            )
            PERMISSION_MODES.forEachIndexed { index, opt ->
                if (index > 0) {
                    HorizontalDivider(
                        color = AgentColors.Divider.copy(alpha = 0.4f),
                        thickness = 0.5.dp,
                    )
                }
                DropdownMenuItem(
                    text = {
                        Column(modifier = Modifier.padding(vertical = 2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = opt.label,
                                    fontSize = 13.sp,
                                    fontWeight = if (opt.value == currentValue) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (opt.value == currentValue) AgentColors.PrimaryDark else AgentColors.TextPrimary,
                                    maxLines = 1,
                                )
                                if (opt.value == currentValue) {
                                    Spacer(Modifier.width(6.dp))
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = AgentColors.Primary.copy(alpha = 0.12f),
                                    ) {
                                        Text(
                                            text = "当前",
                                            fontSize = 9.sp,
                                            color = AgentColors.PrimaryDark,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                            }
                            Text(
                                text = opt.tip,
                                fontSize = 11.sp,
                                color = AgentColors.TextHint,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    },
                    onClick = { onSelect(opt.value) },
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 工作目录只读提示
// ---------------------------------------------------------------------------

@Composable
private fun WorkingDirHint(workingDir: String) {
    val (label, color) = if (workingDir.isBlank()) {
        "工作目录未设置（侧栏「新建会话」可指定）" to AgentColors.StatusDanger
    } else {
        workingDir to AgentColors.TextSecondary
    }
    Text(
        text = label,
        fontSize = 10.sp,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .padding(start = 8.dp)
            .widthIn(max = 220.dp),
    )
}
