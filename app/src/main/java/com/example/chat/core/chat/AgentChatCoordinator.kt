package com.example.chat.core.chat

import android.util.Log
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.config.TerminationPolicy
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AttachedFileInfo
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.orchestrator.OrchestratorAgent
import com.example.chat.core.memory.ContextMetadata
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.MessageType
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.memory.ToolContextManager
import com.example.chat.core.memory.model.ToolExecutionRecord
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.response.Response
import com.example.chat.core.response.RolePersonalizerResponse
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseMetadata
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.logging.ChatLogger
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import androidx.core.net.toUri
import com.example.chat.core.message.MessageContextBuilder
import com.google.gson.Gson

/**
 * 聊天协调器
 *
 * 统一 Agent 路径：所有消息通过 OrchestratorAgent 处理。
 * MessagePreprocessor 负责情感分析、KG 存储等预处理；情绪分析可使用独立 LLM 情绪层。
 */
@Singleton
class AgentChatCoordinator @Inject constructor(
    private val preprocessor: MessagePreprocessor,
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
    private val rolePersonalizerResponse: RolePersonalizerResponse,
    private val botMessageBuilder: BotMessageBuilder,
    private val toolResultSummarizer: ToolResultSummarizer,
    private val botResponseProcessor: BotResponseProcessor,
) : ChatCoordinator {

    companion object {
        private const val TAG = "AgentChatCoordinator"
    }

    private val gson = Gson()

    /**
     * Orchestrator 实时 token 推送 Flow
     *
     * 由 OrchestratorAgent 在 planner / executor 每步累加时回调（onPlannerFinish / onExecutorStepFinish），
     * 上游 ChatViewModel 可 collect 此 Flow 实时更新 UI 顶栏 token 占比。
     */
    private val _tokenTickFlow = kotlinx.coroutines.flow.MutableSharedFlow<OrchestratorTokenTick>(
        replay = 0,
        extraBufferCapacity = 64
    )

    /** 暴露给上游订阅的实时 token 增量事件 */
    override val tokenTicks: kotlinx.coroutines.flow.SharedFlow<OrchestratorTokenTick> = _tokenTickFlow

    override suspend fun processUserMessage(
        text: String,
        imageUris: List<String>,
        attachedFiles: List<AttachedFileInfo>,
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

            // 2. 提取图片文件路径（不再转换为 Base64，由 VisionTool 按需分析）
            val imageFilePaths = mutableListOf<String>()
            imageUris.forEach { imageUri ->
                val path = imageUri.toUri().path
                if (!path.isNullOrBlank()) {
                    imageFilePaths.add(path)
                    Log.d(TAG, "Image file path extracted: $path")
                } else {
                    Log.w(TAG, "Failed to extract path from URI: $imageUri")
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
            if (imageFilePaths.isNotEmpty()) {
                userMessageMetadata["imageFilePaths"] = imageFilePaths
                Log.d(TAG, "User image file paths added to metadata, count: ${imageFilePaths.size}")
            }
            if (attachedFiles.isNotEmpty()) {
                // 持久化到消息元数据，下一次对话仍能恢复附件上下文
                userMessageMetadata["attachedFilePaths"] = attachedFiles
                Log.d(TAG, "User attached file paths added to metadata, count: ${attachedFiles.size}")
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

            // 5. 获取角色（轻量本地操作，提前获取）
            val role = roleManager.getActiveRole()
                ?: return Result.failure(IllegalStateException("No active role"))

            // 6. 并行执行：预处理（情感分析 + KG）与 Agent 调用
            //    Agent 只负责"把事做对"，不涉及情感/KG/长期记忆。
            //    预处理结果仅用于角色润色，Agent 无需等待即可开始生成回复。
            val conversationContext = ConversationContext(
                sessionId = sessionId,
                messages = slidingWindowMemory.getRecentMessages(sessionId, 10),
                longTermSummary = "",
                metadata = ContextMetadata()
            )

            val (preprocessResult, rawResponse) = if (skipExtraProcessing) {
                Log.d(TAG, "Skipping extra processing (emotion analysis, KG retrieval)")
                val emptyPreprocess = MessagePreprocessor.PreprocessResult()
                val response = generateViaAgent(
                    text, conversationContext, role, imageFilePaths,
                    attachedFiles, quotedImageBase64, sessionId,
                    toolExecutionCallback
                )
                Pair(emptyPreprocess, response)
            } else {
                coroutineScope {
                    val preprocessDeferred = async {
                        try {
                            preprocessor.preprocess(sessionId, userMessage)
                        } catch (e: Exception) {
                            Log.e(TAG, "Preprocessing failed, using empty result", e)
                            MessagePreprocessor.PreprocessResult()
                        }
                    }

                    // Agent 不等待预处理结果，立即开始（真正的并行）
                    val agentDeferred = async {
                        generateViaAgent(
                            text, conversationContext, role, imageFilePaths,
                            attachedFiles, quotedImageBase64, sessionId,
                            toolExecutionCallback
                        )
                    }

                    // 等待两者都完成（Agent 通常先完成，预处理后补结果给角色润色）
                    Pair(preprocessDeferred.await(), agentDeferred.await())
                }
            }

            // 7. 角色润色：用预处理结果增强润色（Agent 已完成，原始回复在 rawResponse 中）
            val agentResponse = if (rawResponse is Response.TextResponse && rawResponse.text.isNotBlank()) {
                val locationInfo = locationCache.getCachedLocation()

                val kgEnhancedContext = preprocessResult.enhancedContext?.longTermSummary

                val summaryResult = rolePersonalizerResponse.summarize(
                    RolePersonalizerResponse.SummaryContext(
                        rawAnswer = rawResponse.text,
                        role = role,
                        conversationContext = ConversationContext(
                            sessionId = sessionId,
                            messages = slidingWindowMemory.getRecentMessages(sessionId, 10),
                            longTermSummary = preprocessResult.enhancedContext?.longTermSummary ?: "",
                            metadata = ContextMetadata()
                        ),
                        locationInfo = locationInfo,
                        userEmotionState = preprocessResult.userEmotionState,
                        botEmotionState = preprocessResult.botEmotionState,
                        emotionHistory = preprocessResult.emotionHistory,
                        botEmotionHistory = preprocessResult.botEmotionHistory,
                        behaviorParams = preprocessResult.behaviorParams,
                        crisisDetected = preprocessResult.crisisDetected,
                        kgEnhancedContext = kgEnhancedContext,
                        messageId = rawResponse.metadata.logMessageId,
                        question = text
                    )
                )
                // Summarizer 过程中调用 createFile 创建的文件，需要即时通知 UI 渲染文件卡片
                summaryResult.createdFiles.forEach { file ->
                    toolExecutionCallback?.onFileCreated(
                        filePath = file.filePath,
                        fileName = file.fileName,
                        fileType = file.fileType,
                        fileSize = file.fileSize
                    )
                }
                rawResponse.copy(text = summaryResult.text)
            } else {
                rawResponse
            }

            Result.success(agentResponse)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process user message", e)
            Result.failure(e)
        }
    }

    /**
     * 统一 Agent 路径
     * 所有消息通过 OrchestratorAgent 处理。
     *
     * Agent 只负责"把事做对"（生成原始回复），不涉及情感/行为/KG/长期记忆。
     * 情感注入和角色润色由调用方在 processUserMessage() 中通过 RolePersonalizerResponse 处理。
     */
    private suspend fun generateViaAgent(
        userText: String,
        conversationContext: ConversationContext,
        role: BotRole,
        imageFilePaths: List<String>,
        attachedFiles: List<AttachedFileInfo>,
        quotedImageBase64: String?,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): Response {
        val locationInfo = locationCache.getCachedLocation()

        val agentInput = AgentInput(
            userMessage = userText,
            conversationContext = conversationContext,
            role = role,
            sessionId = sessionId,
            imageFilePaths = imageFilePaths,
            attachedFilePaths = attachedFiles,
            quotedImageBase64 = quotedImageBase64,
            locationInfo = locationInfo
        )

        // 每次调用时实时构建 config，确保读到最新设置值
        // globalMaxSteps 和 terminationPolicy.maxSteps 必须同步：
        // 前者注入 prompt 告知 LLM 最多规划几步，后者是主循环的硬性上限
        val maxSteps = preferencesStorage.getMaxRecursions()
        val config = AgentConfig(
            globalMaxSteps = maxSteps,
            terminationPolicy = TerminationPolicy(maxSteps = maxSteps),
            subAgentMaxSteps = preferencesStorage.subAgentMaxSteps,
            subAgentTimeoutMs = preferencesStorage.subAgentTimeoutMs,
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
                            botResponseProcessor.emittedMcpAppTools.add(toolName)
                            original.onMcpAppReady(uiUri, sid, sName)
                        }

                        // 图片生成完成后即时通知 UI
                        if (toolName == "generateImage" && result.isNotBlank() && result != "图片生成失败") {
                            original.onImageGenerated(result)
                        }
                    }
                }

                /**
                 * 文件创建等结构化结果：系统从 extra 通道读取 filePath/fileName/fileType/fileSize
                 * 通知 UI 渲染文件卡片。这些字段 LLM 看不到，杜绝了本地路径被回显到用户回复的泄漏。
                 */
                override fun onToolExtra(toolName: String, extra: Map<String, Any?>) {
                    original.onToolExtra(toolName, extra)
                    if (toolName == "createFile" &&
                        extra[com.example.chat.infra.cli.tools.CreateFileResult.KEY_FILE_PATH] is String
                    ) {
                        val filePath = extra[com.example.chat.infra.cli.tools.CreateFileResult.KEY_FILE_PATH] as String
                        if (filePath.isNotBlank()) {
                            val fileName = (extra[com.example.chat.infra.cli.tools.CreateFileResult.KEY_FILE_NAME] as? String).orEmpty()
                            val fileType = (extra[com.example.chat.infra.cli.tools.CreateFileResult.KEY_FILE_TYPE] as? String).orEmpty()
                            val fileSize = (extra[com.example.chat.infra.cli.tools.CreateFileResult.KEY_FILE_SIZE] as? Long) ?: 0L
                            original.onFileCreated(filePath, fileName, fileType, fileSize)
                        }
                    }
                }

                override fun onMcpAppReady(mcpAppUri: String, serverId: String?, serverName: String?) {
                    original.onMcpAppReady(mcpAppUri, serverId, serverName)
                }

                override fun onImageGenerated(imagePath: String) {
                    original.onImageGenerated(imagePath)
                }

                override fun onFileCreated(filePath: String, fileName: String, fileType: String, fileSize: Long) {
                    original.onFileCreated(filePath, fileName, fileType, fileSize)
                }

                override fun onSubAgentToolEvent(sessionId: String, agentId: String, toolName: String, isResult: Boolean, isError: Boolean) {
                    original.onSubAgentToolEvent(sessionId, agentId, toolName, isResult, isError)
                }

                override fun onSubAgentComplete(sessionId: String, agentId: String, success: Boolean, summary: String) {
                    original.onSubAgentComplete(sessionId, agentId, success, summary)
                }
            }
        }

        val startTime = System.currentTimeMillis()

        // 先生成 botMessageId，确保日志和 UI 消息使用同一个 ID
        val botMessageId = UUID.randomUUID().toString()

        // P0-3: 编排器层整体超时（默认 10 分钟）。超时走 fallback 兜底，避免 UI 无限转。
        // 注意：必须在 coroutineScope 内以确保 cancellation 传播给 OrchestratorAgent 启动的所有子协程。
        val orchestratorTimeoutMs = config.orchestratorTimeoutMs
        val agentOutput = kotlinx.coroutines.withTimeoutOrNull(orchestratorTimeoutMs) {
            orchestratorAgent.run(
                input = agentInput,
                config = config,
                toolExecutionCallback = wrappedCallback,
                messageId = botMessageId,
            agentCallback = object : com.example.chat.core.agent.model.AgentCallback {
                override fun onThought(stepIndex: Int, thought: String) = Unit
                override fun onActionStart(stepIndex: Int, action: com.example.chat.core.agent.model.action.AgentAction) = Unit
                override fun onObservation(stepIndex: Int, observation: String) = Unit
                override fun onFinish(output: com.example.chat.core.agent.model.AgentOutput) = Unit
                override fun onPlannerFinish(tokensUsed: Int, cumulativePlannerTokens: Int) {
                    _tokenTickFlow.tryEmit(
                        OrchestratorTokenTick(
                            plannerCumulative = cumulativePlannerTokens,
                            executorCumulative = 0
                        )
                    )
                }
                override fun onExecutorStepFinish(stepIndex: Int, tokensUsed: Int, cumulativeExecutorTokens: Int) {
                    _tokenTickFlow.tryEmit(
                        OrchestratorTokenTick(
                            plannerCumulative = 0,
                            executorCumulative = cumulativeExecutorTokens
                        )
                    )
                }
            }
        )
        } ?: run {
            // P0-3: 超时兜底——构造一个明确标记 TIMEOUT 的 AgentOutput，让下游润色器走得体文案
            Log.w("AgentChatCoordinator", "orchestrator timeout after ${orchestratorTimeoutMs}ms, falling back")
            com.example.chat.core.agent.model.AgentOutput(
                finalAnswer = "任务执行时间过长（超过 ${orchestratorTimeoutMs / 1000} 秒），已自动终止。请尝试缩小任务范围或分步执行。",
                toolCalls = emptyList(),
                steps = emptyList(),
                totalTokensUsed = 0,
                plannerTokensUsed = 0,
                executorTokensUsed = 0,
                contextPromptTokens = 0,
                startedAt = startTime
            )
        }

        val processingTimeMs = System.currentTimeMillis() - startTime

        // 通过 ChatLogger 记录 ReAct 执行日志
        logReActExecution(
            agentOutput = agentOutput,
            userText = userText,
            sessionId = sessionId,
            processingTimeMs = processingTimeMs,
            messageId = botMessageId
        )

        // 记录工具执行到 ToolContextManager
        // 复用 summarizeArguments() 做智能摘要，与 DefaultChatCoordinator 行为一致
        for (tc in agentOutput.toolCalls) {
            if (tc.isSuccess && tc.result != null) {
                val record = ToolExecutionRecord(
                    toolName = tc.name,
                    toolType = toolResultSummarizer.determineToolType(tc.name),
                    argumentsSummary = toolResultSummarizer.summarizeArguments(tc.arguments),
                    resultSummary = toolResultSummarizer.sanitizeAndTruncateResult(tc.result),
                    sequenceIndex = toolContextManager.nextSequenceIndex(sessionId),
                    timestamp = System.currentTimeMillis()
                )
                toolContextManager.recordToolExecution(sessionId, record)
                Log.d(TAG, "ReAct: Recorded tool execution: ${tc.name} (seq=${record.sequenceIndex})")
            }
        }

        // 转换为 Response
        // 清理 finalAnswer 中可能残留的图片路径（图片消息已通过 onImageGenerated 即时推送）
        val imageToolCall = agentOutput.toolCalls.firstOrNull { tc ->
            tc.name == "generateImage" && tc.isSuccess && !tc.result.isNullOrBlank()
                && tc.result != "图片生成失败"
        }
        val rawAnswer = if (imageToolCall != null) {
            agentOutput.finalAnswer.replace(imageToolCall.result!!, "").trim()
        } else {
            agentOutput.finalAnswer
        }

        val metadata = ResponseMetadata(
            intent = "CHAT",
            tokensUsed = agentOutput.totalTokensUsed,
            plannerTokensUsed = agentOutput.plannerTokensUsed,
            executorTokensUsed = agentOutput.executorTokensUsed,
            contextPromptTokens = agentOutput.contextPromptTokens,
            logMessageId = botMessageId
        )
        Log.d(TAG, "AgentOutput→Response: contextPromptTokens=${agentOutput.contextPromptTokens}, " +
            "plannerTokens=${agentOutput.plannerTokensUsed}, executorTokens=${agentOutput.executorTokensUsed}, " +
            "totalTokens=${agentOutput.totalTokensUsed}")

        if (rawAnswer.isBlank()) {
            // 纯图片场景，文字部分为空，图片已通过回调发送
            return Response.TextResponse(
                text = "",
                metadata = metadata,
                toolCalls = agentOutput.toolCalls.ifEmpty { null }
            )
        }

        // 直接返回原始回复，情感注入和角色润色由调用方处理
        return Response.TextResponse(
            text = rawAnswer,
            metadata = metadata,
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
        processingTimeMs: Long,
        messageId: String
    ) {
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
                intentType = "AGENT",
                modelUsed = modelUsed,
                processingTimeMs = processingTimeMs,
                tokensUsed = agentOutput.totalTokensUsed,
                toolCalls = agentOutput.toolCalls.ifEmpty { null },
                responseSummary = agentOutput.finalAnswer.take(200),
                roundType = "AGENT_SINGLE",
                roundIndex = 0,
                timestamp = agentOutput.startedAt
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
                    intentType = "AGENT",
                    modelUsed = modelUsed,
                    processingTimeMs = step.durationMs,
                    tokensUsed = 0,
                    toolCalls = stepToolCalls.ifEmpty { null },
                    responseSummary = buildStepSummary(step),
                    roundType = "AGENT_STEP",
                    roundIndex = index,
                    timestamp = step.startedAt
                )
            }

            // 最终汇总日志：使用 Agent 整体开始时间
            chatLogger.saveCompleteLog(
                messageId = messageId,
                requestUrl = "react://$sessionId",
                requestMethod = "REACT",
                requestBody = userText,
                responseStatusCode = 200,
                responseBody = agentOutput.finalAnswer,
                intentType = "AGENT",
                modelUsed = modelUsed,
                processingTimeMs = processingTimeMs,
                tokensUsed = agentOutput.totalTokensUsed,
                toolCalls = agentOutput.toolCalls.ifEmpty { null },
                responseSummary = "Agent ${agentOutput.steps.size}步完成, ${agentOutput.toolCalls.size}次工具调用",
                roundType = "AGENT_SUMMARY",
                roundIndex = agentOutput.steps.size,
                timestamp = agentOutput.startedAt
            )
        }

        Log.d(TAG, "ReAct log saved: messageId=$messageId, steps=${agentOutput.steps.size}, tools=${agentOutput.toolCalls.size}, time=${processingTimeMs}ms")
    }

    private fun buildReActRequestSummary(userText: String, step: com.example.chat.core.agent.model.action.ReActStep?): String {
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

    private fun buildStepSummary(step: com.example.chat.core.agent.model.action.ReActStep): String {
        return when (val action = step.action) {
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

            // 通过 Agent 路径生成主动消息
            val conversationContext = ConversationContext(
                sessionId = sessionId,
                messages = emptyList(),
                longTermSummary = "",
                metadata = ContextMetadata()
            )

            val response = generateViaAgent(
                userText = prompt,
                conversationContext = conversationContext,
                role = role,
                imageFilePaths = emptyList(),
                attachedFiles = emptyList(),
                quotedImageBase64 = null,
                sessionId = sessionId,
                toolExecutionCallback = toolExecutionCallback
            )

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

    override suspend fun processBotResponse(
        response: Response,
        sessionId: String,
        messageId: String
    ): Result<List<ChatUiMessage>> {
        return botResponseProcessor.processResponse(response, sessionId, messageId)
    }

}
