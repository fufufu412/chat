package com.example.chat.ui.official.agent.components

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.ui.official.agent.theme.AgentColors

internal val PERMISSION_MODES = listOf(
    "default" to "默认",
    "acceptEdits" to "允许编辑",
    "plan" to "计划模式",
    "bypassPermissions" to "免确认",
)

@Composable
internal fun AgentPromptInput(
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
