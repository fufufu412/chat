package com.example.chat.infra.llm.providers.doubao

import com.google.gson.annotations.SerializedName

// ============================================================
// Doubao 专属数据类
// ============================================================

/**
 * Doubao API request format
 */
data class DoubaoRequest(
    val model: String,
    val input: List<DoubaoInput>,
    @SerializedName("stream") val stream: Boolean = false,
    val preprocessConfigs: DoubaoPreprocessConfigs? = null,
    val tools: List<DoubaoTool>? = null
)

/**
 * Doubao request for sending tool results back to LLM (follow-up request)
 */
data class DoubaoToolResultRequest(
    val model: String,
    @SerializedName("previous_response_id")
    val previousResponseId: String,
    val input: List<DoubaoToolResultInput>,
    val tools: List<DoubaoTool>? = null
)

data class DoubaoToolResultInput(
    val type: String = "function_call_output",
    @SerializedName("call_id")
    val callId: String? = null,
    val output: String? = null,
    val text: String? = null,  // 用于 input_text 类型
    @SerializedName("image_url")
    val imageUrl: String? = null  // 用于 input_image 类型
)

/**
 * Doubao tool definition for function calling
 * Flat structure matching Doubao API format:
 * {"type": "function", "name": "...", "description": "...", "parameters": {...}}
 */
data class DoubaoTool(
    val type: String = "function",
    val name: String,
    val description: String,
    val parameters: DoubaoParameters
)

data class DoubaoParameters(
    val type: String = "object",
    val properties: Map<String, DoubaoProperty>
)

data class DoubaoProperty(
    val type: String,
    val description: String? = null
)

data class DoubaoInput(
    val role: String,
    val content: List<DoubaoContent>
)

data class DoubaoContent(
    val type: String,
    val text: String? = null,
    @SerializedName("image_url")
    val imageUrl: String? = null,
    @SerializedName("file_id")
    val fileId: String? = null,
)

/**
 * Doubao API response format
 */
data class DoubaoResponse(
    val id: String?,
    val model: String?,
    val output: List<DoubaoOutput>?,
    val usage: DoubaoUsage?
)

data class DoubaoOutput(
    val id: String?,
    val type: String?,  // "reasoning", "message", or "function_call"
    val content: List<DoubaoOutputContent>?,
    val summary: List<DoubaoSummaryContent>?,
    // Function call fields (when type="function_call")
    val name: String?,
    val arguments: String?,
    @SerializedName("call_id")
    val callId: String?,
    val status: String?
)

data class DoubaoOutputContent(
    val type: String?,
    val text: String?
)

data class DoubaoSummaryContent(
    val type: String?,
    val text: String?
)

data class DoubaoUsage(
    val outputTokens: Int?,
    val inputTokens: Int?
)

/**
 * Doubao File Upload Response
 */
data class DoubaoFileResponse(
    val id: String?,
    val `object`: String?,
    val bytes: Int?,
    val createdAt: Long?,
    val expireAt: Long?,
    val fileName: String?,
    val mimeType: String?,
    val purpose: String?,
    val status: String?,
    val preprocessConfigs: DoubaoPreprocessConfigs?
)

data class DoubaoPreprocessConfigs(
    val video: DoubaoVideoConfig?
)

data class DoubaoVideoConfig(
    val fps: Double?
)
