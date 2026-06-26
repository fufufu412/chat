package com.example.chat.core.chat

import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.example.chat.core.agent.infra.trace.AgentTracer
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.config.TerminationPolicy
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AttachedFileInfo
import com.example.chat.core.agent.react.ContextSnapshot
import com.example.chat.core.agent.react.ConversationFocus
import com.example.chat.core.agent.react.EphemeralContext
import com.example.chat.core.agent.react.MultimodalContext
import com.example.chat.core.agent.react.StableContext
import com.example.chat.core.agent.react.ReactRunner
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
    private val reactRunner: ReactRunner,
    private val personalityProfileBuilder: PersonalityProfileBuilder,
    private val agentMemoryRepository: AgentMemoryRepository,
    private val toolResultSummarizer: ToolResultSummarizer,
    private val botResponseProcessor: BotResponseProcessor,
    private val tracer: AgentTracer,
    private val agentConfigLoader: com.example.chat.core.agent.config.AgentConfigLoader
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
            imageUris.forEach { imageUriStr ->
                val resolvedPath = resolveImagePath(imageUriStr)
                if (resolvedPath != null) {
                    imageFilePaths.add(resolvedPath)
                    Log.d(TAG, "Image file path extracted: $resolvedPath")
                } else {
                    Log.w(TAG, "Failed to resolve image path from URI: $imageUriStr")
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

            // 6. 预处理（情感 + KG + 危机检测）必须先完成，结果聚合进 ContextSnapshot 后启动 ReactRunner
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
                    // 异步化：preprocess 在后台并行执行，不再阻塞主 Agent 启动。
                    // 主 Agent 立即进入 reactRunner.run()；preprocess 结果在 buildContextSnapshot
                    // 阶段通过 preprocessor.awaitOrEmpty(deferred, 3s) 短超时获取，
                    // 拿不到就用空 PreprocessResult，保证主链路不被情感分析拖累。
                    val deferred = preprocessor.preprocessAsync(sessionId, userMessage)
                    preprocessor.awaitOrEmpty(deferred, timeoutMs = 3_000L)
                } catch (e: Exception) {
                    Log.e(TAG, "Preprocessing dispatch failed, using empty result", e)
                    MessagePreprocessor.PreprocessResult()
                }
            }

            val rawResponse = generateViaAgent(
                text, conversationContext, role, imageFilePaths,
                attachedFiles, quotedImageBase64, sessionId,
                toolExecutionCallback,
                preprocessResult
            )

            // 7. ReactRunner 已在 generateViaAgent 内部完成"做对+人格化"一次到位，不再润色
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
     * ReactRunner 一次性完成"做对 + 人格化"——不再有润色第二轮。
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
        // maxIterations 是 Planner 单循环硬性上限（Hermes 风格 ReAct）
        // 其他 TerminationPolicy 字段（stalledStepLimit / confidenceThreshold）从
        // agent_config.json 加载（AgentConfigLoader），单点修改全 Agent 生效
        val maxSteps = preferencesStorage.maxIterations
        val policy = com.example.chat.core.agent.model.config.TerminationPolicy
            .fromConfig(agentConfigLoader)
            .copy(maxSteps = maxSteps)
        val config = AgentConfig(terminationPolicy = policy)

        // 包装回调：MCP App / Image / File 路径产物已改由 ToolArtifactBus 拦截器链分发。
        // 这里只保留透传给 ChatViewModel（用于灵动岛等"流式进度通知"）。
        val wrappedCallback = toolExecutionCallback?.let { original ->
            object : ResponseGenerator.ToolExecutionCallback {
                override fun onToolStart(toolCallId: String, toolName: String, arguments: String, serverId: String?) {
                    original.onToolStart(toolCallId, toolName, arguments, serverId)
                }

                override fun onToolResult(toolCallId: String, toolName: String, result: String, isError: Boolean, serverId: String?, invokeResult: com.example.chat.core.protocol.InvokeResult?) {
                    original.onToolResult(toolCallId, toolName, result, isError, serverId, invokeResult)
                }

                override fun onToolExtra(toolName: String, extra: Map<String, Any?>) {
                    original.onToolExtra(toolName, extra)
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
            }
        }

        val startTime = System.currentTimeMillis()

        // 先生成 botMessageId，确保日志和 UI 消息使用同一个 ID
        val botMessageId = UUID.randomUUID().toString()

        // P0-3: 编排器层整体超时
        val orchestratorTimeoutMs = preferencesStorage.plannerTimeoutMs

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
            // P1 修复:从 >=10 降低到 >=3,新会话前 3 轮也能建立关系画像
            // PersonalityProfileBuilder 内部已有缓存(profileCache),
            // 即使前几轮没有画像,buildProfile 自身也有兜底默认值
            if (recentMsgs.size >= 3) {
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
            stable = StableContext(
                role = role,
                personalityConfig = personalityConfig,
                dynamicProfile = dynamicProfile,
                botEmotionState = preprocessResult.botEmotionState,
                botEmotionHistory = preprocessResult.botEmotionHistory,
                behaviorParams = preprocessResult.behaviorParams,
                memoryFragments = conversationContext.memoryFragments,
                agentMemoryContent = agentMemoryContent,
                locationInfo = locationCache.getCachedLocation()
            ),
            ephemeral = EphemeralContext(
                userEmotionState = preprocessResult.userEmotionState,
                userEmotionHistory = preprocessResult.emotionHistory,
                crisisDetected = preprocessResult.crisisDetected,
                kgEnhancedContext = preprocessResult.enhancedContext?.longTermSummary,
                conversationFocus = focus,
                // ✅ Phase 2.2: memoryFragments 作为任务相关记忆透传给 EphemeralLayerInjector
                //   （替代原 SystemPromptAssembler Layer 6 的静态 Top5）
                taskRelevantMemories = conversationContext.memoryFragments
            ),
            multimodal = MultimodalContext(
                imageFilePaths = imageFilePaths,
                attachedFiles = attachedFiles,
                quotedImageBase64 = quotedImageBase64
            )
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
        // Planner-First：通过 ReactRunner 单循环执行，ContextSnapshot 承载情感/记忆/人格
        val agentOutput = kotlinx.coroutines.withTimeoutOrNull(orchestratorTimeoutMs) {
            reactRunner.run(
                input = agentInput,
                config = config,
                messageId = botMessageId,
                snapshot = snapshot,
                toolExecutionCallback = wrappedCallback  // 灵动岛 + MCP App + 图片生成即时通知
            )
        } ?: run {
            Log.w("AgentChatCoordinator", "planner timeout after ${orchestratorTimeoutMs}ms")
            val fallbackAnswer = "任务执行时间过长（超过 ${orchestratorTimeoutMs / 1000} 秒），已自动终止。请尝试缩小任务范围或分步执行。"
            com.example.chat.core.agent.model.AgentOutput(
                finalAnswer = fallbackAnswer,
                toolCalls = emptyList(),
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

    /**
     * 图片 URI → 文件路径解析
     *
     * - file:/// URI：提取 path 后用 canonicalPath 规范化（解决 /data/data vs /data/user/0 差异）
     * - content:// URI：不应出现（copyUriToLocal 已转为 file:///），尝试从 path 段推断
     */
    private fun resolveImagePath(imageUriStr: String): String? {
        val uri = imageUriStr.toUri()
        return when (uri.scheme) {
            "file" -> {
                val path = uri.path ?: return null
                val file = java.io.File(path)
                if (file.exists()) {
                    file.canonicalPath
                } else {
                    Log.w(TAG, "Image file not found at path: $path (from URI: $imageUriStr)")
                    null
                }
            }
            "content" -> {
                // content:// URI 未经过 copyUriToLocal 转换，无法直接提取文件路径
                // 尝试从 URI path 段推断文件路径（兼容相机等入口）
                val path = uri.path
                if (!path.isNullOrBlank()) {
                    val file = java.io.File(path)
                    if (file.exists()) {
                        return file.canonicalPath
                    }
                }
                Log.w(TAG, "content:// URI cannot be resolved without ContentResolver: $imageUriStr")
                null
            }
            else -> {
                Log.w(TAG, "Unsupported URI scheme '${uri.scheme}' for image: $imageUriStr")
                null
            }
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