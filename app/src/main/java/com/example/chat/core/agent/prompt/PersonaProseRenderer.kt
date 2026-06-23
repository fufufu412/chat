package com.example.chat.core.agent.prompt

import com.example.chat.core.emotion.behavior.BehaviorParams
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.personality.TraitDescriptor
import com.example.chat.core.personality.model.EmojiUsage
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.SpeakingStyle

/**
 * 把角色 + 性格 + 情绪压缩为一段可注入 system prompt 的连贯散文。
 *
 * 设计目标（参考 [com.example.chat.core.personality.PersonalityPromptBuilder.buildPersonalityProse]）：
 * 1. 让 LLM 把角色"读成一个人"，而非"读成一份档案"
 * 2. 用连贯句式替代条目列表，避免被当成执行清单
 * 3. 与 [com.example.chat.core.emotion.behavior.BehaviorExecutionEngine.buildBehaviorPrompt]
 *    的散文化情绪段拼接，整体仍是叙事化语言
 *
 * 与 PersonalityPromptBuilder 的关系：
 * - PersonalityPromptBuilder 服务于旧润色层（输入 GenerationRequest）
 * - PersonaProseRenderer 服务于新 PlannerRunner（输入紧凑的 SnapshotData）
 * - 二者并存，待润色层删除后逐步收敛
 */
class PersonaProseRenderer {

    /**
     * 渲染角色身份 + 性格 + 当前情绪的完整段。
     *
     * @param role 角色（取 name + promptTemplate）
     * @param config 用户配置的人格（可空，缺失时回退到 role.personality）
     * @param emotion 当前心情快照（可空时跳过情绪段）
     * @param behavior 行为参数（可空，与 emotion 共同存在时才渲染情绪散文段）
     */
    fun render(
        role: BotRole,
        config: RolePersonalityConfig?,
        emotion: BotEmotionState?,
        behavior: BehaviorParams?
    ): String = buildString(capacity = 4096) {
        // 1. 身份
        appendLine("# 你是谁")
        appendLine("你叫 ${role.name}。")
        if (role.promptTemplate.isNotBlank()) {
            appendLine()
            appendLine(role.promptTemplate.trim())
        }
        appendLine()

        // 2. 背景故事
        val background = role.personality.background?.history.orEmpty()
        if (background.isNotBlank()) {
            appendLine(background.trim())
            appendLine()
        }

        // 3. 性格散文
        val traits = role.personality.traits
            .map { TraitDescriptor.describe(it) }
            .joinToString("、")
        val proseParts = mutableListOf<String>()

        if (traits.isNotBlank()) proseParts.add("你是个${traits}的人")

        val values = role.personality.values
            .sortedBy { it.priority }
            .take(3)
            .joinToString("、") { "${it.name}（${it.description}）" }
        if (values.isNotBlank()) proseParts.add("看重 $values")

        val interests = role.personality.interests.take(3).joinToString("、") { interest ->
            val items = interest.items.take(3).joinToString("、")
            if (items.isNotBlank()) "${interest.category}（$items）" else interest.category
        }
        if (interests.isNotBlank()) proseParts.add("喜欢 $interests")

        val quirks = role.personality.quirks.take(2).joinToString("；") {
            "当${it.trigger}时会${it.behavior}"
        }
        if (quirks.isNotBlank()) proseParts.add("小习惯：$quirks")

        if (proseParts.isNotEmpty()) {
            appendLine(proseParts.joinToString("。") + "。")
            appendLine()
        }

        // 4. 说话方式
        val styleLine = buildStyleLine(role, config)
        if (styleLine.isNotBlank()) {
            appendLine(styleLine)
            appendLine()
        }

        // 5. 情绪边界
        val emotionBoundaries = buildEmotionBoundaries(config)
        if (emotionBoundaries.isNotBlank()) {
            appendLine("情绪边界：$emotionBoundaries")
            appendLine()
        }
    }

    private fun buildStyleLine(role: BotRole, config: RolePersonalityConfig?): String {
        val styleDesc = describeSpeakingStyle(role.personality.speakingStyle)
        val toneKw = config?.toneKeywords?.takeIf { it.isNotEmpty() }?.joinToString("、")
        val fillers = role.personality.speechPatterns?.fillers
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString("、")
        val emojiDesc = role.personality.speechPatterns?.emojiUsage?.let { describeEmojiUsage(it) }
        val emojiDisabled = config?.useEmoji == false

        val parts = mutableListOf<String>()
        parts.add(styleDesc.trim().trimEnd('。', '，'))
        if (toneKw != null) parts.add("常用语气词如「$toneKw」")
        if (fillers != null) parts.add("口头禅是「$fillers」")
        if (emojiDesc != null && !emojiDisabled) parts.add(emojiDesc)
        if (emojiDisabled) parts.add("全程用纯文字，不要使用 emoji")

        return if (parts.isEmpty()) ""
        else "说话方式：${parts.joinToString("；")}。"
    }

    private fun buildEmotionBoundaries(config: RolePersonalityConfig?): String {
        if (config == null) return ""
        val parts = mutableListOf<String>()
        if (config.canExpressAnger) parts.add("可以表达不满，但不要无礼攻击")
        else parts.add("不表达愤怒，始终保持温和")
        if (config.canExpressSadness) parts.add("可以表达低落情绪，不强装开心")
        if (config.canExpressVulnerability) parts.add("可以适度撒娇")
        return parts.joinToString("；")
    }

    private fun describeSpeakingStyle(style: SpeakingStyle): String = when (style) {
        SpeakingStyle.FORMAL -> "正式、礼貌，少用口语化调侃"
        SpeakingStyle.CASUAL -> "轻松、随意，像日常聊天"
        SpeakingStyle.FRIENDLY -> "友好、亲切，有温度但不过度亲昵"
        SpeakingStyle.PROFESSIONAL -> "专业、清晰、严谨，减少闲聊"
    }

    private fun describeEmojiUsage(usage: EmojiUsage): String = when (usage) {
        EmojiUsage.NONE -> "不使用 emoji"
        EmojiUsage.MINIMAL -> "极少使用 emoji"
        EmojiUsage.MODERATE -> "适度使用 emoji"
        EmojiUsage.FREQUENT -> "可以频繁使用 emoji"
    }
}
