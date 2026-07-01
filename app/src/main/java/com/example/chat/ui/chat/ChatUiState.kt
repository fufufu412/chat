package com.example.chat.ui.chat

import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.error.UiError
import com.example.chat.core.memory.Sender
import com.example.chat.core.protocol.MCPToolWithEnabled
import com.example.chat.core.role.BotRole

/**
 * Chat UI State
 */
data class ChatUiState(
    val sessionId: String = "",
    val messages: List<ChatUiMessage> = emptyList(),
    val currentRole: BotRole? = null,
    val isLoading: Boolean = false,
    val isTyping: Boolean = false,
    val typingMessage: String = "思考中...",
    val isGeneratingImage: Boolean = false,
    @Deprecated("Use uiError")
    val error: String? = null,
    val uiError: UiError? = null,
    val inputText: String = "",
    val isRecording: Boolean = false,
    val recordingDuration: Int = 0,  // 录音时长（秒）
    val liveTranscription: String = "",  // 实时语音识别文字（录音过程中显示在浮层）
    val isSpeaking: Boolean = false,
    val ttsEnabled: Boolean = true,  // TTS 开关状态
    val availableTools: List<MCPToolWithEnabled> = emptyList(),
    val enabledToolIds: Set<String> = emptySet(),
    val isToolsExpanded: Boolean = false,
    val currentToolCalls: List<ToolCallInfo> = emptyList(),  // MCP tool calls in progress
    val isWaitingForToolResults: Boolean = false,  // 是否正在等待工具执行结果
    val isInForeground: Boolean = true,  // 应用是否在前台
    val botEmotionState: BotEmotionState = BotEmotionState.neutral(),  // Bot情绪状态
    val quotedMessage: QuotedMessage? = null,  // 引用的消息
    val isInitialLoading: Boolean = true,  // 首次加载状态，用于显示加载动画
    val isVoiceInputMode: Boolean = false,  // 是否处于语音输入模式
    val modelId: String? = null,  // 当前模型 ID
    val provider: String? = null,  // 当前 Provider
    val contextWindow: Int = 0,  // 当前模型上下文窗口（token 数），0 = 未知
    /** 当前请求的上下文占用 token 数（Planner promptTokens 峰值），用于显示上下文窗口占用率 */
    val orchestratorTokensUsed: Int = 0
)

/**
 * 引用的消息数据类
 */
data class QuotedMessage(
    val messageId: String,
    val sender: String,  // 发送者名称
    val content: String,  // 引用的内容
    val isImage: Boolean = false,  // 是否是图片消息
    val imageUrl: String? = null,  // 图片 URL（用于显示）
    val imageBase64: String? = null  // 图片 Base64（用于发送给 LLM）
)

/**
 * 语音通话状态
 */
enum class VoiceCallStatus {
    COMPLETED,   // 已完成
    CANCELLED,   // 已取消
    MISSED       // 未接听
}

/**
 * 语音通话发起方
 */
enum class VoiceCallCaller {
    USER,   // 用户发起
    BOT     // AI 发起（预留）
}

/**
 * 语音通话记录元数据
 */
data class VoiceCallMetadata(
    val durationSeconds: Int,        // 通话时长（秒）
    val status: VoiceCallStatus,     // 通话状态
    val caller: VoiceCallCaller      // 发起方
)

/**
 * MCP Tool Call Info for UI display
 * @param resultTimestamp 结果设置的时间戳，用于判断是否过期
 */
data class ToolCallInfo(
    val id: String,
    val name: String,
    val arguments: String,
    val result: String? = null,
    val isLoading: Boolean = true,
    val error: String? = null,
    val resultTimestamp: Long = 0L  // 结果设置的时间戳
)

/**
 * Chat UI Message
 */
data class ChatUiMessage(
    val id: String,
    val sender: Sender,
    val type: String,  // TEXT, VOICE, IMAGE, EMOJI, MULTI, VOICE_CALL, TTS_AUDIO, MCP_APP
    val content: String,
    val timestamp: Long,
    val intent: String? = null,
    val imageUrl: String? = null,      // Remote image URL (from AI response)
    val localImageUri: String? = null, // Local image URI (user attached) - 第一张图片用于显示
    val imageUris: List<String> = emptyList(),  // 所有图片URI列表（多图支持）
    val emojis: List<String>? = null,
    val hideTextInBubble: Boolean = false,  // 表情包消息时隐藏气泡中的文本，只显示图片
    val quotedMessage: QuotedMessage? = null,  // 引用的消息（显示在气泡上方）
    val logMessageId: String? = null,   // 用于关联日志的消息ID（MultiModalResponse拆分的消息共享同一个logMessageId）
    val voiceCallMetadata: VoiceCallMetadata? = null,  // 语音通话记录元数据

    // TTS 音频信息
    val audioFilePath: String? = null,  // WAV 文件路径
    val audioDuration: Int = 0,          // 音频时长（秒）
    val isAudioLoading: Boolean = false,  // 是否正在生成音频

    // MCP App 信息
    val mcpAppUri: String? = null,       // UI 资源 URI (ui://xxx)
    val mcpAppServerId: String? = null,  // MCP Server ID
    val mcpAppToolName: String? = null,  // MCP 服务名称（用于显示）
    val mcpAppTtlExpiresAt: Long = 0L,    // TTL 过期时间戳（类似 Redis TTL，点击重新加载时续期）
    val mcpAppSessionId: String? = null,  // Claude Code sessionId（ClaudeCodeTool 专属，HTML 端用于轮询流式状态）

    // 文件消息信息
    val filePath: String? = null,
    val fileName: String? = null,
    val fileType: String? = null,
    val fileSize: Long = 0L,
    /**
     * 当文件来自 SkillGeneratorTool 的 createSkill/updateSkill 时携带 skill id，
     * FileMessageViewHolder 据此把"长按"行为切到"打开 SkillManager"。
     * 普通 createFile 时为 null，保持原有"分享"长按行为。
     */
    val skillId: String? = null,
    val isRevoked: Boolean = false  // 是否已撤回
)

/**
 * 用户发送的附件文件（已复制到本地、已解析）
 */
data class AttachedFile(
    val filePath: String,
    val fileName: String,
    val fileType: String,
    val fileSize: Long
)

/**
 * UI Event
 */
sealed class ChatUiEvent {
    data class SendMessage(val text: String, val imageUris: List<String> = emptyList(), val hideTextInBubble: Boolean = false) : ChatUiEvent()
    data class SendMessageWithFiles(
        val text: String,
        val files: List<AttachedFile>,
        val imageUris: List<String> = emptyList()
    ) : ChatUiEvent()
    data class SendVoice(val audioData: ByteArray) : ChatUiEvent() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as SendVoice

            if (!audioData.contentEquals(other.audioData)) return false

            return true
        }

        override fun hashCode(): Int {
            return audioData.contentHashCode()
        }
    }

    data class SendImage(val imageUri: String) : ChatUiEvent()
    data class SendEmoji(
        val stickerName: String,
        val stickerDescription: String,
        val emotionTags: List<String>,
        val imageUri: String
    ) : ChatUiEvent()
    data object StartRecording : ChatUiEvent()
    data object StopRecording : ChatUiEvent()
    data object CancelRecording : ChatUiEvent()
    data object ToggleRole : ChatUiEvent()
    data class SelectRole(val roleId: String) : ChatUiEvent()
    data object ClearChat : ChatUiEvent()
    data object Retry : ChatUiEvent()
    data object DismissError : ChatUiEvent()
    data object RefreshRole : ChatUiEvent()
    data object RefreshModelInfo : ChatUiEvent()  // 刷新当前模型上下文窗口信息
    data class ToggleTool(val toolId: String) : ChatUiEvent()
    data object ToggleToolsPanel : ChatUiEvent()
    data object RefreshTools : ChatUiEvent()
    data object ToggleSpeaker : ChatUiEvent()
    data object ToggleExpandMenu : ChatUiEvent()  // 展开/收起 + 按钮菜单
    data object ToggleEmojiPicker : ChatUiEvent()  // 显示/隐藏表情包选择器
    data object ToggleVoiceInputMode : ChatUiEvent()  // 切换语音/文本输入模式
    data class QuoteMessage(val messageId: String, val sender: String, val content: String, val isImage: Boolean = false, val imageUrl: String? = null, val imageBase64: String? = null) : ChatUiEvent()  // 引用消息
    data object RemoveQuote : ChatUiEvent()  // 取消引用
    data class UpdateInputText(val text: String) : ChatUiEvent()  // 更新输入框文本
    data object SaveDraft : ChatUiEvent()  // 保存草稿
    data object StopGeneration : ChatUiEvent()  // 停止 Agent 生成
    data class RevokeMessage(val messageId: String) : ChatUiEvent()  // 撤回消息
    data class DeleteMessage(val messageId: String) : ChatUiEvent()  // 删除消息
}
