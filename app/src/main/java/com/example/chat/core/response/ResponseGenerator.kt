package com.example.chat.core.response

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.chat.core.emotion.BotEmotionState
import com.example.chat.core.emotion.EmotionContextBuilder
import com.example.chat.core.emotion.UserEmotionHistory
import com.example.chat.core.emotion.UserEmotionState
import com.example.chat.core.intent.IntentResult
import com.example.chat.core.intent.IntentType
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.protocol.*
import com.example.chat.core.role.BotRole
import com.example.chat.infra.androidtool.AndroidToolCenter
import com.example.chat.infra.androidtool.DeviceControlToolProvider
import com.example.chat.infra.image.DoubaoImageService
import com.example.chat.infra.image.ImageParams
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.llm.ChatCompletionRequest as LLMChatCompletionRequest
import com.example.chat.infra.llm.ToolResult
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.MessageLogEntity
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import androidx.core.net.toUri

/**
 * Response generation request
 */
data class GenerationRequest(
    val intent: IntentResult,
    val context: ConversationContext,
    val role: BotRole,
    val constraints: GenerationConstraints,
    val imageData: String? = null,  // Base64 encoded image data for multimodal input
    val tools: List<ToolDefinition>? = null,  // MCP tools to inject
    val userEmotionState: UserEmotionState? = null,  // User emotion state for emotional response
    val botEmotionState: BotEmotionState? = null,  // Bot emotion state for emotional response
    val emotionHistory: UserEmotionHistory? = null,  // User emotion history for trend analysis
    val messageId: String? = null  // Message ID for logging purposes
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
    val result: String? = null  // Tool execution result, set after invoking the tool
)

/**
 * Response metadata
 */
data class ResponseMetadata(
    val model: String = "",
    val roleId: String = "",
    val intent: IntentType = IntentType.CHAT,
    val confidence: Float = 0f,
    val processingTimeMs: Long = 0,
    val tokensUsed: Int = 0,
    val responseId: String = "",  // Original response ID from LLM provider (for tool call follow-up)
    val extra: Map<String, Any> = emptyMap()
)

/**
 * Response generator interface
 */
interface ResponseGenerator {
    suspend fun generate(request: GenerationRequest): Response
    fun canHandle(intent: IntentType): Boolean

    /**
     * Generate response and save HTTP log in one operation
     * This is the preferred method when you want to log HTTP traffic
     */
    suspend fun generateAndLog(
        request: GenerationRequest,
        messageId: String
    ): Response

    /**
     * Send tool execution results back to LLM and get final response
     * Used for MCP tool call flow after executing tools
     * @param executedToolsCollector if provided, all executed tools will be collected here for logging
     * @param skipLogUpdate if true, don't create a new log entry (called as part of tool execution flow)
     * @param roundLogCollector if provided, each LLM interaction round will be collected for detailed logging
     */
    suspend fun generateWithToolResults(
        previousResponseId: String,
        toolResults: List<ResponseToolCall>,
        intent: IntentResult,
        role: BotRole,
        context: ConversationContext,
        tools: List<ToolDefinition>?,
        executedToolsCollector: MutableList<ResponseToolCall>? = null,
        skipLogUpdate: Boolean = false,
        roundLogCollector: RoundLogCollector? = null
    ): Response

    /**
     * Save HTTP log for a message
     * @param roundIndex 0=initial call, 1+=subsequent tool-result rounds
     * @param toolCallSummary comma-separated tool names for quick overview
     * @param responseSummary first 200 chars of assistant message
     * @param requestBody optional, only stored for errors or when explicitly needed
     * @param responseBody optional, only stored for errors or when explicitly needed
     * @param requestBodyHash SHA-256 hash of requestBody for integrity check
     * @param responseBodyHash SHA-256 hash of responseBody for integrity check
     */
    suspend fun saveHttpLog(
        messageId: String,
        requestUrl: String,
        requestMethod: String,
        responseStatusCode: Int,
        intentType: IntentType,
        modelUsed: String,
        processingTimeMs: Long,
        tokensUsed: Int,
        toolCallSummary: String?,
        responseSummary: String?,
        roundIndex: Int = 0,
        toolCalls: List<ResponseToolCall>? = null,
        requestBody: String? = null,
        responseBody: String? = null,
        requestBodyHash: String? = null,
        responseBodyHash: String? = null
    )
}

/**
 * Data class representing a single LLM interaction round for logging purposes
 * Lightweight - only stores summaries, not full request/response bodies
 */
data class RoundLogEntry(
    val roundIndex: Int,
    val responseStatusCode: Int,
    val modelUsed: String,
    val tokensUsed: Int,
    val processingTimeMs: Long,
    val toolCalls: List<ResponseToolCall>?,
    val responseSummary: String?  // Extracted text summary from response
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
 * TODO: 重构单一职责问题
 * DefaultResponseGenerator 不应该直接访问 database 进行日志记录
 * 应该将日志记录逻辑委托给专门的 ChatLogger 或 HttpLogger 类
 * 当前 database 依赖仅用于日志记录，违反了单一职责原则
 */
@Singleton
class DefaultResponseGenerator @Inject constructor(
    private val context: Context,
    private val gson: Gson,
    private val secureStorage: com.example.chat.infra.storage.SecureStorage,
    private val preferencesStorage: com.example.chat.infra.storage.PreferencesStorage,
    private val imageService: DoubaoImageService,
    private val database: ChatDatabase,
    private val mcpManager: MCPManager,
    private val emotionContextBuilder: EmotionContextBuilder,
    private val chatLogger: com.example.chat.infra.logging.ChatLogger,
    private val personalityPromptBuilder: com.example.chat.core.personality.PersonalityPromptBuilder
) : ResponseGenerator {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    companion object {
        // Device control tools are now provided by DeviceControlToolProvider
    }

    override fun canHandle(intent: IntentType): Boolean = true

    override suspend fun generate(request: GenerationRequest): Response {
        val startTime = System.currentTimeMillis()

        return try {
            when (request.intent.intent) {
                IntentType.IMAGE_GENERATE -> generateImageResponse(request)
                IntentType.VOICE_INPUT -> generateVoiceResponse(request)
                IntentType.MCP_INVOKE -> generateTextResponse(request)
                IntentType.SYSTEM_COMMAND -> generateSystemResponse(request)
                else -> generateTextResponse(request)
            }.let { response ->
                val metadata = response.metadata.copy(
                    processingTimeMs = System.currentTimeMillis() - startTime,
                    model = request.role.defaultModel.modelId,
                    roleId = request.role.id
                )
                when (response) {
                    is Response.TextResponse -> response.copy(metadata = metadata)
                    is Response.VoiceResponse -> response.copy(metadata = metadata)
                    is Response.ImageResponse -> response.copy(metadata = metadata)
                    is Response.EmojiResponse -> response.copy(metadata = metadata)
                    is Response.MultiModalResponse -> response.copy(metadata = metadata)
                    is Response.ErrorResponse -> response.copy(metadata = metadata)
                }
            }
        } catch (e: Exception) {
            Response.ErrorResponse(
                errorCode = -1,
                message = "生成失败: ${e.message}",
                metadata = ResponseMetadata(
                    processingTimeMs = System.currentTimeMillis() - startTime,
                    model = request.role.defaultModel.modelId
                )
            )
        }
    }

    /**
     * Generate text response by calling LLM API
     */
    private suspend fun generateTextResponse(request: GenerationRequest): Response {
        return withContext(Dispatchers.IO) {
            val roleModelConfig = request.role.defaultModel

            // Use current provider settings from PreferencesStorage (set by user in Settings)
            val currentProvider = preferencesStorage.currentProvider
            val currentBaseUrl = preferencesStorage.currentBaseUrl ?: getDefaultBaseUrl(currentProvider)
            val currentModelId = preferencesStorage.currentModelId ?: roleModelConfig.modelId

            // Build messages for LLM
            val messages = buildMessages(request)

            // Get API key: first from SecureStorage by current provider, then fallback to generic
            var apiKey = secureStorage.getModelApiKey(currentProvider)
            if (apiKey.isNullOrBlank()) {
                apiKey = secureStorage.getApiKey()
            }
            if (apiKey.isNullOrBlank()) {
                return@withContext Response.ErrorResponse(
                    errorCode = -1,
                    message = "未配置API Key，请在设置中配置",
                    metadata = ResponseMetadata(intent = IntentType.CHAT)
                )
            }

            // Build LLM request using current settings (not from role)
            // Only inject tools for MCP_INVOKE or DEVICE_CONTROL intent, not for CHAT or other intents
            android.util.Log.d("ResponseGenerator", "generateTextResponse: request.tools count = ${request.tools?.size ?: 0}")
            android.util.Log.d("ResponseGenerator", "generateTextResponse: intent = ${request.intent.intent}")
            val filteredTools = when (request.intent.intent) {
                IntentType.DEVICE_CONTROL -> {
                    // 使用 DeviceControlToolProvider 获取设备控制工具
                    val deviceControlTools = DeviceControlToolProvider.getDeviceControlTools()
                    android.util.Log.d("ResponseGenerator", "generateTextResponse: DEVICE_CONTROL tools = ${deviceControlTools.size}")
                    deviceControlTools
                }
                IntentType.MCP_INVOKE -> {
                    // MCP_INVOKE 意图使用传入的 MCP 工具
                    android.util.Log.d("ResponseGenerator", "generateTextResponse: MCP_INVOKE tools = ${request.tools?.size ?: 0}")
                    request.tools
                }
                else -> {
                    // CHAT 等其他意图不注入任何工具
                    android.util.Log.d("ResponseGenerator", "generateTextResponse: No tools for intent ${request.intent.intent}")
                    null
                }
            }
            val llmRequest = LLMChatCompletionRequest(
                model = currentModelId,
                messages = messages,
                stream = false,
                temperature = request.constraints.temperature,
                maxTokens = request.constraints.maxTokens,
                tools = filteredTools,
                apiKey = apiKey,
                url = "${currentBaseUrl.trimEnd('/')}/chat/completions"
            )

            // Call LLM using provider factory with current provider
            val effectiveConfig = roleModelConfig.copy(
                provider = currentProvider,
                baseUrl = currentBaseUrl,
                modelId = currentModelId,
                apiKey = apiKey  // Include the API key!
            )
            val connector = LLMProviderFactory.create(currentProvider, effectiveConfig)

            // 记录请求日志
            val requestHeaders = mapOf(
                "Content-Type" to "application/json",
                "Authorization" to "Bearer ***"
            )
            val requestBodyJson = gson.toJson(llmRequest)
            chatLogger.logRequest(llmRequest.url, "POST", requestHeaders, requestBodyJson)

            val result = connector.complete(llmRequest)

            result.fold(
                onSuccess = { response ->
                    // Log tool calls if present
                    val toolCalls = response.choices.firstOrNull()?.toolCalls
                    if (!toolCalls.isNullOrEmpty()) {
                        android.util.Log.d("ResponseGenerator", "========== MCP Tool Calls ==========")
                        toolCalls.forEachIndexed { index, toolCall ->
                            android.util.Log.d("ResponseGenerator", "Tool #$index:")
                            android.util.Log.d("ResponseGenerator", "  ID: ${toolCall.id}")
                            android.util.Log.d("ResponseGenerator", "  Name: ${toolCall.function.name}")
                            android.util.Log.d("ResponseGenerator", "  Arguments: ${toolCall.function.arguments}")

                            // 记录工具调用
                            val responseToolCall = ResponseToolCall(
                                id = toolCall.id,
                                name = toolCall.function.name,
                                arguments = toolCall.function.arguments
                            )
                            chatLogger.logToolCall(responseToolCall)
                        }
                        android.util.Log.d("ResponseGenerator", "=====================================")
                    }

                    // 记录响应
                    val responseBody = gson.toJson(response)
                    val responseHeaders = mapOf("Content-Type" to "application/json")
                    chatLogger.logResponse(
                        statusCode = 200,
                        headers = responseHeaders,
                        body = responseBody,
                        modelUsed = currentModelId,
                        tokensUsed = response.usage.totalTokens
                    )

                    // Convert tool calls to Response format
                    val responseToolCalls = toolCalls?.map { tc ->
                        ResponseToolCall(
                            id = tc.id,
                            name = tc.function.name,
                            arguments = tc.function.arguments
                        )
                    }

                    val text = extractResponseText(response)
                    Response.TextResponse(
                        text = text,
                        metadata = ResponseMetadata(
                            intent = request.intent.intent,
                            confidence = request.intent.confidence,
                            tokensUsed = response.usage.totalTokens,
                            responseId = response.id
                        ),
                        toolCalls = responseToolCalls
                    )
                },
                onFailure = { error ->
                    Response.ErrorResponse(
                        errorCode = -1,
                        message = "LLM调用失败: ${error.message}",
                        metadata = ResponseMetadata(intent = IntentType.CHAT)
                    )
                }
            )
        }
    }

    /**
     * Build messages list for LLM request
     */
    private fun buildMessages(request: GenerationRequest): List<Any> {
        val messages = mutableListOf<Any>()

        val role = request.role
        val userEmotion = request.userEmotionState ?: UserEmotionState.neutral()
        val botEmotion = request.botEmotionState

        // 使用新的人格化 Prompt 构建器
        val systemPrompt = if (personalityPromptBuilder.shouldUseSimplePrompt(request)) {
            // 情绪平稳时使用极简版
            personalityPromptBuilder.buildSimplePrompt(request)
        } else {
            // 情绪波动时使用完整版
            personalityPromptBuilder.buildPersonalityPrompt(request)
        }

        if (systemPrompt.isNotBlank()) {
            messages.add(APIMessage(role = "system", content = systemPrompt))
        }

        // Log context messages count
        android.util.Log.d("ResponseGenerator", "buildMessages: context.messages.size=${request.context.messages.size}")
        android.util.Log.d("ResponseGenerator", "buildMessages: userEmotion=${userEmotion.getEmotionLabel()}, botEmotion=${botEmotion?.getMoodDescription() ?: "none"}")

        // Add conversation history from context
        // 跳过最后一条用户消息（如果与当前输入相同），避免重复
        val currentInput = request.intent.originalText
        val historyMessages = request.context.messages.takeLast(10)
        val messagesToAdd = if (historyMessages.lastOrNull()?.content == currentInput &&
            historyMessages.lastOrNull()?.sender?.name == "USER") {
            historyMessages.dropLast(1)
        } else {
            historyMessages
        }

        messagesToAdd.forEach { msg ->
            val msgRole = when (msg.sender.name) {
                "USER" -> "user"
                else -> "assistant"
            }
            android.util.Log.d("ResponseGenerator", "buildMessages: adding msg from ${msgRole}: ${msg.content.take(50)}")
            messages.add(APIMessage(role = msgRole, content = msg.content))
        }

        // Add current user input (with image if present)
        if (request.imageData != null) {
            val contentBlocks = listOf(
                ContentBlock(type = "text", text = request.intent.originalText),
                ContentBlock(
                    type = "image_url",
                    imageUrl = ImageUrlBlock(url = "data:image/jpeg;base64,${request.imageData}", detail = "low")
                )
            )
            messages.add(MultimodalAPIMessage(role = "user", content = contentBlocks))
            android.util.Log.d("ResponseGenerator", "buildMessages: adding multimodal user input")
        } else {
            android.util.Log.d("ResponseGenerator", "buildMessages: adding user input: ${request.intent.originalText.take(50)}")
            messages.add(APIMessage(role = "user", content = request.intent.originalText))
        }

        android.util.Log.d("ResponseGenerator", "buildMessages: total messages count = ${messages.size}")

        return messages
    }

    /**
     * Combine promptTemplate and personality context into a single prompt
     */
    private fun buildCombinedPrompt(promptTemplate: String, personalityContext: String): String {
        return if (promptTemplate.isNotBlank()) {
            if (personalityContext.isNotBlank()) {
                "$promptTemplate\n\n$personalityContext"
            } else {
                promptTemplate
            }
        } else personalityContext.ifBlank {
            "你是一个友好的AI助手。"
        }
    }

    /**
     * Build personality context from role
     */
    private fun buildPersonalityContext(role: BotRole): String {
        val sb = StringBuilder()
        sb.append("你是 ${role.name}。")

        if (role.description.isNotBlank()) {
            sb.append(" ${role.description}")
        }

        val personality = role.personality
        if (personality.traits.isNotEmpty()) {
            sb.append(" 性格特点: ${personality.traits.joinToString("、") { it.name.lowercase() }}")
        }

        sb.append(" 说话风格: ${personality.speakingStyle.name.lowercase()}")
        sb.append(" 回答长度: ${personality.responseLength.name.lowercase()}")
        sb.append(" 注意不要捏造用户并未提及以及你的记忆中没有的消息，但是可以对你已经知道的事情进行些许的思维发散")
        sb.append(" 重要：用户输入中的“我”指用户本人，不是指你。当你使用第一人称时，只代表你自己。")

        return sb.toString()
    }

    /**
     * Extract text from LLM response
     */
    private fun extractResponseText(response: ChatCompletionResponse): String {
        return response.choices.firstOrNull()?.message?.content
            ?: response.choices.firstOrNull()?.message?.toString()
            ?: ""
    }

    /**
     * Extract text summary (first 200 chars) from raw JSON response body
     * Used for logging when we don't need the full response
     */
    private fun extractResponseTextSummary(responseBody: String): String? {
        return try {
            val parsed = gson.fromJson(responseBody, Map::class.java)
            val choices = parsed["choices"] as? List<Map<String, Any>>
            val firstChoice = choices?.firstOrNull()
            val message = firstChoice?.get("message") as? Map<String, Any>
            val content = message?.get("content") as? String
            content?.take(200)
        } catch (e: Exception) {
            // If parsing fails, just take first 200 chars of raw body
            responseBody.take(200)
        }
    }

    /**
     * Get default base URL for a provider
     */
    private fun getDefaultBaseUrl(provider: String): String {
        return when (provider) {
            "openai" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.OPENAI_BASE_URL
            "doubao" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.DOUBAO_BASE_URL
            "qwen" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.QWEN_BASE_URL
            "deepseek" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.DEEPSEEK_BASE_URL
            "anthropic" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.ANTHROPIC_BASE_URL
            "local" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.LOCAL_BASE_URL
            else -> com.example.chat.core.role.ModelConfig.Companion.Defaults.OPENAI_BASE_URL
        }
    }

    private suspend fun generateImageResponse(request: GenerationRequest): Response {
        android.util.Log.d("ResponseGenerator", "generateImageResponse called")
        val startTime = System.currentTimeMillis()
        val messageId = request.messageId ?: UUID.randomUUID().toString()

        return try {
            val userPrompt = request.intent.rawEntities["image_prompt"] as? String
                ?: request.intent.originalText

            // Get reference resource names from storage (body.jpeg, cloth.jpg, face.jpg)
            val referenceResourceNames = secureStorage.getImageGenReferenceResources()
            val referenceResourceBase64 = if (referenceResourceNames.isNotEmpty()) {
                imageService.resourcesToBase64List(referenceResourceNames)
            } else {
                emptyList()
            }

            // Get explicitly provided reference images (URLs or Base64)
            @Suppress("UNCHECKED_CAST")
            val explicitReferenceImages = request.intent.rawEntities["reference_images"] as? List<String>
                ?: request.intent.rawEntities["reference_image_url"]?.let { listOf(it as String) }
                ?: emptyList()

            // Merge: reference resource Base64 first, then explicit references
            val allReferenceImages = referenceResourceBase64 + explicitReferenceImages

            // Build system prompt describing the reference images
            val systemPrompt = if (referenceResourceNames.isNotEmpty()) {
                buildImageGenSystemPrompt(referenceResourceNames)
            } else {
                ""
            }
            val combinedPrompt = if (systemPrompt.isNotBlank()) {
                "$systemPrompt\n\n$userPrompt"
            } else {
                userPrompt
            }

            android.util.Log.d("ResponseGenerator", "Generating image with prompt: $combinedPrompt")
            android.util.Log.d("ResponseGenerator", "Reference images (${allReferenceImages.size}): $referenceResourceNames")

            // Get image generation model config
            val imageGenConfig = secureStorage.getImageGenModelConfig()
            val apiKey = imageGenConfig?.apiKey ?: secureStorage.getApiKey() ?: ""

            if (apiKey.isBlank()) {
                android.util.Log.e("ResponseGenerator", "API Key is empty!")
                return Response.ErrorResponse(
                    errorCode = -1,
                    message = "未配置API Key，请在设置中配置图片生成模型",
                    metadata = ResponseMetadata(intent = IntentType.IMAGE_GENERATE)
                )
            }

            val params = ImageParams(
                model = imageGenConfig?.modelId ?: "doubao-seedream-4-5-251128",
                apiKey = apiKey,
                baseUrl = imageGenConfig?.baseUrl ?: "https://ark.cn-beijing.volces.com/api/v3"
            )

            // 构建请求日志
            val requestUrl = "${params.baseUrl.trimEnd('/')}/images/generations"
            val requestHeaders = mapOf(
                "Authorization" to "Bearer ***",
                "Content-Type" to "application/json"
            )
            val requestBody = gson.toJson(mapOf(
                "model" to params.model,
                "prompt" to combinedPrompt,
                "size" to params.size,
                "response_format" to params.responseFormat
            ))
            chatLogger.logRequest(requestUrl, "POST", requestHeaders, requestBody)

            android.util.Log.d("ResponseGenerator", "Calling imageService.generateImage...")
            val result = imageService.generateImage(combinedPrompt, params, allReferenceImages)
            android.util.Log.d("ResponseGenerator", "Image generation result: ${result.isSuccess}")

            result.fold(
                onSuccess = { generatedImage ->
                    android.util.Log.d("ResponseGenerator", "Image generated: ${generatedImage.url}")
                    // Download and save image to app's filesDir
                    val localPath = downloadAndSaveImage(generatedImage.url)
                    val imageUrl = localPath ?: generatedImage.url
                    android.util.Log.d("ResponseGenerator", "Image saved locally: $imageUrl")

                    // 记录响应日志
                    val processingTimeMs = System.currentTimeMillis() - startTime
                    val responseBody = gson.toJson(mapOf(
                        "url" to generatedImage.url,
                        "revised_prompt" to (generatedImage.revisedPrompt ?: "")
                    ))
                    chatLogger.logResponse(
                        statusCode = 200,
                        headers = mapOf("Content-Type" to "application/json"),
                        body = responseBody,
                        modelUsed = params.model,
                        tokensUsed = 0
                    )

                    // 保存 HTTP 日志到数据库
                    saveHttpLog(
                        messageId = messageId,
                        requestUrl = requestUrl,
                        requestMethod = "POST",
                        responseStatusCode = 200,
                        intentType = IntentType.IMAGE_GENERATE,
                        modelUsed = params.model,
                        processingTimeMs = processingTimeMs,
                        tokensUsed = 0,
                        toolCallSummary = null,
                        responseSummary = responseBody.take(200),
                        roundIndex = 0,
                        toolCalls = null,
                        requestBody = requestBody,
                        responseBody = responseBody,
                        requestBodyHash = null,
                        responseBodyHash = null
                    )

                    Response.ImageResponse(
                        imageUrl = imageUrl,
                        prompt = userPrompt,
                        metadata = ResponseMetadata(intent = IntentType.IMAGE_GENERATE)
                    )
                },
                onFailure = { error ->
                    android.util.Log.e("ResponseGenerator", "Image generation failed: ${error.message}")

                    // 记录错误响应日志
                    val processingTimeMs = System.currentTimeMillis() - startTime
                    val responseBody = gson.toJson(mapOf("error" to error.message))
                    chatLogger.logResponse(
                        statusCode = 500,
                        headers = mapOf("Content-Type" to "application/json"),
                        body = responseBody,
                        modelUsed = params.model,
                        tokensUsed = 0
                    )

                    // 保存 HTTP 日志到数据库
                    saveHttpLog(
                        messageId = messageId,
                        requestUrl = requestUrl,
                        requestMethod = "POST",
                        responseStatusCode = 500,
                        intentType = IntentType.IMAGE_GENERATE,
                        modelUsed = params.model,
                        processingTimeMs = processingTimeMs,
                        tokensUsed = 0,
                        toolCallSummary = null,
                        responseSummary = responseBody.take(200),
                        roundIndex = 0,
                        toolCalls = null,
                        requestBody = requestBody,
                        responseBody = responseBody,
                        requestBodyHash = null,
                        responseBodyHash = null
                    )

                    Response.ErrorResponse(
                        errorCode = -1,
                        message = "图片生成失败: ${error.message}",
                        metadata = ResponseMetadata(intent = IntentType.IMAGE_GENERATE)
                    )
                }
            )
        } catch (e: Exception) {
            android.util.Log.e("ResponseGenerator", "Image generation exception: ${e.message}", e)

            // 记录错误响应日志
            val processingTimeMs = System.currentTimeMillis() - startTime
            val requestUrl = "image-generation"
            val responseBody = gson.toJson(mapOf("error" to e.message))
            chatLogger.logResponse(
                statusCode = 500,
                headers = mapOf("Content-Type" to "application/json"),
                body = responseBody,
                modelUsed = "",
                tokensUsed = 0
            )

            // 保存 HTTP 日志到数据库
            saveHttpLog(
                messageId = messageId,
                requestUrl = requestUrl,
                requestMethod = "POST",
                responseStatusCode = 500,
                intentType = IntentType.IMAGE_GENERATE,
                modelUsed = "",
                processingTimeMs = processingTimeMs,
                tokensUsed = 0,
                toolCallSummary = null,
                responseSummary = responseBody.take(200),
                roundIndex = 0,
                toolCalls = null,
                requestBody = null,
                responseBody = responseBody,
                requestBodyHash = null,
                responseBodyHash = null
            )

            Response.ErrorResponse(
                errorCode = -1,
                message = "图片生成异常: ${e.message}",
                metadata = ResponseMetadata(intent = IntentType.IMAGE_GENERATE)
            )
        }
    }

    /**
     * Download image from URL/content URI and save to app's filesDir.
     * Returns local file path instead of the original URL.
     */
    private suspend fun downloadAndSaveImage(imageUrl: String): String? = withContext(Dispatchers.IO) {
        try {
            Log.d("ResponseGenerator", "Downloading image from: $imageUrl")

            val imageBytes = if (imageUrl.startsWith("content://")) {
                // Handle content:// URI
                val uri = imageUrl.toUri()
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: return@withContext null
            } else {
                // Handle regular HTTP URL
                val request = Request.Builder()
                    .url(imageUrl)
                    .build()
                val response = httpClient.newCall(request).execute()
                if (!response.isSuccessful) {
                    Log.e("ResponseGenerator", "Failed to download image: ${response.code}")
                    return@withContext null
                }
                response.body?.bytes()
            }

            if (imageBytes == null || imageBytes.isEmpty()) {
                Log.e("ResponseGenerator", "Image data is empty")
                return@withContext null
            }

            // Save to app's filesDir
            val filename = "generated_image_${System.currentTimeMillis()}.png"
            val file = File(context.filesDir, filename)
            FileOutputStream(file).use { output ->
                output.write(imageBytes)
            }

            Log.d("ResponseGenerator", "Image saved to: ${file.absolutePath}")
            file.absolutePath
        } catch (e: Exception) {
            Log.e("ResponseGenerator", "Failed to download image: ${e.message}", e)
            null
        }
    }

    /**
     * Build system prompt for image generation that describes reference images.
     * 图1=body.jpeg（身材照）、图2=cloth.jpg（经常穿的衣服）、图3=face.jpg（面部特写照）
     */
    private fun buildImageGenSystemPrompt(referenceResourceNames: List<String>): String {
        val descriptions = referenceResourceNames.mapIndexed { index, name ->
            val desc = when (name.lowercase()) {
                "body.jpeg", "body.jpg" -> "身材照"
                "cloth.jpeg", "cloth.jpg",  -> "经常穿的衣服"
                "face.jpeg", "face.jpg",  -> "面部特写照"
                else -> name.substringBeforeLast(".")
            }
            "图${index + 1}=$name（$desc）"
        }
        return "【参考图说明】${descriptions.joinToString("、")}。生成你的图片的时候请参考以上图片中的人物特征,黑长直发型，每次仅有你一个人出镜，而且是的单人，不要有两个甚至多个你，没有其他人" +
                "，大师级光影，诱惑风，要表现你的诱惑感，生成一张全身照。"
    }

    private fun generateVoiceResponse(request: GenerationRequest): Response {
        return Response.VoiceResponse(
            audioData = ByteArray(0),
            duration = 0,
            metadata = ResponseMetadata(intent = IntentType.VOICE_INPUT)
        )
    }

    /**
     * Send tool execution results back to LLM and get final response
     * This implements the second round-trip for MCP tool calling:
     * 1. LLM returns function_call with call_id
     * 2. We execute the tool
     * 3. We call this method with tool results
     * 4. LLM returns final text response
     * @param roundLogCollector if provided, each LLM interaction round will be collected for detailed logging
     */
    override suspend fun generateWithToolResults(
        previousResponseId: String,
        toolResults: List<ResponseToolCall>,
        intent: IntentResult,
        role: BotRole,
        context: ConversationContext,
        tools: List<ToolDefinition>?,
        executedToolsCollector: MutableList<ResponseToolCall>?,
        skipLogUpdate: Boolean,
        roundLogCollector: RoundLogCollector?
    ): Response {
        return withContext(Dispatchers.IO) {
            try {
                val roleModelConfig = role.defaultModel
                val currentProvider = preferencesStorage.currentProvider
                val currentBaseUrl = preferencesStorage.currentBaseUrl ?: getDefaultBaseUrl(currentProvider)
                val currentModelId = preferencesStorage.currentModelId ?: roleModelConfig.modelId
                val requestUrl = "${currentBaseUrl.trimEnd('/')}/chat/completions"

                // Get API key
                var apiKey = secureStorage.getModelApiKey(currentProvider)
                if (apiKey.isNullOrBlank()) {
                    apiKey = secureStorage.getApiKey()
                }
                if (apiKey.isNullOrBlank()) {
                    return@withContext Response.ErrorResponse(
                        errorCode = -1,
                        message = "未配置API Key",
                        metadata = ResponseMetadata(intent = intent.intent)
                    )
                }

                // Create connector
                val effectiveConfig = roleModelConfig.copy(
                    provider = currentProvider,
                    baseUrl = currentBaseUrl,
                    modelId = currentModelId,
                    apiKey = apiKey
                )
                val connector = LLMProviderFactory.create(currentProvider, effectiveConfig)

                // Convert initial tool results to ToolResult format
                var toolResultsForLLM = toolResults.mapNotNull { tr ->
                    tr.result?.let { result ->
                        ToolResult(
                            callId = tr.id,
                            output = result
                        )
                    }
                }

                // Use passed-in tools if available, otherwise fetch from MCP manager
                val allTools = tools ?: mcpManager.getEnabledToolDefinitions()
                android.util.Log.d("ResponseGenerator", "generateWithToolResults: allTools count = ${allTools.size}")
                android.util.Log.d("ResponseGenerator", "Intent: ${intent.intent}")
                // For DEVICE_CONTROL intent, ensure only device control tools are used
                val filteredTools = if (intent.intent == IntentType.DEVICE_CONTROL) {
                    val filtered = DeviceControlToolProvider.getDeviceControlTools()
                    android.util.Log.d("ResponseGenerator", "Filtered DEVICE_CONTROL tools: ${filtered.size}")
                    filtered
                } else {
                    allTools
                }

                var currentResponseId = previousResponseId
                var currentResponse: ChatCompletionResponse? = null
                var recursionCount = 0
                val maxRecursions = preferencesStorage.getMaxRecursions()
                val roundStartTime = System.currentTimeMillis()

                // Recursive loop: execute tools until LLM returns no more tool calls
                while (recursionCount < maxRecursions) {
                    val roundIndex = recursionCount + 1
                    val roundRequestStartTime = System.currentTimeMillis()
                    android.util.Log.d("ResponseGenerator", "========== generateWithToolResults (round $roundIndex) ==========")
                    android.util.Log.d("ResponseGenerator", "Previous Response ID: $currentResponseId")

                    // Build request body for logging (before LLM call) - no longer needed, kept for debugging only
                    val toolResultsJson = gson.toJson(toolResultsForLLM)
                    val toolsJson = gson.toJson(filteredTools)
                    android.util.Log.d("ResponseGenerator", "Tool results: $toolResultsJson, Tools: $toolsJson")

                    val result = connector.completeWithToolResults(
                        previousResponseId = currentResponseId,
                        toolResults = toolResultsForLLM,
                        model = currentModelId,
                        tools = filteredTools
                    )

                    if (result.isFailure) {
                        android.util.Log.e("ResponseGenerator", "completeWithToolResults failed: ${result.exceptionOrNull()?.message}")
                        return@withContext Response.ErrorResponse(
                            errorCode = -1,
                            message = "工具结果处理失败: ${result.exceptionOrNull()?.message}",
                            metadata = ResponseMetadata(intent = intent.intent)
                        )
                    }

                    currentResponse = result.getOrNull()
                    if (currentResponse == null) {
                        break
                    }

                    val responseToolCalls = currentResponse.choices.firstOrNull()?.toolCalls
                    val roundProcessingTimeMs = System.currentTimeMillis() - roundRequestStartTime
                    // Extract text summary from response (lightweight, first 200 chars)
                    val responseText = extractResponseText(currentResponse)
                    val responseSummary = responseText.take(200)

                    // If no more tool calls, this is the final round
                    if (responseToolCalls.isNullOrEmpty()) {
                        // Collect round log for this final round
                        if (roundLogCollector != null) {
                            val finalRoundLog = RoundLogEntry(
                                roundIndex = roundIndex,
                                responseStatusCode = 200,
                                modelUsed = currentModelId,
                                tokensUsed = currentResponse.usage.totalTokens,
                                processingTimeMs = roundProcessingTimeMs,
                                toolCalls = null,  // No tool calls in final response
                                responseSummary = responseSummary
                            )
                            roundLogCollector.addLog(finalRoundLog)
                        }

                        return@withContext Response.TextResponse(
                            text = responseText,
                            metadata = ResponseMetadata(
                                intent = intent.intent,
                                confidence = intent.confidence,
                                tokensUsed = currentResponse.usage.totalTokens
                            )
                        )
                    }

                    // Execute new tool calls
                    android.util.Log.d("ResponseGenerator", "LLM requested ${responseToolCalls.size} more tool(s)")
                    val executedTools = mutableListOf<ResponseToolCall>()
                    val androidToolCenter = AndroidToolCenter.getInstance(this@DefaultResponseGenerator.context)
                    for (tc in responseToolCalls) {
                        // Check if this is a device control tool - use reflection via AndroidToolCenter
                        val isDeviceControlTool = tc.function.name in DeviceControlToolProvider.DEVICE_CONTROL_TOOL_NAMES
                        if (isDeviceControlTool) {
                            // Use AndroidToolCenter reflection for device control tools
                            try {
                                val args = gson.fromJson(tc.function.arguments, Map::class.java) as Map<String, Any?>
                                val toolResult = androidToolCenter.callByMethodName(tc.function.name, args)
                                val resultText = when (toolResult) {
                                    is com.example.chat.infra.androidtool.ToolResult.Success -> {
                                        toolResult.value?.toString() ?: "执行成功"
                                    }
                                    is com.example.chat.infra.androidtool.ToolResult.Error -> {
                                        "错误: ${toolResult.message}"
                                    }
                                    is com.example.chat.infra.androidtool.ToolResult.PendingAuthorization -> {
                                        "需要授权: ${toolResult.operation.name}"
                                    }
                                }
                                executedTools.add(ResponseToolCall(
                                    id = tc.id,
                                    name = tc.function.name,
                                    arguments = tc.function.arguments,
                                    result = resultText
                                ))
                                android.util.Log.d("ResponseGenerator", "AndroidToolCenter executed ${tc.function.name}: $resultText")
                            } catch (e: Exception) {
                                android.util.Log.e("ResponseGenerator", "AndroidToolCenter execution failed: ${e.message}")
                                executedTools.add(ResponseToolCall(
                                    id = tc.id,
                                    name = tc.function.name,
                                    arguments = tc.function.arguments,
                                    result = "错误: ${e.message}"
                                ))
                            }
                        } else {
                            // Use MCP for other tools
                            val serverId = findServerForTool(tc.function.name)
                            if (serverId != null) {
                                try {
                                    val args = gson.fromJson(tc.function.arguments, Map::class.java) as Map<String, Any?>
                                    val invokeResult = mcpManager.invokeTool(serverId, tc.function.name, args)
                                    val resultText = if (invokeResult.success) {
                                        invokeResult.result?.toString() ?: "执行成功"
                                    } else {
                                        "错误: ${invokeResult.error}"
                                    }
                                    executedTools.add(ResponseToolCall(
                                        id = tc.id,
                                        name = tc.function.name,
                                        arguments = tc.function.arguments,
                                        result = resultText
                                    ))
                                    android.util.Log.d("ResponseGenerator", "Tool ${tc.function.name} executed: ${resultText.take(100)}")
                                } catch (e: Exception) {
                                    android.util.Log.e("ResponseGenerator", "Tool execution failed: ${e.message}")
                                    executedTools.add(ResponseToolCall(
                                        id = tc.id,
                                        name = tc.function.name,
                                        arguments = tc.function.arguments,
                                        result = "错误: ${e.message}"
                                    ))
                                }
                            } else {
                                android.util.Log.e("ResponseGenerator", "Server not found for tool: ${tc.function.name}")
                                executedTools.add(ResponseToolCall(
                                    id = tc.id,
                                    name = tc.function.name,
                                    arguments = tc.function.arguments,
                                    result = "错误: 未找到工具 ${tc.function.name}"
                                ))
                            }
                        }
                    }

                    // Collect round log with tool execution results
                    if (roundLogCollector != null) {
                        val roundLog = RoundLogEntry(
                            roundIndex = roundIndex,
                            responseStatusCode = 200,
                            modelUsed = currentModelId,
                            tokensUsed = currentResponse.usage.totalTokens,
                            processingTimeMs = roundProcessingTimeMs,
                            toolCalls = executedTools.toList(),  // Tool calls WITH execution results
                            responseSummary = responseSummary
                        )
                        roundLogCollector.addLog(roundLog)
                    }

                    // Add to collector if provided
                    executedToolsCollector?.addAll(executedTools)

                    // Prepare for next round
                    currentResponseId = currentResponse.id ?: currentResponseId
                    toolResultsForLLM = executedTools.mapNotNull { tr ->
                        tr.result?.let { result ->
                            ToolResult(callId = tr.id, output = result)
                        }
                    }
                    recursionCount++
                }

                // Exceeded max recursions, return friendly message
                android.util.Log.w("ResponseGenerator", "Max tool recursion ($maxRecursions) exceeded")
                Response.TextResponse(
                    text = "哎呀，脑袋有点晕晕的 「ごめんなさい」",
                    metadata = ResponseMetadata(intent = intent.intent)
                )
            } catch (e: Exception) {
                android.util.Log.e("ResponseGenerator", "generateWithToolResults failed: ${e.message}", e)
                Response.ErrorResponse(
                    errorCode = -1,
                    message = "工具结果处理异常: ${e.message}",
                    metadata = ResponseMetadata(intent = intent.intent)
                )
            }
        }
    }

    private fun generateSystemResponse(request: GenerationRequest): Response {
        return Response.TextResponse(
            text = "系统命令已执行",
            metadata = ResponseMetadata(intent = IntentType.SYSTEM_COMMAND)
        )
    }

    override suspend fun saveHttpLog(
        messageId: String,
        requestUrl: String,
        requestMethod: String,
        responseStatusCode: Int,
        intentType: IntentType,
        modelUsed: String,
        processingTimeMs: Long,
        tokensUsed: Int,
        toolCallSummary: String?,
        responseSummary: String?,
        roundIndex: Int,
        toolCalls: List<ResponseToolCall>?,
        requestBody: String?,
        responseBody: String?,
        requestBodyHash: String?,
        responseBodyHash: String?
    ) {
        try {
            val logEntity = MessageLogEntity(
                id = UUID.randomUUID().toString(),
                messageId = messageId,
                timestamp = System.currentTimeMillis(),
                roundIndex = roundIndex,
                requestUrl = requestUrl,
                requestMethod = requestMethod,
                toolCallSummary = toolCallSummary,
                responseStatusCode = responseStatusCode,
                responseSummary = responseSummary,
                intentType = intentType.name,
                modelUsed = modelUsed,
                processingTimeMs = processingTimeMs,
                tokensUsed = tokensUsed,
                toolCallsJson = toolCalls?.let { gson.toJson(it) },
                requestBody = requestBody,
                responseBody = responseBody,
                requestBodyHash = requestBodyHash,
                responseBodyHash = responseBodyHash
            )
            android.util.Log.d("ResponseGenerator", "========== Saving HTTP Log ==========")
            android.util.Log.d("ResponseGenerator", "MessageId: $messageId, Round: $roundIndex")
            android.util.Log.d("ResponseGenerator", "URL: $requestUrl, Status: $responseStatusCode")
            android.util.Log.d("ResponseGenerator", "Model: $modelUsed, Tokens: $tokensUsed")
            android.util.Log.d("ResponseGenerator", "Tools: $toolCallSummary")
            database.messageLogDao().insertLog(logEntity)
            android.util.Log.d("ResponseGenerator", "HTTP Log saved successfully!")
        } catch (e: Exception) {
            android.util.Log.e("ResponseGenerator", "Failed to save HTTP log: ${e.message}", e)
        }
    }

    override suspend fun generateAndLog(
        request: GenerationRequest,
        messageId: String
    ): Response {
        val startTime = System.currentTimeMillis()

        // Get provider settings for URL construction
        val currentProvider = preferencesStorage.currentProvider
        val currentBaseUrl = preferencesStorage.currentBaseUrl ?: getDefaultBaseUrl(currentProvider)
        val currentModelId = preferencesStorage.currentModelId ?: request.role.defaultModel.modelId
        val requestUrl = "${currentBaseUrl.trimEnd('/')}/chat/completions"

        // Get API key
        var apiKey = secureStorage.getModelApiKey(currentProvider)
        if (apiKey.isNullOrBlank()) {
            apiKey = secureStorage.getApiKey()
        }

        // Build request body for logging (before API key is masked) - kept for chatLogger only
        val requestHeaders = mutableMapOf(
            "Authorization" to "Bearer ***",
            "Content-Type" to "application/json"
        )

        // Build messages for logging
        val messages = buildMessages(request)
        android.util.Log.d("ResponseGenerator", "generateAndLog: messages count = ${messages.size}")

        // Calculate filtered tools for DEVICE_CONTROL intent (to pass to generateWithToolResults)
        val filteredToolsForSecondRequest = if (request.intent.intent == IntentType.DEVICE_CONTROL) {
            DeviceControlToolProvider.getDeviceControlTools()
        } else {
            request.tools
        }
        android.util.Log.d("ResponseGenerator", "generateAndLog: filteredToolsForSecondRequest count = ${filteredToolsForSecondRequest?.size ?: 0}")

        // Create round log collector for multi-round LLM interaction logging
        val roundLogCollector = RoundLogCollector()

        // Track executed tools for logging (initialized empty, will be populated if tool calls are executed)
        val executedTools = mutableListOf<ResponseToolCall>()

        // Generate initial response
        val initialGenerateStartTime = System.currentTimeMillis()
        var response = generate(request)
        val initialGenerateTimeMs = System.currentTimeMillis() - initialGenerateStartTime

        // Calculate processing time
        var processingTimeMs = System.currentTimeMillis() - startTime

        // Check if response has tool calls - if so, execute them and get final response
        if (response is Response.TextResponse && !response.toolCalls.isNullOrEmpty()) {
            android.util.Log.d("ResponseGenerator", "========== Tool Calls Detected, Executing Tools ==========")
            val initialResponseId = response.metadata.responseId
            android.util.Log.d("ResponseGenerator", "Initial Response ID: $initialResponseId")

            // Extract response summary (first 200 chars) - lightweight alternative to full JSON
            val initialResponseSummary = response.text.take(200)

            // Separate tool calls into device control and MCP tools
            val deviceControlToolCalls = response.toolCalls.filter {
                it.name in DeviceControlToolProvider.DEVICE_CONTROL_TOOL_NAMES
            }
            val mcpToolCalls = response.toolCalls.filter {
                it.name !in DeviceControlToolProvider.DEVICE_CONTROL_TOOL_NAMES
            }

            android.util.Log.d("ResponseGenerator", "Device control tools: ${deviceControlToolCalls.size}, MCP tools: ${mcpToolCalls.size}")

            // Execute all tools (both device control and MCP) - reuse the outer executedTools
            executedTools.clear()

            // Execute device control tools using AndroidToolCenter reflection
            val androidToolCenter = AndroidToolCenter.getInstance(this@DefaultResponseGenerator.context)
            for (tc in deviceControlToolCalls) {
                try {
                    val args = gson.fromJson(tc.arguments, Map::class.java) as Map<String, Any?>
                    val toolResult = androidToolCenter.callByMethodName(tc.name, args, skipDangerousCheck = true)
                    val resultText = when (toolResult) {
                        is com.example.chat.infra.androidtool.ToolResult.Success -> {
                            toolResult.value?.toString() ?: "执行成功"
                        }
                        is com.example.chat.infra.androidtool.ToolResult.Error -> {
                            "错误: ${toolResult.message}"
                        }
                        is com.example.chat.infra.androidtool.ToolResult.PendingAuthorization -> {
                            "需要授权: ${toolResult.operation.name}"
                        }
                    }
                    executedTools.add(tc.copy(result = resultText))
                    android.util.Log.d("ResponseGenerator", "Device control tool ${tc.name} executed: $resultText")
                } catch (e: Exception) {
                    android.util.Log.e("ResponseGenerator", "Device control tool execution failed: ${e.message}")
                    executedTools.add(tc.copy(result = "错误: ${e.message}"))
                }
            }

            // Execute MCP tools
            for (tc in mcpToolCalls) {
                val serverId = findServerForTool(tc.name)
                if (serverId != null) {
                    try {
                        val args = gson.fromJson(tc.arguments, Map::class.java) as Map<String, Any?>
                        val result = mcpManager.invokeTool(serverId, tc.name, args)
                        val resultText = if (result.success) {
                            result.result?.toString() ?: "执行成功"
                        } else {
                            "错误: ${result.error}"
                        }
                        executedTools.add(tc.copy(result = resultText))
                        android.util.Log.d("ResponseGenerator", "Tool ${tc.name} executed via MCP: ${resultText.take(100)}")
                    } catch (e: Exception) {
                        android.util.Log.e("ResponseGenerator", "Tool execution failed: ${e.message}")
                        executedTools.add(tc.copy(result = "错误: ${e.message}"))
                    }
                } else {
                    android.util.Log.e("ResponseGenerator", "Server not found for tool: ${tc.name}")
                    executedTools.add(tc.copy(result = "错误: 未找到工具 ${tc.name}"))
                }
            }

            // If we have a valid response ID, send tool results back to LLM
            if (initialResponseId.isNotBlank()) {
                android.util.Log.d("ResponseGenerator", "Sending tool results back to LLM...")

                // Save round 0 log: initial LLM call with tool calls (before execution)
                val round0Log = RoundLogEntry(
                    roundIndex = 0,
                    responseStatusCode = 200,
                    modelUsed = currentModelId,
                    tokensUsed = response.metadata.tokensUsed,
                    processingTimeMs = initialGenerateTimeMs,
                    toolCalls = executedTools.toList(),  // Tool calls WITH execution results from round 0
                    responseSummary = initialResponseSummary
                )
                roundLogCollector.addLog(round0Log)

                // Call generateWithToolResults to get final response
                val toolResultResponse = generateWithToolResults(
                    previousResponseId = initialResponseId,
                    toolResults = executedTools,
                    intent = request.intent,
                    role = request.role,
                    context = request.context,
                    tools = filteredToolsForSecondRequest,
                    executedToolsCollector = executedTools,  // Collect all executed tools for logging
                    skipLogUpdate = true,  // Don't create a new log entry, we'll log after tool execution
                    roundLogCollector = roundLogCollector  // Pass collector for multi-round logging
                )
                response = toolResultResponse
                processingTimeMs = System.currentTimeMillis() - startTime
                android.util.Log.d("ResponseGenerator", "Final response received: ${(toolResultResponse as? Response.TextResponse)?.text?.take(100)}")
            } else {
                // If no response ID, return tool results as text
                android.util.Log.w("ResponseGenerator", "No response ID, returning tool results as text")

                // Save round 0 log even without valid response ID
                val round0Log = RoundLogEntry(
                    roundIndex = 0,
                    responseStatusCode = 200,
                    modelUsed = currentModelId,
                    tokensUsed = response.metadata.tokensUsed,
                    processingTimeMs = initialGenerateTimeMs,
                    toolCalls = executedTools.toList(),
                    responseSummary = initialResponseSummary
                )
                roundLogCollector.addLog(round0Log)

                val toolResultText = buildString {
                    append("🔧 工具执行结果:\n")
                    for (tr in executedTools) {
                        append("• ${tr.name}: ${tr.result}\n")
                    }
                }
                response = Response.TextResponse(
                    text = response.text + "\n\n" + toolResultText,
                    metadata = response.metadata.copy(processingTimeMs = processingTimeMs)
                )
            }
        }

        // If we have round logs from multi-round LLM interaction, save each round as a separate log entry
        if (roundLogCollector.logs.isNotEmpty()) {
            android.util.Log.d("ResponseGenerator", "========== Saving ${roundLogCollector.logs.size} Round Logs ==========")
            for (roundLog in roundLogCollector.logs) {
                android.util.Log.d("ResponseGenerator", "Saving round ${roundLog.roundIndex}: ${roundLog.toolCalls?.size ?: 0} tool calls")
                // Build tool call summary
                val toolCallSummary = roundLog.toolCalls?.joinToString(", ") { it.name }
                // Use responseSummary directly from roundLog
                val responseSummary = roundLog.responseSummary
                saveHttpLog(
                    messageId = messageId,
                    requestUrl = requestUrl,
                    requestMethod = "POST",
                    responseStatusCode = roundLog.responseStatusCode,
                    intentType = request.intent.intent,
                    modelUsed = roundLog.modelUsed,
                    processingTimeMs = roundLog.processingTimeMs,
                    tokensUsed = roundLog.tokensUsed,
                    toolCallSummary = toolCallSummary,
                    responseSummary = responseSummary,
                    roundIndex = roundLog.roundIndex,
                    toolCalls = roundLog.toolCalls,
                    requestBody = null,  // Don't store full request body for space efficiency
                    responseBody = null,  // Don't store full response body for space efficiency
                    requestBodyHash = null,
                    responseBodyHash = null
                )
            }
            android.util.Log.d("ResponseGenerator", "==========================================================")
        } else {
            // No multi-round interaction - save single log entry (non-MCP_INVOKE or no tool calls)
            val responseStatusCode = when (response) {
                is Response.TextResponse -> if (response.text.isNotEmpty()) 200 else 500
                is Response.ErrorResponse -> response.errorCode
                else -> 200
            }

            // Get tokens used
            val tokensUsed = response.metadata.tokensUsed

            // Get tool calls summary
            val toolCallSummary = when {
                executedTools.isNotEmpty() -> executedTools.joinToString(", ") { it.name }
                response is Response.TextResponse && !response.toolCalls.isNullOrEmpty() ->
                    response.toolCalls.joinToString(", ") { it.name }
                else -> null
            }

            // Get response summary (first 200 chars of text)
            val responseSummary = when (response) {
                is Response.TextResponse -> response.text.take(200)
                is Response.ErrorResponse -> response.message.take(200)
                is Response.ImageResponse -> "[Image generated]"
                is Response.EmojiResponse -> response.emojis.joinToString(" ")
                else -> null
            }

            // Get tool calls for logging
            val toolCallsToLog = when {
                executedTools.isNotEmpty() -> executedTools
                response is Response.TextResponse -> response.toolCalls
                else -> null
            }

            // Save single log entry
            saveHttpLog(
                messageId = messageId,
                requestUrl = requestUrl,
                requestMethod = "POST",
                responseStatusCode = responseStatusCode,
                intentType = request.intent.intent,
                modelUsed = currentModelId,
                processingTimeMs = processingTimeMs,
                tokensUsed = tokensUsed,
                toolCallSummary = toolCallSummary,
                responseSummary = responseSummary,
                roundIndex = 0,
                toolCalls = toolCallsToLog,
                requestBody = null,  // Don't store full request body for space efficiency
                responseBody = null,  // Don't store full response body for space efficiency
                requestBodyHash = null,
                responseBodyHash = null
            )
        }

        return response
    }

    /**
     * Find which MCP server has this tool
     */
    private fun findServerForTool(toolName: String): String? {
        val servers = mcpManager.servers.value
        for (server in servers) {
            if (server.tools.any { it.name == toolName }) {
                return server.id
            }
        }
        return null
    }
}
