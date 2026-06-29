package com.example.chat.ui.official.agent.model

import com.example.chat.infra.cag.AgentType
import com.example.chat.infra.cag.SessionId
import com.example.chat.infra.cag.TaskId
import kotlinx.serialization.Contextual
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// ---------------------------------------------------------------------------
// 会话与任务
// ---------------------------------------------------------------------------

/**
 * Agent 会话（一个 session 对应 gateway 端一个 --resume 链）
 */
@Serializable
data class AgentSession(
    @Contextual val id: SessionId,
    val agentType: AgentType,
    val title: String = "新会话",
    val createdAt: Long = System.currentTimeMillis(),
    val lastActiveAt: Long = System.currentTimeMillis(),
    val taskIds: List<@Contextual TaskId> = emptyList(),
)

/**
 * Agent 任务状态
 * 镜像 Rust 端 cug-task 状态机
 */
@Serializable
enum class TaskState {
    @SerialName("Created") Created,
    @SerialName("Queued") Queued,
    @SerialName("Running") Running,
    @SerialName("Completed") Completed,
    @SerialName("Failed") Failed,
    @SerialName("Cancelled") Cancelled,
    @SerialName("Timeout") Timeout,
}

@Serializable
data class AgentTask(
    @Contextual val id: TaskId,
    @Contextual val sessionId: SessionId,
    val agentType: AgentType,
    val prompt: String,
    val state: TaskState = TaskState.Created,
    val error: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

// ---------------------------------------------------------------------------
// 消息块（前端 messageStore 的镜像）
// ---------------------------------------------------------------------------

/**
 * 单个消息块
 */
sealed class MessageBlock {
    abstract val id: String

    /** 用户消息（右侧气泡） */
    data class User(val text: String) : MessageBlock() {
        override val id: String = "user-${text.hashCode()}"
    }

    /** 思考块（流式） */
    data class Thinking(
        val text: String = "",
        val isStreaming: Boolean = true,
        override val id: String = java.util.UUID.randomUUID().toString(),
    ) : MessageBlock()

    /** 输出块（流式） */
    data class Output(
        val text: String = "",
        val isStreaming: Boolean = true,
        override val id: String = java.util.UUID.randomUUID().toString(),
    ) : MessageBlock()

    /** 工具调用 */
    data class ToolCall(
        val toolName: String,
        val toolInput: JsonElement? = null,
        val callId: String? = null,
        override val id: String = java.util.UUID.randomUUID().toString(),
    ) : MessageBlock()

    /** 工具结果 */
    data class ToolResult(
        val toolName: String,
        val result: JsonElement? = null,
        val callId: String? = null,
        override val id: String = java.util.UUID.randomUUID().toString(),
    ) : MessageBlock()

    /** 进度 */
    data class Progress(
        val percent: Float,
        val message: String? = null,
        override val id: String = java.util.UUID.randomUUID().toString(),
    ) : MessageBlock()

    /** 任务状态（最终状态指示器） */
    data class TaskStatus(
        val state: TaskState,
        val error: String? = null,
        override val id: String = java.util.UUID.randomUUID().toString(),
    ) : MessageBlock()
}

// ---------------------------------------------------------------------------
// 权限请求
// ---------------------------------------------------------------------------

/**
 * 来自 gateway 的权限请求 / 确认请求
 */
sealed class PermissionRequest {
    abstract val id: String
    abstract val taskId: TaskId?
    abstract val toolName: String
    abstract val description: String

    data class Permission(
        override val id: String,
        override val taskId: TaskId?,
        override val toolName: String,
        override val description: String,
        val riskLevel: String,
    ) : PermissionRequest()

    data class Confirm(
        override val id: String,
        override val taskId: TaskId?,
        override val toolName: String,  // 对 ConfirmRequest 而言 gateway 未必给 toolName，固定为 "Confirm"
        override val description: String,  // 即 message 字段
    ) : PermissionRequest()
}

// ---------------------------------------------------------------------------
// 连接状态
// ---------------------------------------------------------------------------

@Serializable
enum class AgentConnectionState {
    @SerialName("Connected") Connected,
    @SerialName("Disconnected") Disconnected,
    @SerialName("Reconnecting") Reconnecting,
}
