package com.example.chat.ui.floating.model

import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.intent.IntentType
import com.example.chat.core.memory.Sender

/**
 * 悬浮窗聊天 UI 状态
 */
data class FloatingChatUiState(
    val inputText: String = "",
    val responseText: String = "",
    val isLoading: Boolean = false,
    val isTyping: Boolean = false,
    val typingMessage: String = "思考中...",
    val isRecording: Boolean = false,
    val recordingDuration: Int = 0,
    val liveTranscription: String = "",
    val isSpeaking: Boolean = false,
    val ttsEnabled: Boolean = true,
    val error: String? = null,
    val isVisible: Boolean = false,
    val botEmotionState: BotEmotionState = BotEmotionState.neutral(),
    // 消息历史（内存中，不持久化）
    val messages: List<FloatingChatMessage> = emptyList(),
    // 时间线项目 - 新的渲染模型
    val timelineItems: List<TimelineItem> = emptyList(),
    // 待发送的图片 URI
    val pendingImageUri: String? = null,
    // 屏幕共享状态
    val isScreenSharing: Boolean = false,
    // 工具调用信息
    val currentToolCalls: List<FloatingToolCallInfo> = emptyList(),
    // 当前意图
    val currentIntent: String? = null,
    // AI 状态
    val aiStatus: AiStatus = AiStatus.IDLE
)

/**
 * AI 状态枚举
 */
enum class AiStatus {
    IDLE,       // 在线
    THINKING,   // 思考中
    EXECUTING   // 执行中
}

/**
 * 工具调用信息
 */
data class FloatingToolCallInfo(
    val id: String,
    val name: String,
    val arguments: String,
    val result: String? = null,
    val isLoading: Boolean = true,
    val error: String? = null
)

/**
 * 悬浮窗聊天消息
 */
data class FloatingChatMessage(
    val id: String,
    val sender: Sender,
    val content: String,
    val timestamp: Long,
    val intent: IntentType? = null,
    val imageUrl: String? = null,      // 远程图片 URL（AI 响应）
    val localImageUri: String? = null  // 本地图片 URI（用户发送）
)

/**
 * 悬浮窗聊天事件
 */
sealed class FloatingChatEvent {
    data class SendMessage(val text: String, val imageUri: String? = null) : FloatingChatEvent()
    data object StartRecording : FloatingChatEvent()
    data object StopRecording : FloatingChatEvent()
    data object CancelRecording : FloatingChatEvent()
    data object ToggleSpeaker : FloatingChatEvent()
    data class UpdateInputText(val text: String) : FloatingChatEvent()
    data object DismissError : FloatingChatEvent()
    data object ClearChat : FloatingChatEvent()
    data class SelectImage(val imageUri: String) : FloatingChatEvent()
    data object RemoveImage : FloatingChatEvent()
}
