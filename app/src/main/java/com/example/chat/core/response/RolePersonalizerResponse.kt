package com.example.chat.core.response

import android.util.Log
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.agent.orchestrator.OrchestratorPromptBuilder
import com.example.chat.core.emotion.behavior.BehaviorExecutionEngine
import com.example.chat.core.emotion.behavior.BehaviorParams
import com.example.chat.core.emotion.manager.BotEmotionHistory
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Sender
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.prompt.ChatPromptContext
import com.example.chat.core.prompt.DepthPromptInjector
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.SpeakingStyle
import com.example.chat.core.response.strategy.FastFinishStrategy
import com.example.chat.core.response.strategy.PersonalizerStrategyFactory
import com.example.chat.core.llm.ContextWindowGuard
import com.example.chat.core.role.ModelContextWindowMap
import com.example.chat.infra.cli.core.LocalToolProvider
import com.example.chat.infra.storage.PreferencesStorage
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 会话最终响应出口。
 *
 * 对 Agent 的 rawAnswer 进行最终整合：保留工具事实，同时注入角色、人设、说话配置、情感、行为参数和上下文信息。
 */
@Singleton
class RolePersonalizerResponse @Inject constructor(
    private val promptBuilder: OrchestratorPromptBuilder,
    private val llmCaller: LLMCaller,
    private val behaviorExecutionEngine: BehaviorExecutionEngine,
    private val toolExecutor: ToolExecutor,
    private val depthPromptInjector: DepthPromptInjector,
    private val promptRuntime: PromptRuntime,
    private val preferencesStorage: PreferencesStorage
) {
    companion object {
        private const val TAG = "AgentSummarizer"
        private const val SHORT_CONTENT_TIMEOUT_MS = 60_000L  // 短内容超时
        private const val LONG_CONTENT_TIMEOUT_MS = 60_000L   // 长内容超时
        private const val LONG_CONTENT_THRESHOLD = 2000       // 长内容阈值（字符数）
        private const val MAX_TOOL_ROUNDS = 3                 // 工具调用最大轮数
        private const val SUMMARIZER_TOOL_NAME = "createFile" // 注入的 file tool 方法名
    }

    private val gson = Gson()

    /** 润色过程中生成的文件元数据 */
    data class CreatedFile(
        val filePath: String,
        val fileName: String,
        val fileType: String,
        val fileSize: Long
    )

    /** summarize 的结构化返回值：含润色后的文本 + 过程中创建的文件 */
    data class SummaryResult(
        val text: String,
        val createdFiles: List<CreatedFile> = emptyList()
    )

    data class SummaryContext(
        val rawAnswer: String,
        val role: BotRole,
        val conversationContext: ConversationContext? = null,
        val locationInfo: LocationInfo? = null,
        val userEmotionState: UserEmotionState? = null,
        val botEmotionState: BotEmotionState? = null,
        val emotionHistory: UserEmotionHistory? = null,
        val botEmotionHistory: BotEmotionHistory? = null,
        val behaviorParams: BehaviorParams? = null,
        val crisisDetected: Boolean = false,
        val kgEnhancedContext: String? = null,
        val messageId: String? = null,
        val question: String? = null  // 用户的原始问题，用于润色器上下文
    )

    suspend fun summarize(context: SummaryContext): SummaryResult {
        val rawAnswer = context.rawAnswer
        // 动态超时：根据内容长度选择超时时间
        val timeoutMs = if (rawAnswer.length >= LONG_CONTENT_THRESHOLD) {
            Log.d(TAG, "Long content detected (${rawAnswer.length} chars), using ${LONG_CONTENT_TIMEOUT_MS}ms timeout")
            LONG_CONTENT_TIMEOUT_MS
        } else {
            SHORT_CONTENT_TIMEOUT_MS
        }
        val createdFiles = mutableListOf<CreatedFile>()
        val summarizedText = try {
            withContext(Dispatchers.IO) {
                withTimeout(timeoutMs) {
                    val systemPrompt = buildSystemPrompt(context)
                    val messages = buildMessages(systemPrompt, context)
                    Log.d(TAG, "========== Summarize Messages ==========")
                    messages.forEach { msg ->
                        Log.d(TAG, "${msg.role}: ${msg.content.take(200)}")
                    }
                    Log.d(TAG, "======================================")

                    // 根据策略决定是否注入工具
                    val strategy = PersonalizerStrategyFactory.create(rawAnswer)
                    val tools = if (strategy !is FastFinishStrategy) buildSummarizerTools() else null

                    callWithToolLoop(messages, tools, context.messageId, rawAnswer, createdFiles).text
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Summarize failed, using raw answer: ${e.message}")
            // 兜底：润色失败时直接回退到 rawAnswer。rawAnswer 可能来自 OrchestratorAgent 的
            // max-steps 兜底（reviewer.fallbackOnMaxSteps），仍可能残留 [成功 子agent mcp_xxx] 等
            // 内部标签——此处再做一次剥离，防止泄漏到用户对话气泡。
            com.example.chat.core.agent.infra.ObservationUtils.stripInternalLabels(rawAnswer)
        }
        return SummaryResult(text = summarizedText, createdFiles = createdFiles.toList())
    }

    /**
     * 带工具调用循环的 LLM 调用
     *
     * 委托给 LLMCaller.callWithToolLoop() 复用通用工具循环，
     * 通过 toolExecutor lambda 注入润色器特有的执行逻辑（hint、sessionId 等）。
     */
    private suspend fun callWithToolLoop(
        messages: MutableList<APIMessage>,
        tools: List<ToolDefinition>?,
        messageId: String?,
        fallbackAnswer: String,
        createdFiles: MutableList<CreatedFile>
    ): SummaryResult {
        val loopResult = llmCaller.callWithToolLoop(
            messages = messages,
            tools = tools,
            maxTokens = LLMCaller.SUMMARIZER_MAX_TOKENS,
            callerTag = "summarizer",
            maxRounds = MAX_TOOL_ROUNDS,
            messageId = messageId,
            toolExecutor = { toolName, arguments ->
                executeSummarizerTool(toolName, arguments, createdFiles)
            }
        )

        // 如果输出被截断且没有成功创建文件，使用原始回答
        // 兜底路径可能残留 [成功 子agent mcp_xxx] 等内部标签（来自 OrchestratorAgent.maxSteps fallback），
        // 此处必须 strip，否则会泄漏到用户气泡。
        if (loopResult.truncated && createdFiles.isEmpty()) {
            Log.w(TAG, "Summarizer output truncated without successful tool calls, using raw answer")
            return SummaryResult(
                text = com.example.chat.core.agent.infra.ObservationUtils.stripInternalLabels(fallbackAnswer),
                createdFiles = emptyList()
            )
        }

        var content = loopResult.content.trim()

        // 清理 content 中可能残留的工具调用格式文本
        // 当 LLM 没有正确使用 function calling 而是用文本格式输出工具调用时，
        // 这些文本会被原样显示在消息气泡中
        if (createdFiles.isEmpty()) {
            content = stripToolCallArtifacts(content)
        }

        val text = content.ifEmpty {
            Log.w(TAG, "Summarize result is empty, using raw answer")
            // 空内容兜底：同样 strip 内部标签，防止 LLM 返回空 + 上层注入标签的边界情况
            com.example.chat.core.agent.infra.ObservationUtils.stripInternalLabels(fallbackAnswer)
        }
        return SummaryResult(text = text, createdFiles = createdFiles.toList())
    }

    /**
     * 清理文本中残留的工具调用格式
     *
     * 当 LLM 没有正确使用 function calling 而是用文本描述工具调用时，
     * content 中可能包含类似以下格式的文本：
     * - "Action: createFile(...)"
     * - "tool_call: createFile"
     * - "调用 createFile 工具"
     * - JSON 格式的工具参数
     *
     * 如果这些文本残留且工具实际未执行，需要移除以避免显示在消息气泡中。
     */
    private fun stripToolCallArtifacts(text: String): String {
        var cleaned = text

        // 移除 "Action: xxx" 格式的行（ReAct 格式残留）
        cleaned = Regex("(?m)^Action:\\s*\\S+.*$").replace(cleaned, "")

        // 移除 "tool_call:" 前缀的行
        cleaned = Regex("(?m)^tool_call:\\s*.*$").replace(cleaned, "",)

        // 移除 "调用 xxx 工具" 的整行（中文描述工具调用意图）
        cleaned = Regex("(?m)^.*调用\\s+\\S+\\s*工具.*$").replace(cleaned, "")

        // 移除独立的 JSON 工具参数块（多行 ```json ... ``` 包裹的）
        cleaned = Regex("```json\\s*\\n[\\s\\S]*?```").replace(cleaned, "")

        // 清理多余空行
        cleaned = Regex("\n{3,}").replace(cleaned, "\n\n")

        return cleaned.trim()
    }

    /**
     * 执行润色器场景下的工具调用
     *
     * 复用 ToolExecutor 统一走熔断、风险评估、错误处理。
     * 拦截 createFile 结果，从 [com.example.chat.core.agent.tool.ToolExecuteResult.extra]
     * 通道读取文件元数据存入累加器供 UI 渲染文件卡片。
     * 这些元数据走独立通道，**LLM 看不到**，杜绝 filePath 被回显。
     */
    private suspend fun executeSummarizerTool(
        toolName: String,
        arguments: String,
        createdFiles: MutableList<CreatedFile>
    ): String {
        return try {
            val args = gson.fromJson(arguments, Map::class.java) as Map<String, Any?>
            val result = toolExecutor.execute(
                toolName = toolName,
                args = args,
                sessionId = "summarizer"
            )
            // 拦截 createFile：从 extra 通道读取文件元数据
            if (toolName == SUMMARIZER_TOOL_NAME) {
                createdFileFromExtra(result.extra)?.let { createdFiles.add(it) }
            }
            result.text
        } catch (e: Exception) {
            Log.w(TAG, "Summarizer tool execution failed: ${e.message}")
            "工具执行失败：${e.message}"
        }
    }

    /**
     * 从 ToolExecuteResult.extra 中提取文件元数据
     */
    private fun createdFileFromExtra(extra: Map<String, Any?>): CreatedFile? {
        val filePath = extra[com.example.chat.infra.cli.tools.CreateFileResult.KEY_FILE_PATH] as? String
        if (filePath.isNullOrBlank()) return null
        return CreatedFile(
            filePath = filePath,
            fileName = (extra[com.example.chat.infra.cli.tools.CreateFileResult.KEY_FILE_NAME] as? String).orEmpty(),
            fileType = (extra[com.example.chat.infra.cli.tools.CreateFileResult.KEY_FILE_TYPE] as? String).orEmpty(),
            fileSize = (extra[com.example.chat.infra.cli.tools.CreateFileResult.KEY_FILE_SIZE] as? Long) ?: 0L
        )
    }

    /**
     * 构建多轮对话的 messages 列表
     *
     * 将对话历史作为独立的 user/assistant message 对注入，
     * 而不是压缩到一个 user message 中。
     *
     * 返回 MutableList 以便 callWithToolLoop 追加 assistant/tool 消息。
     */
    private fun buildMessages(systemPrompt: String, context: SummaryContext): MutableList<APIMessage> {
        val messages = mutableListOf<APIMessage>()

        // 1. System message
        messages.add(APIMessage(role = "system", content = systemPrompt))

        // 2. 历史对话作为独立的 user/assistant message 对
        val allMessages = context.conversationContext?.messages?.takeIf { it.isNotEmpty() }
        val recentMessages = if (allMessages != null) {
            val contextWindow = ModelContextWindowMap.getContextWindow(
                preferencesStorage.currentModelId ?: "",
                preferencesStorage.currentProvider
            )
            ContextWindowGuard.trimToFit(
                messages = allMessages,
                tokenEstimator = { ContextWindowGuard.estimateTextTokens(it.content) },
                contextWindow = contextWindow,
                systemPrompt = systemPrompt,
                maxOutputTokens = LLMCaller.SUMMARIZER_MAX_TOKENS
            )
        } else {
            null
        }
        if (recentMessages != null) {
            for (msg in recentMessages) {
                val role = if (msg.sender == Sender.USER) "user" else "assistant"
                messages.add(APIMessage(role = role, content = msg.content))
            }
        }

        // 2.5 深度锚定（Depth Prompt）：当历史对话足够长时，在中间插入性格提醒
        // 参考 SillyTavern 的 depth=4 设计，防止长对话中角色人设漂移
        val historyMsgCount = recentMessages?.size ?: 0
        if (depthPromptInjector.shouldInject(historyMsgCount)) {
            val personalityConfig = try {
                context.role.personalityConfigJson?.let { json ->
                    gson.fromJson(json, RolePersonalityConfig::class.java)
                }
            } catch (_: Exception) { null }

            val chatContext = ChatPromptContext(
                roleName = context.role.name,
                personalityAnchoring = personalityConfig?.toPersonalityAnchoring() ?: ""
            )

            val emotionSummary = context.botEmotionState?.let { state ->
                buildString {
                    when {
                        state.angerLevel >= 0.5f -> append("有些生气")
                        state.sadnessLevel >= 0.5f -> append("有点难过")
                        state.joyLevel >= 0.5f -> append("心情不错")
                        state.anxietyLevel >= 0.6f -> append("有些焦虑")
                        else -> append("情绪平稳")
                    }
                }
            } ?: ""

            val depthContent = depthPromptInjector.renderDepthPrompt(chatContext, emotionSummary)
            val insertIndex = depthPromptInjector.getInsertIndex(messages.size)
            if (insertIndex >= 0) {
                messages.add(insertIndex, APIMessage(role = "system", content = depthContent))
            }
        }

        // 3. 当前用户消息（包含任务指令和要回复的内容）
        val currentUserContent = buildUserPrompt(context)
        messages.add(APIMessage(role = "user", content = currentUserContent))

        return messages
    }


    /**
     * 构建系统 Prompt
     *
     * 使用 OrchestratorPromptBuilder 构建完整的系统提示词。
     * System prompt 包含：核心身份 + 代词语义说明 + 对话风格指导 + 位置时间 + 记忆线索。
     * 情感行为参数（isCold/isWarm 等）放在 user prompt 中，避免与 system prompt 冲突。
     */
    private fun buildSystemPrompt(context: SummaryContext): String {
        return promptBuilder.buildSummarizePrompt(
            role = context.role,
            reactResult = context.rawAnswer,
            conversationContext = buildConversationContextSection(context),
            locationInfo = context.locationInfo,
            memoryFragments = buildMemoryFragments(context),
            behaviorParams = emptyMap()  // 情感行为参数在 user prompt 中传递
        )
    }

    /**
     * 构建用户 Prompt
     *
     * 使用策略模式委托差异化部分（任务说明、内容、风格规则），
     * 共享部分（角色配置、情感上下文）由本类统一处理。
     */
    private fun buildUserPrompt(context: SummaryContext): String {
        val strategy = PersonalizerStrategyFactory.create(context.rawAnswer)
        return buildString {
            with(strategy) { appendTaskInstructions(context) }
            appendRoleConfigSection(context)
            appendEmotionalContextSection(context)
            with(strategy) { appendContentToReply(context.rawAnswer) }
        }
    }

    // ========== Section Builders ==========

    /**
     * 角色配置部分
     */
    private fun StringBuilder.appendRoleConfigSection(context: SummaryContext) {
        appendRoleStyleSection(context)
    }

    /**
     * 情感上下文部分
     */
    private fun StringBuilder.appendEmotionalContextSection(context: SummaryContext) {
        // 使用完整的行为参数指导（如果有）
        if (context.behaviorParams != null && context.botEmotionState != null) {
            appendBehaviorParamsSection(context)
        } else {
            // 降级：使用简单的情感描述
            appendSimpleEmotionSection(context)
        }
    }

    // ========== Role Style Section ==========

    /**
     * 角色说话配置部分
     *
     * 设计原则：
     * - 用叙述代替条款，避免"必须优先遵守"的合同口吻让模型把对话变成执行
     * - emoji 总开关由 system PHI 控制，此处仅在允许 emoji 时给频率参考
     * - 差异化的回复长度/信息完整性规则委托给策略
     */
    private fun StringBuilder.appendRoleStyleSection(context: SummaryContext) {
        val role = context.role
        val config = parseRolePersonalityConfig(role)
        val strategy = PersonalizerStrategyFactory.create(context.rawAnswer)

        val styleDesc = describeSpeakingStyle(role.personality.speakingStyle)
        val toneKw = config?.toneKeywords
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString("、")
        val normalStyle = config?.normalStyle?.responseStyle
            ?.takeIf { it.isNotBlank() }
            ?.trim()
            ?.trimEnd('。', '，')
        val normalKw = config?.normalStyle?.toneKeywords
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString("、")
        val emojiHint = config?.takeIf { it.useEmoji }?.let { cfg ->
            buildList {
                if (cfg.happyStyle.emojiFrequency > 0) add("开心${cfg.happyStyle.emojiFrequency}%")
                if (cfg.sadStyle.emojiFrequency > 0) add("难过${cfg.sadStyle.emojiFrequency}%")
                if (cfg.angryStyle.emojiFrequency > 0) add("生气${cfg.angryStyle.emojiFrequency}%")
                if (cfg.caringStyle.emojiFrequency > 0) add("安慰${cfg.caringStyle.emojiFrequency}%")
            }.takeIf { it.isNotEmpty() }?.joinToString("、")
        }

        appendLine()
        appendLine("## ${role.name} 的说话方式")
        appendLine(buildString {
            append(styleDesc.trim().trimEnd('。', '，'))
            if (toneKw != null) append("；常用语气词如「${toneKw}」")
            if (normalStyle != null) append("；常态是${normalStyle}")
            if (normalKw != null) append("（${normalKw}）")
            append("。")
            if (emojiHint != null) append("emoji 频率可参考：${emojiHint}。")
        })
        appendLine("除非角色配置或对方明确给出，否则不要使用未确认的亲昵称呼（例如妹妹/弟弟）。")

        // 委托给策略：回复长度限制 / 信息完整性等差异化规则
        with(strategy) { appendStyleRules(role, config) }
    }

    // ========== Emotion & Behavior Sections ==========

    /**
     * 简单的情感描述（降级方案）
     */
    private fun StringBuilder.appendSimpleEmotionSection(context: SummaryContext) {
        val userEmotion = context.userEmotionState
        val botEmotion = context.botEmotionState
        val behaviorParams = context.behaviorParams
        if (userEmotion == null && botEmotion == null && behaviorParams == null) return

        appendLine()
        appendLine("## 当前情感与行为上下文")
        userEmotion?.let {
            appendLine("- 用户情绪：${it.getEmotionLabel()}，强度：${formatFloat(it.intensity)}")
        }
        botEmotion?.let {
            appendLine(
                "- 角色情绪：愤怒 ${formatFloat(it.angerLevel)}，悲伤 ${formatFloat(it.sadnessLevel)}，" +
                    "开心 ${formatFloat(it.joyLevel)}，焦虑 ${formatFloat(it.anxietyLevel)}，孤独 ${formatFloat(it.lonelinessLevel)}"
            )
        }
        behaviorParams?.let {
            appendLine("- 行为模式：${it.behaviorDescription}，表达风格：${it.getResponseStyle()}")
            appendLine("- 语气关键词参考：${it.getToneKeywords().joinToString("、")}")
        }
    }

    /**
     * 构建完整的行为参数指导
     *
     * 使用 BehaviorExecutionEngine 生成完整的行为指导，包括：
     * - 情绪状态描述
     * - 关系状态描述
     * - 行为目标指导
     * - 用户配置的情绪风格
     */
    private fun StringBuilder.appendBehaviorParamsSection(context: SummaryContext) {
        val role = context.role
        val behaviorParams = context.behaviorParams ?: return
        val botEmotion = context.botEmotionState ?: return
        val userEmotion = context.userEmotionState
        val botEmotionHistory = context.botEmotionHistory
        val userEmotionHistory = context.emotionHistory

        // 解析角色的 personalityConfigJson
        val personalityConfig = parseRolePersonalityConfig(role)

        // 判断情绪是否已恢复
        val isEmotionRecovered = !context.crisisDetected && botEmotion.angerLevel < 0.5f && botEmotion.sadnessLevel < 0.5f && botEmotionHistory?.hasUnresolvedNegativeEvents() == true

        // 使用 BehaviorExecutionEngine 生成完整的行为指导
        val behaviorPrompt = behaviorExecutionEngine.buildBehaviorPrompt(
            params = behaviorParams,
            botEmotionState = botEmotion,
            userEmotionState = userEmotion,
            emotionHistory = botEmotionHistory,
            userEmotionHistory = userEmotionHistory,
            isEmotionRecovered = isEmotionRecovered,
            personalityConfig = personalityConfig
        )

        appendLine()
        appendLine(behaviorPrompt)
    }

    // ========== Context & Memory Sections ==========

    /**
     * 构建对话上下文部分
     *
     * 注意：短期对话历史已作为独立的 user/assistant message 对注入，
     * 这里只保留长期记忆、知识图谱、情绪历史等上下文信息。
     */
    private fun buildConversationContextSection(context: SummaryContext): String {
        val parts = mutableListOf<String>()

        // 长期摘要
        context.conversationContext?.longTermSummary
            ?.takeIf { it.isNotBlank() }
            ?.let { parts.add("长期摘要：$it") }

        // 知识图谱增强上下文
        context.kgEnhancedContext
            ?.takeIf { it.isNotBlank() }
            ?.let { parts.add("知识图谱增强上下文：$it") }

        // 用户情绪历史
        context.emotionHistory
            ?.getRecentHistory(5)
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString("；") { "${it.emotionType.name}(${formatFloat(it.intensity)})" }
            ?.let { parts.add("近期用户情绪：$it") }

        // 角色情绪记忆
        context.botEmotionHistory
            ?.generateBriefStatus(context.crisisDetected)
            ?.takeIf { it.isNotBlank() }
            ?.let { parts.add("角色情绪记忆：$it") }

        return parts.joinToString("\n")
    }

    /**
     * 构建记忆片段列表
     */
    private fun buildMemoryFragments(context: SummaryContext): List<String> {
        return context.conversationContext?.memoryFragments
            ?.mapNotNull { fragment -> fragment.content.takeIf { it.isNotBlank() } }
            ?.take(5)
            ?: emptyList()
    }

    // ========== Helper Methods ==========

    /**
     * 构建润色器可用的工具列表
     *
     * 复用 LocalToolProvider（KSP 从 FileTool.@ToolMethod 注解自动生成的工具定义），
     * 不再手写 JSON Schema。这样与 ChatActivity 中能看到的工具保持一致。
     */
    private fun buildSummarizerTools(): List<ToolDefinition> {
        return LocalToolProvider.getToolByName(SUMMARIZER_TOOL_NAME)
            ?.let { listOf(it) }
            ?: emptyList()
    }

    /**
     * 解析角色的人格配置
     */
    private fun parseRolePersonalityConfig(role: BotRole): RolePersonalityConfig? {
        val json = role.personalityConfigJson?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { gson.fromJson(json, RolePersonalityConfig::class.java) }
            .onFailure { Log.w(TAG, "Failed to parse role personality config: ${it.message}") }
            .getOrNull()
    }

    /**
     * 描述说话风格
     */
    private fun describeSpeakingStyle(style: SpeakingStyle): String = when (style) {
        SpeakingStyle.FORMAL -> "正式、礼貌，少用口语化调侃"
        SpeakingStyle.CASUAL -> "轻松、随意，像日常聊天"
        SpeakingStyle.FRIENDLY -> "友好、亲切，有温度但不过度亲昵"
        SpeakingStyle.PROFESSIONAL -> "专业、清晰、严谨，减少闲聊"
    }

    /**
     * 将行为参数转换为 Prompt Map
     */
    private fun BehaviorParams?.toPromptMap(crisisDetected: Boolean): Map<String, Any> {
        if (this == null && !crisisDetected) return emptyMap()
        return buildMap {
            this@toPromptMap?.let {
                put("warmth", it.warmth)
                put("coldness", it.coldness)
                put("playfulness", it.playfulness)
                put("melancholy", it.melancholy)
                put("proactiveness", it.proactiveness)
                put("vulnerability", it.vulnerability)
                put("lengthPreference", it.lengthPreference.name)
                put("emojiFrequency", it.emojiFrequency)
                put("isRestrictedOutputMode", it.isRestrictedOutputMode)
                put("isProtectiveMode", it.isProtectiveMode)
                put("behaviorDescription", it.behaviorDescription)
                put("responseStyle", it.getResponseStyle())
                put("toneKeywords", it.getToneKeywords())
            }
            put("crisisDetected", crisisDetected)
        }
    }

    /**
     * 格式化浮点数
     */
    private fun formatFloat(value: Float): String = String.format("%.2f", value)
}
