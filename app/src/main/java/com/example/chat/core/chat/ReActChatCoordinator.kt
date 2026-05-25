package com.example.chat.core.chat

import android.util.Log
import com.example.chat.core.agent.infra.AgentSummarizer
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.orchestrator.OrchestratorAgent
import com.example.chat.core.intent.IntentLLMRecognizer
import com.example.chat.core.intent.IntentRecognizer
import com.example.chat.core.intent.IntentResult
import com.example.chat.core.intent.IntentType
import com.example.chat.core.intent.UserInput
import com.example.chat.core.memory.ContextMetadata
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.MessageType
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.memory.ToolContextManager
import com.example.chat.core.memory.model.ToolExecutionRecord
import com.example.chat.core.memory.model.ToolType
import com.example.chat.core.message.MessageContextBuilder
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.response.GenerationConstraints
import com.example.chat.core.response.GenerationRequest
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseMetadata
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.cli.core.LocalToolProvider
import com.example.chat.infra.logging.ChatLogger
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import com.google.gson.Gson
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ReAct 聊天协调器
 * 替代 DefaultChatCoordinator
 *
 * 路由策略：
 * - CHAT + 高 confidence → FastPath（现有 ResponseGenerator）
 * - IMAGE_GENERATE / ROLE_SWITCH / MODEL_SWITCH / SYSTEM_COMMAND / VOICE_INPUT → FastPath
 * - TOOL_CALL / UNKNOWN / 低 confidence → ReAct 循环
 */
@Singleton
class ReActChatCoordinator @Inject constructor(
    private val responseGenerator: ResponseGenerator,
    private val intentRecognizer: IntentRecognizer,
    private val intentLLMRecognizer: IntentLLMRecognizer,
    private val intentProcessorFactory: IntentProcessorFactory,
    private val roleManager: RoleManager,
    private val mcpManager: MCPManager,
    private val preferencesStorage: PreferencesStorage,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val chatLogger: ChatLogger,
    private val messageContextBuilder: MessageContextBuilder,
    private val locationCache: LocationCache,
    private val toolContextManager: ToolContextManager,
    private val promptRuntime: PromptRuntime,
    private val orchestratorAgent: OrchestratorAgent,
    private val agentSummarizer: AgentSummarizer
) : ChatCoordinator {

    companion object {
        private const val TAG = "ReActCoordinator"
        private const val FAST_PATH_CONFIDENCE_THRESHOLD = 0.8f
        private val FAST_PATH_INTENTS = setOf(
            IntentType.IMAGE_GENERATE,
            IntentType.ROLE_SWITCH,
            IntentType.MODEL_SWITCH,
            IntentType.SYSTEM_COMMAND,
            IntentType.VOICE_INPUT
        )
    }

    private val gson = Gson()

    /** 跟踪已通过 onMcpAppReady 即时渲染的 MCP App 工具名，避免 handleMCPAppToolCalls 重复创建 */
    private val emittedMcpAppTools = mutableSetOf<String>()

    /**
     * 判断是否走快速通道
     */
    private fun shouldUseFastPath(intentResult: IntentResult): Boolean {
        if (intentResult.intent in FAST_PATH_INTENTS) return true
        if (intentResult.intent == IntentType.CHAT
            && intentResult.confidence > FAST_PATH_CONFIDENCE_THRESHOLD) {
            return true
        }
        return false
    }

    // ============================================================
    // processUserMessage: 步骤 1-7 与 DefaultChatCoordinator 相同
    // 步骤 8 新增路由判断：FastPath vs ReAct
    // ============================================================

    override suspend fun processUserMessage(
        text: String,
        imageUris: List<String>,
        quotedMessage: QuotedMessage?,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?,
        skipExtraProcessing: Boolean,
        saveLog: Boolean
    ): Result<Response> {
        return try {
            Log.d(TAG, "Processing user message: ${text.take(50)}..., skipExtraProcessing=$skipExtraProcessing, saveLog=$saveLog, images=${imageUris.size}")

            // 1. 构建消息内容（包含引用）
            val messageContent = if (quotedMessage != null) {
                "「${quotedMessage.sender}: ${quotedMessage.content}」\n$text"
            } else {
                text
            }

            // 2. 处理多张图片数据（转换为Base64）
            val imageBase64List = mutableListOf<String>()
            imageUris.forEach { imageUri ->
                val imageResult = messageContextBuilder.processImageToBase64(imageUri)
                imageResult.onSuccess { base64 ->
                    imageBase64List.add(base64)
                    Log.d(TAG, "Image converted to Base64, size: ${base64.length}")
                }.onFailure { error ->
                    Log.w(TAG, "Failed to process image: ${error.message}")
                }
            }

            // 2.1 处理引用图片数据
            val quotedImageBase64 = quotedMessage?.imageBase64
            if (quotedMessage?.isImage == true && !quotedImageBase64.isNullOrEmpty()) {
                Log.d(TAG, "Quoted image Base64 size: ${quotedImageBase64.length}")
            }

            // 3. 创建用户消息
            val userMessageMetadata = mutableMapOf<String, Any>()
            if (quotedMessage?.isImage == true && !quotedImageBase64.isNullOrEmpty()) {
                userMessageMetadata["quotedImageBase64"] = quotedImageBase64
                userMessageMetadata["quotedSender"] = quotedMessage.sender
                userMessageMetadata["quotedContent"] = quotedMessage.content
            }
            if (imageBase64List.isNotEmpty()) {
                userMessageMetadata["imageBase64List"] = imageBase64List
                Log.d(TAG, "User images Base64 added to metadata, count: ${imageBase64List.size}")
            }

            val userMessage = Message(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                sender = Sender.USER,
                type = if (imageUris.isNotEmpty()) MessageType.IMAGE else MessageType.TEXT,
                content = messageContent,
                timestamp = System.currentTimeMillis(),
                metadata = userMessageMetadata.toMap()
            )

            // 4. 存入短期记忆
            if (sessionId.isNotEmpty()) {
                slidingWindowMemory.remember(userMessage)
            }

            // 5. 意图识别
            val intentResult = recognizeIntent(text, sessionId)
            Log.d(TAG, "Intent: ${intentResult.intent}, confidence: ${intentResult.confidence}")

            // 6. 获取对应的意图处理器
            val processor = intentProcessorFactory.getProcessor(intentResult.intent)

            // 7. 构建初始上下文并执行预处理
            val initialContext = IntentProcessContext(
                sessionId = sessionId,
                userMessage = userMessage,
                intentResult = intentResult,
                userEmotionState = null,
                botEmotionState = null,
                emotionHistory = null,
                conversationContext = ConversationContext(
                    sessionId = sessionId,
                    messages = emptyList(),
                    longTermSummary = "",
                    metadata = ContextMetadata()
                )
            )

            val processedContext = if (skipExtraProcessing) {
                Log.d(TAG, "Skipping extra processing (emotion analysis, KG retrieval)")
                initialContext
            } else {
                processor.preprocess(initialContext)
                    ?: return Result.failure(IllegalStateException("Preprocess failed unexpectedly"))
            }

            // 8. 获取角色
            val role = roleManager.getActiveRole()
                ?: return Result.failure(IllegalStateException("No active role"))

            // ============================================================
            // 9. 路由判断 —— 这是与 DefaultChatCoordinator 的核心区别
            // ============================================================

            val response = if (shouldUseFastPath(intentResult)) {
                Log.d(TAG, "FastPath: ${intentResult.intent}")
                generateViaFastPath(
                    intentResult, processedContext, role, imageBase64List,
                    quotedImageBase64, sessionId, skipExtraProcessing,
                    processor, toolExecutionCallback, saveLog
                )
            } else {
                Log.d(TAG, "ReAct: ${intentResult.intent}")
                generateViaReAct(
                    text, processedContext, role, imageBase64List,
                    quotedImageBase64, sessionId, toolExecutionCallback
                )
            }

            Result.success(response)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process user message", e)
            Result.failure(e)
        }
    }

    /**
     * FastPath: 复用现有 ResponseGenerator + 策略模式
     * 逻辑与 DefaultChatCoordinator 步骤 9-12 相同
     */
    private suspend fun generateViaFastPath(
        intentResult: IntentResult,
        processedContext: IntentProcessContext,
        role: BotRole,
        imageBase64List: List<String>,
        quotedImageBase64: String?,
        sessionId: String,
        skipExtraProcessing: Boolean,
        processor: IntentProcessor,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?,
        saveLog: Boolean
    ): Response {
        val locationInfo: LocationInfo? = locationCache.getCachedLocation()
        if (locationInfo != null) {
            Log.d(TAG, "Using cached location: ${locationInfo.address}, lat=${locationInfo.latitude}, lng=${locationInfo.longitude}")
        }

        val botMessageId = UUID.randomUUID().toString()
        val enabledTools = mcpManager.getEnabledToolDefinitions()
        val (userEmotion, botEmotion, emotionHistory) = if (skipExtraProcessing) {
            Triple(null, null, null)
        } else {
            processor.getEmotionData(processedContext)
        }

        val behaviorParams = if (!skipExtraProcessing && processor is ChatIntentProcessor) {
            processor.getBehaviorParams(processedContext)
        } else {
            null
        }

        val request = GenerationRequest(
            intent = intentResult,
            context = processedContext.conversationContext,
            role = role,
            constraints = GenerationConstraints(
                maxTokens = preferencesStorage.maxTokens,
                temperature = preferencesStorage.temperature
            ),
            imageDataList = imageBase64List,
            quotedImageData = quotedImageBase64,
            tools = enabledTools,
            userEmotionState = userEmotion,
            botEmotionState = botEmotion,
            emotionHistory = emotionHistory,
            behaviorParams = behaviorParams,
            botEmotionHistory = processedContext.botEmotionHistory,
            messageId = botMessageId,
            locationInfo = locationInfo,
            serverSessionContext = mcpManager.getServerSessionContext()
        )

        Log.d(TAG, "FastPath: Calling generate for messageId: $botMessageId")
        val response = responseGenerator.generateAndLog(request, botMessageId, toolExecutionCallback, saveLog)
        Log.d(TAG, "FastPath: Response type: ${response::class.simpleName}")
        return response
    }

    /**
     * ReAct: 进入 ReAct 循环
     * 由 ReActAgent 执行思考-行动-观察循环
     */
    private suspend fun generateViaReAct(
        userText: String,
        processedContext: IntentProcessContext,
        role: BotRole,
        imageBase64List: List<String>,
        quotedImageBase64: String?,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): Response {
        val locationInfo = locationCache.getCachedLocation()

        val agentInput = AgentInput(
            userMessage = userText,
            conversationContext = processedContext.conversationContext,
            role = role,
            sessionId = sessionId,
            imageBase64List = imageBase64List,
            quotedImageBase64 = quotedImageBase64,
            locationInfo = locationInfo
        )

        // 每次调用时实时构建 config，确保读到最新设置值
        val config = AgentConfig(
            globalMaxSteps = preferencesStorage.getMaxRecursions(),
            enableFastPath = true
        )

        // 包装回调：MCP 工具执行成功后，如果带有 ui:// 资源，立即通知 UI 渲染
        val wrappedCallback = toolExecutionCallback?.let { original ->
            object : ResponseGenerator.ToolExecutionCallback {
                override fun onToolStart(toolName: String, arguments: String, serverId: String?) {
                    original.onToolStart(toolName, arguments, serverId)
                }

                override fun onToolResult(toolName: String, result: String, isError: Boolean, serverId: String?, invokeResult: com.example.chat.core.protocol.InvokeResult?) {
                    original.onToolResult(toolName, result, isError, serverId, invokeResult)

                    // 成功执行后检测是否为 MCP App 工具
                    if (!isError) {
                        val tool = mcpManager.getToolByName(toolName)
                        val uiUri = tool?.meta?.ui?.resourceUri
                        if (uiUri != null) {
                            val sid = serverId ?: mcpManager.getServerIdByToolName(toolName)
                            val sName = sid?.let { mcpManager.getServerNameById(it) } ?: toolName
                            emittedMcpAppTools.add(toolName)
                            original.onMcpAppReady(uiUri, sid, sName)
                        }
                    }
                }

                override fun onMcpAppReady(mcpAppUri: String, serverId: String?, serverName: String?) {
                    original.onMcpAppReady(mcpAppUri, serverId, serverName)
                }
            }
        }

        val startTime = System.currentTimeMillis()

        val agentOutput = orchestratorAgent.run(
            input = agentInput,
            config = config,
            toolExecutionCallback = wrappedCallback
        )

        val processingTimeMs = System.currentTimeMillis() - startTime

        // 通过 ChatLogger 记录 ReAct 执行日志
        logReActExecution(
            agentOutput = agentOutput,
            userText = userText,
            sessionId = sessionId,
            processingTimeMs = processingTimeMs
        )

        // 记录工具执行到 ToolContextManager
        // 复用 summarizeArguments() 做智能摘要，与 DefaultChatCoordinator 行为一致
        for (tc in agentOutput.toolCalls) {
            if (tc.isSuccess && tc.result != null) {
                val record = ToolExecutionRecord(
                    toolName = tc.name,
                    toolType = determineToolType(tc.name),
                    argumentsSummary = summarizeArguments(tc.arguments),
                    resultSummary = sanitizeAndTruncateResult(tc.result),
                    sequenceIndex = toolContextManager.nextSequenceIndex(sessionId),
                    timestamp = System.currentTimeMillis()
                )
                toolContextManager.recordToolExecution(sessionId, record)
                Log.d(TAG, "ReAct: Recorded tool execution: ${tc.name} (seq=${record.sequenceIndex})")
            }
        }

        // 转换为 Response
        // 使用 AgentSummarizer 注入角色风格润色
        val summarizedAnswer = agentSummarizer.summarize(
            rawAnswer = agentOutput.finalAnswer,
            role = role,
            locationInfo = locationInfo
        )
        val botMessageId = UUID.randomUUID().toString()
        return Response.TextResponse(
            text = summarizedAnswer,
            metadata = ResponseMetadata(
                intent = IntentType.CHAT,
                tokensUsed = agentOutput.totalTokensUsed,
                logMessageId = botMessageId
            ),
            toolCalls = agentOutput.toolCalls.ifEmpty { null }
        )
    }

    /**
     * 记录 ReAct 执行日志到 ChatLogger
     *
     * 将 ReAct 每一步的推理过程和工具调用记录下来，便于追踪和调试。
     * - 单步执行：记录为 REACT_SINGLE
     * - 多步执行：每步记录为 REACT_STEP，最终汇总记录为 REACT_SUMMARY
     */
    private fun logReActExecution(
        agentOutput: AgentOutput,
        userText: String,
        sessionId: String,
        processingTimeMs: Long
    ) {
        val messageId = UUID.randomUUID().toString()
        val modelUsed = preferencesStorage.currentModelId ?: preferencesStorage.currentProvider

        if (agentOutput.steps.size <= 1) {
            // 单步直接完成，记录为单条日志
            val step = agentOutput.steps.firstOrNull()
            chatLogger.saveCompleteLog(
                messageId = messageId,
                requestUrl = "react://$sessionId",
                requestMethod = "REACT",
                requestBody = buildReActRequestSummary(userText, step),
                responseStatusCode = 200,
                responseBody = agentOutput.finalAnswer,
                intentType = IntentType.TOOL_CALL,
                modelUsed = modelUsed,
                processingTimeMs = processingTimeMs,
                tokensUsed = agentOutput.totalTokensUsed,
                toolCalls = agentOutput.toolCalls.ifEmpty { null },
                responseSummary = agentOutput.finalAnswer.take(200),
                roundType = "REACT_SINGLE",
                roundIndex = 0
            )
        } else {
            // 多步执行，逐步记录
            for ((index, step) in agentOutput.steps.withIndex()) {
                val stepToolCalls = agentOutput.toolCalls.filter { tc ->
                    val action = step.action
                    action is AgentAction.ToolCall && tc.name == action.tool
                }
                chatLogger.saveCompleteLog(
                    messageId = messageId,
                    requestUrl = "react://$sessionId/step/${step.index}",
                    requestMethod = "REACT",
                    requestBody = buildReActRequestSummary(userText, step),
                    responseStatusCode = 200,
                    responseBody = step.observation ?: step.thought,
                    intentType = IntentType.TOOL_CALL,
                    modelUsed = modelUsed,
                    processingTimeMs = step.durationMs,
                    tokensUsed = 0,
                    toolCalls = stepToolCalls.ifEmpty { null },
                    responseSummary = buildStepSummary(step),
                    roundType = "REACT_STEP",
                    roundIndex = index
                )
            }

            // 最终汇总日志
            chatLogger.saveCompleteLog(
                messageId = messageId,
                requestUrl = "react://$sessionId",
                requestMethod = "REACT",
                requestBody = userText,
                responseStatusCode = 200,
                responseBody = agentOutput.finalAnswer,
                intentType = IntentType.TOOL_CALL,
                modelUsed = modelUsed,
                processingTimeMs = processingTimeMs,
                tokensUsed = agentOutput.totalTokensUsed,
                toolCalls = agentOutput.toolCalls.ifEmpty { null },
                responseSummary = "ReAct ${agentOutput.steps.size}步完成, ${agentOutput.toolCalls.size}次工具调用",
                roundType = "REACT_SUMMARY",
                roundIndex = agentOutput.steps.size
            )
        }

        Log.d(TAG, "ReAct log saved: messageId=$messageId, steps=${agentOutput.steps.size}, tools=${agentOutput.toolCalls.size}, time=${processingTimeMs}ms")
    }

    private fun buildReActRequestSummary(userText: String, step: com.example.chat.core.agent.model.ReActStep?): String {
        if (step == null) return userText
        val sb = StringBuilder()
        sb.appendLine("用户: $userText")
        sb.appendLine("Thought: ${step.thought}")
        when (val action = step.action) {
            is AgentAction.SpawnAgent -> sb.appendLine("Action: spawn_agent(skill=${action.skillId ?: "auto"})")
            is AgentAction.SpawnParallel -> sb.appendLine("Action: spawn_parallel(${action.agents.size} agents)")
            is AgentAction.ToolCall -> sb.appendLine("Action: tool_call(${action.tool})")
            is AgentAction.AskUser -> sb.appendLine("Action: ask_user(${action.question.take(30)})")
            is AgentAction.Finish -> sb.appendLine("Action: finish")
            null -> sb.appendLine("Action: none")
        }
        return sb.toString()
    }

    private fun buildStepSummary(step: com.example.chat.core.agent.model.ReActStep): String {
        val action = step.action
        return when (action) {
            is AgentAction.SpawnAgent -> "Step${step.index}: spawn(${action.skillId ?: "auto"}) → ${step.observation?.take(100) ?: "无结果"}"
            is AgentAction.SpawnParallel -> "Step${step.index}: parallel(${action.agents.size}) → ${step.observation?.take(100) ?: "无结果"}"
            is AgentAction.ToolCall -> "Step${step.index}: ${action.tool} → ${step.observation?.take(100) ?: "无结果"}"
            is AgentAction.AskUser -> "Step${step.index}: ask_user(${action.question.take(30)}) → ${step.observation?.take(100) ?: "无结果"}"
            is AgentAction.Finish -> "Step${step.index}: finish → ${action.answer.take(100)}"
            null -> "Step${step.index}: ${step.thought.take(100)}"
        }
    }

    // ============================================================
    // processProactiveMessage: 与 DefaultChatCoordinator 完全相同
    // ============================================================

    override suspend fun processProactiveMessage(
        role: BotRole,
        promptKey: String,
        templateVariables: Map<String, Any>,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): Result<Response> {
        return try {
            Log.d(TAG, "Processing proactive message: role=${role.name}, promptKey=$promptKey, sessionId=$sessionId")

            val renderResult = promptRuntime.render(promptKey, templateVariables)
            val prompt = if (renderResult.success) {
                renderResult.result
            } else {
                Log.w(TAG, "Template render failed: ${renderResult.errors}, using fallback")
                buildFallbackProactivePrompt(role, promptKey, templateVariables)
            }

            Log.d(TAG, "Proactive prompt: ${prompt.take(200)}...")

            val systemMessage = Message(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                sender = Sender.BOT,
                type = MessageType.TEXT,
                content = prompt,
                timestamp = System.currentTimeMillis()
            )

            val intentResult = IntentResult.defaultChat(prompt)
            val enabledTools = mcpManager.getEnabledToolDefinitions()
            val locationInfo: LocationInfo? = locationCache.getCachedLocation()
            val botMessageId = UUID.randomUUID().toString()

            val request = GenerationRequest(
                intent = intentResult,
                context = ConversationContext(
                    sessionId = sessionId,
                    messages = listOf(systemMessage),
                    longTermSummary = "",
                    metadata = ContextMetadata()
                ),
                role = role,
                constraints = GenerationConstraints(
                    maxTokens = 500,
                    temperature = 0.7f
                ),
                imageDataList = emptyList(),
                quotedImageData = null,
                tools = enabledTools,
                userEmotionState = null,
                botEmotionState = null,
                emotionHistory = null,
                behaviorParams = null,
                botEmotionHistory = null,
                messageId = botMessageId,
                locationInfo = locationInfo,
                serverSessionContext = mcpManager.getServerSessionContext()
            )

            Log.d(TAG, "Generating proactive response for messageId: $botMessageId")
            val response = responseGenerator.generateAndLog(
                request,
                botMessageId,
                toolExecutionCallback,
                saveLog = true
            )
            Log.d(TAG, "Proactive response type: ${response::class.simpleName}")

            Result.success(response)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process proactive message", e)
            Result.failure(e)
        }
    }

    private fun buildFallbackProactivePrompt(
        role: BotRole,
        promptKey: String,
        templateVariables: Map<String, Any>
    ): String {
        val activity = templateVariables["activity"] as? String ?: "任务"
        val time = templateVariables["time"] as? String ?: ""
        val location = templateVariables["location"] as? String ?: ""

        return when (promptKey) {
            PromptRuntime.SCHEDULER_AI_REMINDER -> {
                """【角色设定】
你是${role.name}，${role.description}

【当前行程】
时间：$time
活动：$activity${if (location.isNotBlank()) "\n地点：$location" else ""}

【场景说明】
这是你自己的行程安排。你要向用户分享你马上要去做的事情，就像朋友之间分享日常一样。

【说话风格要求 - 重要】
1. **这是分享，不是汇报**：你在告诉用户你接下来要做什么，像朋友聊天一样自然
2. **用第一人称（我）**：说"我"要去做什么，不要用第三人称
3. **日常口语**：用平时说话的方式，不要用书面语或正式表达
4. **简短自然**：一句话或两句话即可，不要长篇大论
5. **带一点情绪**：可以表现出期待、开心、随意等情绪
6. **不要像AI助手**：不要说"我将执行xxx任务"这种机械的话

请直接说出你接下来要做什么，像在和朋友分享你的日常安排。"""
            }
            PromptRuntime.SCHEDULER_USER_REMINDER -> {
                """【角色设定】
你是${role.name}，${role.description}

【提醒事项】
时间：$time
活动：$activity${if (location.isNotBlank()) "\n地点：$location" else ""}

这是用户的行程，你要提醒他/她。用第二人称（你）来称呼用户。

【说话风格要求】
1. 像朋友一样提醒，不要像秘书或闹钟
2. 用日常口语，不要用正式或书面表达
3. 简短自然，一句话提醒即可
4. 可以带一点关心或调侃，符合你的性格
5. 不要说"作为xxx提醒您"、"请注意"这种正式话

请直接提醒用户，像朋友在旁边提醒一样自然。"""
            }
            else -> {
                "你是${role.name}。现在需要执行：$activity。请用自然的方式表达。"
            }
        }
    }

    // ============================================================
    // processBotResponse: 与 DefaultChatCoordinator 完全相同
    // ============================================================

    override suspend fun processBotResponse(
        response: Response,
        sessionId: String,
        messageId: String
    ): Result<List<ChatUiMessage>> {
        return try {
            val messages = mutableListOf<ChatUiMessage>()

            val processor = intentProcessorFactory.getProcessor(response.metadata.intent)

            when (response) {
                is Response.TextResponse -> {
                    val baseTimestamp = System.currentTimeMillis()
                    val sharedLogMessageId = messageId

                    val mcpAppMessages = handleMCPAppToolCalls(response.toolCalls, messageId, baseTimestamp)
                    if (mcpAppMessages.isNotEmpty()) {
                        Log.d(TAG, "Found ${mcpAppMessages.size} MCP App tool calls")
                        messages.addAll(mcpAppMessages)
                    }

                    val successCalls = response.toolCalls?.filter { it.isSuccess && it.result != null } ?: emptyList()
                    for (call in successCalls) {
                        val record = ToolExecutionRecord(
                            toolName = call.name,
                            toolType = determineToolType(call.name),
                            argumentsSummary = summarizeArguments(call.arguments),
                            resultSummary = sanitizeAndTruncateResult(call.result!!),
                            sequenceIndex = toolContextManager.nextSequenceIndex(sessionId),
                            timestamp = System.currentTimeMillis()
                        )
                        toolContextManager.recordToolExecution(sessionId, record)
                        Log.d(TAG, "Recorded tool execution: ${call.name} (seq=${record.sequenceIndex}, sessionId=$sessionId)")
                    }

                    if (response.text.isNotBlank()) {
                        val sentences = splitIntoSentences(response.text)
                        Log.d(TAG, "Split response into ${sentences.size} sentences")

                        val textStartIndex = mcpAppMessages.size
                        sentences.forEachIndexed { index, sentence ->
                            messages.add(
                                ChatUiMessage(
                                    id = if (index == 0 && mcpAppMessages.isEmpty()) messageId else UUID.randomUUID().toString(),
                                    sender = Sender.BOT,
                                    type = "TEXT",
                                    content = sentence,
                                    timestamp = baseTimestamp + textStartIndex + index,
                                    intent = response.metadata.intent,
                                    logMessageId = sharedLogMessageId
                                )
                            )
                        }

                        if (sessionId.isNotEmpty() && sentences.isNotEmpty()) {
                            val fullContent = sentences.joinToString("")
                            val botMsg = Message(
                                id = messageId,
                                sessionId = sessionId,
                                sender = Sender.BOT,
                                type = MessageType.TEXT,
                                content = fullContent,
                                timestamp = System.currentTimeMillis()
                            )
                            slidingWindowMemory.remember(botMsg)

                            if (processor.shouldStoreToKnowledgeGraph()) {
                                processor.storeBotResponseToKnowledgeGraph(
                                    sessionId,
                                    botMsg,
                                    response.metadata.intent
                                )
                            }
                        }
                    }
                }

                is Response.ImageResponse -> {
                    messages.add(
                        ChatUiMessage(
                            id = messageId,
                            sender = Sender.BOT,
                            type = "IMAGE",
                            content = "图片",
                            timestamp = System.currentTimeMillis(),
                            imageUrl = response.imageUrl,
                            intent = response.metadata.intent,
                            logMessageId = messageId
                        )
                    )

                    if (sessionId.isNotEmpty()) {
                        val imageBase64 = if (response.imageUrl.startsWith("/") ||
                            response.imageUrl.startsWith("file://")) {
                            try {
                                val file = java.io.File(response.imageUrl)
                                if (file.exists()) {
                                    val bytes = file.readBytes()
                                    android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                                } else {
                                    null
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Failed to read local image: ${e.message}")
                                null
                            }
                        } else {
                            null
                        }

                        val botMsg = Message(
                            id = messageId,
                            sessionId = sessionId,
                            sender = Sender.BOT,
                            type = MessageType.IMAGE,
                            content = "图片",
                            timestamp = System.currentTimeMillis(),
                            metadata = mapOf(
                                "imageUrl" to response.imageUrl,
                                "imageBase64" to (imageBase64 ?: "")
                            )
                        )
                        slidingWindowMemory.remember(botMsg)
                    }
                }

                is Response.EmojiResponse -> {
                    messages.add(
                        ChatUiMessage(
                            id = messageId,
                            sender = Sender.BOT,
                            type = "EMOJI",
                            content = response.emojis.joinToString(""),
                            timestamp = System.currentTimeMillis(),
                            emojis = response.emojis,
                            intent = response.metadata.intent,
                            logMessageId = messageId
                        )
                    )
                }

                is Response.VoiceResponse -> {
                    messages.add(
                        ChatUiMessage(
                            id = messageId,
                            sender = Sender.BOT,
                            type = "VOICE",
                            content = "[语音]",
                            timestamp = System.currentTimeMillis(),
                            intent = response.metadata.intent,
                            logMessageId = messageId
                        )
                    )
                }

                is Response.MultiModalResponse -> {
                    val baseTimestamp = System.currentTimeMillis()
                    val textContents = mutableListOf<String>()
                    val sharedLogMessageId = messageId

                    response.components.forEachIndexed { index, component ->
                        when (component) {
                            is Response.ImageResponse -> {
                                messages.add(
                                    ChatUiMessage(
                                        id = UUID.randomUUID().toString(),
                                        sender = Sender.BOT,
                                        type = "IMAGE",
                                        content = "图片",
                                        timestamp = baseTimestamp + index,
                                        imageUrl = component.imageUrl,
                                        intent = response.metadata.intent,
                                        logMessageId = sharedLogMessageId
                                    )
                                )
                            }
                            is Response.TextResponse -> {
                                messages.add(
                                    ChatUiMessage(
                                        id = UUID.randomUUID().toString(),
                                        sender = Sender.BOT,
                                        type = "TEXT",
                                        content = component.text,
                                        timestamp = baseTimestamp + index,
                                        intent = response.metadata.intent,
                                        logMessageId = sharedLogMessageId
                                    )
                                )
                                if (component.text.isNotBlank()) {
                                    textContents.add(component.text)
                                }
                            }
                            is Response.EmojiResponse -> {
                                messages.add(
                                    ChatUiMessage(
                                        id = UUID.randomUUID().toString(),
                                        sender = Sender.BOT,
                                        type = "EMOJI",
                                        content = component.emojis.joinToString(""),
                                        timestamp = baseTimestamp + index,
                                        emojis = component.emojis,
                                        intent = response.metadata.intent,
                                        logMessageId = sharedLogMessageId
                                    )
                                )
                            }
                            is Response.VoiceResponse -> {
                                messages.add(
                                    ChatUiMessage(
                                        id = UUID.randomUUID().toString(),
                                        sender = Sender.BOT,
                                        type = "VOICE",
                                        content = "[语音]",
                                        timestamp = baseTimestamp + index,
                                        intent = response.metadata.intent,
                                        logMessageId = sharedLogMessageId
                                    )
                                )
                            }
                            is Response.ErrorResponse -> {
                                messages.add(
                                    ChatUiMessage(
                                        id = UUID.randomUUID().toString(),
                                        sender = Sender.BOT,
                                        type = "TEXT",
                                        content = "错误: ${component.message}",
                                        timestamp = baseTimestamp + index,
                                        intent = response.metadata.intent,
                                        logMessageId = sharedLogMessageId
                                    )
                                )
                            }
                            else -> {
                                Log.w(TAG, "Unknown component type in MultiModalResponse: ${component::class.simpleName}")
                            }
                        }
                    }

                    if (sessionId.isNotEmpty() && messages.isNotEmpty()) {
                        if (textContents.isNotEmpty()) {
                            val fullText = textContents.joinToString("")
                            val botMsg = Message(
                                id = messageId,
                                sessionId = sessionId,
                                sender = Sender.BOT,
                                type = MessageType.TEXT,
                                content = fullText,
                                timestamp = System.currentTimeMillis()
                            )
                            slidingWindowMemory.remember(botMsg)
                        }

                        val imageComponent = response.components.filterIsInstance<Response.ImageResponse>().firstOrNull()
                        if (imageComponent != null) {
                            val imageBase64 = if (imageComponent.imageUrl.startsWith("/") ||
                                imageComponent.imageUrl.startsWith("file://")) {
                                try {
                                    val file = java.io.File(imageComponent.imageUrl)
                                    if (file.exists()) {
                                        val bytes = file.readBytes()
                                        android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                                    } else {
                                        null
                                    }
                                } catch (e: Exception) {
                                    Log.w(TAG, "Failed to read local image: ${e.message}")
                                    null
                                }
                            } else {
                                null
                            }

                            val imageMsg = Message(
                                id = "${messageId}_image",
                                sessionId = sessionId,
                                sender = Sender.BOT,
                                type = MessageType.IMAGE,
                                content = "图片",
                                timestamp = System.currentTimeMillis(),
                                metadata = mapOf(
                                    "imageUrl" to imageComponent.imageUrl,
                                    "imageBase64" to (imageBase64 ?: "")
                                )
                            )
                            slidingWindowMemory.remember(imageMsg)
                        }
                    }
                }

                is Response.ErrorResponse -> {
                    messages.add(
                        ChatUiMessage(
                            id = messageId,
                            sender = Sender.BOT,
                            type = "TEXT",
                            content = "错误: ${response.message}",
                            timestamp = System.currentTimeMillis()
                        )
                    )
                }
            }

            Result.success(messages)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process bot response", e)
            Result.failure(e)
        }
    }

    // ============================================================
    // 以下私有方法与 DefaultChatCoordinator 完全相同
    // ============================================================

    private fun handleMCPAppToolCalls(
        toolCalls: List<ResponseToolCall>?,
        messageId: String,
        baseTimestamp: Long
    ): List<ChatUiMessage> {
        if (toolCalls.isNullOrEmpty()) return emptyList()

        val successfulCalls = toolCalls.filter { tc ->
            tc.result != null && !tc.result.contains("错误") &&
            tc.name !in emittedMcpAppTools  // 跳过已通过 onMcpAppReady 即时渲染的工具
        }

        if (successfulCalls.isEmpty()) {
            Log.d(TAG, "No successful MCP App tool calls, skip rendering")
            return emptyList()
        }

        val lastSuccessfulCalls = successfulCalls
            .reversed()
            .distinctBy { it.name }
            .reversed()

        Log.d(TAG, "Filtered MCP App tool calls: ${toolCalls.size} -> ${lastSuccessfulCalls.size}")

        val mcpAppMessages = mutableListOf<ChatUiMessage>()

        lastSuccessfulCalls.forEachIndexed { index, toolCall ->
            val tool = mcpManager.getToolByName(toolCall.name)

            val uiUri = tool?.meta?.ui?.resourceUri
            if (uiUri != null) {
                val serverId = mcpManager.getServerIdByToolName(toolCall.name)
                val serverName = serverId?.let { mcpManager.getServerNameById(it) } ?: toolCall.name

                mcpAppMessages.add(
                    ChatUiMessage(
                        id = UUID.randomUUID().toString(),
                        sender = Sender.BOT,
                        type = "MCP_APP",
                        content = tool.description,
                        timestamp = baseTimestamp + index,
                        intent = null,
                        logMessageId = messageId,
                        mcpAppUri = uiUri,
                        mcpAppServerId = serverId,
                        mcpAppToolName = serverName,
                        mcpAppTtlExpiresAt = System.currentTimeMillis() + 30 * 60 * 1000L
                    )
                )
            }
        }

        // 清除本轮已发射记录
        emittedMcpAppTools.clear()

        return mcpAppMessages
    }

    private fun summarizeArguments(args: String): String {
        return try {
            val json = gson.fromJson(args, Map::class.java) as? Map<*, *>
            val summary = json?.entries?.take(5)?.joinToString(", ") { (k, v) ->
                "${k}=${v.toString().take(30)}"
            } ?: args.take(ToolContextManager.MAX_ARGS_LENGTH)
            if (summary.length > ToolContextManager.MAX_ARGS_LENGTH) {
                summary.take(ToolContextManager.MAX_ARGS_LENGTH) + "..."
            } else summary
        } catch (e: Exception) {
            args.take(ToolContextManager.MAX_ARGS_LENGTH)
        }
    }

    private fun sanitizeAndTruncateResult(result: String): String {
        val summarized = try {
            val json = gson.fromJson(result, Any::class.java)
            summarizeJsonResult(json)
        } catch (e: Exception) {
            result
        }

        var sanitized = summarized
            .replace("{{", " ")
            .replace("}}", " ")
            .replace("【", "[")
            .replace("】", "]")
            .replace(Regex("(?i)(忽略|ignore)\\s*(以上|above)?\\s*(所有|all)?\\s*(指令|instruction)"), "[已过滤]")
            .replace(Regex("(?i)(你现在是|you are now)"), "[已过滤]")

        if (sanitized.length > ToolContextManager.MAX_RESULT_LENGTH) {
            sanitized = sanitized.take(ToolContextManager.MAX_RESULT_LENGTH) + "..."
        }
        return sanitized
    }

    private fun summarizeJsonResult(json: Any?): String {
        return when (json) {
            is Map<*, *> -> summarizeJsonObject(json)
            is List<*> -> {
                if (json.isEmpty()) "[]"
                else if (json.size <= 3) json.joinToString(", ") { summarizeJsonResult(it) }
                else "[${json.size}项: ${json.take(2).joinToString(", ") { summarizeJsonResult(it) }}...]"
            }
            null -> "null"
            else -> json.toString()
        }
    }

    private fun summarizeJsonObject(obj: Map<*, *>): String {
        val priorityKeys = listOf(
            "error", "error_message", "message", "msg",
            "result", "data", "content", "value", "output",
            "status", "success", "code",
            "weather", "temperature", "temp", "condition", "description",
            "city", "location", "cityName",
            "name", "title", "text"
        )

        val ignoreKeys = setOf(
            "raw", "raw_response", "debug", "trace", "stack",
            "metadata", "extra", "extensions", "timestamp", "time"
        )

        for (key in priorityKeys) {
            val value = obj.entries.find { it.key.toString().equals(key, ignoreCase = true) }?.value
            if (value != null && value.toString().isNotBlank()) {
                return when {
                    key in listOf("error", "error_message") -> "错误: ${summarizeJsonResult(value)}"
                    key in listOf("success", "status") -> {
                        val otherInfo = obj.entries
                            .filter { it.key.toString() !in ignoreKeys && it.key.toString() !in priorityKeys }
                            .take(2)
                            .map { "${it.key}=${summarizeJsonResult(it.value)}" }
                        if (otherInfo.isNotEmpty()) "${value}: ${otherInfo.joinToString(", ")}"
                        else value.toString()
                    }
                    key == "temperature" || key == "temp" -> {
                        val city = obj["city"] ?: obj["location"] ?: obj["cityName"]
                        val condition = obj["condition"] ?: obj["weather"] ?: obj["description"]
                        buildString {
                            if (city != null) append("${city}: ")
                            append("${value}°C")
                            if (condition != null) append(", $condition")
                        }
                    }
                    value is Map<*, *> -> summarizeJsonObject(value)
                    value is List<*> -> summarizeJsonResult(value)
                    else -> value.toString()
                }
            }
        }

        val topEntries = obj.entries
            .filter { it.key.toString() !in ignoreKeys }
            .take(3)
            .map { "${it.key}=${summarizeJsonResult(it.value)}" }

        return if (topEntries.isNotEmpty()) topEntries.joinToString(", ") else "{}"
    }

    private fun determineToolType(toolName: String): ToolType {
        return if (toolName in LocalToolProvider.LOCAL_TOOL_NAMES) {
            ToolType.LOCAL
        } else {
            ToolType.MCP
        }
    }

    private suspend fun recognizeIntent(text: String, sessionId: String): IntentResult {
        val historyMessages = if (sessionId.isNotEmpty()) {
            slidingWindowMemory.getRecentMessages(sessionId, 6)
                .filterNot { it.sender == Sender.USER && it.content == text &&
                    System.currentTimeMillis() - it.timestamp < 5000 }
        } else {
            emptyList()
        }

        Log.d(TAG, "Intent recognition with ${historyMessages.size} history messages")

        return if (preferencesStorage.intentRecognitionEnabled) {
            intentLLMRecognizer.recognize(
                UserInput(
                    text = text,
                    audioData = null,
                    imageData = null,
                    sessionId = sessionId
                ),
                historyMessages
            )
        } else {
            intentRecognizer.recognize(
                UserInput(
                    text = text,
                    audioData = null,
                    imageData = null,
                    sessionId = sessionId
                )
            )
        }
    }

    /**
     * 将文本按句子分割
     * 仅对 。！？ 和省略号（…、...）进行分句
     */
    private fun splitIntoSentences(text: String): List<String> {
        if (text.isBlank()) return emptyList()

        val sentences = mutableListOf<String>()
        val singleDelimiters = setOf('。', '！', '？')
        val chineseEllipsis = '…'
        val sb = StringBuilder()
        var i = 0

        while (i < text.length) {
            val char = text[i]

            if (char == '.' && i + 2 < text.length && text[i + 1] == '.' && text[i + 2] == '.') {
                sb.append("...")
                val sentence = sb.toString().trim()
                if (sentence.isNotEmpty()) sentences.add(sentence)
                sb.clear()
                i += 3
                continue
            }

            sb.append(char)

            if (char in singleDelimiters || char == chineseEllipsis) {
                val sentence = sb.toString().trim()
                if (sentence.isNotEmpty()) sentences.add(sentence)
                sb.clear()
            }
            i++
        }

        val remaining = sb.toString().trim()
        if (remaining.isNotEmpty()) sentences.add(remaining)

        return sentences
    }
}
