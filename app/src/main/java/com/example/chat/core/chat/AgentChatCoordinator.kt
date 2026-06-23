package com.example.chat.core.chat

import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.example.chat.core.agent.infra.trace.AgentTracer
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.config.TerminationPolicy
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AttachedFileInfo
import com.example.chat.core.agent.orchestrator.OrchestratorAgent
import com.example.chat.core.agent.planner.ContextSnapshot
import com.example.chat.core.agent.planner.ConversationFocus
import com.example.chat.core.agent.planner.PlannerRunner
import com.example.chat.core.memory.ContextMetadata
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.MessageType
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.memory.ToolContextManager
import com.example.chat.core.memory.file.AgentMemoryRepository
import com.example.chat.core.memory.model.ToolExecutionRecord
import com.example.chat.core.personality.PersonalityProfileBuilder
import com.example.chat.core.personality.RolePersonalityConfig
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
    private val plannerRunner: PlannerRunner,
    private val personalityProfileBuilder: PersonalityProfileBuilder,
    private val agentMemoryRepository: AgentMemoryRepository,
    private val rolePersonalizerResponse: RolePersonalizerResponse,
    private val toolResultSummarizer: ToolResultSummarizer,
    private val botResponseProcessor: BotResponseProcessor,
    private val tracer: AgentTracer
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

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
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

            // 检测表情包消息：text 以 "[用户发送了表情包:" 开头，注入 metadata 供历史渲染
            var messageType = if (imageUris.isNotEmpty()) MessageType.IMAGE else MessageType.TEXT
            if (text.startsWith("[用户发送了表情包:")) {
                messageType = MessageType.EMOJI
                // 解析表情包信息（格式：[用户发送了表情包: xxx]\n描述：xxx\n情绪标签：xxx）
                val nameMatch = Regex("\\[用户发送了表情包: (.+?)]").find(text)
                val descMatch = Regex("描述：(.+)").find(text)
                val tagsMatch = Regex("情绪标签：(.+)").find(text)
                nameMatch?.groupValues?.get(1)?.let { userMessageMetadata["emojiStickerName"] = it }
                descMatch?.groupValues?.get(1)?.let { userMessageMetadata["emojiStickerDescription"] = it }
                tagsMatch?.groupValues?.get(1)?.let {
                    userMessageMetadata["emojiEmotionTags"] = it.split("、")
                }
                Log.d(TAG, "Emoji sticker metadata injected: name=${nameMatch?.groupValues?.get(1)}")
            }

            val userMessage = Message(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                sender = Sender.USER,
                type = messageType,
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

            // 6. 预处理（情感 + KG + 危机检测）必须先完成，结果聚合进 ContextSnapshot 后启动 PlannerRunner
            //    Hermes 风格：稳定层（emotion/behavior/memory）冻结到 system prompt，命中 prompt caching
            //    Ephemeral 层（user emotion / crisis / 多模态）注入到 user message
            val conversationContext = ConversationContext(
                sessionId = sessionId,
                messages = slidingWindowMemory.getRecentMessages(sessionId, 10),
                longTermSummary = "",
                metadata = ContextMetadata()
            )

            val preprocessResult: MessagePreprocessor.PreprocessResult = if (skipExtraProcessing) {
                Log.d(TAG, "Skipping extra processing (emotion analysis, KG retrieval)")
                MessagePreprocessor.PreprocessResult()
            } else {
                try {
                    preprocessor.preprocess(sessionId, userMessage)
                } catch (e: Exception) {
                    Log.e(TAG, "Preprocessing failed, using empty result", e)
                    MessagePreprocessor.PreprocessResult()
                }
            }

            val rawResponse = generateViaAgent(
                text, conversationContext, role, imageFilePaths,
                attachedFiles, quotedImageBase64, sessionId,
                toolExecutionCallback,
                preprocessResult
            )

            // 7. PlannerRunner 已在 generateViaAgent 内部完成"做对+人格化"一次到位，不再润色
            //    取消旧 rolePersonalizerResponse.summarize() 调用，避免多一次 LLM 调用
            val agentResponse = rawResponse

            Result.success(agentResponse)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process user message", e)
            Result.failure(e)
        }
    }

    /**
     * 通过 Planner-First 引擎生成回复（Hermes 单循环）。
     *
     * PlannerRunner 一次性完成"做对 + 人格化"——不再有润色第二轮。
     * preprocessResult 通过 [ContextSnapshot] 注入到 system prompt 和 ephemeral 层。
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private suspend fun generateViaAgent(
        userText: String,
        conversationContext: ConversationContext,
        role: BotRole,
        imageFilePaths: List<String>,
        attachedFiles: List<AttachedFileInfo>,
        quotedImageBase64: String?,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?,
        preprocessResult: MessagePreprocessor.PreprocessResult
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
            subAgentMaxOutputTokens = preferencesStorage.subAgentMaxTokens,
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
                 *
                 * 同时拦截 SkillGeneratorTool 的 createSkill/updateSkill（与 createFile 复用同一
                 * 个 onFileCreated 通道），把 SKILL.md 与每个脚本循环推给 UI，让聊天界面渲染文件卡片。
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
                    } else if (toolName == "createSkill" || toolName == "updateSkill") {
                        dispatchSkillFiles(toolName, extra, original)
                    }
                }

                override fun onMcpAppReady(mcpAppUri: String, serverId: String?, serverName: String?) {
                    original.onMcpAppReady(mcpAppUri, serverId, serverName)
                }

                override fun onImageGenerated(imagePath: String) {
                    original.onImageGenerated(imagePath)
                }

                override fun onFileCreated(filePath: String, fileName: String, fileType: String, fileSize: Long, skillId: String?) {
                    original.onFileCreated(filePath, fileName, fileType, fileSize, skillId)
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

        // P0-3: 编排器层整体超时
        val orchestratorTimeoutMs = config.orchestratorTimeoutMs

        // 用 tracer.trace 包裹 agent 执行，自动发出 SpanStarted/SpanEnded 事件
        // traceId = botMessageId，所有 LLM 调用通过拦截器自动关联到此 span
        return tracer.trace("user_message", traceId = botMessageId, attributes = mapOf(
            "userText" to userText.take(100),
            "sessionId" to sessionId
        )) {
            val snapshot = buildContextSnapshot(
                userText = userText,
                role = role,
                conversationContext = conversationContext,
                imageFilePaths = imageFilePaths,
                attachedFiles = attachedFiles,
                quotedImageBase64 = quotedImageBase64,
                sessionId = sessionId,
                preprocessResult = preprocessResult
            )
            _generateViaAgentInternal(
                userText, conversationContext, role, imageFilePaths,
                attachedFiles, quotedImageBase64, sessionId,
                toolExecutionCallback, agentInput, config, wrappedCallback,
                startTime, botMessageId, orchestratorTimeoutMs, snapshot
            )
        }
    }

    /**
     * 把 [MessagePreprocessor.PreprocessResult] 与运行时上下文聚合为 [ContextSnapshot]。
     *
     * 聚合规则（参考 Hermes prompt assembly）：
     * - 稳定层：role + personalityConfig + dynamicProfile + behavior + emotion + memory + location
     * - Ephemeral 层：userEmotion + userEmotionHistory + crisis + KG + conversationFocus + 多模态
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private suspend fun buildContextSnapshot(
        userText: String,
        role: BotRole,
        conversationContext: ConversationContext,
        imageFilePaths: List<String>,
        attachedFiles: List<AttachedFileInfo>,
        quotedImageBase64: String?,
        sessionId: String,
        preprocessResult: MessagePreprocessor.PreprocessResult
    ): ContextSnapshot {
        // 解析角色的人格配置
        val personalityConfig = try {
            role.personalityConfigJson?.let { gson.fromJson(it, RolePersonalityConfig::class.java) }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse personalityConfig: ${e.message}")
            null
        }

        // 动态画像（关系 + 用户偏好 + 学习到的特质）
        val dynamicProfile = try {
            val derivedPersonality = personalityConfig?.toPersonality() ?: role.personality
            val recentMsgs = slidingWindowMemory.getRecentMessages(sessionId, 30)
            if (recentMsgs.size >= 10) {
                personalityProfileBuilder.buildProfile(derivedPersonality, role.id, sessionId, recentMsgs)
            } else null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to build dynamic profile: ${e.message}")
            null
        }

        // 长期记忆 memory.md
        val agentMemoryContent = try {
            agentMemoryRepository.loadForPrompt(role.id)
        } catch (e: Exception) {
            ""
        }

        // 对话焦点：从历史中提取上一轮 bot 和当前 user
        val history = conversationContext.messages
        val previousBotMessage = history.lastOrNull { it.sender == Sender.BOT }?.content
        val focus = previousBotMessage?.let {
            ConversationFocus(previousBotMessage = it, currentUserReply = userText)
        }

        return ContextSnapshot(
            role = role,
            personalityConfig = personalityConfig,
            dynamicProfile = dynamicProfile,
            botEmotionState = preprocessResult.botEmotionState,
            botEmotionHistory = preprocessResult.botEmotionHistory,
            behaviorParams = preprocessResult.behaviorParams,
            memoryFragments = conversationContext.memoryFragments,
            agentMemoryContent = agentMemoryContent,
            locationInfo = locationCache.getCachedLocation(),
            userEmotionState = preprocessResult.userEmotionState,
            userEmotionHistory = preprocessResult.emotionHistory,
            crisisDetected = preprocessResult.crisisDetected,
            kgEnhancedContext = preprocessResult.enhancedContext?.longTermSummary,
            conversationFocus = focus,
            imageFilePaths = imageFilePaths,
            attachedFiles = attachedFiles,
            quotedImageBase64 = quotedImageBase64
        )
    }

    /**
     * generateViaAgent 的内部实现，被 tracer.trace 包裹
     */
    private suspend fun _generateViaAgentInternal(
        userText: String,
        conversationContext: ConversationContext,
        role: BotRole,
        imageFilePaths: List<String>,
        attachedFiles: List<AttachedFileInfo>,
        quotedImageBase64: String?,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?,
        agentInput: AgentInput,
        config: AgentConfig,
        wrappedCallback: ResponseGenerator.ToolExecutionCallback?,
        startTime: Long,
        botMessageId: String,
        orchestratorTimeoutMs: Long,
        snapshot: ContextSnapshot
    ): Response {

        // P0-3: 编排器层整体超时（默认 10 分钟）。超时走 fallback 兜底，避免 UI 无限转。
        // Planner-First：通过 PlannerRunner 单循环执行，ContextSnapshot 承载情感/记忆/人格
        val agentOutput = kotlinx.coroutines.withTimeoutOrNull(orchestratorTimeoutMs) {
            plannerRunner.run(
                input = agentInput,
                config = config,
                messageId = botMessageId,
                snapshot = snapshot
            )
        } ?: run {
            Log.w("AgentChatCoordinator", "planner timeout after ${orchestratorTimeoutMs}ms")
            val fallbackAnswer = "任务执行时间过长（超过 ${orchestratorTimeoutMs / 1000} 秒），已自动终止。请尝试缩小任务范围或分步执行。"
            com.example.chat.core.agent.model.AgentOutput(
                finalAnswer = fallbackAnswer,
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

    // ============================================================
    // processProactiveMessage: 与 DefaultChatCoordinator 完全相同
    // ============================================================

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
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
                toolExecutionCallback = toolExecutionCallback,
                preprocessResult = MessagePreprocessor.PreprocessResult()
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

/**
 * 技能生成器工具的 extra 派发器
 *
 * 把 SkillOperationResult.extra 中的 SKILL.md 路径与脚本路径列表转成一系列 onFileCreated
 * 回调，复用现有 FileMessageViewHolder 在聊天界面渲染文件卡片。
 *
 * 失败场景（isError=true）跳过派发，避免指向已删除/未创建的路径。
 */
private fun dispatchSkillFiles(
    toolName: String,
    extra: Map<String, Any?>,
    callback: com.example.chat.core.response.ResponseGenerator.ToolExecutionCallback,
) {
    val isError = (extra[com.example.chat.infra.cli.tools.SkillOperationResult.KEY_IS_ERROR] as? Boolean) ?: false
    if (isError) return

    val skillId = (extra[com.example.chat.infra.cli.tools.SkillOperationResult.KEY_SKILL_ID] as? String).orEmpty()
    val skillMdPath = (extra[com.example.chat.infra.cli.tools.SkillOperationResult.KEY_SKILL_MD_PATH] as? String).orEmpty()
    val skillMdSize = (extra[com.example.chat.infra.cli.tools.SkillOperationResult.KEY_SKILL_MD_SIZE] as? Long) ?: 0L

    // 1) 先推 SKILL.md 主产物，附带 skillId 供 UI 区分长按行为
    if (skillMdPath.isNotBlank()) {
        callback.onFileCreated(skillMdPath, "SKILL.md", "md", skillMdSize, skillId.ifBlank { null })
    }

    // 2) 再按 scripts 顺序逐个推脚本文件
    @Suppress("UNCHECKED_CAST")
    val scripts = (extra[com.example.chat.infra.cli.tools.SkillOperationResult.KEY_SCRIPT_PATHS]
            as? List<com.example.chat.infra.cli.tools.SkillOperationResult.ScriptFileInfo>) ?: return
    scripts.forEach { sf ->
        if (sf.filePath.isNotBlank() && sf.fileName.isNotBlank()) {
            callback.onFileCreated(sf.filePath, sf.fileName, sf.fileType, sf.fileSize, skillId.ifBlank { null })
        }
    }
}
