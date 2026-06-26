package com.example.chat.core.agent.prompt

import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.personality.TraitDescriptor
import com.example.chat.core.personality.model.EmojiUsage
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.SpeakingStyle

/**
 * 把角色 + 性格压缩为一段可注入 system prompt 的连贯散文。
 *
 * 设计目标：
 * 1. 让 LLM 把角色"读成一个人"，而非"读成一份档案"
 * 2. 用连贯句式替代条目列表，避免被当成执行清单
 *
 * 范围：只渲染**静态人设**（身份 / 背景 / 性格 / 说话方式 / 情绪边界）。
 * 当轮 Bot 情绪 + 行为参数走 [com.example.chat.core.emotion.behavior.BehaviorExecutionEngine.buildBehaviorPrompt]，
 * 由 [SystemPromptAssembler] 的 Layer 4 单独拼装，**不在本类作用域内**。
 *
 * 仅服务新 [com.example.chat.core.agent.react.ReactRunner] 路径。
 *
 * P1 优化：渲染结果缓存（key = role.id + config.hashCode），避免主循环每轮重复
 * buildString 拼接。最大缓存 32 条，accessOrder 真 LRU，超限淘汰最久未用条目。
 */
class PersonaProseRenderer {

    /**
     * 渲染结果缓存（真 LRU，accessOrder=true）。
     * - key: "${role.id}_${config?.hashCode() ?: 0}"
     * - value: 已渲染的散文
     *
     * 注意：RolePersonalityConfig 是 data class, hashCode 稳定,
     * 适合做缓存键。角色 ID + config hashCode 唯一标识一次渲染结果。
     *
     * 线程安全：所有访问在 synchronized(cache) 内完成。
     */
    private val cache = object : LinkedHashMap<String, String>(
        16, 0.75f, /* accessOrder = */ true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
            return size > CACHE_MAX_SIZE
        }
    }

    /**
     * 渲染角色身份 + 性格的完整段。
     *
     * 数据来源（按优先级）：
     * 1. 身份 / 描述：`role.name` + `role.description`（用户填的"基本信息"）
     * 2. 背景故事：`role.personality.background.history`（来自 `RolePersonalityConfig.toPersonality()`）
     * 3. promptTemplate：仅当 personality.background 缺失时显示（兼容老数据：老 promptTemplate
     *    是一整段含【你是谁】+背景+性格的完整模板，迁移期保留它避免老角色回退）
     * 4. 性格 / 说话方式 / 情绪边界：从 `role.personality` 散文化渲染
     *
     * @param role 角色
     * @param config 用户配置的人格（可空，缺失时回退到 role.personality）
     */
    fun render(
        role: BotRole,
        config: RolePersonalityConfig?
    ): String {
        val cacheKey = "${role.id}_${config?.hashCode() ?: 0}"
        synchronized(cache) {
            cache[cacheKey]?.let { return it }
        }

        val result = buildString(capacity = 4096) {
            // 1. 身份
            appendLine("# 你是谁")
            appendLine("你叫 ${role.name}。")
            if (role.description.isNotBlank()) {
                appendLine()
                appendLine(role.description.trim())
            }
            appendLine()

            // 2. 背景故事：优先用 personality.background.history（新数据走这里），
            //    promptTemplate 仅作为老数据回退（新数据下 promptTemplate 就是 background 自身，避免重复）
            val background = role.personality.background?.history.orEmpty()
            if (background.isNotBlank()) {
                appendLine(background.trim())
                appendLine()
            } else if (role.promptTemplate.isNotBlank()) {
                // 老数据：promptTemplate 是完整模板（【你是谁】+名字+background+性格+...），
                // 这里把整段透传，避免老角色信息丢失
                appendLine()
                appendLine(role.promptTemplate.trim())
                appendLine()
            }

            // 3. 性格散文
            val traits = role.personality.traits.joinToString("、") { TraitDescriptor.describe(it) }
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

        // 真 LRU：LinkedHashMap(accessOrder=true) + removeEldestEntry 自动淘汰最久未用条目
        synchronized(cache) {
            cache[cacheKey] = result
        }
        return result
    }

    companion object {
        /** 渲染结果缓存最大条目数 */
        private const val CACHE_MAX_SIZE = 32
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
