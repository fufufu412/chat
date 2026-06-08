package com.example.chat.core.response

import android.util.Log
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
import com.example.chat.core.personality.ResponseLengthType
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.ResponseLength
import com.example.chat.core.role.SpeakingStyle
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
    private val behaviorExecutionEngine: BehaviorExecutionEngine
) {
    companion object {
        private const val TAG = "AgentSummarizer"
        private const val SHORT_CONTENT_TIMEOUT_MS = 30_000L  // 短内容超时
        private const val LONG_CONTENT_TIMEOUT_MS = 60_000L   // 长内容超时
        private const val LONG_CONTENT_THRESHOLD = 2000       // 长内容阈值（字符数）
    }

    private val gson = Gson()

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
        val messageId: String? = null
    )

    suspend fun summarize(context: SummaryContext): String = withContext(Dispatchers.IO) {
        val rawAnswer = context.rawAnswer
        // 动态超时：根据内容长度选择超时时间
        val timeoutMs = if (rawAnswer.length >= LONG_CONTENT_THRESHOLD) {
            Log.d(TAG, "Long content detected (${rawAnswer.length} chars), using ${LONG_CONTENT_TIMEOUT_MS}ms timeout")
            LONG_CONTENT_TIMEOUT_MS
        } else {
            SHORT_CONTENT_TIMEOUT_MS
        }
        try {
            withTimeout(timeoutMs) {
                val systemPrompt = buildSystemPrompt(context)
                val userPrompt = buildUserPrompt(context)
                Log.d(TAG, "========== Summarize Prompt ==========")
                Log.d(TAG, "System:\n$systemPrompt")
                Log.d(TAG, "User:\n$userPrompt")
                Log.d(TAG, "======================================")
                val llmResult = llmCaller.call(
                    systemPrompt,
                    userPrompt,
                    maxTokens = LLMCaller.SUMMARIZER_MAX_TOKENS,
                    callerTag = "summarizer",
                    messageId = context.messageId
                )
                if (llmResult == null) {
                    Log.w(TAG, "Summarize LLM call failed, using raw answer")
                    rawAnswer
                } else {
                    val result = llmResult.content.trim()
                    result.ifEmpty {
                        Log.w(TAG, "Summarize result is empty, using raw answer")
                        rawAnswer
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Summarize failed, using raw answer: ${e.message}")
            rawAnswer
        }
    }

    suspend fun summarize(
        rawAnswer: String,
        role: BotRole,
        locationInfo: LocationInfo? = null
    ): String = summarize(
        SummaryContext(
            rawAnswer = rawAnswer,
            role = role,
            locationInfo = locationInfo
        )
    )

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
     * 包含任务说明、角色配置、情感状态和要回复的内容
     */
    private fun buildUserPrompt(context: SummaryContext): String {
        return buildString {
            appendTaskInstructions(context)
            appendRoleConfigSection(context)
            appendEmotionalContextSection(context)
            appendContentToReply(context)
        }
    }

    // ========== Section Builders ==========

    /**
     * 任务说明部分
     *
     * 精简为核心指令，避免过多否定约束导致 LLM 困惑。
     * 风格指导已由 system prompt 中的代词指导和对话风格指导覆盖。
     */
    private fun StringBuilder.appendTaskInstructions(context: SummaryContext) {
        appendLine("## 任务")
        appendLine("下面的内容是工具执行的结果，代表「你要对用户说的话」，不是用户说的话。")
        appendLine("请用你的角色人格和说话风格，把这些内容重新表达出来，作为你自己的回复。")
        appendLine()
        appendLine("## 规则")
        appendLine("- 这些内容是你自己的输出，不是用户的消息，不要回应或评论这些内容")
        appendLine("- 直接表达结果，像在和朋友聊天一样自然")
        appendLine("- 完整保留所有关键数据、公式、代码、列表等结构化信息，只在外层包装角色语气")
        appendLine("- 信息完整性优先于长度限制（长度限制只约束叙述性文字）")
        appendLine("- 情感和人格只影响表达方式，不改变事实结论")

        if (context.crisisDetected || context.behaviorParams?.isProtectiveMode == true) {
            appendLine("- 当前处于保护/危机模式：优先稳定、支持、陪伴，避免调侃或冷淡")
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

    /**
     * 要回复的内容部分
     */
    private fun StringBuilder.appendContentToReply(context: SummaryContext) {
        appendLine()
        appendLine("## 要回复的内容")
        appendLine(context.rawAnswer)
    }

    // ========== Role Style Section ==========

    /**
     * 角色说话配置部分
     */
    private fun StringBuilder.appendRoleStyleSection(context: SummaryContext) {
        val role = context.role
        val config = parseRolePersonalityConfig(role)

        appendLine()
        appendLine("## 角色说话配置（必须优先遵守）")
        appendLine("- 说话风格：${describeSpeakingStyle(role.personality.speakingStyle)}")
        appendLine("- 默认回复长度：${describeResponseLength(role.personality.responseLength)}")

        config?.let {
            appendLine("- 配置回复长度：${describeConfigResponseLength(it.responseLength)}")
            if (it.toneKeywords.isNotEmpty()) {
                appendLine("- 常用语气词/口癖：${it.toneKeywords.joinToString("、")}")
            }
            // Emoji 使用规则 - useEmoji 作为总开关
            if (it.useEmoji) {
                appendLine("- 表情符号：可以使用 emoji，根据情绪状态调整频率")
                // 输出各情绪状态下的 emoji 频率
                val emojiInfo = buildList {
                    if (it.happyStyle.emojiFrequency > 0) add("开心${it.happyStyle.emojiFrequency}%")
                    if (it.sadStyle.emojiFrequency > 0) add("难过${it.sadStyle.emojiFrequency}%")
                    if (it.angryStyle.emojiFrequency > 0) add("生气${it.angryStyle.emojiFrequency}%")
                    if (it.caringStyle.emojiFrequency > 0) add("安慰${it.caringStyle.emojiFrequency}%")
                }
                if (emojiInfo.isNotEmpty()) {
                    appendLine("- 各情绪Emoji频率：${emojiInfo.joinToString("、")}")
                }
            } else {
                appendLine("- 表情符号：禁止使用 emoji 和图标")
            }
            if (it.normalStyle.responseStyle.isNotBlank()) {
                appendLine("- 常态表达方式：${it.normalStyle.responseStyle}")
            }
            if (it.normalStyle.toneKeywords.isNotEmpty()) {
                appendLine("- 常态语气关键词：${it.normalStyle.toneKeywords.joinToString("、")}")
            }
        }

        appendLine("- 若角色说话配置与行为参数冲突，以角色配置的回复长度和 emoji 开关为准")
        appendLine("- 不要使用未确认的亲昵称呼，例如’妹妹/弟弟’，除非用户或角色配置明确要求")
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
            isEmotionRecovered = isEmotionRecovered,
            personalityConfig = personalityConfig
        )

        appendLine()
        appendLine(behaviorPrompt)
    }

    // ========== Context & Memory Sections ==========

    /**
     * 构建对话上下文部分
     */
    private fun buildConversationContextSection(context: SummaryContext): String {
        val parts = mutableListOf<String>()

        // 短期记忆：近期对话消息
        val recentMessages = context.conversationContext?.messages
            ?.takeIf { it.isNotEmpty() }
            ?.takeLast(6)
        if (recentMessages != null) {
            val historyText = recentMessages.joinToString("\n") { msg ->
                val sender = if (msg.sender == Sender.USER) "用户" else "助手"
                "$sender：${msg.content}"
            }
            parts.add("近期对话：\n$historyText")
        }

        context.conversationContext?.longTermSummary
            ?.takeIf { it.isNotBlank() }
            ?.let { parts.add("长期摘要：$it") }
        context.kgEnhancedContext
            ?.takeIf { it.isNotBlank() }
            ?.let { parts.add("知识图谱增强上下文：$it") }
        context.emotionHistory
            ?.getRecentHistory(5)
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString("；") { "${it.emotionType.name}(${formatFloat(it.intensity)})" }
            ?.let { parts.add("近期用户情绪：$it") }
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
     * 描述回复长度
     */
    private fun describeResponseLength(length: ResponseLength): String = when (length) {
        ResponseLength.SHORT -> "简短回复，通常 1-2 句；只保留关键结论和必要数据"
        ResponseLength.MEDIUM -> "适中回复，通常 2-4 句；自然说明关键数据"
        ResponseLength.LONG -> "详细回复，可分点展开；保留更多解释和建议"
    }

    /**
     * 描述配置的回复长度
     */
    private fun describeConfigResponseLength(length: ResponseLengthType): String = when (length) {
        ResponseLengthType.SHORT -> "简短回复，通常 1-2 句；避免追加无关寒暄或追问"
        ResponseLengthType.MEDIUM -> "适中回复，通常 2-4 句"
        ResponseLengthType.LONG -> "详细回复，可充分展开"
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
