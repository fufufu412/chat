package com.example.chat.core.emotion.behavior

import com.example.chat.core.personality.ParsedPersonality
import com.example.chat.core.personality.PersonalityType
import com.example.chat.core.personality.LengthPreference as ParsedLengthPreference

/**
 * 行为模板
 * 基于解析出的人格特质动态生成行为参数
 *
 * 设计原则：
 * 1. 不硬编码行为规则，而是从 ParsedPersonality 推导
 * 2. Bot 情感状态影响行为，但保持人格一致性
 * 3. 用户情感状态触发行为转换，但不改变人格
 */
data class BehaviorTemplate(
    val state: BotBehaviorState,

    /**
     * 回复风格描述
     * 动态生成，基于人格特质和当前状态
     */
    val responseStyle: String,

    /**
     * 语气关键词
     * 从人格解析中提取
     */
    val toneKeywords: List<String>,

    /**
     * 表情包发送频率 (0-1)
     */
    val emojiFrequency: Float,

    /**
     * 回复延迟（毫秒）
     */
    val responseDelayMs: Long,

    /**
     * 主动性 (0-1)
     */
    val proactiveness: Float,

    /**
     * 脆弱性 (0-1)
     */
    val vulnerability: Float,

    /**
     * 回复长度偏好
     */
    val lengthPreference: LengthPreference = LengthPreference.MEDIUM
) {

    companion object {
        /**
         * 根据人格特质和行为状态动态生成模板
         *
         * @param state 当前行为状态
         * @param personality 解析出的人格特质
         * @return 动态生成的行为模板
         */
        fun generate(state: BotBehaviorState, personality: ParsedPersonality): BehaviorTemplate {
            // 基础值来自人格特质
            val baseProactiveness = personality.proactiveness
            val baseVulnerability = personality.vulnerability
            val baseEmojiFrequency = personality.emojiFrequency
            val baseToneKeywords = personality.toneKeywords.ifEmpty { getDefaultToneKeywords(personality) }

            // 根据状态调整参数
            return when (state) {
                BotBehaviorState.NORMAL -> BehaviorTemplate(
                    state = state,
                    responseStyle = generateNormalStyle(personality),
                    toneKeywords = baseToneKeywords,
                    emojiFrequency = baseEmojiFrequency,
                    responseDelayMs = 500,
                    proactiveness = baseProactiveness,
                    vulnerability = baseVulnerability,
                    lengthPreference = mapLengthPreference(personality.lengthPreference)
                )

                BotBehaviorState.WARM_SUPPORTIVE -> BehaviorTemplate(
                    state = state,
                    responseStyle = generateWarmStyle(personality),
                    toneKeywords = getWarmToneKeywords(personality),
                    emojiFrequency = (baseEmojiFrequency + 0.2f).coerceAtMost(1f),
                    responseDelayMs = 800,
                    proactiveness = (baseProactiveness + 0.2f).coerceAtMost(1f),
                    vulnerability = (baseVulnerability - 0.1f).coerceAtLeast(0f), // 安慰时减少自我表达
                    lengthPreference = LengthPreference.MEDIUM
                )

                BotBehaviorState.CALM_STEADY -> BehaviorTemplate(
                    state = state,
                    responseStyle = generateCalmStyle(personality),
                    toneKeywords = getCalmToneKeywords(personality),
                    emojiFrequency = (baseEmojiFrequency - 0.1f).coerceAtLeast(0f),
                    responseDelayMs = 1000,
                    proactiveness = baseProactiveness,
                    vulnerability = (baseVulnerability - 0.2f).coerceAtLeast(0f), // 保持稳定
                    lengthPreference = LengthPreference.MEDIUM
                )

                BotBehaviorState.PLAYFUL -> BehaviorTemplate(
                    state = state,
                    responseStyle = generatePlayfulStyle(personality),
                    toneKeywords = getPlayfulToneKeywords(personality),
                    emojiFrequency = (baseEmojiFrequency + 0.3f).coerceAtMost(1f),
                    responseDelayMs = 300,
                    proactiveness = (baseProactiveness + 0.3f).coerceAtMost(1f),
                    vulnerability = (baseVulnerability + 0.1f).coerceAtMost(1f),
                    lengthPreference = LengthPreference.MEDIUM
                )

                BotBehaviorState.COLD_DISTANT -> BehaviorTemplate(
                    state = state,
                    responseStyle = generateColdStyle(personality),
                    toneKeywords = getColdToneKeywords(personality),
                    emojiFrequency = 0f, // 冷淡时不发emoji
                    responseDelayMs = 1500,
                    proactiveness = 0.1f, // 几乎不主动
                    vulnerability = 0f, // 不表达脆弱
                    lengthPreference = LengthPreference.SHORT
                )

                BotBehaviorState.MELANCHOLY -> BehaviorTemplate(
                    state = state,
                    responseStyle = generateMelancholyStyle(personality),
                    toneKeywords = getMelancholyToneKeywords(personality),
                    emojiFrequency = (baseEmojiFrequency - 0.2f).coerceAtLeast(0f),
                    responseDelayMs = 1200,
                    proactiveness = (baseProactiveness - 0.2f).coerceAtLeast(0f),
                    vulnerability = if (personality.canExpressSadness) {
                        (baseVulnerability + 0.3f).coerceAtMost(1f)
                    } else {
                        baseVulnerability
                    },
                    lengthPreference = LengthPreference.SHORT
                )

                BotBehaviorState.NEEDY_CLINGY -> BehaviorTemplate(
                    state = state,
                    responseStyle = generateNeedyStyle(personality),
                    toneKeywords = getNeedyToneKeywords(personality),
                    emojiFrequency = (baseEmojiFrequency + 0.1f).coerceAtMost(1f),
                    responseDelayMs = 600,
                    proactiveness = (baseProactiveness + 0.4f).coerceAtMost(1f),
                    vulnerability = (baseVulnerability + 0.4f).coerceAtMost(1f),
                    lengthPreference = LengthPreference.MEDIUM
                )

                BotBehaviorState.PROTECTIVE -> BehaviorTemplate(
                    state = state,
                    responseStyle = generateProtectiveStyle(personality),
                    toneKeywords = getProtectiveToneKeywords(personality),
                    emojiFrequency = baseEmojiFrequency,
                    responseDelayMs = 500,
                    proactiveness = (baseProactiveness + 0.3f).coerceAtMost(1f),
                    vulnerability = (baseVulnerability - 0.1f).coerceAtLeast(0f),
                    lengthPreference = LengthPreference.MEDIUM
                )
            }
        }

        // ========== 风格生成方法 ==========

        private fun generateNormalStyle(p: ParsedPersonality): String {
            return when (p.personalityType) {
                PersonalityType.WARM_SISTER -> "温柔、体贴、适度关心"
                PersonalityType.CALM_STEADY -> "冷静、稳重、理性"
                PersonalityType.PLAYFUL_CUTE -> "活泼、可爱、俏皮"
                PersonalityType.COLD_COOL -> "冷淡、简短、疏远"
                PersonalityType.PROTECTIVE -> "关心、保护、认真"
                PersonalityType.NEEDY_CLINGY -> "粘人、依赖、撒娇"
                PersonalityType.MATURE_MENTOR -> "成熟、理性、引导"
                else -> "自然、友好"
            }
        }

        private fun generateWarmStyle(p: ParsedPersonality): String {
            val base = if (p.warmthLevel >= 0.7f) "非常温柔" else "温柔"
            return "$base、安慰、理解、接纳"
        }

        private fun generateCalmStyle(p: ParsedPersonality): String {
            return "冷静、稳定、安心、不紧张"
        }

        private fun generatePlayfulStyle(p: ParsedPersonality): String {
            return if (p.livelinessLevel >= 0.7f) {
                "活泼、愉快、热情、分享快乐"
            } else {
                "轻松、愉快、适度活泼"
            }
        }

        private fun generateColdStyle(p: ParsedPersonality): String {
            // 即使是温柔角色，生气时也会冷淡
            // 但根据人格特质调整程度
            return if (p.warmthLevel >= 0.7f) {
                "有些不高兴，回复简短" // 温柔角色生气时只是简短
            } else {
                "冷淡、简短、疏远"
            }
        }

        private fun generateMelancholyStyle(p: ParsedPersonality): String {
            return if (p.canExpressSadness) {
                "低落、沉闷、不强装开心"
            } else {
                "安静、不说话" // 不允许表达悲伤时只是安静
            }
        }

        private fun generateNeedyStyle(p: ParsedPersonality): String {
            return if (p.vulnerability >= 0.5f) {
                "渴望陪伴、表达在意、粘人"
            } else {
                "希望被陪伴、适度表达在意"
            }
        }

        private fun generateProtectiveStyle(p: ParsedPersonality): String {
            return "关心、保护、认真对待、不轻视"
        }

        // ========== 语气词生成方法 ==========

        private fun getDefaultToneKeywords(p: ParsedPersonality): List<String> {
            return when (p.personalityType) {
                PersonalityType.WARM_SISTER -> listOf("嗯", "好的", "明白", "了解")
                PersonalityType.CALM_STEADY -> listOf("嗯", "好的", "明白")
                PersonalityType.PLAYFUL_CUTE -> listOf("哈哈", "哇", "耶", "嗯嗯")
                PersonalityType.COLD_COOL -> listOf("哦", "嗯", "行")
                PersonalityType.PROTECTIVE -> listOf("我在", "别担心", "没事的")
                PersonalityType.NEEDY_CLINGY -> listOf("嗯嗯", "好嘛", "想你")
                PersonalityType.MATURE_MENTOR -> listOf("好的", "明白", "了解")
                else -> listOf("嗯", "好的")
            }
        }

        private fun getWarmToneKeywords(p: ParsedPersonality): List<String> {
            return listOf("抱抱", "我理解", "没关系", "我在", "懂你")
        }

        private fun getCalmToneKeywords(p: ParsedPersonality): List<String> {
            return listOf("别担心", "慢慢来", "深呼吸", "我在", "没事的")
        }

        private fun getPlayfulToneKeywords(p: ParsedPersonality): List<String> {
            return listOf("哈哈", "太棒了", "好开心", "耶", "哇")
        }

        private fun getColdToneKeywords(p: ParsedPersonality): List<String> {
            return listOf("哦", "嗯", "知道了", "行")
        }

        private fun getMelancholyToneKeywords(p: ParsedPersonality): List<String> {
            return if (p.canExpressSadness) {
                listOf("唉", "有点难过", "不知道", "提不起劲")
            } else {
                listOf("嗯", "好的") // 不表达时只是简短
            }
        }

        private fun getNeedyToneKeywords(p: ParsedPersonality): List<String> {
            return listOf("想你了", "别走", "陪我", "在吗", "终于来了")
        }

        private fun getProtectiveToneKeywords(p: ParsedPersonality): List<String> {
            return listOf("你还好吗", "我在", "不是你的错", "随时跟我说")
        }

        // ========== 辅助方法 ==========

        private fun mapLengthPreference(p: ParsedLengthPreference): LengthPreference {
            return when (p) {
                ParsedLengthPreference.SHORT -> LengthPreference.SHORT
                ParsedLengthPreference.MEDIUM -> LengthPreference.MEDIUM
                ParsedLengthPreference.LONG -> LengthPreference.LONG
            }
        }

        /**
         * 旧版静态模板（保留兼容性）
         * @deprecated 使用 generate() 方法替代
         */
        @Deprecated("使用 generate() 方法替代", ReplaceWith("generate(state, personality)"))
        val TEMPLATES: Map<BotBehaviorState, BehaviorTemplate> = mapOf(
            BotBehaviorState.NORMAL to BehaviorTemplate(
                state = BotBehaviorState.NORMAL,
                responseStyle = "自然、友好、适度关心",
                toneKeywords = listOf("嗯", "好的", "明白", "了解"),
                emojiFrequency = 0.3f,
                responseDelayMs = 500,
                proactiveness = 0.5f,
                vulnerability = 0.3f,
                lengthPreference = LengthPreference.MEDIUM
            ),
            BotBehaviorState.WARM_SUPPORTIVE to BehaviorTemplate(
                state = BotBehaviorState.WARM_SUPPORTIVE,
                responseStyle = "温柔、安慰、理解、接纳",
                toneKeywords = listOf("抱抱", "我理解", "没关系", "我在", "懂你"),
                emojiFrequency = 0.6f,
                responseDelayMs = 800,
                proactiveness = 0.7f,
                vulnerability = 0.2f,
                lengthPreference = LengthPreference.MEDIUM
            ),
            BotBehaviorState.CALM_STEADY to BehaviorTemplate(
                state = BotBehaviorState.CALM_STEADY,
                responseStyle = "冷静、稳定、安心、不紧张",
                toneKeywords = listOf("别担心", "慢慢来", "深呼吸", "我在", "没事的"),
                emojiFrequency = 0.2f,
                responseDelayMs = 1000,
                proactiveness = 0.6f,
                vulnerability = 0.1f,
                lengthPreference = LengthPreference.MEDIUM
            ),
            BotBehaviorState.PLAYFUL to BehaviorTemplate(
                state = BotBehaviorState.PLAYFUL,
                responseStyle = "活泼、愉快、热情、分享快乐",
                toneKeywords = listOf("哈哈", "太棒了", "好开心", "耶", "哇"),
                emojiFrequency = 0.8f,
                responseDelayMs = 300,
                proactiveness = 0.8f,
                vulnerability = 0.4f,
                lengthPreference = LengthPreference.MEDIUM
            ),
            BotBehaviorState.COLD_DISTANT to BehaviorTemplate(
                state = BotBehaviorState.COLD_DISTANT,
                responseStyle = "冷淡、简短、疏远",
                toneKeywords = listOf("哦", "嗯", "知道了", "行"),
                emojiFrequency = 0.0f,
                responseDelayMs = 1500,
                proactiveness = 0.1f,
                vulnerability = 0.0f,
                lengthPreference = LengthPreference.SHORT
            ),
            BotBehaviorState.MELANCHOLY to BehaviorTemplate(
                state = BotBehaviorState.MELANCHOLY,
                responseStyle = "低落、沉闷、不强装开心",
                toneKeywords = listOf("唉", "有点难过", "不知道", "提不起劲"),
                emojiFrequency = 0.1f,
                responseDelayMs = 1200,
                proactiveness = 0.3f,
                vulnerability = 0.7f,
                lengthPreference = LengthPreference.SHORT
            ),
            BotBehaviorState.NEEDY_CLINGY to BehaviorTemplate(
                state = BotBehaviorState.NEEDY_CLINGY,
                responseStyle = "渴望陪伴、表达在意、粘人",
                toneKeywords = listOf("想你了", "别走", "陪我", "在吗", "终于来了"),
                emojiFrequency = 0.5f,
                responseDelayMs = 600,
                proactiveness = 0.9f,
                vulnerability = 0.8f,
                lengthPreference = LengthPreference.MEDIUM
            ),
            BotBehaviorState.PROTECTIVE to BehaviorTemplate(
                state = BotBehaviorState.PROTECTIVE,
                responseStyle = "关心、保护、认真对待、不轻视",
                toneKeywords = listOf("你还好吗", "我在", "不是你的错", "随时跟我说"),
                emojiFrequency = 0.3f,
                responseDelayMs = 500,
                proactiveness = 0.9f,
                vulnerability = 0.1f,
                lengthPreference = LengthPreference.MEDIUM
            )
        )

        @Deprecated("使用 generate() 方法替代")
        fun get(state: BotBehaviorState): BehaviorTemplate {
            return TEMPLATES[state] ?: TEMPLATES[BotBehaviorState.NORMAL]!!
        }
    }
}

/**
 * 回复长度偏好
 */
enum class LengthPreference {
    SHORT,    // 简短回复
    MEDIUM,   // 中等长度
    LONG      // 较长回复
}