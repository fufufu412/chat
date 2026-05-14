package com.example.chat.core.response

import android.util.Log
import com.example.chat.core.intent.IntentType
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.response.strategy.McpInvokeStrategy
import com.example.chat.core.response.strategy.ResponseStrategyFactory
import com.example.chat.core.response.strategy.StrategyResult
import com.example.chat.core.response.strategy.ToolAwareStrategy
import com.example.chat.infra.logging.ChatLogger
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Response generator interface
 */
interface ResponseGenerator {
    suspend fun generate(request: GenerationRequest): Response
    fun canHandle(intent: IntentType): Boolean

    suspend fun generateAndLog(
        request: GenerationRequest,
        messageId: String,
        toolExecutionCallback: ToolExecutionCallback? = null,
        saveLog: Boolean = true
    ): Response

    interface ToolExecutionCallback {
        fun onToolStart(toolName: String, arguments: String, serverId: String? = null)
        fun onToolResult(toolName: String, result: String, isError: Boolean, serverId: String? = null, invokeResult: com.example.chat.core.protocol.InvokeResult? = null)
    }

    suspend fun generateWithToolResults(
        previousResponseId: String,
        toolResults: List<ResponseToolCall>,
        intent: com.example.chat.core.intent.IntentResult,
        role: com.example.chat.core.role.BotRole,
        context: com.example.chat.core.memory.ConversationContext,
        tools: List<ToolDefinition>?,
        executedToolsCollector: MutableList<ResponseToolCall>? = null,
        skipLogUpdate: Boolean = false,
        roundLogCollector: RoundLogCollector? = null,
        messageId: String? = null,
        toolExecutionCallback: ToolExecutionCallback? = null
    ): Response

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
        roundType: String = "INITIAL_CALL",
        roundIndex: Int = 0,
        toolCalls: List<ResponseToolCall>? = null,
        requestBody: String? = null,
        responseBody: String? = null,
        requestBodyHash: String? = null,
        responseBodyHash: String? = null
    )
}

/**
 * DefaultResponseGenerator - 响应生成器
 * 使用策略模式处理不同意图类型
 */
@Singleton
class DefaultResponseGenerator @Inject constructor(
    private val context: android.content.Context,
    private val gson: Gson,
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage,
    private val chatLogger: ChatLogger,
    private val strategyFactory: ResponseStrategyFactory,
    private val toolExecutionHandler: ToolExecutionHandler,
    private val mcpInvokeStrategy: McpInvokeStrategy
) : ResponseGenerator {

    private val logScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override fun canHandle(intent: IntentType): Boolean = strategyFactory.hasStrategy(intent)

    override suspend fun generate(request: GenerationRequest): Response {
        val startTime = System.currentTimeMillis()

        return try {
            val strategy = strategyFactory.getStrategy(request.intent.intent)
            val result = strategy.generate(request)

            // 检查是否需要多轮 Function Calling
            val finalResponse = if (result.response is Response.TextResponse && !result.response.toolCalls.isNullOrEmpty()) {
                handleMultiRoundToolCalling(request, result.response)
            } else {
                result.response
            }

            updateMetadata(finalResponse, request, startTime)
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

    private suspend fun handleMultiRoundToolCalling(
        request: GenerationRequest,
        initialResponse: Response.TextResponse
    ): Response {
        Log.d("ResponseGenerator", "handleMultiRoundToolCalling: ${initialResponse.toolCalls?.size} tool calls")

        if (request.intent.intent == IntentType.MCP_INVOKE) {
            val result = mcpInvokeStrategy.generateWithMultiRoundToolCalling(
                request = request,
                initialResponse = initialResponse,
                androidContext = context,
                toolExecutionCallback = null
            )
            return result.response
        }

        val executedTools = toolExecutionHandler.executeToolCalls(
            toolCalls = initialResponse.toolCalls!!,
            context = context,
            toolExecutionCallback = null
        )

        if (initialResponse.metadata.responseId.isNotBlank()) {
            return toolExecutionHandler.generateWithToolResults(
                previousResponseId = initialResponse.metadata.responseId,
                toolResults = executedTools,
                intent = request.intent,
                role = request.role,
                context = request.context,
                tools = (strategyFactory.getStrategy(request.intent.intent) as? ToolAwareStrategy)
                    ?.getTools(request),
                androidContext = this.context,
                messageId = request.messageId,
                toolExecutionCallback = null
            )
        }

        val toolResultText = buildString {
            append(initialResponse.text)
            if (initialResponse.text.isNotBlank()) append("\n\n")
            append("工具执行结果:\n")
            for (tr in executedTools) append("• ${tr.name}: ${tr.result}\n")
        }
        return initialResponse.copy(text = toolResultText)
    }

    private fun updateMetadata(response: Response, request: GenerationRequest, startTime: Long): Response {
        Log.d("ResponseGenerator", "========== updateMetadata ==========")
        Log.d("ResponseGenerator", "response type: ${response::class.simpleName}")
        Log.d("ResponseGenerator", "response.metadata.logMessageId (before): '${response.metadata.logMessageId}'")
        Log.d("ResponseGenerator", "request.messageId: '${request.messageId}'")

        val metadata = response.metadata.copy(
            processingTimeMs = System.currentTimeMillis() - startTime,
            model = request.role.defaultModel.modelId,
            roleId = request.role.id,
            // 保留原有的 logMessageId，如果为空则使用 request.messageId
            logMessageId = response.metadata.logMessageId.ifEmpty { request.messageId ?: "" }
        )
        Log.d("ResponseGenerator", "metadata.logMessageId (after): '${metadata.logMessageId}'")

        val result = when (response) {
            is Response.TextResponse -> response.copy(metadata = metadata)
            is Response.VoiceResponse -> response.copy(metadata = metadata)
            is Response.ImageResponse -> response.copy(metadata = metadata)
            is Response.EmojiResponse -> response.copy(metadata = metadata)
            is Response.MultiModalResponse -> response.copy(metadata = metadata)
            is Response.ErrorResponse -> response.copy(metadata = metadata)
        }
        Log.d("ResponseGenerator", "result.metadata.logMessageId (final): '${result.metadata.logMessageId}'")
        return result
    }

    override suspend fun generateWithToolResults(
        previousResponseId: String,
        toolResults: List<ResponseToolCall>,
        intent: com.example.chat.core.intent.IntentResult,
        role: com.example.chat.core.role.BotRole,
        context: com.example.chat.core.memory.ConversationContext,
        tools: List<ToolDefinition>?,
        executedToolsCollector: MutableList<ResponseToolCall>?,
        skipLogUpdate: Boolean,
        roundLogCollector: RoundLogCollector?,
        messageId: String?,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): Response {
        return toolExecutionHandler.generateWithToolResults(
            previousResponseId = previousResponseId,
            toolResults = toolResults,
            intent = intent,
            role = role,
            context = context,
            tools = tools,
            androidContext = this.context,
            executedToolsCollector = executedToolsCollector,
            roundLogCollector = roundLogCollector,
            messageId = messageId,
            toolExecutionCallback = toolExecutionCallback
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
        roundType: String,
        roundIndex: Int,
        toolCalls: List<ResponseToolCall>?,
        requestBody: String?,
        responseBody: String?,
        requestBodyHash: String?,
        responseBodyHash: String?
    ) {
        chatLogger.saveCompleteLog(
            messageId = messageId,
            requestUrl = requestUrl,
            requestMethod = requestMethod,
            requestBody = requestBody,
            responseStatusCode = responseStatusCode,
            responseBody = responseBody,
            intentType = intentType,
            modelUsed = modelUsed,
            processingTimeMs = processingTimeMs,
            tokensUsed = tokensUsed,
            toolCalls = toolCalls,
            responseSummary = responseSummary,
            roundType = roundType,
            roundIndex = roundIndex
        )
    }

    override suspend fun generateAndLog(
        request: GenerationRequest,
        messageId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?,
        saveLog: Boolean
    ): Response {
        val startTime = System.currentTimeMillis()
        Log.d("ResponseGenerator", "========== generateAndLog START ==========")
        Log.d("ResponseGenerator", "messageId: $messageId")
        Log.d("ResponseGenerator", "intent: ${request.intent.intent}")
        Log.d("ResponseGenerator", "saveLog: $saveLog")

        val currentProvider = preferencesStorage.currentProvider
        val currentBaseUrl = preferencesStorage.currentBaseUrl ?: getDefaultBaseUrl(currentProvider)
        val currentModelId = preferencesStorage.currentModelId ?: request.role.defaultModel.modelId
        val requestUrl = "${currentBaseUrl.trimEnd('/')}/chat/completions"
        Log.d("ResponseGenerator", "requestUrl: $requestUrl")

        val strategy = strategyFactory.getStrategy(request.intent.intent)
        Log.d("ResponseGenerator", "strategy: ${strategy::class.simpleName}")

        val filteredToolsForSecondRequest = (strategy as? ToolAwareStrategy)
            ?.getTools(request) ?: request.tools

        val roundLogCollector = RoundLogCollector()
        val executedTools = mutableListOf<ResponseToolCall>()

        // Generate initial response using strategy
        val initialGenerateStartTime = System.currentTimeMillis()
        var strategyResult = strategy.generate(request)
        var response = strategyResult.response
        val initialGenerateTimeMs = System.currentTimeMillis() - initialGenerateStartTime

        Log.d("ResponseGenerator", "Strategy result - requestBody length: ${strategyResult.requestBody?.length ?: 0}")
        Log.d("ResponseGenerator", "Strategy result - responseBody length: ${strategyResult.responseBody?.length ?: 0}")
        Log.d("ResponseGenerator", "Strategy result - requestUrl: ${strategyResult.requestUrl}")
        Log.d("ResponseGenerator", "Response type: ${response::class.simpleName}")

        var processingTimeMs = System.currentTimeMillis() - startTime

        // Check if response has tool calls
        Log.d("ResponseGenerator", "Checking for tool calls...")
        if (response is Response.TextResponse && !response.toolCalls.isNullOrEmpty()) {
            Log.d("ResponseGenerator", "Response has ${response.toolCalls.size} tool calls")
            val initialResponseId = response.metadata.responseId
            val initialResponseSummary = response.text.take(200)

            executedTools.clear()

            // Execute tools using ToolExecutionHandler
            val toolResults = toolExecutionHandler.executeToolCalls(
                toolCalls = response.toolCalls,
                context = context,
                toolExecutionCallback = toolExecutionCallback
            )
            executedTools.addAll(toolResults)
            Log.d("ResponseGenerator", "Executed ${executedTools.size} tools")

            // Send tool results back to LLM
            if (initialResponseId.isNotBlank()) {
                Log.d("ResponseGenerator", "Sending tool results back to LLM...")
                roundLogCollector.addLog(RoundLogEntry(
                    roundIndex = 0, responseStatusCode = 200, modelUsed = currentModelId,
                    tokensUsed = response.metadata.tokensUsed, processingTimeMs = initialGenerateTimeMs,
                    toolCalls = executedTools.toList(), responseSummary = initialResponseSummary,
                    requestBody = strategyResult.requestBody,
                    responseBody = strategyResult.responseBody,
                    roundType = "INITIAL_CALL"
                ))

                val toolResultResponse = toolExecutionHandler.generateWithToolResults(
                    previousResponseId = initialResponseId,
                    toolResults = executedTools,
                    intent = request.intent,
                    role = request.role,
                    context = request.context,
                    tools = filteredToolsForSecondRequest,
                    androidContext = context,
                    executedToolsCollector = executedTools,
                    roundLogCollector = roundLogCollector,
                    messageId = messageId,
                    toolExecutionCallback = toolExecutionCallback
                )
                response = toolResultResponse
                processingTimeMs = System.currentTimeMillis() - startTime
                Log.d("ResponseGenerator", "Tool result response received")
            } else {
                Log.d("ResponseGenerator", "No responseId, building tool result text directly")
                roundLogCollector.addLog(RoundLogEntry(
                    roundIndex = 0, responseStatusCode = 200, modelUsed = currentModelId,
                    tokensUsed = response.metadata.tokensUsed, processingTimeMs = initialGenerateTimeMs,
                    toolCalls = executedTools.toList(), responseSummary = initialResponseSummary,
                    requestBody = strategyResult.requestBody,
                    responseBody = strategyResult.responseBody,
                    roundType = "INITIAL_CALL"
                ))
                val toolResultText = buildString {
                    append("工具执行结果:\n")
                    for (tr in executedTools) append("• ${tr.name}: ${tr.result}\n")
                }
                response = Response.TextResponse(
                    text = response.text + "\n\n" + toolResultText,
                    metadata = response.metadata.copy(processingTimeMs = processingTimeMs)
                )
            }
        } else {
            Log.d("ResponseGenerator", "No tool calls in response - will save single round log")
        }

        // 更新 metadata，确保 logMessageId 正确设置
        // 同时保留已执行的工具信息用于 MCP App 检测
        val responseWithUpdatedMetadata = updateMetadata(response, request.copy(messageId = messageId), startTime)
        val responseWithToolCalls = if (responseWithUpdatedMetadata is Response.TextResponse && executedTools.isNotEmpty()) {
            responseWithUpdatedMetadata.copy(toolCalls = executedTools)
        } else {
            responseWithUpdatedMetadata
        }
        Log.d("ResponseGenerator", "Updated metadata with logMessageId: ${responseWithToolCalls.metadata.logMessageId}")

        // 异步保存日志
        val finalResponse = responseWithToolCalls
        val finalProcessingTimeMs = processingTimeMs
        val finalExecutedTools = executedTools.toList()
        val finalRequestBody = strategyResult.requestBody
        val finalResponseBody = strategyResult.responseBody
        val finalRequestUrl = strategyResult.requestUrl ?: requestUrl
        val finalModelUsed = strategyResult.modelUsed ?: currentModelId
        val finalTokensUsed = strategyResult.tokensUsed

        Log.d("ResponseGenerator", "========== 准备保存日志 ==========")
        Log.d("ResponseGenerator", "messageId: $messageId")
        Log.d("ResponseGenerator", "saveLog: $saveLog")
        Log.d("ResponseGenerator", "requestUrl: $finalRequestUrl")
        Log.d("ResponseGenerator", "modelUsed: $finalModelUsed")
        Log.d("ResponseGenerator", "tokensUsed: $finalTokensUsed")
        Log.d("ResponseGenerator", "roundLogCollector.logs.size: ${roundLogCollector.logs.size}")
        Log.d("ResponseGenerator", "requestBody length: ${finalRequestBody?.length ?: 0}")
        Log.d("ResponseGenerator", "responseBody length: ${finalResponseBody?.length ?: 0}")
        Log.d("ResponseGenerator", "finalResponse type: ${finalResponse::class.simpleName}")
        Log.d("ResponseGenerator", "finalResponse.metadata.logMessageId: ${finalResponse.metadata.logMessageId}")

        // 根据 saveLog 参数决定是否保存日志
        if (saveLog) {
            logScope.launch {
                try {
                    Log.d("ResponseGenerator", "开始异步保存日志...")
                    saveLogsAsync(
                        messageId = messageId,
                        request = request,
                        response = finalResponse,
                        strategyResult = StrategyResult(
                            response = finalResponse,
                            requestBody = finalRequestBody,
                            responseBody = finalResponseBody,
                            requestUrl = finalRequestUrl,
                            tokensUsed = finalTokensUsed,
                            modelUsed = finalModelUsed
                        ),
                        processingTimeMs = finalProcessingTimeMs,
                        executedTools = finalExecutedTools,
                        roundLogCollector = roundLogCollector
                    )
                    Log.d("ResponseGenerator", "异步保存日志完成")
                } catch (e: Exception) {
                    Log.e("ResponseGenerator", "Async log save failed: ${e.message}", e)
                }
            }
        } else {
            Log.d("ResponseGenerator", "跳过日志保存 (saveLog=false)")
        }

        Log.d("ResponseGenerator", "========== generateAndLog END ==========")
        return responseWithToolCalls
    }

    private suspend fun saveLogsAsync(
        messageId: String,
        request: GenerationRequest,
        response: Response,
        strategyResult: StrategyResult,
        processingTimeMs: Long,
        executedTools: List<ResponseToolCall>,
        roundLogCollector: RoundLogCollector
    ) {
        Log.d("ResponseGenerator", "saveLogsAsync: roundLogCollector.logs.size = ${roundLogCollector.logs.size}")
        Log.d("ResponseGenerator", "saveLogsAsync: strategyResult.requestUrl = ${strategyResult.requestUrl}")
        Log.d("ResponseGenerator", "saveLogsAsync: strategyResult.modelUsed = ${strategyResult.modelUsed}")
        Log.d("ResponseGenerator", "saveLogsAsync: strategyResult.tokensUsed = ${strategyResult.tokensUsed}")
        Log.d("ResponseGenerator", "saveLogsAsync: response type = ${response::class.simpleName}")

        // 如果 strategyResult.requestBody 为空且 strategyResult.responseBody 为空
        // 说明策略内部已经保存了日志（如 ImageGenerateStrategy），跳过保存
        if (strategyResult.requestBody.isNullOrBlank() && strategyResult.responseBody.isNullOrBlank()) {
            Log.d("ResponseGenerator", "Skipping log save - strategy may have already saved logs internally")
            return
        }

        if (roundLogCollector.logs.isNotEmpty()) {
            Log.d("ResponseGenerator", "保存多轮日志...")
            for (roundLog in roundLogCollector.logs) {
                Log.d("ResponseGenerator", "保存第 ${roundLog.roundIndex} 轮日志, type=${roundLog.roundType}")
                chatLogger.saveCompleteLog(
                    messageId = messageId,
                    requestUrl = roundLog.requestBody?.let { strategyResult.requestUrl } ?: "",
                    requestMethod = "POST",
                    requestBody = roundLog.requestBody,
                    responseStatusCode = roundLog.responseStatusCode,
                    responseBody = roundLog.responseBody,
                    intentType = request.intent.intent,
                    modelUsed = roundLog.modelUsed,
                    processingTimeMs = roundLog.processingTimeMs,
                    tokensUsed = roundLog.tokensUsed,
                    toolCalls = roundLog.toolCalls,
                    responseSummary = roundLog.responseSummary,
                    roundType = roundLog.roundType,
                    roundIndex = roundLog.roundIndex
                )
            }
        } else {
            Log.d("ResponseGenerator", "保存单轮日志...")
            val responseStatusCode = when (response) {
                is Response.TextResponse -> if (response.text.isNotEmpty()) 200 else 500
                is Response.ErrorResponse -> response.errorCode
                else -> 200
            }
            val responseSummary = when (response) {
                is Response.TextResponse -> response.text.take(200)
                is Response.ErrorResponse -> response.message.take(200)
                is Response.ImageResponse -> "[Image generated]"
                is Response.EmojiResponse -> response.emojis.joinToString(" ")
                else -> null
            }
            val toolCallsToLog = when {
                executedTools.isNotEmpty() -> executedTools
                response is Response.TextResponse -> response.toolCalls
                else -> null
            }

            // 根据意图类型确定 roundType
            val roundType = when (request.intent.intent) {
                IntentType.IMAGE_GENERATE -> "IMAGE_GENERATION"
                IntentType.MCP_INVOKE, IntentType.LOCAL_TOOL_CALL -> "INITIAL_CALL"
                else -> "INITIAL_CALL"
            }

            Log.d("ResponseGenerator", "单轮日志详情:")
            Log.d("ResponseGenerator", "  responseStatusCode: $responseStatusCode")
            Log.d("ResponseGenerator", "  responseSummary: ${responseSummary?.take(50)}")
            Log.d("ResponseGenerator", "  toolCallsToLog: ${toolCallsToLog?.size ?: 0} tools")
            Log.d("ResponseGenerator", "  requestUrl: ${strategyResult.requestUrl}")
            Log.d("ResponseGenerator", "  modelUsed: ${strategyResult.modelUsed}")
            Log.d("ResponseGenerator", "  tokensUsed: ${strategyResult.tokensUsed}")
            Log.d("ResponseGenerator", "  intentType: ${request.intent.intent}")
            Log.d("ResponseGenerator", "  roundType: $roundType")

            Log.d("ResponseGenerator", "调用 chatLogger.saveCompleteLog...")
            chatLogger.saveCompleteLog(
                messageId = messageId,
                requestUrl = strategyResult.requestUrl ?: "",
                requestMethod = "POST",
                requestBody = strategyResult.requestBody,
                responseStatusCode = responseStatusCode,
                responseBody = strategyResult.responseBody,
                intentType = request.intent.intent,
                modelUsed = strategyResult.modelUsed ?: "",
                processingTimeMs = processingTimeMs,
                tokensUsed = strategyResult.tokensUsed,
                toolCalls = toolCallsToLog,
                responseSummary = responseSummary,
                roundType = roundType,
                roundIndex = 0
            )
            Log.d("ResponseGenerator", "chatLogger.saveCompleteLog 调用完成")
        }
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