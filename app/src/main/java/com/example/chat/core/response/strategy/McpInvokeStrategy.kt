package com.example.chat.core.response.strategy

import android.util.Log
import com.example.chat.core.intent.IntentType
import com.example.chat.core.protocol.ChatCompletionResponse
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
 * MCP调用策略 - 处理MCP工具调用意图
 * 支持多轮 Function Calling
 */
@Singleton
class McpInvokeStrategy @Inject constructor(
    private val messageBuilder: MessageBuilder,
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage,
    private val gson: Gson,
    private val mcpManager: com.example.chat.core.protocol.MCPManager
) : ToolAwareStrategy {

    override val supportedIntent: IntentType = IntentType.MCP_INVOKE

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
                        intent = IntentType.MCP_INVOKE,
                        logMessageId = request.messageId ?: ""
                    )
                )
                return@withContext StrategyResult(
                    response = errorResponse,
                    requestUrl = requestUrl,
                    modelUsed = currentModelId
                )
            }

            Log.d("McpInvokeStrategy", "generate: request.tools count = ${request.tools?.size ?: 0}")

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
                        Log.d("McpInvokeStrategy", "========== MCP Tool Calls ==========")
                        toolCalls.forEachIndexed { index, toolCall ->
                            Log.d("McpInvokeStrategy", "Tool #$index: ${toolCall.function.name}")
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
                    Log.e("McpInvokeStrategy", "LLM调用失败: ${error.message}", error)
                    val errorResponse = Response.ErrorResponse(
                        errorCode = -1,
                        message = "LLM调用失败: ${error.message}",
                        metadata = ResponseMetadata(
                            intent = IntentType.MCP_INVOKE,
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

    /**
     * 执行多轮 Function Calling
     */
    suspend fun generateWithMultiRoundToolCalling(
        request: GenerationRequest,
        initialResponse: Response.TextResponse,
        androidContext: android.content.Context,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
    ): StrategyResult {
        return withContext(Dispatchers.IO) {
            try {
                val roleModelConfig = request.role.defaultModel
                val currentProvider = preferencesStorage.currentProvider
                val currentBaseUrl = preferencesStorage.currentBaseUrl ?: getDefaultBaseUrl(currentProvider)
                val currentModelId = preferencesStorage.currentModelId ?: roleModelConfig.modelId
                val requestUrl = "${currentBaseUrl.trimEnd('/')}/chat/completions"

                var apiKey = secureStorage.getModelApiKey(currentProvider)
                if (apiKey.isNullOrBlank()) {
                    apiKey = secureStorage.getApiKey()
                }

                val effectiveConfig = roleModelConfig.copy(
                    provider = currentProvider,
                    baseUrl = currentBaseUrl,
                    modelId = currentModelId,
                    apiKey = apiKey ?: ""
                )
                val connector = LLMProviderFactory.create(currentProvider, effectiveConfig)

                val filteredTools = getTools(request)
                var currentResponseId = initialResponse.metadata.responseId
                var currentToolCalls = initialResponse.toolCalls
                var recursionCount = 0
                val maxRecursions = preferencesStorage.getMaxRecursions()
                val executedToolsCollector = mutableListOf<ResponseToolCall>()
                var lastRequestBody: String? = null
                var lastResponseBody: String? = null
                var totalTokensUsed = 0

                // 多轮循环
                while (currentToolCalls != null && recursionCount < maxRecursions) {
                    val roundIndex = recursionCount + 1
                    Log.d("McpInvokeStrategy", "========== Multi-round Tool Calling (round $roundIndex) ==========")

                    // 执行工具
                    val executedTools = executeToolCallsInternal(
                        toolCalls = currentToolCalls,
                        androidContext = androidContext,
                        toolExecutionCallback = toolExecutionCallback
                    )
                    executedToolsCollector.addAll(executedTools)

                    // 将工具结果发回 LLM
                    val toolResultsForLLM = executedTools.mapNotNull { tr ->
                        tr.result?.let { result ->
                            com.example.chat.infra.llm.ToolResult(callId = tr.id, output = result)
                        }
                    }

                    // 构建请求体 JSON
                    lastRequestBody = gson.toJson(mapOf(
                        "model" to currentModelId,
                        "previous_response_id" to currentResponseId,
                        "tool_results" to toolResultsForLLM,
                        "tools" to filteredTools
                    ))

                    val result = connector.completeWithToolResults(
                        previousResponseId = currentResponseId,
                        toolResults = toolResultsForLLM,
                        model = currentModelId,
                        tools = filteredTools
                    )

                    if (result.isFailure) {
                        Log.e("McpInvokeStrategy", "completeWithToolResults failed: ${result.exceptionOrNull()?.message}")
                        val errorResponse = Response.ErrorResponse(
                            errorCode = -1,
                            message = "工具结果处理失败: ${result.exceptionOrNull()?.message}",
                            metadata = ResponseMetadata(
                                intent = request.intent.intent,
                                logMessageId = request.messageId ?: ""
                            )
                        )
                        return@withContext StrategyResult(
                            response = errorResponse,
                            requestBody = lastRequestBody,
                            responseBody = gson.toJson(mapOf("error" to result.exceptionOrNull()?.message)),
                            requestUrl = requestUrl,
                            modelUsed = currentModelId
                        )
                    }

                    val response = result.getOrNull()
                    if (response == null) {
                        break
                    }

                    totalTokensUsed += response.usage.totalTokens
                    lastResponseBody = buildFullResponseBodyJson(response)

                    val responseToolCalls = response.choices.firstOrNull()?.toolCalls
                    val responseText = extractResponseText(response)

                    // 如果没有更多工具调用，返回最终响应
                    if (responseToolCalls.isNullOrEmpty()) {
                        val finalResponse = Response.TextResponse(
                            text = responseText,
                            metadata = ResponseMetadata(
                                intent = request.intent.intent,
                                confidence = request.intent.confidence,
                                tokensUsed = totalTokensUsed,
                                logMessageId = request.messageId ?: ""
                            )
                        )
                        return@withContext StrategyResult(
                            response = finalResponse,
                            requestBody = lastRequestBody,
                            responseBody = lastResponseBody,
                            requestUrl = requestUrl,
                            tokensUsed = totalTokensUsed,
                            modelUsed = currentModelId
                        )
                    }

                    // 准备下一轮
                    currentResponseId = response.id ?: currentResponseId
                    currentToolCalls = responseToolCalls.map { tc ->
                        ResponseToolCall(
                            id = tc.id,
                            name = tc.function.name,
                            arguments = tc.function.arguments
                        )
                    }
                    recursionCount++
                }

                // 超过最大递归次数
                Log.w("McpInvokeStrategy", "Max tool recursion ($maxRecursions) exceeded")
                val finalResponse = Response.TextResponse(
                    text = "哎呀，脑袋有点晕晕的 「ごめんなさい」",
                    metadata = ResponseMetadata(
                        intent = request.intent.intent,
                        logMessageId = request.messageId ?: ""
                    )
                )
                StrategyResult(
                    response = finalResponse,
                    requestBody = lastRequestBody,
                    responseBody = lastResponseBody,
                    requestUrl = requestUrl,
                    tokensUsed = totalTokensUsed,
                    modelUsed = currentModelId
                )
            } catch (e: Exception) {
                Log.e("McpInvokeStrategy", "Multi-round tool calling failed: ${e.message}", e)
                val errorResponse = Response.ErrorResponse(
                    errorCode = -1,
                    message = "工具调用异常: ${e.message}",
                    metadata = ResponseMetadata(
                        intent = request.intent.intent,
                        logMessageId = request.messageId ?: ""
                    )
                )
                StrategyResult(
                    response = errorResponse,
                    responseBody = gson.toJson(mapOf("error" to e.message))
                )
            }
        }
    }

    /**
     * 执行工具调用（内部方法）
     */
    private suspend fun executeToolCallsInternal(
        toolCalls: List<ResponseToolCall>,
        androidContext: android.content.Context,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): List<ResponseToolCall> {
        val executedTools = mutableListOf<ResponseToolCall>()

        val localToolCalls = toolCalls.filter {
            it.name in com.example.chat.infra.localtool.core.LocalToolProvider.LOCAL_TOOL_NAMES
        }
        val mcpToolCalls = toolCalls.filter {
            it.name !in com.example.chat.infra.localtool.core.LocalToolProvider.LOCAL_TOOL_NAMES
        }

        // 执行本地工具
        val androidToolCenter = com.example.chat.infra.localtool.core.LocalToolCenter.getInstance(androidContext)
        for (tc in localToolCalls) {
            toolExecutionCallback?.onToolStart(tc.name, tc.arguments)

            try {
                val args = gson.fromJson(tc.arguments, Map::class.java) as Map<String, Any?>
                val toolResult = androidToolCenter.callByMethodNameSuspend(tc.name, args)
                val resultText = when (toolResult) {
                    is com.example.chat.infra.localtool.core.ToolResult.Success -> toolResult.value?.toString() ?: "执行成功"
                    is com.example.chat.infra.localtool.core.ToolResult.Error -> "错误: ${toolResult.message}"
                    is com.example.chat.infra.localtool.core.ToolResult.PendingAuthorization -> "需要授权: ${toolResult.operation.name}"
                }
                val isSuccess = toolResult is com.example.chat.infra.localtool.core.ToolResult.Success
                executedTools.add(tc.copy(result = resultText, isSuccess = isSuccess))

                val isError = !isSuccess
                toolExecutionCallback?.onToolResult(tc.name, resultText, isError)
            } catch (e: Exception) {
                val errorText = "错误: ${e.message}"
                executedTools.add(tc.copy(result = errorText, isSuccess = false))
                toolExecutionCallback?.onToolResult(tc.name, errorText, true)
            }
        }

        // 执行 MCP 工具
        for (tc in mcpToolCalls) {
            val serverId = findServerForTool(tc.name)
            toolExecutionCallback?.onToolStart(tc.name, tc.arguments, serverId)

            if (serverId != null) {
                try {
                    val args = gson.fromJson(tc.arguments, Map::class.java) as Map<String, Any?>
                    val result = mcpManager.invokeTool(serverId, tc.name, args)
                    val resultText = if (result.success) result.result?.toString() ?: "执行成功" else "错误: ${result.error}"
                    executedTools.add(tc.copy(result = resultText, isSuccess = result.success))

                    toolExecutionCallback?.onToolResult(tc.name, resultText, !result.success, serverId, result)
                } catch (e: Exception) {
                    val errorText = "错误: ${e.message}"
                    executedTools.add(tc.copy(result = errorText, isSuccess = false))
                    toolExecutionCallback?.onToolResult(tc.name, errorText, true, serverId)
                }
            } else {
                val errorText = "错误: 未找到工具 ${tc.name}"
                executedTools.add(tc.copy(result = errorText, isSuccess = false))
                toolExecutionCallback?.onToolResult(tc.name, errorText, true)
            }
        }

        return executedTools
    }

    private fun findServerForTool(toolName: String): String? {
        val servers = mcpManager.servers.value
        for (server in servers) {
            if (server.tools.any { it.name == toolName }) {
                return server.id
            }
        }
        return null
    }

    override fun getTools(request: GenerationRequest): List<ToolDefinition>? {
        return request.tools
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
    private fun buildFullResponseBodyJson(response: ChatCompletionResponse): String {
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