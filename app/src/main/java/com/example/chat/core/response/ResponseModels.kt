package com.example.chat.core.response

import com.example.chat.core.emotion.manager.BotEmotionHistory
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.emotion.behavior.BehaviorParams
import com.example.chat.core.protocol.ToolDefinition

/**
 * Response generation request
 *
 * 架构简化：
 * - intentName: 意图名称字符串（"CHAT"、"IMAGE_GENERATE" 等）
 * - originalText: 用户原始输入文本
 * - rawEntities: 附加数据（如 image_prompt）
 */
data class GenerationRequest(
    val intentName: String = "CHAT",
    val originalText: String = "",
    val rawEntities: Map<String, String> = emptyMap(),
    val confidence: Float = 1.0f,
    val context: com.example.chat.core.memory.ConversationContext,
    val role: com.example.chat.core.role.BotRole,
    val constraints: GenerationConstraints,
    val imageDataList: List<String> = emptyList(),  // Base64 encoded image data list for multimodal input (支持多图)
    val imageData: String? = null,  // 单张图片（兼容旧代码）
    val quotedImageData: String? = null,  // Base64 encoded quoted image data for multimodal input
    val tools: List<ToolDefinition>? = null,  // MCP tools to inject
    val userEmotionState: UserEmotionState? = null,  // User emotion state for emotional response
    val botEmotionState: BotEmotionState? = null,  // Bot emotion state for emotional response
    val emotionHistory: UserEmotionHistory? = null,  // User emotion history for trend analysis
    val behaviorParams: BehaviorParams? = null,  // Behavior params (continuous values)
    val botEmotionHistory: BotEmotionHistory? = null,  // Bot emotion history for remembering why angry/sad
    val messageId: String? = null,  // Message ID for logging purposes
    val locationInfo: LocationInfo? = null,  // 用户当前位置信息
    val serverSessionContext: String = ""  // MCP 服务会话上下文（服务名称 + sessionId）
)

/**
 * 用户位置信息
 */
data class LocationInfo(
    val latitude: Double,      // 纬度
    val longitude: Double,     // 经度
    val address: String? = null,  // 地址描述（如：北京市朝阳区）
    val city: String? = null   // 城市名称
)

/**
 * Generation constraints
 */
data class GenerationConstraints(
    val maxTokens: Int = 1000,
    val temperature: Float = 0.7f,
    val responseLength: ResponseLength = ResponseLength.MEDIUM,
    val format: ResponseFormat = ResponseFormat.TEXT
)

enum class ResponseLength {
    SHORT,
    MEDIUM,
    LONG
}

enum class ResponseFormat {
    TEXT,
    JSON,
    MARKDOWN
}

/**
 * Response interface
 */
sealed class Response {
    abstract val metadata: ResponseMetadata

    data class TextResponse(
        val text: String,
        override val metadata: ResponseMetadata,
        val toolCalls: List<ResponseToolCall>? = null
    ) : Response()

    data class VoiceResponse(
        val audioData: ByteArray,
        val duration: Long,
        override val metadata: ResponseMetadata
    ) : Response() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false
            other as VoiceResponse
            return audioData.contentEquals(other.audioData) && duration == other.duration
        }

        override fun hashCode(): Int {
            var result = audioData.contentHashCode()
            result = 31 * result + duration.hashCode()
            return result
        }
    }

    data class ImageResponse(
        val imageUrl: String,
        val prompt: String,
        override val metadata: ResponseMetadata
    ) : Response()

    data class EmojiResponse(
        val emojis: List<String>,
        override val metadata: ResponseMetadata
    ) : Response()

    data class MultiModalResponse(
        val components: List<Response>,
        override val metadata: ResponseMetadata
    ) : Response()

    data class ErrorResponse(
        val errorCode: Int,
        val message: String,
        override val metadata: ResponseMetadata
    ) : Response()
}

/**
 * Tool call from LLM response, converted to Response format
 */
data class ResponseToolCall(
    val id: String,
    val name: String,
    val arguments: String,
    val result: String? = null,  // Tool execution result, set after invoking the tool
    val isSuccess: Boolean = true  // Execution success flag, set by tool execution layer
)

/**
 * Response metadata
 */
data class ResponseMetadata(
    val model: String = "",
    val roleId: String = "",
    val intent: String = "CHAT",
    val confidence: Float = 0f,
    val processingTimeMs: Long = 0,
    val tokensUsed: Int = 0,
    val responseId: String = "",  // Original response ID from LLM provider (for tool call follow-up)
    val logMessageId: String = "",  // Message ID used for logging (to link with UI message)
    val extra: Map<String, Any> = emptyMap()
)

/**
 * Data class representing a single LLM interaction round for logging purposes
 */
data class RoundLogEntry(
    val roundIndex: Int,
    val responseStatusCode: Int,
    val modelUsed: String,
    val tokensUsed: Int,
    val processingTimeMs: Long,
    val toolCalls: List<ResponseToolCall>?,
    val responseSummary: String?,  // Extracted text summary from response
    val requestBody: String? = null,  // Full request body
    val responseBody: String? = null,  // Full response body
    val roundType: String = "INITIAL_CALL"  // Type of this round for UI display
)

/**
 * Collector for gathering round logs during multi-round LLM interactions
 */
class RoundLogCollector {
    private val _logs = mutableListOf<RoundLogEntry>()
    val logs: List<RoundLogEntry> get() = _logs

    fun addLog(log: RoundLogEntry) {
        _logs.add(log)
    }
}

/**
 * 统一响应出口的处理结果
 *
 * 包含经过情感/人格增强润色后的文本、可选贴纸、更新后的 Bot 情绪状态。
 */
data class ProcessedResponse(
    val text: String,
    val stickerFileName: String? = null,
    val botEmotionState: BotEmotionState? = null,
    val metadata: ProcessingMetadata = ProcessingMetadata()
)

/**
 * 响应处理过程的元数据
 */
data class ProcessingMetadata(
    val wasSummarized: Boolean = false,
    val emotionApplied: Boolean = false,
    val processingTimeMs: Long = 0
)