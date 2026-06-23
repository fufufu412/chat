package com.example.chat.core.protocol

import com.google.gson.annotations.SerializedName

/**
 * Internal IPC message types
 */
enum class MessageType {
    INTENT_RECOGNIZE,
    GENERATE_RESPONSE,
    TOOL_CALL,
    MEMORY_QUERY,
    ROLE_SWITCH,
    MODEL_SWITCH
}

/**
 * IPC Status
 */
enum class Status {
    SUCCESS,
    ERROR,
    PARTIAL,
    TIMEOUT
}

/**
 * IPC Request
 */
data class IPCRequest(
    @SerializedName("id") val id: String = java.util.UUID.randomUUID().toString(),
    @SerializedName("type") val type: MessageType,
    @SerializedName("payload") val payload: Map<String, Any>,
    @SerializedName("timestamp") val timestamp: Long = System.currentTimeMillis(),
    @SerializedName("source") val source: String,
    @SerializedName("target") val target: String
)

/**
 * IPC Response
 */
data class IPCResponse(
    @SerializedName("request_id") val requestId: String,
    @SerializedName("status") val status: Status,
    @SerializedName("payload") val payload: Map<String, Any>?,
    @SerializedName("error") val error: String?
)

/**
 * Chat message for protocol
 */
data class ChatMessage(
    @SerializedName("msg_id") val msgId: String = java.util.UUID.randomUUID().toString(),
    @SerializedName("session_id") val sessionId: String,
    @SerializedName("sender") val sender: String, // "user" or "bot"
    @SerializedName("type") val type: String, // "text", "voice", "image", "emoji", "multi"
    @SerializedName("content") val content: MessageContent,
    @SerializedName("metadata") val metadata: MessageMetadata,
    @SerializedName("references") val references: List<MessageReference> = emptyList()
)

/**
 * Message content
 */
data class MessageContent(
    @SerializedName("text") val text: String? = null,
    @SerializedName("audio_url") val audioUrl: String? = null,
    @SerializedName("image_url") val imageUrl: String? = null,
    @SerializedName("emojis") val emojis: List<String>? = null,
    @SerializedName("raw_data") val rawData: String? = null
)

/**
 * Message metadata
 */
data class MessageMetadata(
    @SerializedName("intent") val intent: String? = null,
    @SerializedName("confidence") val confidence: Float = 0f,
    @SerializedName("model") val model: String? = null,
    @SerializedName("role_id") val roleId: String? = null,
    @SerializedName("timestamp") val timestamp: Long = System.currentTimeMillis(),
    @SerializedName("extra") val extra: Map<String, Any> = emptyMap()
)

/**
 * Message reference (e.g., MCP tool call)
 */
data class MessageReference(
    @SerializedName("type") val type: String, // "mcp_tool", "web_search", etc.
    @SerializedName("tool_id") val toolId: String? = null,
    @SerializedName("result") val result: Map<String, Any>? = null
)

/**
 * API Request for chat completion
 */
data class ChatCompletionRequest(
    @SerializedName("model") val model: String,
    @SerializedName("messages") val messages: List<APIMessage>,
    @SerializedName("stream") val stream: Boolean = false,
    @SerializedName("temperature") val temperature: Float = 0.7f,
    @SerializedName("max_tokens") val maxTokens: Int = 1000,
    @SerializedName("tools") val tools: List<ToolDefinition>? = null
)

/**
 * Content block for multimodal messages
 */
data class ContentBlock(
    @SerializedName("type") val type: String, // "text" or "image_url"
    @SerializedName("text") val text: String? = null,
    @SerializedName("image_url") val imageUrl: ImageUrlBlock? = null
)

/**
 * Image URL block for multimodal messages
 */
data class ImageUrlBlock(
    @SerializedName("url") val url: String, // base64 or URL
    @SerializedName("detail") val detail: String = "low" // "low", "high", "auto"
)

/**
 * API Message format - supports both text and multimodal content
 */
data class APIMessage(
    @SerializedName("role") val role: String, // "system", "user", "assistant", "tool"
    @SerializedName("content") val content: String, // For simple text messages
    @SerializedName("name") val name: String? = null,
    @SerializedName("tool_calls") val toolCalls: List<ToolCall>? = null,
    @SerializedName("tool_call_id") val toolCallId: String? = null // For role="tool" response messages
)

/**
 * API Message with multimodal content (images)
 */
data class MultimodalAPIMessage(
    @SerializedName("role") val role: String,
    @SerializedName("content") val content: List<ContentBlock>,
    @SerializedName("name") val name: String? = null
)

/**
 * Tool definition for API
 */
data class ToolDefinition(
    @SerializedName("type") val type: String = "function",
    @SerializedName("function") val function: FunctionDefinition
)

data class FunctionDefinition(
    @SerializedName("name") val name: String,
    @SerializedName("description") val description: String,
    @SerializedName("parameters") val parameters: Map<String, Any>
)

/**
 * API Response
 */
data class ChatCompletionResponse(
    @SerializedName("id") val id: String,
    @SerializedName("object") val `object`: String = "chat.completion",
    @SerializedName("created") val created: Long,
    @SerializedName("model") val model: String,
    @SerializedName("choices") val choices: List<Choice>,
    @SerializedName("usage") val usage: Usage
)

data class Choice(
    @SerializedName("index") val index: Int,
    @SerializedName("message") val message: APIMessage,
    @SerializedName("finish_reason") val finishReason: String,
    @SerializedName("tool_calls") val toolCalls: List<ToolCall>? = null
)

/**
 * Tool call from LLM response
 */
data class ToolCall(
    @SerializedName("id") val id: String,
    @SerializedName("type") val type: String = "function",
    @SerializedName("function") val function: ToolCallFunction
)

data class ToolCallFunction(
    @SerializedName("name") val name: String,
    @SerializedName("arguments") val arguments: String  // JSON string of arguments
)

data class Usage(
    @SerializedName("prompt_tokens") val promptTokens: Int = 0,
    @SerializedName("completion_tokens") val completionTokens: Int = 0,
    @SerializedName("total_tokens") val totalTokens: Int = 0,
    @SerializedName("completion_tokens_details") val completionTokensDetails: CompletionTokensDetails? = null,
    /**
     * Prompt 中命中缓存的 token 数（OpenAI 风格嵌套字段）。
     * Anthropic 通过 `cache_creation_input_tokens` + `cache_read_input_tokens` 区分；
     * DeepSeek 通过 `prompt_cache_hit_tokens` 平铺；
     * OpenAI / OpenRouter 通过 `prompt_tokens_details.cached_tokens` 嵌套。
     * 为统一接口，本字段优先取嵌套结构。
     */
    @SerializedName("prompt_tokens_details") val promptTokensDetails: PromptTokensDetails? = null,
    /** DeepSeek 风格平铺字段 */
    @SerializedName("prompt_cache_hit_tokens") val promptCacheHitTokens: Int = 0,
    /** Anthropic 风格：本轮写入缓存的 token */
    @SerializedName("cache_creation_input_tokens") val cacheCreationInputTokens: Int = 0,
    /** Anthropic 风格：本轮从缓存读取的 token */
    @SerializedName("cache_read_input_tokens") val cacheReadInputTokens: Int = 0
)

/**
 * OpenAI / OpenRouter 风格的 prompt_tokens_details 嵌套对象。
 */
data class PromptTokensDetails(
    @SerializedName("cached_tokens") val cachedTokens: Int = 0
)

/**
 * completion_tokens 详情（推理模型返回 reasoning_tokens）
 *
 * DeepSeek/Qwen 等推理模型在 usage 中返回此字段，区分思考 token 和内容 token。
 * MiniMax 等不返回此字段，Gson 反序列化时默认为 null。
 */
data class CompletionTokensDetails(
    @SerializedName("reasoning_tokens") val reasoningTokens: Int = 0
)
