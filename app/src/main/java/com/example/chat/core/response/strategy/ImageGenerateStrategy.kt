package com.example.chat.core.response.strategy

import android.util.Log
import com.example.chat.core.intent.IntentType
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.response.*
import com.example.chat.infra.llm.ChatCompletionRequest as LLMChatCompletionRequest
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.logging.ChatLogger
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 图片生成策略 - 处理图片生成意图
 *
 * 流程：
 * 1. 准备图片上下文（判断是否需要人物参考图等）
 * 2. 增强提示词（使用 LLM 添加场景、光影等细节）
 * 3. 并发生成图片和文字回复（两者都基于增强后的提示词）
 */
@Singleton
class ImageGenerateStrategy @Inject constructor(
    private val imageResponseGenerator: ImageResponseGenerator,
    private val promptEnhancer: ImagePromptEnhancer,
    private val messageBuilder: MessageBuilder,
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage,
    private val chatLogger: ChatLogger,
    private val gson: Gson
) : ResponseStrategy {

    companion object {
        private const val TAG = "ImageGenerateStrategy"
    }

    override val supportedIntent: IntentType = IntentType.IMAGE_GENERATE

    override suspend fun generate(request: GenerationRequest): StrategyResult = coroutineScope {
        Log.d(TAG, "开始图片生成流程")

        // 1. 准备图片上下文
        val imageContext = imageResponseGenerator.prepareImageContext(request)
        Log.d(TAG, "图片上下文准备完成, needsCharacter=${imageContext.needsCharacter}")

        // 2. 增强提示词
        val enhancedPrompt = enhancePrompt(request, imageContext)
        Log.d(TAG, "提示词增强完成: $enhancedPrompt")

        // 3. 并发生成图片和文字
        val imageDeferred = async(Dispatchers.IO) {
            imageResponseGenerator.generateImageWithEnhancedPrompt(request, imageContext, enhancedPrompt)
        }

        val textDeferred = async(Dispatchers.IO) {
            generateTextResponse(request, imageContext.userPrompt, enhancedPrompt)
        }

        // 等待两个任务完成
        val results = awaitAll(imageDeferred, textDeferred)
        val imageResponse = results[0] as Response
        val textResponse = results[1] as Response.TextResponse

        // 根据图片生成结果决定返回
        when (imageResponse) {
            is Response.ImageResponse -> {
                val multiModalResponse = Response.MultiModalResponse(
                    components = listOf(imageResponse, textResponse),
                    metadata = imageResponse.metadata
                )
                StrategyResult(
                    response = multiModalResponse,
                    modelUsed = "image-generation + chat"
                )
            }
            is Response.ErrorResponse -> {
                val multiModalResponse = Response.MultiModalResponse(
                    components = listOf(imageResponse, textResponse),
                    metadata = imageResponse.metadata
                )
                StrategyResult(
                    response = multiModalResponse,
                    modelUsed = "image-generation + chat"
                )
            }
            else -> {
                StrategyResult(
                    response = imageResponse,
                    modelUsed = "image-generation"
                )
            }
        }
    }

    /**
     * 增强提示词
     */
    private suspend fun enhancePrompt(
        request: GenerationRequest,
        imageContext: ImageResponseGenerator.ImageContext
    ): String {
        val result = promptEnhancer.enhancePrompt(
            userPrompt = imageContext.userPrompt,
            conversationContext = request.context.messages,
            referenceImageDesc = imageContext.referenceImageDesc
        )
        return result.getOrDefault(imageContext.userPrompt)
    }

    /**
     * 生成文字回复
     * 根据用户原始输入和增强后的提示词生成自然的回应
     */
    private suspend fun generateTextResponse(
        request: GenerationRequest,
        userPrompt: String,
        enhancedPrompt: String
    ): Response.TextResponse = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()
        val messageId = request.messageId ?: java.util.UUID.randomUUID().toString()

        try {
            Log.d(TAG, "开始生成文字回复")

            val roleModelConfig = request.role.defaultModel
            val currentProvider = preferencesStorage.currentProvider
            val currentBaseUrl = preferencesStorage.currentBaseUrl ?: getDefaultBaseUrl(currentProvider)
            val currentModelId = preferencesStorage.currentModelId ?: roleModelConfig.modelId
            val requestUrl = "${currentBaseUrl.trimEnd('/')}/chat/completions"

            // 构建消息
            val messages = buildMessagesForImageReply(request, userPrompt, enhancedPrompt)

            var apiKey = secureStorage.getModelApiKey(currentProvider)
            if (apiKey.isNullOrBlank()) {
                apiKey = secureStorage.getApiKey()
            }

            if (apiKey.isNullOrBlank()) {
                return@withContext buildDefaultTextResponse(messageId, userPrompt)
            }

            val llmRequest = LLMChatCompletionRequest(
                model = currentModelId,
                messages = messages,
                stream = false,
                temperature = request.constraints.temperature,
                maxTokens = 300,
                tools = null,
                apiKey = apiKey,
                url = requestUrl
            )

            val requestBody = gson.toJson(mapOf(
                "model" to currentModelId,
                "messages" to messages,
                "temperature" to request.constraints.temperature,
                "max_tokens" to 300,
                "stream" to false
            ))

            val effectiveConfig = roleModelConfig.copy(
                provider = currentProvider,
                baseUrl = currentBaseUrl,
                modelId = currentModelId,
                apiKey = apiKey
            )
            val connector = LLMProviderFactory.create(currentProvider, effectiveConfig)
            val result = connector.complete(llmRequest)

            result.fold(
                onSuccess = { response ->
                    val text = extractResponseText(response)
                    val processingTimeMs = System.currentTimeMillis() - startTime
                    Log.d(TAG, "文字回复生成成功: $text")

                    // 保存文字生成的日志
                    val responseBody = gson.toJson(mapOf(
                        "id" to response.id,
                        "choices" to listOf(mapOf(
                            "message" to mapOf("role" to "assistant", "content" to text),
                            "finish_reason" to "stop"
                        )),
                        "usage" to mapOf(
                            "prompt_tokens" to response.usage.promptTokens,
                            "completion_tokens" to response.usage.completionTokens,
                            "total_tokens" to response.usage.totalTokens
                        )
                    ))
                    chatLogger.saveCompleteLog(
                        messageId = messageId,
                        requestUrl = requestUrl,
                        requestMethod = "POST",
                        requestBody = requestBody,
                        responseStatusCode = 200,
                        responseBody = responseBody,
                        intentType = IntentType.IMAGE_GENERATE,
                        modelUsed = currentModelId,
                        processingTimeMs = processingTimeMs,
                        tokensUsed = response.usage.totalTokens,
                        responseSummary = text.take(200),
                        roundType = "TEXT_RESPONSE",
                        roundIndex = 1  // 使用 roundIndex=1 表示这是第二轮（文字回复）
                    )

                    Response.TextResponse(
                        text = text,
                        metadata = ResponseMetadata(
                            intent = IntentType.IMAGE_GENERATE,
                            tokensUsed = response.usage.totalTokens,
                            responseId = response.id,
                            logMessageId = messageId
                        )
                    )
                },
                onFailure = { error ->
                    Log.e(TAG, "文字回复生成失败: ${error.message}", error)
                    val processingTimeMs = System.currentTimeMillis() - startTime

                    // 保存失败的日志
                    val responseBody = gson.toJson(mapOf("error" to error.message))
                    chatLogger.saveCompleteLog(
                        messageId = messageId,
                        requestUrl = requestUrl,
                        requestMethod = "POST",
                        requestBody = requestBody,
                        responseStatusCode = 500,
                        responseBody = responseBody,
                        intentType = IntentType.IMAGE_GENERATE,
                        modelUsed = currentModelId,
                        processingTimeMs = processingTimeMs,
                        tokensUsed = 0,
                        responseSummary = "Error: ${error.message}",
                        roundType = "TEXT_RESPONSE",
                        roundIndex = 1
                    )

                    buildDefaultTextResponse(messageId, userPrompt)
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "文字回复生成异常: ${e.message}", e)
            val processingTimeMs = System.currentTimeMillis() - startTime

            // 保存异常的日志
            val responseBody = gson.toJson(mapOf("error" to e.message))
            chatLogger.saveCompleteLog(
                messageId = messageId,
                requestUrl = "text-generation",
                requestMethod = "POST",
                requestBody = null,
                responseStatusCode = 500,
                responseBody = responseBody,
                intentType = IntentType.IMAGE_GENERATE,
                modelUsed = "",
                processingTimeMs = processingTimeMs,
                tokensUsed = 0,
                responseSummary = "Exception: ${e.message}",
                roundType = "TEXT_RESPONSE",
                roundIndex = 1
            )

            buildDefaultTextResponse(messageId, userPrompt)
        }
    }

    /**
     * 构建用于图片回复的消息列表
     */
    private suspend fun buildMessagesForImageReply(
        request: GenerationRequest,
        userPrompt: String,
        enhancedPrompt: String
    ): List<Any> {
        val messages = mutableListOf<Any>()

        // 使用 MessageBuilder 构建基础消息
        val baseMessages = messageBuilder.buildMessages(request)
        messages.addAll(baseMessages)

        // 添加图片回复的提示
        val imageReplyPrompt = buildImageReplyPrompt(userPrompt, enhancedPrompt)
        messages.add(APIMessage(
            role = "system",
            content = imageReplyPrompt
        ))

        return messages
    }

    /**
     * 构建图片回复提示
     * 根据用户原始输入和增强后的提示词生成自然的回应
     */
    private fun buildImageReplyPrompt(userPrompt: String, enhancedPrompt: String): String {
        return """
【图片回复指导】

用户对你说：「$userPrompt」

你正在为用户生成一张图片回应这个请求。图片的内容描述如下：
$enhancedPrompt

你需要用文字自然地回应用户，配合图片的内容。

回复原则：
1. 不要说「我生成了一张图片」「这是生成的图片」这种机械的话
2. 直接回应用户的请求内容，就像你真的在做用户请求的事情
3. 回复要与图片内容呼应，比如图片是在居家场景，就自然地说在家里的状态
4. 简短自然，1-2句话即可，不要长篇大论
5. 保持你的人格特点和说话风格
6. 不要过度解释，不要像客服一样

回复示例：
用户：「看看你」→ 你：「喏，给你看～」或「这就是我啦～」
用户：「想看看你今天的状态」→ 你：「今天心情不错呢～」
用户：「穿这件衣服好看吗」→ 你：「我觉得挺好看的呀，你觉得呢？」
用户：「你在干嘛」→ 你：「刚在看书呢～」（根据图片实际场景调整）
用户：「想你了，给我看看你」→ 你：「我也想你～给你看看我」
用户：「新买的裙子好看吗」→ 你：「好看！我很喜欢这个颜色～」

记住：你的回复要像真人聊天一样自然，不要暴露你在「生成图片」这件事。
        """.trimIndent()
    }

    /**
     * 构建默认文字回复（当 LLM 调用失败时）
     */
    private fun buildDefaultTextResponse(messageId: String?, userPrompt: String): Response.TextResponse {
        val defaultText = when {
            userPrompt.contains("看看") || userPrompt.contains("想看") -> "给你看～"
            userPrompt.contains("好看吗") || userPrompt.contains("怎么样") -> "你觉得怎么样？"
            userPrompt.contains("在干嘛") || userPrompt.contains("在做什么") -> "给你看看我现在的样子～"
            userPrompt.contains("想你") -> "我也想你～"
            else -> "喏，给你看～"
        }

        return Response.TextResponse(
            text = defaultText,
            metadata = ResponseMetadata(
                intent = IntentType.IMAGE_GENERATE,
                logMessageId = messageId ?: ""
            )
        )
    }

    private fun extractResponseText(response: ChatCompletionResponse): String {
        return response.choices.firstOrNull()?.message?.content
            ?: response.choices.firstOrNull()?.message?.toString()
            ?: ""
    }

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
}