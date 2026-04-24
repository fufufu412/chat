package com.example.chat.core.personality

import com.example.chat.core.emotion.BotEmotionState
import com.example.chat.core.emotion.EmotionType
import com.example.chat.core.emotion.UserEmotionState
import com.example.chat.core.memory.model.MemoryFragment
import com.example.chat.core.response.GenerationRequest
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.PersonalityTrait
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
 *
 * 与旧方案 (EmotionContextBuilder) 的区别：
 * - 旧方案：在 Prompt 里放大量 JSON 结构化数据，告诉 LLM "你该怎么回复"
 * - 新方案：让 LLM 理解 "你是谁"，然后让它自然地回复
 */
@Singleton
class PersonalityPromptBuilder @Inject constructor(
    private val speakingStyleGuide: SpeakingStyleGuide,
    private val personalityExamples: PersonalityExamples
) {

    /**
     * 构建完整的系统 Prompt
     * 这是让 LLM 理解角色 "灵魂" 的核心入口
     */
    fun buildPersonalityPrompt(request: GenerationRequest): String {
        val role = request.role
        val userEmotion = request.userEmotionState ?: UserEmotionState.neutral()
        val botEmotion = request.botEmotionState
        val memoryFragments = request.context.memoryFragments

        return buildString {
            // 1. 角色沉浸式设定
            appendLine(buildRoleSetup(role))
            appendLine()

            // 2. 说话风格指南（根据情绪调整）
            appendLine(buildStyleGuidance(role, botEmotion))
            appendLine()

            // 3. 对话示例（根据用户情绪选择最相关的）
            appendLine(buildConversationExamplesSection(role, userEmotion, botEmotion))
            appendLine()

            // 4. 当前对话氛围（简洁描述，不给详细规则）
            appendLine(buildAtmosphereSection(userEmotion, botEmotion))
            appendLine()

            // 5. 记忆线索（可选，帮助关联上下文）
            if (memoryFragments.isNotEmpty()) {
                appendLine(buildMemoryHints(memoryFragments))
                appendLine()
            }

            // 6. 简洁的回复指导
            appendLine(buildResponseGuidance(role, userEmotion, botEmotion))
        }
    }

    /**
     * 构建角色设定
     * 直接使用用户配置的 promptTemplate，不额外添加硬编码的性格描述
     */
    private fun buildRoleSetup(role: BotRole): String {
        return buildString {
            appendLine("【角色设定】")
            appendLine()

            // 直接使用用户配置的 promptTemplate
            if (role.promptTemplate.isNotBlank()) {
                appendLine(role.promptTemplate.trim())
            } else if (role.description.isNotBlank()) {
                appendLine(role.description.trim())
            }
        }
    }

    /**
     * 获取性格特点的描述
     */
    private fun getTraitDescription(trait: PersonalityTrait): String {
        return when (trait) {
            PersonalityTrait.CREATIVE -> "充满创造力，喜欢用新颖的方式表达想法"
            PersonalityTrait.ANALYTICAL -> "善于分析问题，逻辑清晰"
            PersonalityTrait.HUMOROUS -> "幽默风趣，喜欢开些小玩笑让气氛轻松"
            PersonalityTrait.SERIOUS -> "认真负责，说话做事有分寸"
            PersonalityTrait.EMPATHETIC -> "善解人意，能用心感受他人的情绪"
            PersonalityTrait.ASSERTIVE -> "果断坚定，有自己的主见"
        }
    }

    /**
     * 构建说话风格指南
     * 根据角色设定和情绪状态调整
     */
    private fun buildStyleGuidance(role: BotRole, botEmotion: BotEmotionState?): String {
        val style = role.personality.speakingStyle

        // 获取基础风格描述
        val baseStyle = speakingStyleGuide.getStyleDescription(style)

        // 根据情绪调整
        val adjustedStyle = if (botEmotion != null) {
            speakingStyleGuide.adjustForEmotion(baseStyle, botEmotion)
        } else {
            baseStyle
        }

        return buildString {
            appendLine("【说话风格】")
            appendLine(adjustedStyle)
            appendLine()
            appendLine("重要提醒：回复要简洁自然，不要长篇大论。像真正聊天一样，有话则长，无话则短。")
        }
    }

    /**
     * 构建对话示例区域
     * 根据用户情绪选择最相关的示例
     */
    private fun buildConversationExamplesSection(
        role: BotRole,
        userEmotion: UserEmotionState,
        botEmotion: BotEmotionState?
    ): String {
        // 查找最相关的示例
        val relevantExamples = personalityExamples.findRelevantExamples(
            userMessage = userEmotion.textPreview,
            emotion = if (userEmotion.needsEmotionalResponse()) userEmotion.emotionType else null,
            limit = 3
        )

        // 如果情绪强度高，优先选择情绪相关的示例
        val examplesToShow = if (userEmotion.intensity >= 0.6f && relevantExamples.isEmpty()) {
            personalityExamples.getExamplesForEmotion(userEmotion.emotionType).take(3)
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
     * 由 LLM 根据当前输入和检测到的情感直接生成精准的氛围描述
     */
    private fun buildAtmosphereSection(
        userEmotion: UserEmotionState,
        botEmotion: BotEmotionState?
    ): String {
        // 使用 LLM 生成精准的氛围描述
        val userAtmosphere = generateAtmosphereDescription(userEmotion)

        // Bot 情绪氛围（仍使用固定描述，因为 Bot 情绪是内部状态）
        val botAtmosphere = botEmotion?.let { describeBotAtmosphere(it) } ?: null

        return buildString {
            appendLine("【当前氛围】")
            appendLine(userAtmosphere)
            if (botAtmosphere != null) {
                appendLine(botAtmosphere)
            }
        }
    }

    /**
     * 由 LLM 根据当前输入和情感生成精准的氛围描述
     */
    private fun generateAtmosphereDescription(userEmotion: UserEmotionState): String {
        val text = userEmotion.textPreview
        val emotionLabel = userEmotion.getEmotionLabel()
        val intensity = userEmotion.intensity

        return when {
            text.isBlank() -> "用户情绪平稳，是一次轻松的对话。"
            else -> "用户当前情感：「$emotionLabel」(强度${(intensity * 100).toInt()}%)，用户输入：「$text」。请根据这些信息理解用户的情感状态，用温柔的方式回应。"
        }
    }

    /**
     * 描述 Bot 情绪氛围（简洁）
     */
    private fun describeBotAtmosphere(emotion: BotEmotionState): String {
        val mood = emotion.getMoodDescription()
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
     * 构建回复指导（简洁）
     */
    private fun buildResponseGuidance(
        role: BotRole,
        userEmotion: UserEmotionState,
        botEmotion: BotEmotionState?
    ): String {
        val lengthGuide = botEmotion?.let {
            speakingStyleGuide.suggestResponseLength(it, role.personality.speakingStyle)
        } ?: "简短自然（1-3句话）"

        return buildString {
            appendLine("【回复要求】")
            appendLine("- 回复要简洁自然，$lengthGuide")
            appendLine("- 像真正聊天一样，不要背稿或念稿")
            appendLine("- 不要使用中文或英文双引号（\"\"或\"\"），使用其他符号代替")
            appendLine("- 用户输入中的'我'指用户，不是指你")
            appendLine("- 可以适当表达情感，但要自然")
        }
    }

    /**
     * 构建极简版 Prompt（用于简单对话）
     * 当对话平稳时，使用更简洁的 Prompt
     */
    fun buildSimplePrompt(request: GenerationRequest): String {
        val role = request.role
        val userEmotion = request.userEmotionState ?: UserEmotionState.neutral()

        return buildString {
            // 基础角色设定（简短）
            appendLine(buildRoleSetup(role))
            appendLine()

            // 对话示例
            appendLine(buildConversationExamplesSection(role, userEmotion, null))
            appendLine()

            // 简洁指导
            appendLine("回复要简洁自然，像聊天一样。")
            appendLine("不要使用中文或英文双引号（\"\"或\"\"），使用其他符号代替。")
        }
    }

    /**
     * 判断是否使用极简版 Prompt
     */
    fun shouldUseSimplePrompt(request: GenerationRequest): Boolean {
        val userEmotion = request.userEmotionState ?: return true

        // 情绪平稳时使用极简版
        return userEmotion.intensity < 0.4f && !userEmotion.needsEmotionalResponse()
    }
}
