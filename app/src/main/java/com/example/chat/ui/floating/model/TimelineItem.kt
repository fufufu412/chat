package com.example.chat.ui.floating.model

/**
 * 时间线项目基类
 * 用于渲染类似终端的交互日志
 */
sealed class TimelineItem {
    abstract val id: String
    abstract val timestamp: Long

    /**
     * 用户消息
     */
    data class UserMessage(
        override val id: String,
        override val timestamp: Long,
        val content: String,
        val imageUrl: String? = null
    ) : TimelineItem()

    /**
     * AI 消息
     */
    data class AssistantMessage(
        override val id: String,
        override val timestamp: Long,
        val content: String,
        val isStreaming: Boolean = false
    ) : TimelineItem()

    /**
     * 工具调用日志
     * 终端风格渲染：
     * → tool_name
     *   param: value
     * ✓ success (1.2s)
     */
    data class ToolCallLog(
        override val id: String,
        override val timestamp: Long,
        val toolName: String,
        val toolCallId: String? = null,
        val arguments: Map<String, String> = emptyMap(),
        val status: ToolCallStatus = ToolCallStatus.RUNNING,
        val result: String? = null,
        val durationMs: Long? = null
    ) : TimelineItem()

    /**
     * 思考状态指示器
     */
    data class ThinkingIndicator(
        override val id: String,
        override val timestamp: Long,
        val message: String = "思考中..."
    ) : TimelineItem()
}

/**
 * 工具调用状态
 */
enum class ToolCallStatus {
    RUNNING,    // 执行中 - 蓝色
    SUCCESS,    // 成功 - 绿色
    ERROR       // 失败 - 红色
}

/**
 * 时间线状态
 */
data class TimelineState(
    val items: List<TimelineItem> = emptyList(),
    val isAtBottom: Boolean = true
)
