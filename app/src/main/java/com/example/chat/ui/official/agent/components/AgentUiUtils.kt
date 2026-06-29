package com.example.chat.ui.official.agent.components

import com.example.chat.infra.cag.AgentType
import com.example.chat.ui.official.agent.model.MessageBlock
import com.example.chat.ui.official.agent.model.TaskState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

internal fun agentTypeLabel(agentType: AgentType?): String = when (agentType) {
    AgentType.Claude -> "Claude"
    AgentType.Gemini -> "Gemini"
    AgentType.Codex -> "Codex"
    AgentType.Mcp -> "MCP"
    AgentType.OpenAI -> "OpenAI"
    null -> "未选择"
}

internal fun isTaskRunning(blocks: List<MessageBlock>): Boolean {
    val lastStatus = blocks.lastOrNull { it is MessageBlock.TaskStatus } as? MessageBlock.TaskStatus
    return lastStatus?.state == TaskState.Running
}

internal fun formatTime(timestamp: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))

internal fun formatRelativeTime(timestamp: Long): String {
    val diff = System.currentTimeMillis() - timestamp
    return when {
        diff < TimeUnit.MINUTES.toMillis(1) -> "刚刚"
        diff < TimeUnit.HOURS.toMillis(1) -> "${diff / TimeUnit.MINUTES.toMillis(1)}分钟前"
        diff < TimeUnit.DAYS.toMillis(1) -> "${diff / TimeUnit.HOURS.toMillis(1)}小时前"
        diff < TimeUnit.DAYS.toMillis(7) -> "${diff / TimeUnit.DAYS.toMillis(1)}天前"
        else -> SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date(timestamp))
    }
}
