package com.example.chat.ui.official.agent.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.ui.official.agent.model.AgentConnectionState
import com.example.chat.ui.official.agent.model.AgentSession
import com.example.chat.ui.official.agent.theme.AgentColors

@Composable
internal fun AgentTopBar(
    connection: AgentConnectionState,
    currentSession: AgentSession?,
    currentModel: String?,
    onBackClick: () -> Unit,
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
                    text = currentModel?.let { "${agentTypeLabel(currentSession?.agentType)} · 已连接 $it" }
                        ?: agentTypeLabel(currentSession?.agentType),
                    fontSize = 12.sp,
                    color = AgentColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
