package com.example.chat.core.response

import android.util.Log
import com.example.chat.core.intent.IntentResult
import com.example.chat.core.intent.IntentType
import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.role.BotRole
import com.example.chat.core.memory.ConversationContext
import com.example.chat.infra.localtool.core.LocalToolCenter
import com.example.chat.infra.localtool.core.LocalToolProvider
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.llm.ToolResult
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具执行处理器 - 负责处理 MCP 工具和设备控制工具的执行
 * 遵循单一职责原则
 */
@Singleton
class ToolExecutionHandler @Inject constructor(
    private val gson: Gson,
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage,
    private val mcpManager: com.example.chat.core.protocol.MCPManager
) {

    /**
     * Execute tool calls and return results
     */
    suspend fun executeToolCalls(
        toolCalls: List<ResponseToolCall>,
        context: android.content.Context,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
    ): List<ResponseToolCall> {
        val executedTools = mutableListOf<ResponseToolCall>()

        // Separate tool calls into local tools and MCP tools
        val localToolCalls = toolCalls.filter {
            it.name in LocalToolProvider.LOCAL_TOOL_NAMES
        }
        val mcpToolCalls = toolCalls.filter {
            it.name !in LocalToolProvider.LOCAL_TOOL_NAMES
        }

        // Execute local tools
        val androidToolCenter = LocalToolCenter.getInstance(context)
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

        // Execute MCP tools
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

    /**
     * Send tool execution results back to LLM and get final response
     * This implements the recursive tool calling loop
     */
    suspend fun generateWithToolResults(
        previousResponseId: String,
        toolResults: List<ResponseToolCall>,
        intent: IntentResult,
        role: BotRole,
        context: ConversationContext,
        tools: List<ToolDefinition>?,
        androidContext: android.content.Context,
        executedToolsCollector: MutableList<ResponseToolCall>? = null,
        roundLogCollector: RoundLogCollector? = null,
        messageId: String? = null,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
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
                        metadata = ResponseMetadata(intent = intent.intent, logMessageId = messageId ?: "")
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
                Log.d("ToolExecutionHandler", "generateWithToolResults: allTools count = ${allTools.size}")
                Log.d("ToolExecutionHandler", "Intent: ${intent.intent}")

                // For LOCAL_TOOL_CALL intent, ensure only local tools are used
                val filteredTools = if (intent.intent == IntentType.LOCAL_TOOL_CALL) {
                    val filtered = LocalToolProvider.getLocalTools()
                    Log.d("ToolExecutionHandler", "Filtered LOCAL_TOOL_CALL tools: ${filtered.size}")
                    filtered
                } else {
                    allTools
                }

                var currentResponseId = previousResponseId
                var currentResponse: ChatCompletionResponse? = null
                var recursionCount = 0
                val maxRecursions = preferencesStorage.getMaxRecursions()

                // Recursive loop: execute tools until LLM returns no more tool calls
                while (recursionCount < maxRecursions) {
                    val roundIndex = recursionCount + 1
                    val roundRequestStartTime = System.currentTimeMillis()
                    Log.d("ToolExecutionHandler", "========== generateWithToolResults (round $roundIndex) ==========")
                    Log.d("ToolExecutionHandler", "Previous Response ID: $currentResponseId")

                    val toolResultsJson = gson.toJson(toolResultsForLLM)
                    val toolsJson = gson.toJson(filteredTools)
                    Log.d("ToolExecutionHandler", "Tool results: $toolResultsJson, Tools: $toolsJson")

                    // 构建请求体 JSON（用于日志）
                    val roundRequestBody = gson.toJson(mapOf(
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
                        Log.e("ToolExecutionHandler", "completeWithToolResults failed: ${result.exceptionOrNull()?.message}")
                        return@withContext Response.ErrorResponse(
                            errorCode = -1,
                            message = "工具结果处理失败: ${result.exceptionOrNull()?.message}",
                            metadata = ResponseMetadata(intent = intent.intent, logMessageId = messageId ?: "")
                        )
                    }

                    currentResponse = result.getOrNull()
                    if (currentResponse == null) {
                        break
                    }

                    val responseToolCalls = currentResponse.choices.firstOrNull()?.toolCalls
                    val roundProcessingTimeMs = System.currentTimeMillis() - roundRequestStartTime
                    val responseText = extractResponseText(currentResponse)
                    val responseSummary = responseText.take(200)
                    val roundResponseBody = buildFullResponseBodyJson(currentResponse)

                    // If no more tool calls, this is the final round
                    if (responseToolCalls.isNullOrEmpty()) {
                        if (roundLogCollector != null) {
                            val finalRoundLog = RoundLogEntry(
                                roundIndex = roundIndex,
                                responseStatusCode = 200,
                                modelUsed = currentModelId,
                                tokensUsed = currentResponse.usage.totalTokens,
                                processingTimeMs = roundProcessingTimeMs,
                                toolCalls = null,
                                responseSummary = responseSummary,
                                requestBody = roundRequestBody,
                                responseBody = roundResponseBody,
                                roundType = "FINAL_RESPONSE"
                            )
                            roundLogCollector.addLog(finalRoundLog)
                        }

                        return@withContext Response.TextResponse(
                            text = responseText,
                            metadata = ResponseMetadata(
                                intent = intent.intent,
                                confidence = intent.confidence,
                                tokensUsed = currentResponse.usage.totalTokens,
                                logMessageId = messageId ?: ""
                            )
                        )
                    }

                    // Execute new tool calls
                    Log.d("ToolExecutionHandler", "LLM requested ${responseToolCalls.size} more tool(s)")
                    val executedTools = mutableListOf<ResponseToolCall>()
                    val androidToolCenter = LocalToolCenter.getInstance(androidContext)

                    for (tc in responseToolCalls) {
                        val isLocalTool = tc.function.name in LocalToolProvider.LOCAL_TOOL_NAMES
                        val serverId = if (!isLocalTool) findServerForTool(tc.function.name) else null

                        // 通知 UI 工具开始执行
                        toolExecutionCallback?.onToolStart(tc.function.name, tc.function.arguments, serverId)

                        if (isLocalTool) {
                            try {
                                val args = gson.fromJson(tc.function.arguments, Map::class.java) as Map<String, Any?>
                                // 使用 suspend 版本的调用，避免阻塞线程
                                val toolResult = androidToolCenter.callByMethodNameSuspend(tc.function.name, args)
                                val resultText = when (toolResult) {
                                    is com.example.chat.infra.localtool.core.ToolResult.Success -> toolResult.value?.toString() ?: "执行成功"
                                    is com.example.chat.infra.localtool.core.ToolResult.Error -> "错误: ${toolResult.message}"
                                    is com.example.chat.infra.localtool.core.ToolResult.PendingAuthorization -> "需要授权: ${toolResult.operation.name}"
                                }
                                val isSuccess = toolResult is com.example.chat.infra.localtool.core.ToolResult.Success
                                executedTools.add(ResponseToolCall(
                                    id = tc.id,
                                    name = tc.function.name,
                                    arguments = tc.function.arguments,
                                    result = resultText,
                                    isSuccess = isSuccess
                                ))
                                Log.d("ToolExecutionHandler", "LocalToolCenter executed ${tc.function.name}: $resultText")
                                toolExecutionCallback?.onToolResult(tc.function.name, resultText, !isSuccess)
                            } catch (e: Exception) {
                                Log.e("ToolExecutionHandler", "LocalToolCenter execution failed: ${e.message}")
                                val errorText = "错误: ${e.message}"
                                executedTools.add(ResponseToolCall(
                                    id = tc.id,
                                    name = tc.function.name,
                                    arguments = tc.function.arguments,
                                    result = errorText,
                                    isSuccess = false
                                ))
                                toolExecutionCallback?.onToolResult(tc.function.name, errorText, true)
                            }
                        } else {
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
                                        result = resultText,
                                        isSuccess = invokeResult.success
                                    ))
                                    Log.d("ToolExecutionHandler", "Tool ${tc.function.name} executed: ${resultText.take(100)}")
                                    toolExecutionCallback?.onToolResult(tc.function.name, resultText, !invokeResult.success, serverId, invokeResult)
                                } catch (e: Exception) {
                                    Log.e("ToolExecutionHandler", "Tool execution failed: ${e.message}")
                                    val errorText = "错误: ${e.message}"
                                    executedTools.add(ResponseToolCall(
                                        id = tc.id,
                                        name = tc.function.name,
                                        arguments = tc.function.arguments,
                                        result = errorText,
                                        isSuccess = false
                                    ))
                                    toolExecutionCallback?.onToolResult(tc.function.name, errorText, true, serverId)
                                }
                            } else {
                                Log.e("ToolExecutionHandler", "Server not found for tool: ${tc.function.name}")
                                val errorText = "错误: 未找到工具 ${tc.function.name}"
                                executedTools.add(ResponseToolCall(
                                    id = tc.id,
                                    name = tc.function.name,
                                    arguments = tc.function.arguments,
                                    result = errorText,
                                    isSuccess = false
                                ))
                                toolExecutionCallback?.onToolResult(tc.function.name, errorText, true)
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
                            toolCalls = executedTools.toList(),
                            responseSummary = responseSummary,
                            requestBody = roundRequestBody,
                            responseBody = roundResponseBody,
                            roundType = "TOOL_RESULT"
                        )
                        roundLogCollector.addLog(roundLog)
                    }

                    executedToolsCollector?.addAll(executedTools)

                    // Prepare for next round
                    currentResponseId = currentResponse.id ?: currentResponseId
                    toolResultsForLLM = executedTools.mapNotNull { tr ->
                        tr.result?.let { result ->
                            ToolResult(
                                callId = tr.id,
                                output = result
                            )
                        }
                    }
                    recursionCount++
                }

                // Exceeded max recursions
                Log.w("ToolExecutionHandler", "Max tool recursion ($maxRecursions) exceeded")
                Response.TextResponse(
                    text = "哎呀，脑袋有点晕晕的 「ごめんなさい」",
                    metadata = ResponseMetadata(intent = intent.intent, logMessageId = messageId ?: "")
                )
            } catch (e: Exception) {
                Log.e("ToolExecutionHandler", "generateWithToolResults failed: ${e.message}", e)
                Response.ErrorResponse(
                    errorCode = -1,
                    message = "工具结果处理异常: ${e.message}",
                    metadata = ResponseMetadata(intent = intent.intent, logMessageId = messageId ?: "")
                )
            }
        }
    }

    /**
     * Find which MCP server has this tool
     */
    fun findServerForTool(toolName: String): String? {
        val servers = mcpManager.servers.value
        for (server in servers) {
            if (server.tools.any { it.name == toolName }) {
                return server.id
            }
        }
        return null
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
     * Build full response body JSON for logging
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
}