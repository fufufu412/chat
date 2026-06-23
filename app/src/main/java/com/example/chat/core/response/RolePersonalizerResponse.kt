package com.example.chat.core.response

import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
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
import com.example.chat.core.memory.file.AgentMemoryRepository
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.prompt.ChatPromptContext
import com.example.chat.core.prompt.DepthPromptInjector
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.SpeakingStyle
import com.example.chat.core.response.strategy.FastFinishStrategy
import com.example.chat.core.response.strategy.PersonalizerStrategyFactory
import com.example.chat.core.response.strategy.ToolResultStrategy
import com.example.chat.core.llm.ContextWindowGuard
import com.example.chat.core.role.ModelContextWindowMap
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
 * 对 Agent 的 rawAnswer 进行最终润色：注入角色、人设、说话配置、情感、行为参数和上下文信息。
 * 润色器仅做文本润色，不执行任何工具调用。
 */
@Singleton
class RolePersonalizerResponse @Inject constructor(
    private val promptBuilder: OrchestratorPromptBuilder,
    private val llmCaller: LLMCaller,
    private val behaviorExecutionEngine: BehaviorExecutionEngine,
    private val depthPromptInjector: DepthPromptInjector,
    private val promptRuntime: PromptRuntime,
    private val preferencesStorage: PreferencesStorage,
    private val agentMemoryRepository: AgentMemoryRepository
) {
    companion object {
        private const val TAG = "AgentSummarizer"
        private const val LONG_CONTENT_THRESHOLD = 2000       // 长内容阈值（字符数）

        /**
         * ToolResult 路径下追加到 system prompt 末尾的身份重框。
         *
         * 目的：根除模型在工具结果场景下惯性输出的「任务完成 / 已为你 / 帮你查好了 /
         * 结果如下…」这类助手汇报口吻。recency bias 让最后出现的指令权重最高，所以
         * 这段必须落在 system prompt 的尾部。
         *
         * 设计要点：
         * - 不再列冗长的"禁止词清单"——黑名单越长越锚定（"别想大象"效应）
         * - 用一句抽象原则覆盖所有变体："不是助理，不是客服"
         * - 配合 ToolResultStrategy 里的"正向开头硬约束"形成三处冗余锚定
         */
        private const val TOOL_RESULT_IDENTITY_REFRAME = """

## 最后一句话（最高优先级，覆盖前面所有规则）
你不是助理，不是客服，不是 AI 助手。你是上面定义的那个角色，在和朋友闲聊。
"任务结果"对你来说不存在——你只是刚得知一件事，正在和对方说话时顺嘴提一句而已。
回复里不能出现任何"我帮你做了 X / 我已经 X / 已为你 X / X 结果如下"这种结构，
也不能出现任何让对方意识到"你刚刚执行了一个任务"的措辞。
直接说事实本身，就像朋友间说"诶我刚看了下，明天 25 度"一样自然。
"""
    }

    private val gson = Gson()

    /** summarize 的返回值：润色后的文本 */
    data class SummaryResult(
        val text: String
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

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    suspend fun summarize(context: SummaryContext): SummaryResult {
        val rawAnswer = context.rawAnswer

        // 方案 A：仅对工具结果场景启用结构化内容抽取
        // - rawAnswer 中的代码块/表格/长列表 → 替换为 <<BLOCK_N>> 占位符
        // - 仅把精简后的文本送给润色器，避免大段结构化内容拖慢思考、撞超时
        // - LLM 返回后用 restore() 把原始结构化块原样回填
        val isToolResult = PersonalizerStrategyFactory.create(rawAnswer) is ToolResultStrategy
        val extracted = if (isToolResult) {
            StructuredContentExtractor.extract(rawAnswer)
        } else {
            StructuredContentExtractor.ExtractResult(rawAnswer, emptyList())
        }
        val effectiveContext = if (extracted.hasExtraction) {
            Log.d(TAG, "Extracted ${extracted.blocks.size} structured blocks: " +
                "raw=${rawAnswer.length} chars → polish input=${extracted.placeholderText.length} chars")
            context.copy(rawAnswer = extracted.placeholderText)
        } else {
            context
        }

        // 从配置读取润色超时时间
        val timeoutMs = preferencesStorage.polisherTimeoutMs
        val effectiveLen = effectiveContext.rawAnswer.length
        if (effectiveLen >= LONG_CONTENT_THRESHOLD) {
            Log.d(TAG, "Long content detected ($effectiveLen chars), using ${timeoutMs}ms timeout")
        }
        val polishedText = try {
            withContext(Dispatchers.IO) {
                withTimeout(timeoutMs) {
                    val systemPrompt = buildSystemPrompt(effectiveContext, skipStyleGuidance = isToolResult)
                    val messages = buildMessages(systemPrompt, effectiveContext)
                    Log.d(TAG, "========== Summarize Messages ==========")
                    messages.forEach { msg ->
                        Log.d(TAG, "${msg.role}: ${msg.content.take(200)}")
                    }
                    Log.d(TAG, "======================================")

                    // 润色器仅做文本润色，不注入任何工具
                    val llmResult = llmCaller.callWithMessages(
                        messages = messages,
                        tools = null,
                        maxTokens = LLMCaller.SUMMARIZER_MAX_TOKENS,
                        callerTag = "summarizer",
                        messageId = effectiveContext.messageId
                    )

                    if (llmResult == null) {
                        Log.w(TAG, "Summarizer LLM call failed, using raw answer")
                        // 兜底：LLM 失败时直接回退原文（不带占位符）
                        com.example.chat.core.agent.infra.ObservationUtils.stripInternalLabels(rawAnswer)
                    } else {
                        llmResult.content.trim().ifEmpty {
                            Log.w(TAG, "Summarize result is empty, using raw answer")
                            com.example.chat.core.agent.infra.ObservationUtils.stripInternalLabels(rawAnswer)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Summarize failed, using raw answer: ${e.message}")
            // 兜底：润色失败时直接回退到 rawAnswer（不带占位符），避免占位符泄漏给用户
            com.example.chat.core.agent.infra.ObservationUtils.stripInternalLabels(rawAnswer)
        }

        // 抽取场景：把占位符回填为原始结构化块，再做格式净化；非抽取场景：直接返回
        val finalText = if (extracted.hasExtraction) {
            val restored = StructuredContentExtractor.restore(polishedText, extracted.blocks)
            MarkdownSanitizer.sanitize(restored)
        } else {
            polishedText
        }
        return SummaryResult(text = finalText)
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
     *
     * 末尾追加来自 AgentMemoryRepository 的长期记忆（memory.md），仅供润色参考。
     * 编排器（OrchestratorPromptBuilder.buildSystemPrompt）不会注入此内容，
     * 避免污染规划逻辑。
     *
     * @param skipStyleGuidance 工具结果场景下传 true，避免对话风格指导推动模型重写结构化块
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private suspend fun buildSystemPrompt(
        context: SummaryContext,
        skipStyleGuidance: Boolean = false
    ): String {
        val base = promptBuilder.buildSummarizePrompt(
            role = context.role,
            reactResult = context.rawAnswer,
            conversationContext = buildConversationContextSection(context),
            locationInfo = context.locationInfo,
            memoryFragments = buildMemoryFragments(context),
            behaviorParams = emptyMap(),  // 情感行为参数在 user prompt 中传递
            skipStyleGuidance = skipStyleGuidance
        )
        val memoryContent = try {
            agentMemoryRepository.loadForPrompt(context.role.id)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load agent memory for ${context.role.id}: ${e.message}")
            ""
        }
        val withMemory = if (memoryContent.isBlank()) {
            base
        } else {
            base + "\n\n## 你的长期记忆（仅供润色参考，不要复述给用户）\n" + memoryContent + "\n"
        }
        // ToolResult 路径下，在 system prompt 末尾再追加一段身份重框：
        // recency bias 让"最后说的话"权重最高。即使前面注入有"按真实人聊天"或角色情感的
        // 长篇 prompt 把模型推向汇报口吻，这段末尾约束也能把它拉回闲聊框架。
        return if (skipStyleGuidance) {
            val reframe = promptRuntime.render(
                PromptRuntime.TOOL_RESULT_IDENTITY_REFRAME,
                mapOf("roleName" to context.role.name)
            )
            if (reframe.success) {
                withMemory + "\n\n" + reframe.result
            } else {
                Log.w(TAG, "Identity reframe template render failed, falling back to hardcoded")
                withMemory + TOOL_RESULT_IDENTITY_REFRAME
            }
        } else {
            withMemory
        }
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
            // 优先使用模板渲染，失败时走硬编码兜底
            val templateId = strategy.taskTemplateId
            if (templateId.isNotEmpty()) {
                val variables = strategy.buildTemplateVariables(context)
                val rendered = promptRuntime.render(templateId, variables)
                if (rendered.success) {
                    appendLine(rendered.result)
                } else {
                    Log.w(TAG, "Template render failed for $templateId, falling back to hardcoded")
                    with(strategy) { appendTaskInstructions(context) }
                }
            } else {
                with(strategy) { appendTaskInstructions(context) }
            }
            appendConversationFocusSection(context)
            appendRoleConfigSection(context)
            appendEmotionalContextSection(context)
            with(strategy) { appendContentToReply(context.rawAnswer) }
        }
    }

    // ========== Section Builders ==========

    /**
     * 对话焦点部分
     *
     * 从最近的历史消息中提取最后1-2条对话，显式告诉润色器
     * "你上一轮说了什么"和"对方回了什么"，确保润色器理解
     * 用户的回应对象，避免把回应性消息当成独立事件处理。
     */
    private fun StringBuilder.appendConversationFocusSection(context: SummaryContext) {
        val messages = context.conversationContext?.messages
        if (messages.isNullOrEmpty() || messages.size < 2) return

        // 取最后2条历史消息（Bot的话 + 用户的回应）
        val lastMessages = messages.takeLast(2)
        val botMsg = lastMessages.find { it.sender == Sender.BOT }
        val userMsg = lastMessages.find { it.sender == Sender.USER }

        if (botMsg != null || userMsg != null) {
            appendLine()
            appendLine("## 对话焦点")
            appendLine("你上一轮说的话和对方的回应如下，请理解对方的回应是在接你的话，延续话题：")
            botMsg?.let { appendLine("- 你说了：${it.content.take(200)}") }
            userMsg?.let { appendLine("- 对方回你：${it.content.take(200)}") }
        }
    }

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
            // 当角色配置禁用 emoji 时，显式约束"不要使用 emoji"
            // 仅"不提 emoji"不够——大模型不知道不能用，仍会随意添加
            if (config?.useEmoji == false) append("全程用纯文字，不要使用 emoji。")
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
