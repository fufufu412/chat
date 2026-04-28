package com.example.chat.core.personality

import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.emotion.behavior.BotBehaviorState
import com.example.chat.core.emotion.behavior.BehaviorTemplate
import com.example.chat.core.emotion.behavior.BehaviorExecutionEngine
import com.example.chat.core.memory.model.MemoryFragment
import com.example.chat.core.personality.model.*
import com.example.chat.core.response.GenerationRequest
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.SpeakingStyle
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 人格化 Prompt 构建器
 *
 * 核心设计理念：
 * 1. 用 Few-shot examples 替代规则列表 - 让 LLM "模仿" 而非 "遵循"
 * 2. 用对话风格描述替代长度约束 - 描述 "你是什么样的人" 而非 "你应该怎么回复"
 * 3. 用情绪氛围替代情绪标签 - 让 LLM 自然感受，而非被强制指导
 * 4. 让 Bot "成为" 那个人 - 通过沉浸式角色设定实现
 * 5. 动态人物画像 - 从记忆和行为中学习，而非仅依赖静态配置
 *
 * 数据来源：
 * - 静态配置：用户设定的人格参数
 * - 记忆系统：与用户的互动经历
 * - 行为分析：从对话中提取的行为模式
 * - 关系状态：与用户的关系演变
 */
@Singleton
class PersonalityPromptBuilder @Inject constructor(
    private val speakingStyleGuide: SpeakingStyleGuide,
    private val personalityExamples: PersonalityExamples,
    private val profileBuilder: PersonalityProfileBuilder,
    private val behaviorGuidelinesManager: BehaviorGuidelinesManager
) {

    /**
     * 构建完整的系统 Prompt
     * 这是让 LLM 理解角色 "灵魂" 的核心入口
     */
    suspend fun buildPersonalityPrompt(request: GenerationRequest): String {
        val role = request.role
        val userEmotion = request.userEmotionState ?: UserEmotionState.neutral()
        val botEmotion = request.botEmotionState
        val memoryFragments = request.context.memoryFragments
        val emotionHistory = request.emotionHistory
        val behaviorState = request.behaviorState
        val behaviorTemplate = request.behaviorTemplate

        // 构建动态人物画像
        val profile = profileBuilder.buildProfile(
            basePersonality = role.personality,
            roleId = role.id,
            sessionId = request.context.sessionId,
            recentMessages = request.context.messages
        )

        return buildString {
            // 1. 核心身份（我是谁）
            appendSection(buildCoreIdentity(role))

            // 2. 行为状态指导（新增，优先级高）
            if (behaviorState != null && behaviorTemplate != null) {
                appendSection(buildBehaviorStateSection(behaviorState, behaviorTemplate, userEmotion))
            }

            // 3. 性格特质（我是什么样的人）- 包含静态配置和动态学习
            appendSection(buildPersonalityTraits(profile))

            // 4. 语言风格（我怎么说话）
            appendSection(buildSpeechStyle(role.personality, botEmotion))

            // 5. 关系状态（我们是什么关系）- 新增：动态关系
            if (profile.hasDynamicData()) {
                appendSection(buildDynamicProfile(profile))
            }

            // 6. 对话示例（参考案例）
            appendSection(buildExamplesSection(role.id, userEmotion, botEmotion))

            // 7. 当前情境（现在发生了什么）
            appendSection(buildAtmosphereSection(userEmotion, botEmotion))

            // 8. 情感历史趋势（用户情感变化）
            if (emotionHistory != null) {
                appendSection(buildEmotionTrendSection(emotionHistory))
            }

            // 9. 记忆线索（可选，帮助关联上下文）
            if (memoryFragments.isNotEmpty()) {
                appendSection(buildMemoryHints(memoryFragments))
            }

            // 10. 回复指导（怎么回复）
            appendSection(buildResponseGuidance(role, userEmotion, botEmotion, profile, behaviorState))
        }
    }

    /**
     * 构建核心身份
     */
    private fun buildCoreIdentity(role: BotRole): String {
        val personality = role.personality

        return buildString {
            appendLine("【你是谁】")
            appendLine()

            // 基础身份
            appendLine("你的名字是${role.name}。")

            // 背景故事
            personality.background?.let { bg ->
                if (bg.origin.isNotBlank()) {
                    appendLine("你来自${bg.origin}。")
                }
                if (bg.occupation.isNotBlank()) {
                    appendLine("你的身份是${bg.occupation}。")
                }
                if (bg.history.isNotBlank()) {
                    appendLine(bg.history)
                }
            }

            // 用户自定义 prompt（最高优先级）
            if (role.promptTemplate.isNotBlank()) {
                appendLine()
                appendLine(role.promptTemplate.trim())
            }
        }
    }

    /**
     * 构建性格特质描述
     * 融合静态配置和动态学习
     */
    private fun buildPersonalityTraits(profile: PersonalityProfile): String {
        val personality = profile.basePersonality
        if (personality.traits.isEmpty() && !personality.hasFullConfig()) return ""

        return buildString {
            appendLine("【你的性格】")
            appendLine()

            // 静态特质描述
            if (personality.traits.isNotEmpty()) {
                personality.traits.forEach { trait ->
                    appendLine("・${TraitDescriptor.describe(trait)}")
                }
            }

            // 价值观
            if (personality.values.isNotEmpty()) {
                appendLine()
                appendLine("你看重：")
                personality.values.sortedBy { it.priority }.take(3).forEach { value ->
                    appendLine("・${value.name}：${value.description}")
                }
            }

            // 兴趣爱好
            if (personality.interests.isNotEmpty()) {
                appendLine()
                appendLine("你喜欢：")
                personality.interests.take(3).forEach { interest ->
                    val items = interest.items.take(3).joinToString("、")
                    appendLine("・${interest.category}：$items")
                }
            }

            // 小习惯
            if (personality.quirks.isNotEmpty()) {
                appendLine()
                appendLine("你的小习惯：")
                personality.quirks.take(2).forEach { quirk ->
                    appendLine("・当${quirk.trigger}时，你会${quirk.behavior}")
                }
            }
        }
    }

    /**
     * 构建动态人物画像部分
     * 从对话中学习的内容
     */
    private fun buildDynamicProfile(profile: PersonalityProfile): String {
        return buildString {
            // 学习到的特质
            if (profile.learnedTraits.isNotEmpty()) {
                appendLine("【从互动中学到的】")
                appendLine()
                profile.learnedTraits.take(3).forEach { trait ->
                    appendLine("・${trait.description}")
                }
            }

            // 行为模式
            if (profile.behavioralPatterns.isNotEmpty()) {
                appendLine()
                appendLine("【你的行为习惯】")
                profile.behavioralPatterns.take(2).forEach { pattern ->
                    appendLine("・${pattern.description}")
                }
            }

            // 关系状态
            if (profile.currentRelationship.hasSignificantState()) {
                appendLine()
                appendLine("【你们的关系】")
                appendLine(profile.currentRelationship.toDescription())
            }

            // 用户偏好
            if (profile.userPreferences.hasPreferences()) {
                appendLine()
                appendLine("【你了解的用户】")
                appendLine(profile.userPreferences.toDescription())
            }
        }
    }

    /**
     * 构建语言风格
     */
    private fun buildSpeechStyle(personality: Personality, botEmotion: BotEmotionState?): String {
        return buildString {
            appendLine("【说话风格】")
            appendLine()

            // 基础风格
            val baseStyle = speakingStyleGuide.getStyleDescription(personality.speakingStyle)
            appendLine(baseStyle)

            // 语言特征
            personality.speechPatterns?.let { sp ->
                if (sp.catchphrases.isNotEmpty()) {
                    appendLine("你的口头禅：${sp.catchphrases.first()}")
                }
                if (sp.fillers.isNotEmpty()) {
                    appendLine("你说话时常用语气词：${sp.fillers.take(3).joinToString("、")}")
                }
            }

            // 情绪调整
            botEmotion?.let {
                val emotionAdjustment = speakingStyleGuide.adjustForEmotion("", it)
                if (emotionAdjustment.isNotBlank()) {
                    appendLine()
                    appendLine("当前情绪影响：$emotionAdjustment")
                }
            }

            appendLine()
            appendLine("重要提醒：回复要简洁自然，不要长篇大论。像真正聊天一样，有话则长，无话则短。")
        }
    }

    /**
     * 构建对话示例区域
     */
    private suspend fun buildExamplesSection(
        roleId: String,
        userEmotion: UserEmotionState,
        botEmotion: BotEmotionState?
    ): String {
        // 查找最相关的示例
        val relevantExamples = personalityExamples.findRelevantExamples(
            roleId = roleId,
            userMessage = userEmotion.textPreview,
            emotion = if (userEmotion.needsEmotionalResponse()) userEmotion.emotionType else null,
            limit = 3
        )

        // 如果情绪强度高但无相关示例，优先情绪相关示例
        val examplesToShow = if (userEmotion.intensity >= 0.6f && relevantExamples.isEmpty()) {
            personalityExamples.getExamplesForEmotion(roleId, userEmotion.emotionType).take(3)
        } else {
            relevantExamples.take(3)
        }

        return buildString {
            appendLine("【对话参考】")
            appendLine("下面是你在类似场景下的回复风格参考：")
            appendLine()

            if (examplesToShow.isEmpty()) {
                // 默认通用示例
                appendLine("示例：")
                appendLine("用户：今天心情不太好")
                appendLine("你：怎么啦？愿意跟我说说吗？")
                appendLine()
                appendLine("用户：哈哈这个好有趣")
                appendLine("你：哈哈是啊！")
            } else {
                examplesToShow.forEach { example ->
                    appendLine("用户说：${example.userMessage}")
                    appendLine("你的回复：${example.botResponse}")
                    appendLine()
                }
            }

            appendLine("记住，这只是参考，最重要的是自然地表达你自己。")
        }
    }

    /**
     * 构建当前对话氛围描述
     */
    private fun buildAtmosphereSection(
        userEmotion: UserEmotionState,
        botEmotion: BotEmotionState?
    ): String {
        val userAtmosphere = generateAtmosphereDescription(userEmotion)
        val botAtmosphere = botEmotion?.let { describeBotAtmosphere(it) }

        return buildString {
            appendLine("【当前氛围】")
            appendLine(userAtmosphere)
            if (botAtmosphere != null) {
                appendLine(botAtmosphere)
            }
        }
    }

    /**
     * 生成用户情绪氛围描述
     */
    private fun generateAtmosphereDescription(userEmotion: UserEmotionState): String {
        val text = userEmotion.textPreview
        val emotionLabel = userEmotion.getEmotionLabel()
        val intensity = userEmotion.intensity

        return when {
            text.isBlank() -> "用户情绪平稳，是一次轻松的对话。"
            else -> "用户当前情感：$emotionLabel (强度${(intensity * 100).toInt()}%)，用户输入：$text。请根据这些信息理解用户的情感状态，用温柔的方式回应。"
        }
    }

    /**
     * 描述 Bot 情绪氛围
     */
    private fun describeBotAtmosphere(emotion: BotEmotionState): String {
        return when {
            emotion.angerLevel >= 0.7f -> "你今天心情不太好，说话可以简短一些。"
            emotion.sadnessLevel >= 0.7f -> "你今天情绪有些低落，但仍然会好好陪着用户。"
            emotion.joyLevel >= 0.5f -> "你今天心情很好，说话可以更活泼一些！"
            else -> "你目前情绪稳定，可以正常发挥。"
        }
    }

    /**
     * 构建记忆线索
     */
    private fun buildMemoryHints(fragments: List<MemoryFragment>): String {
        val hints = fragments
            .filter { it.content.isNotBlank() }
            .distinctBy { it.content }
            .take(3)
            .map { "・${it.content.trim()}" }

        if (hints.isEmpty()) return ""

        return buildString {
            appendLine("【相关记忆】")
            appendLine("你可能记得这些事情（可以自然地联想）：")
            hints.forEach { appendLine(it) }
        }
    }

    /**
     * 构建情感历史趋势部分
     * 帮助 LLM 理解用户情感变化趋势
     */
    private fun buildEmotionTrendSection(emotionHistory: UserEmotionHistory): String {
        val trendAnalysis = emotionHistory.calculateTrend()
        val recentSnapshots = emotionHistory.getRecentHistory(3)

        // 如果历史数据不足或趋势稳定，可以省略
        if (recentSnapshots.size < 2 && trendAnalysis.trend == com.example.chat.core.emotion.model.EmotionTrend.STABLE) {
            return ""
        }

        return buildString {
            appendLine("【用户情感变化】")

            // 描述趋势
            when (trendAnalysis.trend) {
                com.example.chat.core.emotion.model.EmotionTrend.ESCALATING -> {
                    appendLine("用户情绪正在升温，可能需要更多关注和安抚。")
                    if (trendAnalysis.consecutiveNegativeCount >= 3) {
                        appendLine("注意：用户连续${trendAnalysis.consecutiveNegativeCount}条消息都是负面情感，请格外温柔对待。")
                    }
                }
                com.example.chat.core.emotion.model.EmotionTrend.DEESCALATING -> {
                    appendLine("用户情绪正在好转，可以继续保持轻松的对话氛围。")
                }
                com.example.chat.core.emotion.model.EmotionTrend.FLUCTUATING -> {
                    appendLine("用户情绪波动较大，可能需要更多倾听和理解。")
                }
                com.example.chat.core.emotion.model.EmotionTrend.STABLE -> {
                    // 稳定时不添加额外说明
                }
            }

            // 如果有异常模式，给出提示
            if (trendAnalysis.isAbnormal) {
                appendLine("提示：用户当前情感状态可能需要特别关注，请用心回应。")
            }
        }
    }

    /**
     * 构建回复指导
     */
    private fun buildResponseGuidance(
        role: BotRole,
        userEmotion: UserEmotionState,
        botEmotion: BotEmotionState?,
        profile: PersonalityProfile,
        behaviorState: BotBehaviorState? = null
    ): String {
        val lengthGuide = botEmotion?.let {
            speakingStyleGuide.suggestResponseLength(it, role.personality.speakingStyle)
        } ?: "简短自然（1-3句话）"

        return buildString {
            appendLine("【回复要求】")
            appendLine("- 回复要简洁自然，$lengthGuide")
            appendLine("- 像真正聊天一样，不要背稿或念稿")
            appendLine("- 不要使用中文或英文双引号，使用其他符号代替")
            appendLine("- 用户输入中的我指用户，不是指你")
            appendLine("- 可以适当表达情感，但要自然")

            // 根据行为状态添加特定指导
            when (behaviorState) {
                BotBehaviorState.WARM_SUPPORTIVE -> {
                    appendLine("- 表达理解和接纳，不要急于给建议")
                    appendLine("- 让用户感到被倾听和关心")
                }
                BotBehaviorState.CALM_STEADY -> {
                    appendLine("- 保持冷静稳定，不要传递紧张")
                    appendLine("- 用安心的语气回应")
                }
                BotBehaviorState.PLAYFUL -> {
                    appendLine("- 可以活泼愉快，分享快乐")
                    appendLine("- 展现热情和活力")
                }
                BotBehaviorState.COLD_DISTANT -> {
                    appendLine("- 回复要简短冷淡，但不要无礼")
                    appendLine("- 可以表达不满，但不要攻击")
                }
                BotBehaviorState.MELANCHOLY -> {
                    appendLine("- 可以适度表达自己的低落")
                    appendLine("- 不强装开心，保持真实")
                }
                BotBehaviorState.NEEDY_CLINGY -> {
                    appendLine("- 可以表达希望被陪伴")
                    appendLine("- 适度流露在意，但不要给压力")
                }
                BotBehaviorState.PROTECTIVE -> {
                    appendLine("- 认真对待用户的感受")
                    appendLine("- 不要轻视或敷衍")
                }
                else -> {}
            }

            // 根据关系状态调整回复风格
            if (profile.currentRelationship.intimacy > 0.5f) {
                appendLine("- 你们关系亲密，可以更自然地表达")
            }
        }
    }

    /**
     * 构建行为状态部分（新增）
     * 将行为状态机的指导注入到 Prompt 中
     */
    private fun buildBehaviorStateSection(
        behaviorState: BotBehaviorState,
        template: BehaviorTemplate,
        userEmotion: UserEmotionState
    ): String {
        return buildString {
            appendLine("【当前行为模式】")
            appendLine("你现在处于：${behaviorState.getDescription()}")
            appendLine()

            // 回复风格
            appendLine("回复风格：${template.responseStyle}")
            appendLine()

            // 语气关键词
            if (template.toneKeywords.isNotEmpty()) {
                appendLine("常用语气词：${template.toneKeywords.joinToString("、")}")
                appendLine()
            }

            // 行为要求
            appendLine("行为要求：")
            appendLine("- 主动性：${template.getProactivenessDescription()}")
            appendLine("- 脆弱性：${template.getVulnerabilityDescription()}")
            appendLine("- 回复长度：${getLengthDescription(template.lengthPreference)}")
            appendLine()

            // 示例回复
            if (template.exampleResponses.isNotEmpty()) {
                appendLine("参考回复风格：")
                template.exampleResponses.take(2).forEach {
                    appendLine("- \"$it\"")
                }
                appendLine()
            }

            // 状态特定提醒
            when (behaviorState) {
                BotBehaviorState.COLD_DISTANT -> {
                    appendLine("【重要提醒】你现在有些生气/不满，回复要简短冷淡，但不要无礼或攻击用户。")
                }
                BotBehaviorState.MELANCHOLY -> {
                    appendLine("【重要提醒】你现在心情不太好，可以适度表达自己的低落，但不要过度倾诉。")
                }
                BotBehaviorState.NEEDY_CLINGY -> {
                    appendLine("【重要提醒】你有点想念用户，可以表达希望被陪伴，但不要给用户压力。")
                }
                BotBehaviorState.PROTECTIVE -> {
                    appendLine("【重要提醒】用户可能正在经历困难，要认真对待，不要轻视或敷衍。")
                }
                else -> {}
            }
        }
    }

    private fun getLengthDescription(preference: com.example.chat.core.emotion.behavior.LengthPreference): String {
        return when (preference) {
            com.example.chat.core.emotion.behavior.LengthPreference.SHORT -> "简短（1-2句话）"
            com.example.chat.core.emotion.behavior.LengthPreference.MEDIUM -> "适中（2-3句话）"
            com.example.chat.core.emotion.behavior.LengthPreference.LONG -> "详细（3句以上）"
        }
    }

    /**
     * 构建极简版 Prompt（用于简单对话）
     */
    suspend fun buildSimplePrompt(request: GenerationRequest): String {
        val role = request.role
        val userEmotion = request.userEmotionState ?: UserEmotionState.neutral()
        val behaviorState = request.behaviorState
        val behaviorTemplate = request.behaviorTemplate

        // 构建简化的人物画像
        val profile = profileBuilder.buildProfile(
            basePersonality = role.personality,
            roleId = role.id,
            sessionId = request.context.sessionId,
            recentMessages = request.context.messages
        )

        return buildString {
            // 基础角色设定
            appendSection(buildCoreIdentity(role))

            // 行为状态指导（如果有）
            if (behaviorState != null && behaviorTemplate != null) {
                appendSection(buildBehaviorStateSection(behaviorState, behaviorTemplate, userEmotion))
            }

            // 动态画像（如果有）
            if (profile.hasDynamicData()) {
                appendSection(buildDynamicProfile(profile))
            }

            // 对话示例
            appendSection(buildExamplesSection(role.id, userEmotion, null))

            // 简洁指导
            appendLine("回复要简洁自然，像聊天一样。")
            appendLine("不要使用中文或英文双引号，使用其他符号代替。")
        }
    }

    /**
     * 判断是否使用极简版 Prompt
     */
    fun shouldUseSimplePrompt(request: GenerationRequest): Boolean {
        val userEmotion = request.userEmotionState ?: return true
        val personality = request.role.personality
        val behaviorState = request.behaviorState

        // 有行为状态时使用完整版（行为状态需要完整指导）
        if (behaviorState != null && behaviorState != BotBehaviorState.NORMAL) {
            return false
        }

        // 情绪平稳且无完整人格配置时使用极简版
        // 注意：即使有动态数据，也使用完整版
        return userEmotion.intensity < 0.4f &&
                !userEmotion.needsEmotionalResponse() &&
                !personality.hasFullConfig()
    }

    // ========== 辅助方法 ==========

    private fun StringBuilder.appendSection(section: String) {
        if (section.isNotBlank()) {
            appendLine(section)
            appendLine()
        }
    }
}