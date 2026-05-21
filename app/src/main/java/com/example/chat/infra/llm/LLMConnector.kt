package com.example.chat.infra.llm

import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.protocol.Choice
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.protocol.Usage
import com.example.chat.core.role.ModelConfig
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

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
    val url: String
)

/**
 * Default LLM Connector implementation
 */
@Singleton
class DefaultLLMConnector @Inject constructor(
    private val gson: Gson
) : LLMConnector {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        return withContext(Dispatchers.IO) {
            try {
                // Log tools being sent
                if (!request.tools.isNullOrEmpty()) {
                    android.util.Log.d("LLMConnector", "========== Sending ${request.tools.size} Tools to LLM ==========")
                    request.tools.forEachIndexed { index, tool ->
                        android.util.Log.d("LLMConnector", "Tool #$index: ${tool.function.name}")
                        android.util.Log.d("LLMConnector", "  Description: ${tool.function.description}")
                        android.util.Log.d("LLMConnector", "  Parameters: ${tool.function.parameters}")
                    }
                    android.util.Log.d("LLMConnector", "====================================================")
                }

                val json = gson.toJson(request)
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                val httpRequest = Request.Builder()
                    .url(request.url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${request.apiKey}")
                    .addHeader("Content-Type", "application/json")
                    .build()

                val response = client.newCall(httpRequest).execute()

                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        Exception("HTTP ${response.code}: ${response.message}")
                    )
                }

                val responseBody = response.body?.string()
                    ?: return@withContext Result.failure(Exception("Empty response"))

                val completionResponse = gson.fromJson(responseBody, ChatCompletionResponse::class.java)
                Result.success(completionResponse)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: (String) -> Unit
    ): Result<Unit> {
        return withContext(Dispatchers.IO) {
            try {
                val streamRequest = mutableMapOf(
                    "model" to request.model,
                    "messages" to request.messages,
                    "stream" to true,
                    "temperature" to request.temperature,
                    "max_tokens" to request.maxTokens
                )

                // Add tools if present
                request.tools?.let { tools ->
                    if (tools.isNotEmpty()) {
                        streamRequest["tools"] = tools
                    }
                }

                val json = gson.toJson(streamRequest)
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                val httpRequest = Request.Builder()
                    .url(request.url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${request.apiKey}")
                    .addHeader("Content-Type", "application/json")
                    .build()

                client.newCall(httpRequest).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(
                            Exception("HTTP ${response.code}: ${response.message}")
                        )
                    }

                    response.body?.let { responseBody ->
                        val source = responseBody.source()
                        val buffer = okio.Buffer()

                        while (!Thread.currentThread().isInterrupted) {
                            val bytesRead = source.read(buffer, 1024)
                            if (bytesRead == -1L) break

                            val line = buffer.readUtf8Line()
                            if (line != null && line.startsWith("data: ")) {
                                val data = line.removePrefix("data: ")
                                if (data != "[DONE]") {
                                    callback(data)
                                }
                            }
                        }
                    }
                }

                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }
}

/**
 * LLM Provider factory
 */
object LLMProviderFactory {
    /**
     * Supported providers:
     * - openai: OpenAI GPT models
     * - doubao: ByteDance Doubao (Volcano Engine)
     * - qwen: Alibaba Qwen models
     * - deepseek: DeepSeek models
     * - anthropic: Anthropic Claude models
     * - local: Local models (Ollama, etc.)
     */
    fun create(provider: String, config: ModelConfig): LLMConnector {
        return when (provider.lowercase()) {
            "openai" -> OpenAIProvider(config)
            "doubao", "volcano", "ark" -> DoubaoProvider(config)
            "qwen", "quest", "aliyun" -> QwenProvider(config)
            "deepseek" -> DeepSeekProvider(config)
            "anthropic" -> AnthropicProvider(config)
            "local" -> LocalProvider(config)
            else -> throw IllegalArgumentException("Unknown provider: $provider")
        }
    }

    /**
     * Get list of supported providers
     */
    fun supportedProviders(): List<ProviderInfo> = listOf(
        ProviderInfo("openai", "OpenAI", "GPT-4, GPT-4o, GPT-3.5", "https://api.openai.com/v1"),
        ProviderInfo("doubao", "豆包 (Doubao)", "Doubao-pro, Doubao-lite", "https://ark.cn-beijing.volces.com/api/v3"),
        ProviderInfo("qwen", "千问 (Qwen)", "Qwen-Turbo, Qwen-Plus, Qwen-Max", "https://dashscope.aliyuncs.com/compatible-mode/v1"),
        ProviderInfo("deepseek", "DeepSeek", "DeepSeek-V3, DeepSeek-Coder", "https://api.deepseek.com/v1"),
        ProviderInfo("anthropic", "Anthropic", "Claude-3.5, Claude-3", "https://api.anthropic.com/v1"),
        ProviderInfo("local", "本地 (Local)", "Ollama, vLLM 等", "http://localhost:11434/v1")
    )
}

/**
 * Provider info for UI display
 */
data class ProviderInfo(
    val id: String,
    val name: String,
    val models: String,
    val defaultBaseUrl: String
)

/**
 * OpenAI Provider
 */
class OpenAIProvider(private val config: ModelConfig) : LLMConnector {
    private val baseUrl = config.baseUrl.trimEnd('/') + "/chat/completions"
    private val connector = DefaultLLMConnector(com.google.gson.Gson())

    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        val extRequest = ChatCompletionRequest(
            model = request.model,
            messages = request.messages,
            stream = request.stream,
            temperature = request.temperature,
            maxTokens = request.maxTokens,
            tools = request.tools,
            contextWindow = request.contextWindow,
            apiKey = config.apiKey ?: "",
            url = baseUrl
        )
        return connector.complete(extRequest)
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: (String) -> Unit
    ): Result<Unit> {
        val extRequest = ChatCompletionRequest(
            model = request.model,
            messages = request.messages,
            stream = true,
            temperature = request.temperature,
            maxTokens = request.maxTokens,
            tools = request.tools,
            contextWindow = request.contextWindow,
            apiKey = config.apiKey ?: "",
            url = baseUrl
        )
        return connector.streamComplete(extRequest, callback)
    }
}

/**
 * Anthropic Provider (placeholder)
 */
class AnthropicProvider(private val config: ModelConfig) : LLMConnector {
    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        return Result.failure(Exception("Anthropic provider not implemented"))
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: (String) -> Unit
    ): Result<Unit> {
        return Result.failure(Exception("Anthropic streaming not implemented"))
    }
}

/**
 * Local Provider (Ollama, vLLM, etc.)
 */
class LocalProvider(private val config: ModelConfig) : LLMConnector {
    private val baseUrl = config.baseUrl.trimEnd('/') + "/chat/completions"
    private val connector = DefaultLLMConnector(com.google.gson.Gson())

    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        val extRequest = ChatCompletionRequest(
            model = request.model,
            messages = request.messages,
            stream = request.stream,
            temperature = request.temperature,
            maxTokens = request.maxTokens,
            tools = request.tools,
            contextWindow = request.contextWindow,
            apiKey = config.apiKey ?: "",
            url = baseUrl
        )
        return connector.complete(extRequest)
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: (String) -> Unit
    ): Result<Unit> {
        val extRequest = ChatCompletionRequest(
            model = request.model,
            messages = request.messages,
            stream = true,
            temperature = request.temperature,
            maxTokens = request.maxTokens,
            tools = request.tools,
            contextWindow = request.contextWindow,
            apiKey = config.apiKey ?: "",
            url = baseUrl
        )
        return connector.streamComplete(extRequest, callback)
    }
}

/**
 * Doubao Provider (ByteDance Volcano Engine / Ark)
 * API: https://www.volcengine.com/docs/82379/1263482
 */
class DoubaoProvider(private val config: ModelConfig) : LLMConnector {

    private val gson = com.google.gson.Gson()
    private val tag = "DoubaoProvider"

    // 共享 OkHttpClient：复用连接池 + 自动重试
    private val sharedClient = okhttp3.OkHttpClient.Builder()
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(60, java.util.concurrent.TimeUnit.SECONDS)  // 增大 writeTimeout，15MB 请求体需要更长时间
        .retryOnConnectionFailure(true)  // 自动重试连接失败（包括 Software caused connection abort）
        .build()

    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                // Build Doubao API request format (with image upload if needed)
                val doubaoRequest = buildDoubaoRequestWithUpload(request)
                val json = gson.toJson(doubaoRequest)
                android.util.Log.d(tag, "Request: $json")
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                // Use /responses endpoint (not /chat/completions)
                val url = config.baseUrl.trimEnd('/') + "/responses"

                val httpRequest = Request.Builder()
                    .url(url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${config.apiKey ?: ""}")
                    .addHeader("Content-Type", "application/json")
                    .build()

                val response = sharedClient.newCall(httpRequest).execute()

                if (!response.isSuccessful) {
                    val errorBody = response.body?.string() ?: "Empty response"
                    android.util.Log.e(tag, "Error Response: $errorBody")
                    return@withContext Result.failure(
                        Exception("HTTP ${response.code}: $errorBody")
                    )
                }

                val responseBody = response.body?.string()
                    ?: return@withContext Result.failure(Exception("Empty response"))

                android.util.Log.d(tag, "Raw Response: $responseBody")

                // Parse Doubao response and convert to standard format
                val doubaoResponse = gson.fromJson(responseBody, DoubaoResponse::class.java)
                android.util.Log.d(tag, "Parsed DoubaoResponse: $doubaoResponse")
                val completionResponse = convertToChatCompletionResponse(doubaoResponse, request.model)
                Result.success(completionResponse)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: (String) -> Unit
    ): Result<Unit> {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val doubaoRequest = buildDoubaoRequest(request)
                val json = gson.toJson(doubaoRequest)
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                val url = config.baseUrl.trimEnd('/') + "/responses"

                val httpRequest = Request.Builder()
                    .url(url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${config.apiKey ?: ""}")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Accept", "text/event-stream")
                    .build()

                sharedClient.newCall(httpRequest).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(
                            Exception("HTTP ${response.code}: ${response.message}")
                        )
                    }

                    response.body?.let { responseBody ->
                        val source = responseBody.source()
                        val buffer = okio.Buffer()

                        while (!Thread.currentThread().isInterrupted) {
                            val bytesRead = source.read(buffer, 1024)
                            if (bytesRead == -1L) break

                            val line = buffer.readUtf8Line()
                            if (line != null && line.startsWith("data: ")) {
                                val data = line.removePrefix("data: ")
                                if (data != "[DONE]") {
                                    callback(data)
                                }
                            }
                        }
                    }
                }

                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    /**、
     *
     * Build Doubao API request format
     * Note: Doubao /responses API has limited image support. For full vision support,
     * images should be uploaded to CDN first or use a different model/endpoint.
     * Here we extract text from multimodal messages and note the image.
     */
    private fun buildDoubaoRequest(request: ChatCompletionRequest): DoubaoRequest {
        val inputContent = mutableListOf<DoubaoContent>()

        for (msg in request.messages) {
            when (msg) {
                is com.example.chat.core.protocol.APIMessage -> {
                    when (msg.role) {
                        "system" -> {
                            inputContent.add(DoubaoContent(type = "input_text", text = msg.content))
                        }
                        "user" -> {
                            inputContent.add(DoubaoContent(type = "input_text", text = msg.content))
                        }
                        "assistant" -> {
                            inputContent.add(DoubaoContent(type = "input_text", text = "[助理]: ${msg.content}"))
                        }
                    }
                }
                is com.example.chat.core.protocol.MultimodalAPIMessage -> {
                    var hasImage = false
                    for (block in msg.content) {
                        when (block.type) {
                            "text" -> {
                                if (!block.text.isNullOrBlank()) {
                                    inputContent.add(DoubaoContent(type = "input_text", text = block.text))
                                }
                            }
                            "image_url" -> {
                                // Note that image was sent - Doubao may not fully support vision via /responses
                                hasImage = true
                            }
                        }
                    }
                    // If there was an image, add a note about it
                    if (hasImage) {
                        inputContent.add(DoubaoContent(
                            type = "input_text",
                            text = "[用户发送了一张图片]"
                        ))
                    }
                }
            }
        }

        val input = listOf(
            DoubaoInput(
                role = "user",
                content = inputContent
            )
        )

        val doubaoTools = convertToolsToDoubao(request.tools)
        android.util.Log.d("DoubaoProvider", "Tools converted: ${doubaoTools?.size ?: 0}")

        return DoubaoRequest(
            model = request.model,
            input = input,
            stream = request.stream,
            tools = doubaoTools
        )
    }

    /**
     * Convert OpenAI-style tools to Doubao format
     * Doubao API expects flat structure: {"type": "function", "name": "...", "description": "...", "parameters": {...}}
     */
    private fun convertToolsToDoubao(tools: List<ToolDefinition>?): List<DoubaoTool>? {
        if (tools.isNullOrEmpty()) {
            android.util.Log.d("DoubaoProvider", "convertToolsToDoubao: tools is null or empty")
            return null
        }

        return tools.mapNotNull { tool ->
            try {
                DoubaoTool(
                    type = "function",
                    name = tool.function.name,
                    description = tool.function.description,
                    parameters = convertParametersToDoubao(tool.function.parameters)
                )
            } catch (e: Exception) {
                android.util.Log.e("DoubaoProvider", "Error converting tool ${tool.function.name}: ${e.message}")
                null
            }
        }
    }

    /**
     * Convert OpenAI-style parameters to Doubao format
     */
    private fun convertParametersToDoubao(parameters: Map<String, Any>): DoubaoParameters {
        val properties = mutableMapOf<String, DoubaoProperty>()

        @Suppress("UNCHECKED_CAST")
        val propsMap = parameters["properties"] as? Map<String, Map<String, Any>>
        propsMap?.forEach { (name, prop) ->
            val type = prop["type"] as? String ?: "string"
            val description = prop["description"] as? String
            properties[name] = DoubaoProperty(type = type, description = description)
        }

        return DoubaoParameters(
            type = "object",
            properties = properties
        )
    }

    /**
     * Build Doubao API request with image upload support
     * Images are uploaded to get a URL, then that URL is used in the request
     */
    private suspend fun buildDoubaoRequestWithUpload(request: ChatCompletionRequest): DoubaoRequest {
        val inputContent = mutableListOf<DoubaoContent>()

        for (msg in request.messages) {
            when (msg) {
                is com.example.chat.core.protocol.APIMessage -> {
                    when (msg.role) {
                        "system" -> {
                            inputContent.add(DoubaoContent(type = "input_text", text = msg.content))
                        }
                        "user" -> {
                            inputContent.add(DoubaoContent(type = "input_text", text = msg.content))
                        }
                        "assistant" -> {
                            inputContent.add(DoubaoContent(type = "input_text", text = "[助理]: ${msg.content}"))
                        }
                    }
                }
                is com.example.chat.core.protocol.MultimodalAPIMessage -> {
                    for (block in msg.content) {
                        when (block.type) {
                            "text" -> {
                                if (!block.text.isNullOrBlank()) {
                                    inputContent.add(DoubaoContent(type = "input_text", text = block.text))
                                }
                            }
                            "image_url" -> {
                                // For Doubao vision, use input_image with the URL directly
                                // Doubao supports base64 data URLs in image_url field
                                block.imageUrl?.url?.let { url ->
                                    android.util.Log.d(tag, "Processing image_url: ${url.take(100)}...")
                                    if (url.startsWith("data:image")) {
                                        // Base64 data URL - use directly with input_image
                                        android.util.Log.d(tag, "Using base64 data URL directly for vision")
                                        inputContent.add(DoubaoContent(
                                            type = "input_image",
                                            text = null,
                                            imageUrl = url
                                        ))
                                    } else {
                                        // Regular URL, use directly
                                        android.util.Log.d(tag, "Using URL directly: $url")
                                        inputContent.add(DoubaoContent(
                                            type = "input_image",
                                            text = null,
                                            imageUrl = url
                                        ))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val input = listOf(
            DoubaoInput(
                role = "user",
                content = inputContent
            )
        )

        return DoubaoRequest(
            model = request.model,
            input = input,
            stream = request.stream,
            tools = convertToolsToDoubao(request.tools)
        )
    }

    /**
     * Convert Doubao response to standard ChatCompletionResponse
     */
    private fun convertToChatCompletionResponse(doubaoResponse: DoubaoResponse, model: String): ChatCompletionResponse {
        android.util.Log.d(tag, "Converting response. Output count: ${doubaoResponse.output?.size}")

        // Find all output items and log their types
        doubaoResponse.output?.forEachIndexed { index, output ->
            android.util.Log.d(tag, "Output[$index]: type=${output.type}, hasContent=${output.content != null}, hasSummary=${output.summary != null}, name=${output.name}, args=${output.arguments?.take(50)}")
        }

        // Doubao returns text in "message" type output with nested content
        // Output structure: type="message" -> content=[{type="output_text", text="..."}]
        val messageItem = doubaoResponse.output?.filter { it.type == "message" && it.content != null }?.firstOrNull()
        android.util.Log.d(tag, "Found message item: ${messageItem != null}")

        var outputText = ""
        if (messageItem?.content != null && messageItem.content.isNotEmpty()) {
            // Content is a list of DoubaoOutputContent, look for type="output_text" with text
            val textContent = messageItem.content.filter { it.type == "output_text" }.firstOrNull()
            outputText = textContent?.text ?: ""
        }

        android.util.Log.d(tag, "Extracted outputText length: ${outputText.length}")

        // Check for function_call outputs (tool calls)
        val functionCalls = doubaoResponse.output?.filter { it.type == "function_call" && it.name != null }
        android.util.Log.d(tag, "Found function calls: ${functionCalls?.size ?: 0}")

        val toolCalls = functionCalls?.map { fc ->
            com.example.chat.core.protocol.ToolCall(
                id = fc.callId ?: fc.id ?: "",
                type = "function",
                function = com.example.chat.core.protocol.ToolCallFunction(
                    name = fc.name ?: "",
                    arguments = fc.arguments ?: "{}"
                )
            )
        }

        val finishReason = if (toolCalls?.isNotEmpty() == true) "tool_calls" else "stop"

        return ChatCompletionResponse(
            id = doubaoResponse.id ?: "doubao-${System.currentTimeMillis()}",
            `object` = "chat.completion",
            created = System.currentTimeMillis() / 1000,
            model = model,
            choices = listOf(
                Choice(
                    index = 0,
                    message = APIMessage(role = "assistant", content = outputText),
                    finishReason = finishReason,
                    toolCalls = toolCalls
                )
            ),
            usage = Usage(
                promptTokens = doubaoResponse.usage?.inputTokens ?: 0,
                completionTokens = doubaoResponse.usage?.outputTokens ?: 0,
                totalTokens = (doubaoResponse.usage?.inputTokens ?: 0) + (doubaoResponse.usage?.outputTokens ?: 0)
            )
        )
    }

    /**
     * Send image to LLM for analysis (used for screenshot tools, etc.)
     * This starts a new request with the image as user message content
     */
    override suspend fun completeWithImage(
        imageBase64: String,
        prompt: String,
        model: String,
        tools: List<ToolDefinition>?
    ): Result<ChatCompletionResponse> {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                android.util.Log.d(tag, "========== Sending Image to Doubao LLM ==========")
                android.util.Log.d(tag, "Image Base64 length: ${imageBase64.length}")
                android.util.Log.d(tag, "Prompt: $prompt")

                // Build request with image as user message
                val inputContent = listOf(
                    DoubaoContent(
                        type = "input_image",
                        imageUrl = "data:image/png;base64,$imageBase64"
                    ),
                    DoubaoContent(
                        type = "input_text",
                        text = prompt
                    )
                )

                val input = listOf(
                    DoubaoInput(
                        role = "user",
                        content = inputContent
                    )
                )

                val doubaoTools = if (tools.isNullOrEmpty()) null else convertToolsToDoubao(tools)

                val request = DoubaoRequest(
                    model = model,
                    input = input,
                    stream = false,
                    tools = doubaoTools
                )

                val json = gson.toJson(request)
                android.util.Log.d(tag, "Image Request: model=$model, hasTools=${doubaoTools != null}")
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                val url = config.baseUrl.trimEnd('/') + "/responses"

                val httpRequest = Request.Builder()
                    .url(url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${config.apiKey ?: ""}")
                    .addHeader("Content-Type", "application/json")
                    .build()

                val response = sharedClient.newCall(httpRequest).execute()

                if (!response.isSuccessful) {
                    val errorBody = response.body?.string() ?: "Empty response"
                    android.util.Log.e(tag, "Error Response: $errorBody")
                    return@withContext Result.failure(
                        Exception("HTTP ${response.code}: $errorBody")
                    )
                }

                val responseBody = response.body?.string()
                    ?: return@withContext Result.failure(Exception("Empty response"))

                android.util.Log.d(tag, "Raw Response: $responseBody")

                val doubaoResponse = gson.fromJson(responseBody, DoubaoResponse::class.java)
                val completionResponse = convertToChatCompletionResponse(doubaoResponse, model)
                Result.success(completionResponse)
            } catch (e: Exception) {
                android.util.Log.e(tag, "completeWithImage failed: ${e.message}", e)
                Result.failure(e)
            }
        }
    }

    /**
     * Send tool execution results back to Doubao LLM and get final response
     * This is the second round-trip for tool calling flow:
     * 1. LLM returns function_call
     * 2. We execute the tool
     * 3. We call this method with tool results
     * 4. LLM returns final text response
     */
    override suspend fun completeWithToolResults(
        previousResponseId: String,
        toolResults: List<ToolResult>,
        model: String,
        tools: List<ToolDefinition>?
    ): Result<ChatCompletionResponse> {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                android.util.Log.d(tag, "========== Sending Tool Results to Doubao LLM ==========")
                android.util.Log.d(tag, "Previous Response ID: $previousResponseId")
                toolResults.forEachIndexed { index, result ->
                    val outputPreview = if (result.imageBase64 != null) {
                        "[图片 Base64: ${result.imageBase64.length} 字符]"
                    } else {
                        result.output.take(100) + if (result.output.length > 100) "..." else ""
                    }
                    android.util.Log.d(tag, "Tool Result #$index: callId=${result.callId}, output=$outputPreview")
                }
                if (!tools.isNullOrEmpty()) {
                    android.util.Log.d(tag, "Tools being sent: ${tools.size}")
                    tools.forEachIndexed { index, tool ->
                        android.util.Log.d(tag, "  Tool #$index: ${tool.function.name} - ${tool.function.description}")
                    }
                }
                android.util.Log.d(tag, "============================================================")

                // Build tool result request - support both text and image results
                val toolInputs = mutableListOf<DoubaoToolResultInput>()

                for (result in toolResults) {
                    // 如果有图片数据，添加 input_image
                    if (result.imageBase64 != null) {
                        // 先添加文本说明
                        toolInputs.add(DoubaoToolResultInput(
                            type = "input_text",
                            text = result.output
                        ))
                        // 再添加图片
                        toolInputs.add(DoubaoToolResultInput(
                            type = "input_image",
                            imageUrl = "data:image/jpeg;base64,${result.imageBase64}"
                        ))
                    } else {
                        // 普通文本结果
                        toolInputs.add(DoubaoToolResultInput(
                            type = "function_call_output",
                            callId = result.callId,
                            output = result.output
                        ))
                    }
                }

                // Ensure input is not empty - add a placeholder text input if needed
                val finalInput = if (toolInputs.isEmpty()) {
                    // Doubao API requires input to not be empty, add a placeholder
                    listOf(DoubaoToolResultInput(
                        type = "function_call_output",
                        callId = "placeholder",
                        output = " "
                    ))
                } else {
                    toolInputs
                }

                // Convert tools to Doubao format if provided
                val doubaoTools = if (tools.isNullOrEmpty()) {
                    null
                } else {
                    convertToolsToDoubao(tools)
                }

                val request = DoubaoToolResultRequest(
                    model = model,
                    previousResponseId = previousResponseId,
                    input = finalInput,
                    tools = doubaoTools
                )

                val json = gson.toJson(request)
                android.util.Log.d(tag, "Tool Result Request: $json")
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                val url = config.baseUrl.trimEnd('/') + "/responses"

                val httpRequest = Request.Builder()
                    .url(url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${config.apiKey ?: ""}")
                    .addHeader("Content-Type", "application/json")
                    .build()

                val response = sharedClient.newCall(httpRequest).execute()

                if (!response.isSuccessful) {
                    val errorBody = response.body?.string() ?: "Empty response"
                    android.util.Log.e(tag, "Error Response: $errorBody")
                    return@withContext Result.failure(
                        Exception("HTTP ${response.code}: $errorBody")
                    )
                }

                val responseBody = response.body?.string()
                    ?: return@withContext Result.failure(Exception("Empty response"))

                android.util.Log.d(tag, "Raw Response: $responseBody")

                // Parse Doubao response and convert to standard format
                val doubaoResponse = gson.fromJson(responseBody, DoubaoResponse::class.java)
                android.util.Log.d(tag, "Parsed DoubaoResponse: $doubaoResponse")
                val completionResponse = convertToChatCompletionResponse(doubaoResponse, model)
                Result.success(completionResponse)
            } catch (e: Exception) {
                android.util.Log.e(tag, "completeWithToolResults failed: ${e.message}", e)
                Result.failure(e)
            }
        }
    }
}

/**
 * Doubao API request format
 */
data class DoubaoRequest(
    val model: String,
    val input: List<DoubaoInput>,
    @com.google.gson.annotations.SerializedName("stream") val stream: Boolean = false,
    val preprocessConfigs: DoubaoPreprocessConfigs? = null,
    val tools: List<DoubaoTool>? = null
)

/**
 * Doubao request for sending tool results back to LLM (follow-up request)
 */
data class DoubaoToolResultRequest(
    val model: String,
    @com.google.gson.annotations.SerializedName("previous_response_id")
    val previousResponseId: String,
    val input: List<DoubaoToolResultInput>,
    val tools: List<DoubaoTool>? = null
)

data class DoubaoToolResultInput(
    val type: String = "function_call_output",
    @com.google.gson.annotations.SerializedName("call_id")
    val callId: String? = null,
    val output: String? = null,
    val text: String? = null,  // 用于 input_text 类型
    @com.google.gson.annotations.SerializedName("image_url")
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
    @com.google.gson.annotations.SerializedName("image_url")
    val imageUrl: String? = null,
    @com.google.gson.annotations.SerializedName("file_id")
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
    @com.google.gson.annotations.SerializedName("call_id")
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

/**
 * Qwen Provider (Alibaba Cloud / DashScope)
 * API: https://help.aliyun.com/zh/dashscope/
 */
class QwenProvider(private val config: ModelConfig) : LLMConnector {
    private val baseUrl = config.baseUrl.trimEnd('/') + "/chat/completions"
    private val connector = DefaultLLMConnector(com.google.gson.Gson())

    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        val extRequest = ChatCompletionRequest(
            model = request.model,
            messages = request.messages,
            stream = request.stream,
            temperature = request.temperature,
            maxTokens = request.maxTokens,
            tools = request.tools,
            contextWindow = request.contextWindow,
            apiKey = config.apiKey ?: "",
            url = baseUrl
        )
        return connector.complete(extRequest)
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: (String) -> Unit
    ): Result<Unit> {
        val extRequest = ChatCompletionRequest(
            model = request.model,
            messages = request.messages,
            stream = true,
            temperature = request.temperature,
            maxTokens = request.maxTokens,
            tools = request.tools,
            contextWindow = request.contextWindow,
            apiKey = config.apiKey ?: "",
            url = baseUrl
        )
        return connector.streamComplete(extRequest, callback)
    }
}

/**
 * DeepSeek Provider
 * API: https://platform.deepseek.com/docs
 */
class DeepSeekProvider(private val config: ModelConfig) : LLMConnector {
    private val baseUrl = config.baseUrl.trimEnd('/') + "/chat/completions"
    private val connector = DefaultLLMConnector(com.google.gson.Gson())

    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        val extRequest = ChatCompletionRequest(
            model = request.model,
            messages = request.messages,
            stream = request.stream,
            temperature = request.temperature,
            maxTokens = request.maxTokens,
            tools = request.tools,
            contextWindow = request.contextWindow,
            apiKey = config.apiKey ?: "",
            url = baseUrl
        )
        return connector.complete(extRequest)
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: (String) -> Unit
    ): Result<Unit> {
        val extRequest = ChatCompletionRequest(
            model = request.model,
            messages = request.messages,
            stream = true,
            temperature = request.temperature,
            maxTokens = request.maxTokens,
            tools = request.tools,
            contextWindow = request.contextWindow,
            apiKey = config.apiKey ?: "",
            url = baseUrl
        )
        return connector.streamComplete(extRequest, callback)
    }
}
