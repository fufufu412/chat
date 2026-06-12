package com.example.chat.infra.llm

import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.protocol.ToolDefinition

/**
 * LLM Connector interface
 */
interface LLMConnector {
    suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse>
    suspend fun streamComplete(request: ChatCompletionRequest, callback: (String) -> Unit): Result<Unit>
    /**
     * Send tool execution results back to LLM and get final response
     * Used for MCP tool call flow: execute tool -> send results to LLM -> get final answer
     */
    suspend fun completeWithToolResults(
        previousResponseId: String,
        toolResults: List<ToolResult>,
        model: String,
        tools: List<ToolDefinition>? = null
    ): Result<ChatCompletionResponse> = Result.failure(
        NotImplementedError("This provider does not support tool result follow-up")
    )

    /**
     * Send image to LLM for analysis (used for screenshot tools, etc.)
     * This starts a new request with the image as user message content
     */
    suspend fun completeWithImage(
        imageBase64: String,
        prompt: String,
        model: String,
        tools: List<ToolDefinition>? = null
    ): Result<ChatCompletionResponse> = Result.failure(
        NotImplementedError("This provider does not support image input")
    )
}

/**
 * Tool execution result for sending back to LLM
 */
data class ToolResult(
    val callId: String,
    val output: String,
    val imageBase64: String? = null  // 图片 Base64 数据（用于截图等工具）
)

/**
 * Extended request with auth info
 */
data class ChatCompletionRequest(
    val model: String,
    val messages: List<Any>,
    val stream: Boolean = false,
    val temperature: Float = 0.7f,
    val maxTokens: Int = 1000,
    val tools: List<ToolDefinition>? = null,
    val contextWindow: Int = 10,
    val apiKey: String,
    val url: String,
    /** 额外请求参数，如 thinking={"type":"disabled"} 关闭推理模型的深度思考 */
    val extraParams: Map<String, Any>? = null
)

/**
 * Provider info for UI display
 */
data class ProviderInfo(
    val id: String,
    val name: String,
    val models: String,
    val defaultBaseUrl: String
)
