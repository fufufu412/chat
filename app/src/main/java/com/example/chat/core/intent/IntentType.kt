package com.example.chat.core.intent

/**
 * Intent types for user input classification
 */
enum class IntentType {
    /** General conversation */
    CHAT,

    /** Image generation request */
    IMAGE_GENERATE,

    /** Voice/audio input */
    VOICE_INPUT,

    /** System command */
    SYSTEM_COMMAND,

    /** MCP tool invocation */
    MCP_INVOKE,

    /** Bot role switch */
    ROLE_SWITCH,

    /** Model switch request */
    MODEL_SWITCH,

    /** 本地工具调用（打开应用、设置提醒、获取新闻等） */
    LOCAL_TOOL_CALL,

    /** Unknown intent */
    UNKNOWN
}

/**
 * Sentiment analysis result
 */
enum class Sentiment {
    POSITIVE,
    NEUTRAL,
    NEGATIVE,
    MIXED
}

/**
 * Entity extracted from user input
 */
data class Entity(
    val type: String,
    val value: String,
    val confidence: Float,
    val startIndex: Int,
    val endIndex: Int
)

/**
 * Intent recognition result
 */
data class IntentResult(
    val intent: IntentType,
    val entities: List<Entity>,
    val sentiment: Sentiment,
    val confidence: Float,
    val rawEntities: Map<String, Any>,
    val originalText: String,
    val processingTimeMs: Long
) {
    companion object {
        /**
         * 创建默认的 CHAT 意图结果（用于识别失败时）
         */
        fun defaultChat(originalText: String): IntentResult {
            return IntentResult(
                intent = IntentType.CHAT,
                entities = emptyList(),
                sentiment = Sentiment.NEUTRAL,
                confidence = 0.5f,
                rawEntities = emptyMap(),
                originalText = originalText,
                processingTimeMs = 0
            )
        }
    }
}

/**
 * User input wrapper
 */
data class UserInput(
    val text: String?,
    val audioData: ByteArray?,
    val imageData: ByteArray?,
    val sessionId: String,
    val timestamp: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as UserInput
        return text == other.text &&
               audioData?.contentEquals(other.audioData) == true &&
               imageData?.contentEquals(other.imageData) == true &&
               sessionId == other.sessionId
    }

    override fun hashCode(): Int {
        var result = text?.hashCode() ?: 0
        result = 31 * result + (audioData?.contentHashCode() ?: 0)
        result = 31 * result + (imageData?.contentHashCode() ?: 0)
        result = 31 * result + sessionId.hashCode()
        return result
    }
}
