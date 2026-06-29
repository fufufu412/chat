@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.example.chat.ui.official.agent.components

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.R
import com.example.chat.infra.cag.AgentType
import com.example.chat.ui.official.agent.model.AgentSettings
import com.example.chat.ui.official.agent.model.PermissionRequest
import com.example.chat.ui.official.agent.theme.AgentColors

@Composable
internal fun NewSessionSheet(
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

@Composable
internal fun AgentSettingsSheet(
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
internal fun PermissionDialog(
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
internal fun AgentTypeBadge(agentType: AgentType?, size: Int = 16) {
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
