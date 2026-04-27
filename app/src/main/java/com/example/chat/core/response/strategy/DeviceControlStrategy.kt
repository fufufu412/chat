package com.example.chat.core.response.strategy

import android.util.Log
import com.example.chat.core.intent.IntentType
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.response.*
import com.example.chat.infra.llm.ChatCompletionRequest as LLMChatCompletionRequest
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 设备控制策略 - 处理设备控制意图
 */
@Singleton
class DeviceControlStrategy @Inject constructor(
    private val messageBuilder: MessageBuilder,
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage,
    private val gson: Gson
) : ToolAwareStrategy {

    override val supportedIntent: IntentType = IntentType.DEVICE_CONTROL

    override suspend fun generate(request: GenerationRequest): StrategyResult {
        return withContext(Dispatchers.IO) {
            val roleModelConfig = request.role.defaultModel
            val currentProvider = preferencesStorage.currentProvider
            val currentBaseUrl = preferencesStorage.currentBaseUrl ?: getDefaultBaseUrl(currentProvider)
            val currentModelId = preferencesStorage.currentModelId ?: roleModelConfig.modelId
            val requestUrl = "${currentBaseUrl.trimEnd('/')}/chat/completions"

            val messages = messageBuilder.buildMessages(request)

            var apiKey = secureStorage.getModelApiKey(currentProvider)
            if (apiKey.isNullOrBlank()) {
                apiKey = secureStorage.getApiKey()
            }
            if (apiKey.isNullOrBlank()) {
                val errorResponse = Response.ErrorResponse(
                    errorCode = -1,
                    message = "未配置API Key，请在设置中配置",
                    metadata = ResponseMetadata(
                        intent = IntentType.DEVICE_CONTROL,
                        logMessageId = request.messageId ?: ""
                    )
                )
                return@withContext StrategyResult(
                    response = errorResponse,
                    requestUrl = requestUrl,
                    modelUsed = currentModelId
                )
            }

            Log.d("DeviceControlStrategy", "generate: using device control tools")

            val filteredTools = getTools(request)

            val llmRequest = LLMChatCompletionRequest(
                model = currentModelId,
                messages = messages,
                stream = false,
                temperature = request.constraints.temperature,
                maxTokens = request.constraints.maxTokens,
                tools = filteredTools,
                apiKey = apiKey,
                url = requestUrl
            )

            // 构建完整的请求体 JSON（用于日志）
            val requestBodyJson = buildFullRequestBodyJson(llmRequest)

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
                    val toolCalls = response.choices.firstOrNull()?.toolCalls
                    if (!toolCalls.isNullOrEmpty()) {
                        Log.d("DeviceControlStrategy", "========== Device Control Tool Calls ==========")
                        toolCalls.forEachIndexed { index, toolCall ->
                            Log.d("DeviceControlStrategy", "Tool #$index: ${toolCall.function.name}")
                        }
                    }

                    val responseToolCalls = toolCalls?.map { tc ->
                        ResponseToolCall(
                            id = tc.id,
                            name = tc.function.name,
                            arguments = tc.function.arguments
                        )
                    }

                    val text = extractResponseText(response)
                    // 构建完整的响应体 JSON（用于日志）
                    val responseBodyJson = buildFullResponseBodyJson(response)

                    val textResponse = Response.TextResponse(
                        text = text,
                        metadata = ResponseMetadata(
                            intent = request.intent.intent,
                            confidence = request.intent.confidence,
                            tokensUsed = response.usage.totalTokens,
                            responseId = response.id,
                            logMessageId = request.messageId ?: ""
                        ),
                        toolCalls = responseToolCalls
                    )

                    StrategyResult(
                        response = textResponse,
                        requestBody = requestBodyJson,
                        responseBody = responseBodyJson,
                        requestUrl = requestUrl,
                        tokensUsed = response.usage.totalTokens,
                        modelUsed = currentModelId
                    )
                },
                onFailure = { error ->
                    Log.e("DeviceControlStrategy", "LLM调用失败: ${error.message}", error)
                    val errorResponse = Response.ErrorResponse(
                        errorCode = -1,
                        message = "LLM调用失败: ${error.message}",
                        metadata = ResponseMetadata(
                            intent = IntentType.DEVICE_CONTROL,
                            logMessageId = request.messageId ?: ""
                        )
                    )
                    StrategyResult(
                        response = errorResponse,
                        requestBody = requestBodyJson,
                        responseBody = gson.toJson(mapOf("error" to error.message)),
                        requestUrl = requestUrl,
                        modelUsed = currentModelId
                    )
                }
            )
        }
    }

    override fun getTools(request: GenerationRequest): List<ToolDefinition> {
        return com.example.chat.infra.androidtool.DeviceControlToolProvider.getDeviceControlTools()
    }

    /**
     * 构建完整的请求体 JSON
     */
    private fun buildFullRequestBodyJson(request: LLMChatCompletionRequest): String {
        return gson.toJson(mapOf(
            "model" to request.model,
            "messages" to request.messages,
            "stream" to request.stream,
            "temperature" to request.temperature,
            "max_tokens" to request.maxTokens,
            "tools" to request.tools
        ))
    }

    /**
     * 构建完整的响应体 JSON
     */
    private fun buildFullResponseBodyJson(response: com.example.chat.core.protocol.ChatCompletionResponse): String {
        return gson.toJson(mapOf(
            "id" to response.id,
            "choices" to response.choices.map { choice ->
                mapOf(
                    "index" to choice.index,
                    "message" to mapOf(
                        "role" to choice.message.role,
                        "content" to choice.message.content,
                        "tool_calls" to choice.toolCalls?.map { tc ->
                            mapOf(
                                "id" to tc.id,
                                "type" to tc.type,
                                "function" to mapOf(
                                    "name" to tc.function.name,
                                    "arguments" to tc.function.arguments
                                )
                            )
                        }
                    ),
                    "finish_reason" to choice.finishReason
                )
            },
            "usage" to mapOf(
                "prompt_tokens" to response.usage.promptTokens,
                "completion_tokens" to response.usage.completionTokens,
                "total_tokens" to response.usage.totalTokens
            )
        ))
    }

    private fun extractResponseText(response: com.example.chat.core.protocol.ChatCompletionResponse): String {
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