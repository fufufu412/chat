package com.example.chat.infra.llm.providers.anthropic

import android.util.Log
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.protocol.Choice
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolCallFunction
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.protocol.Usage
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.ContextLengthExceededException
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.llm.SharedHttpClient
import com.example.chat.infra.llm.stream.StreamCallback
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Anthropic Provider（迭代 3 实装）。
 *
 * Anthropic Messages API 与 OpenAI Chat Completions API 的核心差异：
 *
 * 1. System prompt 是请求体顶层 `system` 字符串,不是 messages 数组里的项
 * 2. 认证用 `x-api-key` header,不是 `Authorization: Bearer`
 * 3. 请求需要 `anthropic-version` header（当前用 2023-06-01）
 * 4. 响应 content 是 `[{type: "text", text: "..."}, {type: "tool_use", ...}]` 数组
 * 5. Usage 中用 `cache_read_input_tokens` / `cache_creation_input_tokens` 报告缓存命中
 * 6. 消息内的 `cache_control: {type: "ephemeral"}` 字段直接透传给 Anthropic（其原生协议支持）
 *
 * 本类负责：
 * - OpenAI → Anthropic 请求格式转换
 * - Anthropic → OpenAI 响应格式转换（让上游 LLMCaller 无需感知差异）
 * - cache_control 字段透传（已在 PromptCacheController 阶段标记到 APIMessage 上）
 */
class AnthropicProvider(private val config: ModelConfig) : LLMConnector {

    companion object {
        private const val TAG = "AnthropicProvider"

        /** Anthropic API base URL */
        private const val DEFAULT_BASE_URL = "https://api.anthropic.com"

        /** Anthropic API version header */
        private const val ANTHROPIC_VERSION = "2023-06-01"

        /** 重试状态码 */
        private val RETRYABLE_CODES = setOf(429, 529, 500, 502, 503)
    }

    private val gson = Gson()
    private val client = SharedHttpClient.client
    private val baseUrl: String
        get() = config.baseUrl.trimEnd('/').takeIf { it.isNotBlank() } ?: DEFAULT_BASE_URL

    // ─── 公开接口 ───

    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        return withContext(Dispatchers.IO) {
            try {
                val anthropicBody = buildAnthropicBody(request)
                val bodyJson = gson.toJson(anthropicBody)
                Log.d(TAG, "anthropic.request model=${request.model} msgs=${request.messages.size} bodyLen=${bodyJson.length}")

                val httpRequest = Request.Builder()
                    .url("$baseUrl/v1/messages")
                    .post(bodyJson.toRequestBody("application/json".toMediaTypeOrNull()))
                    .addHeader("x-api-key", request.apiKey)
                    .addHeader("anthropic-version", ANTHROPIC_VERSION)
                    .addHeader("Content-Type", "application/json")
                    .build()

                val call = client.newCall(httpRequest)
                val startTime = System.currentTimeMillis()

                val httpResp = suspendCancellableCoroutine<okhttp3.Response> { cont ->
                    cont.invokeOnCancellation { call.cancel() }
                    try { cont.resumeWith(Result.success(call.execute())) }
                    catch (e: Exception) { cont.resumeWith(Result.failure(e)) }
                }

                httpResp.use { resp ->
                    val elapsed = System.currentTimeMillis() - startTime

                    if (!resp.isSuccessful) {
                        val errorBody = resp.body?.string() ?: "Empty error body"
                        Log.e(TAG, "anthropic HTTP ${resp.code} (${elapsed}ms): $errorBody")
                        if (isContextLengthError(resp.code, errorBody)) {
                            return@withContext Result.failure(
                                ContextLengthExceededException(request.model, errorBody))
                        }
                        // 抛 LLMHttpException（携带 provider=anthropic + httpCode + errorBody），
                        // ErrorClassifier 会按 HTTP 状态码和 provider error 字段分类为 AgentError，
                        // 交由 ErrorPresenter 渲染成可爱风提示
                        return@withContext Result.failure(
                            com.example.chat.infra.llm.LLMHttpException(
                                provider = "anthropic",
                                httpCode = resp.code,
                                errorBody = errorBody
                            ))
                    }

                    val respBody = resp.body?.string()
                        ?: return@withContext Result.failure(Exception("Empty Anthropic response"))
                    Log.d(TAG, "anthropic response (${elapsed}ms, ${respBody.length} chars)")

                    val result = parseAnthropicResponse(request.model, respBody)
                    result.onSuccess { cr ->
                        Log.d(TAG, "anthropic parsed: contentLen=${cr.choices.firstOrNull()?.message?.content?.length ?: 0} " +
                            "toolCalls=${cr.choices.firstOrNull()?.let { c -> c.message.toolCalls?.size ?: c.toolCalls?.size } ?: 0} " +
                            "usage: prompt=${cr.usage.promptTokens} cached=${cr.usage.cacheReadInputTokens}")
                    }.onFailure { Log.w(TAG, "anthropic parse failed: ${it.message}") }
                    result
                }
            } catch (e: Exception) {
                Log.e(TAG, "anthropic complete failed: ${e.message}", e)
                Result.failure(e)
            }
        }
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: StreamCallback
    ): Result<ChatCompletionResponse> {
        // 迭代 3 初步: Anthropic SSE 协议(event: content_block_delta)与 OpenAI 风格不同,
        // 流式暂走非流式 complete 再通过 callback 推送内容。
        // 后续可单独实现 Anthropic SSE 解析器。
        Log.d(TAG, "anthropic streamComplete → fallback to complete (SSE protocol not yet adapted)")

        val result = complete(request)
        result.onSuccess { resp ->
            val content = resp.choices.firstOrNull()?.message?.content ?: ""
            callback.onDelta(com.example.chat.infra.llm.stream.StreamDelta.Content(content))
        }
        return result
    }

    // ─── Anthropic 请求体构建 ───

    /**
     * 从 OpenAI 风格的 ChatCompletionRequest 构建 Anthropic 风格请求体。
     *
     * 关键转换：
     * 1. 提取 role="system" 的消息作为顶层 `system` 字符串
     * 2. 剩余 messages 去除 system 角色,保留 user/assistant/tool
     * 3. 合并 content 和 tool_calls（Anthropic 的消息是结构数组而非简单字符串）
     * 4. tools 定义转为 Anthropic 格式（去掉 function wrapper）
     * 5. cache_control 字段原样透传（Anthropic 原生支持）
     */
    private fun buildAnthropicBody(request: ChatCompletionRequest): JsonObject {
        val root = JsonObject()
        root.addProperty("model", request.model)
        root.addProperty("max_tokens", request.maxTokens)

        // temperature: Anthropic 要求 0~1
        if (request.temperature > 0) {
            root.addProperty("temperature", request.temperature.toDouble())
        }

        // 提取 system prompt（顶层字段,不进 messages 数组）
        var systemText: String? = null
        val anthropicMessages = JsonArray()

        for (msg in request.messages) {
            when (msg) {
                is APIMessage -> {
                    if (msg.role == "system") {
                        systemText = msg.content
                    } else if (msg.role == "user" || msg.role == "assistant") {
                        val item = convertToAnthropicMessage(msg)
                        anthropicMessages.add(item)
                    } else if (msg.role == "tool") {
                        // tool 响应在 Anthropic 中是 user message + content block
                        val item = convertToolResultToAnthropic(msg)
                        anthropicMessages.add(item)
                    }
                }
                is com.example.chat.core.protocol.MultimodalAPIMessage -> {
                    val item = convertMultimodalToAnthropic(msg)
                    anthropicMessages.add(item)
                }
            }
        }

        systemText?.let { root.addProperty("system", it) }
        root.add("messages", anthropicMessages)

        // tools: 转为 Anthropic 格式
        if (!request.tools.isNullOrEmpty()) {
            val toolsArray = JsonArray()
            for (tool in request.tools) {
                val toolObj = JsonObject()
                toolObj.addProperty("name", tool.function.name)
                toolObj.addProperty("description", tool.function.description)
                toolObj.add("input_schema", gson.toJsonTree(tool.function.parameters))
                toolsArray.add(toolObj)
            }
            root.add("tools", toolsArray)
        }

        // tool_choice
        request.extraParams?.get("tool_choice")?.let {
            root.addProperty("tool_choice", it.toString())
        }

        return root
    }

    /**
     * 将 APIMessage 转为 Anthropic 消息格式。
     *
     * user 消息: {"role":"user", "content": "text" | [{type:"text", text:"..."}, ...]}
     * assistant 消息: {"role":"assistant", "content": [{type:"text", text:"..."}, {type:"tool_use", ...}]}
     *
     * cache_control 字段如果在 APIMessage 上已标记,Anthropic 原生支持,
     * Gson 会自动序列化——前提是 JSON 对象层级正确。
     * Anthropic 的 cache_control 放在 message 内部:
     *   {"role":"user", "content":[{"type":"text", "text":"...", "cache_control":{"type":"ephemeral"}}]}
     * 注意:cache_control 在 **content block** 层级,不是 message 层级(对 user/assistant)。
     * system 顶层字符串不支持 cache_control;但 Anthropic 自动缓存 system 字符串。
     */
    private fun convertToAnthropicMessage(msg: APIMessage): JsonObject {
        val item = JsonObject()
        item.addProperty("role", msg.role)

        // 构建 content 数组
        val contentArray = JsonArray()

        if (msg.content.isNotBlank()) {
            val textBlock = JsonObject()
            textBlock.addProperty("type", "text")
            textBlock.addProperty("text", msg.content)
            // cache_control 在 content block 层级
            if (msg.cacheControl != null) {
                textBlock.add("cache_control", gson.toJsonTree(msg.cacheControl))
            }
            contentArray.add(textBlock)
        }

        // tool_calls → Anthropic tool_use blocks
        if (!msg.toolCalls.isNullOrEmpty()) {
            for (tc in msg.toolCalls) {
                val toolBlock = JsonObject()
                toolBlock.addProperty("type", "tool_use")
                toolBlock.addProperty("id", tc.id)
                toolBlock.addProperty("name", tc.function.name)
                val input = try {
                    JsonParser.parseString(tc.function.arguments)
                } catch (_: Exception) {
                    JsonObject()
                }
                toolBlock.add("input", input)
                if (msg.cacheControl != null) {
                    toolBlock.add("cache_control", gson.toJsonTree(msg.cacheControl))
                }
                contentArray.add(toolBlock)
            }
        }

        item.add("content", contentArray)
        return item
    }

    private fun convertToolResultToAnthropic(msg: APIMessage): JsonObject {
        val item = JsonObject()
        item.addProperty("role", "user")
        val contentArray = JsonArray()
        val toolBlock = JsonObject()
        toolBlock.addProperty("type", "tool_result")
        toolBlock.addProperty("tool_use_id", msg.toolCallId ?: "")
        if (msg.content.isNotBlank()) {
            toolBlock.addProperty("content", msg.content)
        } else {
            toolBlock.addProperty("content", "(empty tool result)")
        }
        if (msg.cacheControl != null) {
            toolBlock.add("cache_control", gson.toJsonTree(msg.cacheControl))
        }
        contentArray.add(toolBlock)
        item.add("content", contentArray)
        return item
    }

    private fun convertMultimodalToAnthropic(
        msg: com.example.chat.core.protocol.MultimodalAPIMessage
    ): JsonObject {
        val item = JsonObject()
        item.addProperty("role", msg.role)
        val contentArray = JsonArray()
        for (block in msg.content) {
            if (block.type == "text" && block.text != null) {
                val textBlock = JsonObject()
                textBlock.addProperty("type", "text")
                textBlock.addProperty("text", block.text)
                contentArray.add(textBlock)
            } else if (block.type == "image_url" && block.imageUrl != null) {
                val imageBlock = JsonObject()
                imageBlock.addProperty("type", "image")
                val source = JsonObject()
                source.addProperty("type", "base64")
                source.addProperty("media_type", imageMediaType(block.imageUrl.url))
                source.addProperty("data", extractBase64(block.imageUrl.url))
                imageBlock.add("source", source)
                contentArray.add(imageBlock)
            }
        }
        item.add("content", contentArray)
        return item
    }

    // ─── Anthropic 响应解析（→ OpenAI 格式） ───

    /**
     * 将 Anthropic Messages API 响应转为 OpenAI 兼容 ChatCompletionResponse。
     *
     * Anthropic 响应格式:
     * ```
     * {
     *   "id": "msg_xxx",
     *   "type": "message",
     *   "role": "assistant",
     *   "content": [{"type":"text","text":"..."}, {"type":"tool_use","id":"...","name":"...","input":{...}}],
     *   "model": "claude-sonnet-4-20250514",
     *   "stop_reason": "end_turn" | "tool_use" | "max_tokens",
     *   "usage": {"input_tokens":..., "output_tokens":..., "cache_read_input_tokens":..., "cache_creation_input_tokens":...}
     * }
     * ```
     */
    private fun parseAnthropicResponse(model: String, responseBody: String): Result<ChatCompletionResponse> {
        return try {
            val root = gson.fromJson(responseBody, JsonObject::class.java)
            val contentArray = root.getAsJsonArray("content")

            // 分离文本与 tool_use
            val textParts = mutableListOf<String>()
            val toolCalls = mutableListOf<ToolCall>()

            for (block in contentArray) {
                val obj = block.asJsonObject
                val type = obj.get("type")?.asString ?: continue
                when (type) {
                    "text" -> {
                        obj.get("text")?.asString?.let { textParts.add(it) }
                    }
                    "tool_use" -> {
                        val id = obj.get("id")?.asString ?: continue
                        val name = obj.get("name")?.asString ?: "unknown"
                        val input = obj.get("input")?.toString() ?: "{}"
                        toolCalls.add(ToolCall(
                            id = id,
                            type = "function",
                            function = ToolCallFunction(name = name, arguments = input)
                        ))
                    }
                }
            }

            val combinedText = textParts.joinToString("\n")
            val stopReason = root.get("stop_reason")?.asString ?: "end_turn"

            // finish_reason 映射
            val finishReason = when (stopReason) {
                "end_turn" -> "stop"
                "tool_use" -> "tool_calls"
                "max_tokens" -> "length"
                else -> "stop"
            }

            // usage: Anthropic → OpenAI 兼容字段
            val usageObj = root.getAsJsonObject("usage")
            val inputTokens = usageObj.get("input_tokens")?.asInt ?: 0
            val outputTokens = usageObj.get("output_tokens")?.asInt ?: 0
            val cacheRead = usageObj.get("cache_read_input_tokens")?.asInt ?: 0
            val cacheCreated = usageObj.get("cache_creation_input_tokens")?.asInt ?: 0

            val usage = Usage(
                promptTokens = inputTokens,
                completionTokens = outputTokens,
                totalTokens = inputTokens + outputTokens,
                cacheReadInputTokens = cacheRead,
                cacheCreationInputTokens = cacheCreated
            )

            val choice = Choice(
                index = 0,
                message = APIMessage(
                    role = "assistant",
                    content = combinedText,
                    toolCalls = toolCalls.takeIf { it.isNotEmpty() }
                ),
                finishReason = finishReason,
                toolCalls = toolCalls.takeIf { it.isNotEmpty() }
            )

            val completionResponse = ChatCompletionResponse(
                id = root.get("id")?.asString ?: "",
                model = root.get("model")?.asString ?: model,
                created = System.currentTimeMillis() / 1000,
                choices = listOf(choice),
                usage = usage
            )

            Result.success(completionResponse)
        } catch (e: Exception) {
            Log.e(TAG, "parse anthropic response failed: ${e.message}", e)
            Result.failure(Exception("Failed to parse Anthropic response: ${e.message}"))
        }
    }

    // ─── 辅助 ───

    private fun isContextLengthError(httpCode: Int, errorBody: String): Boolean {
        if (httpCode !in listOf(400, 413)) return false
        val lower = errorBody.lowercase()
        return lower.contains("context_length_exceeded") ||
            lower.contains("maximum context length") ||
            lower.contains("too many tokens") ||
            lower.contains("prompt is too long") ||
            lower.contains("input is too long")
    }

    /** 从 `data:image/png;base64,xxx` 提取 MIME 类型 */
    private fun imageMediaType(dataUrl: String): String {
        return dataUrl.substringAfter("data:", "").substringBefore(";base64,").takeIf { it.isNotBlank() }
            ?: "image/png"
    }

    private fun extractBase64(dataUrl: String): String {
        return dataUrl.substringAfter(";base64,", "")
    }
}
