package com.example.chat.ui.official.agent.model

import com.example.chat.infra.cag.AgentType
import com.example.chat.infra.cag.SessionId
import com.example.chat.infra.cag.TaskId
import kotlinx.serialization.Contextual
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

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
    val workingDir: String = "",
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
 *
 * 关键：task 相关块通过 [taskId] 关联，使流式输出/状态/进度能按 task 聚合，
 * 避免不同 task 的内容串区、同一 task 的状态多次重复渲染。
 * [timestamp] 用于列表时间戳分组显示。
 */
@Serializable
sealed class MessageBlock {
    abstract val id: String
    abstract val timestamp: Long

    /** 用户消息（右侧气泡） */
    @Serializable
    data class User(
        val text: String,
        override val timestamp: Long = System.currentTimeMillis(),
    ) : MessageBlock() {
        override val id: String = "user-${USER_SEQ.incrementAndGet()}"
    }

    /** 思考块（流式，按 taskId 聚合） */
    @Serializable
    data class Thinking(
        val text: String = "",
        val isStreaming: Boolean = true,
        @Contextual val taskId: TaskId,
        override val timestamp: Long = System.currentTimeMillis(),
        override val id: String = UUID.randomUUID().toString(),
    ) : MessageBlock()

    /** 输出块（流式，按 taskId 聚合） */
    @Serializable
    data class Output(
        val text: String = "",
        val isStreaming: Boolean = true,
        @Contextual val taskId: TaskId,
        override val timestamp: Long = System.currentTimeMillis(),
        override val id: String = UUID.randomUUID().toString(),
    ) : MessageBlock()

    /**
     * 工具调用（ToolCall + ToolResult 按 callId 合并到同一块，渲染为可折叠卡片）。
     * - [toolInput]：调用输入（来自 ToolCall 事件）
     * - [result]：调用结果（来自 ToolResult 事件），为空表示尚未返回
     */
    @Serializable
    data class ToolCall(
        val toolName: String,
        val toolInput: JsonElement? = null,
        val callId: String? = null,
        @Contextual val taskId: TaskId? = null,
        val result: JsonElement? = null,
        override val timestamp: Long = System.currentTimeMillis(),
        override val id: String = UUID.randomUUID().toString(),
    ) : MessageBlock()

    /** 进度（按 taskId upsert，同一 task 进度更新同一块） */
    @Serializable
    data class Progress(
        val percent: Float,
        val message: String? = null,
        @Contextual val taskId: TaskId? = null,
        override val timestamp: Long = System.currentTimeMillis(),
        override val id: String = if (taskId != null) "progress-$taskId" else UUID.randomUUID().toString(),
    ) : MessageBlock()

    /** 任务状态（按 taskId upsert，单状态行随生命周期流转） */
    @Serializable
    data class TaskStatus(
        val state: TaskState,
        val error: String? = null,
        @Contextual val taskId: TaskId,
        override val timestamp: Long = System.currentTimeMillis(),
        override val id: String = "status-$taskId",
    ) : MessageBlock()

    companion object {
        private val USER_SEQ = AtomicLong(0L)
    }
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

// ---------------------------------------------------------------------------
// Agent 设置（工作目录 / 权限模式 / 最近工作目录）
// ---------------------------------------------------------------------------

/**
 * Agent 运行设置。由 UI 设置面板写入，[com.example.chat.ui.official.agent.service.AgentEventService.sendPrompt]
 * 发送 CreateTask 时读取。
 *
 * - [permissionMode]：权限模式，对齐 Claude Code（default / acceptEdits / plan / bypassPermissions）
 * - [recentDirs]：最近使用的工作目录，用于新建会话面板快捷填入
 */
@Serializable
data class AgentSettings(
    val permissionMode: String = "default",
    val recentDirs: List<String> = emptyList(),
)

/**
 * 各会话历史消息的持久化包装。
 *
 * 直接序列化 Map<SessionId, List<MessageBlock>> 时，Contextual 的 SessionId 作为 key
 * 需要额外配置；用 wrapper 包一层以 SessionId 字符串化为 key，稳定可靠。
 *
 * - [bySession]：sessionId 字符串 → 该会话的消息块列表
 */
@Serializable
data class SessionMessages(
    val bySession: Map<String, List<MessageBlock>> = emptyMap(),
)

