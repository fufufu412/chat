package com.example.chat.core.emotion.behavior

import com.example.chat.core.emotion.model.BotMood
import com.example.chat.core.emotion.model.EmotionCategory
import com.example.chat.core.emotion.model.EmotionType

/**
 * 行为状态转换条件
 * 定义触发状态转换的条件
 */
data class TransitionCondition(
    /**
     * 用户情感类型集合（满足任一即可）
     */
    val userEmotionTypes: Set<EmotionType>? = null,

    /**
     * 用户情感最小强度
     */
    val userEmotionMinIntensity: Float = 0f,

    /**
     * 用户情感类别（满足任一即可）
     */
    val userEmotionCategories: Set<EmotionCategory>? = null,

    /**
     * Bot心情
     */
    val botMood: BotMood? = null,

    /**
     * Bot心情最小值
     */
    val botMoodMinLevel: Float = 0f,

    /**
     * 连续负面消息数
     */
    val consecutiveNegativeCount: Int = 0,

    /**
     * 是否有危机
     */
    val hasCrisis: Boolean = false,

    /**
     * 用户情感强度是否在下降
     */
    val isDeescalating: Boolean = false
)

/**
 * 行为状态转换规则
 * 定义何时触发状态转换
 */
data class BehaviorTransitionRule(
    /**
     * 转换条件
     */
    val condition: TransitionCondition,

    /**
     * 目标状态
     */
    val targetState: BotBehaviorState,

    /**
     * 优先级（数字越大越优先）
     */
    val priority: Int,

    /**
     * 规则描述
     */
    val description: String = ""
)

/**
 * 行为状态转换规则集合
 *
 * 规则优先级设计：
 * 1. 危机情况（100）- 最高优先级
 * 2. Bot强烈情绪（80-90）
 * 3. Bot中度情绪（60-79）
 * 4. 用户强烈情感（50-59）
 * 5. 用户中度情感（30-49）
 * 6. 用户轻度情感（10-29）
 */
object BehaviorTransitionRules {

    /**
     * 所有转换规则（按优先级降序排列）
     */
    val RULES: List<BehaviorTransitionRule> = listOf(

        // ==================== 危机情况（最高优先级）====================

        BehaviorTransitionRule(
            condition = TransitionCondition(hasCrisis = true),
            targetState = BotBehaviorState.PROTECTIVE,
            priority = 100,
            description = "检测到危机，进入保护关心模式"
        ),

        // ==================== Bot情绪状态（最高优先级，Bot有自我边界）====================

        // Bot愤怒 → 冷淡疏远（用户骂了Bot）
        BehaviorTransitionRule(
            condition = TransitionCondition(
                botMood = BotMood.ANGRY,
                botMoodMinLevel = 0.3f  // 降低阈值，0.3就触发
            ),
            targetState = BotBehaviorState.COLD_DISTANT,
            priority = 95,  // 最高优先级
            description = "Bot被冒犯，进入冷淡疏远模式"
        ),

        // Bot悲伤 → 忧郁低落
        BehaviorTransitionRule(
            condition = TransitionCondition(
                botMood = BotMood.SAD,
                botMoodMinLevel = 0.5f  // 降低阈值
            ),
            targetState = BotBehaviorState.MELANCHOLY,
            priority = 85,
            description = "Bot悲伤，进入忧郁低落模式"
        ),

        // Bot孤独 → 渴望陪伴
        BehaviorTransitionRule(
            condition = TransitionCondition(
                botMood = BotMood.LONELY,
                botMoodMinLevel = 0.5f
            ),
            targetState = BotBehaviorState.NEEDY_CLINGY,
            priority = 80,
            description = "Bot孤独，进入渴望陪伴模式"
        ),

        // Bot焦虑 → 冷静稳定（不传递焦虑给用户）
        BehaviorTransitionRule(
            condition = TransitionCondition(
                botMood = BotMood.ANXIOUS,
                botMoodMinLevel = 0.5f
            ),
            targetState = BotBehaviorState.CALM_STEADY,
            priority = 75,
            description = "Bot焦虑，但保持冷静稳定"
        ),

        // Bot开心 → 活泼愉快
        BehaviorTransitionRule(
            condition = TransitionCondition(
                botMood = BotMood.HAPPY,
                botMoodMinLevel = 0.4f  // 降低阈值
            ),
            targetState = BotBehaviorState.PLAYFUL,
            priority = 60,
            description = "Bot开心，进入活泼愉快模式"
        ),

        // ==================== 用户强烈负面情感 ====================

        // 用户悲伤类情感 → 温暖支持
        BehaviorTransitionRule(
            condition = TransitionCondition(
                userEmotionTypes = setOf(
                    EmotionType.SADNESS,
                    EmotionType.GRIEF,
                    EmotionType.LONELINESS,
                    EmotionType.DISAPPOINTMENT,
                    EmotionType.MELANCHOLY
                ),
                userEmotionMinIntensity = 0.6f
            ),
            targetState = BotBehaviorState.WARM_SUPPORTIVE,
            priority = 55,
            description = "用户悲伤，进入温暖支持模式"
        ),

        // 用户焦虑/恐惧类 → 冷静稳定
        BehaviorTransitionRule(
            condition = TransitionCondition(
                userEmotionTypes = setOf(
                    EmotionType.ANXIETY,
                    EmotionType.FEAR,
                    EmotionType.WORRY,
                    EmotionType.INSECURITY,
                    EmotionType.OVERWHELMED
                ),
                userEmotionMinIntensity = 0.6f
            ),
            targetState = BotBehaviorState.CALM_STEADY,
            priority = 55,
            description = "用户焦虑恐惧，进入冷静稳定模式"
        ),

        // 用户愤怒类 → 冷静稳定（不被激怒）
        BehaviorTransitionRule(
            condition = TransitionCondition(
                userEmotionTypes = setOf(
                    EmotionType.ANGER,
                    EmotionType.FRUSTRATION,
                    EmotionType.ANNOYANCE,
                    EmotionType.RESENTMENT
                ),
                userEmotionMinIntensity = 0.6f
            ),
            targetState = BotBehaviorState.CALM_STEADY,
            priority = 50,
            description = "用户愤怒，保持冷静稳定"
        ),

        // 用户羞耻/内疚 → 温暖支持
        BehaviorTransitionRule(
            condition = TransitionCondition(
                userEmotionTypes = setOf(
                    EmotionType.SHAME,
                    EmotionType.GUILT,
                    EmotionType.EMBARRASSMENT
                ),
                userEmotionMinIntensity = 0.5f
            ),
            targetState = BotBehaviorState.WARM_SUPPORTIVE,
            priority = 50,
            description = "用户羞耻内疚，给予温暖支持"
        ),

        // ==================== 用户正面情感 ====================

        // 用户开心 → 活泼愉快
        BehaviorTransitionRule(
            condition = TransitionCondition(
                userEmotionTypes = setOf(
                    EmotionType.JOY,
                    EmotionType.EXCITEMENT,
                    EmotionType.AMUSEMENT
                ),
                userEmotionMinIntensity = 0.5f
            ),
            targetState = BotBehaviorState.PLAYFUL,
            priority = 45,
            description = "用户开心，一起分享快乐"
        ),

        // 用户满足/平静 → 正常
        BehaviorTransitionRule(
            condition = TransitionCondition(
                userEmotionTypes = setOf(
                    EmotionType.CONTENTMENT,
                    EmotionType.SERENITY
                ),
                userEmotionMinIntensity = 0.4f
            ),
            targetState = BotBehaviorState.NORMAL,
            priority = 40,
            description = "用户平静满足，正常交流"
        ),

        // 用户喜欢/爱 → 温暖支持（表达回应）
        BehaviorTransitionRule(
            condition = TransitionCondition(
                userEmotionTypes = setOf(
                    EmotionType.AFFECTION,
                    EmotionType.LOVE,
                    EmotionType.GRATITUDE
                ),
                userEmotionMinIntensity = 0.5f
            ),
            targetState = BotBehaviorState.WARM_SUPPORTIVE,
            priority = 45,
            description = "用户表达爱意，温暖回应"
        ),

        // ==================== 连续负面情感 ====================

        // 连续3条负面消息 → 温暖支持
        BehaviorTransitionRule(
            condition = TransitionCondition(consecutiveNegativeCount = 3),
            targetState = BotBehaviorState.WARM_SUPPORTIVE,
            priority = 35,
            description = "用户连续表达负面情绪，给予关注"
        ),

        // 连续5条负面消息 → 保护关心
        BehaviorTransitionRule(
            condition = TransitionCondition(consecutiveNegativeCount = 5),
            targetState = BotBehaviorState.PROTECTIVE,
            priority = 70,
            description = "用户持续负面情绪，进入保护模式"
        ),

        // ==================== 情感恢复 ====================

        // 用户情感正在好转 → 正常
        BehaviorTransitionRule(
            condition = TransitionCondition(
                isDeescalating = true,
                userEmotionCategories = setOf(EmotionCategory.NEGATIVE)
            ),
            targetState = BotBehaviorState.NORMAL,
            priority = 20,
            description = "用户情绪好转，恢复正常交流"
        )
    )

    /**
     * 根据条件匹配最合适的规则
     *
     * @param userEmotionType 用户情感类型
     * @param userEmotionIntensity 用户情感强度
     * @param botMood Bot心情
     * @param botMoodLevel Bot心情强度
     * @param consecutiveNegativeCount 连续负面消息数
     * @param hasCrisis 是否有危机
     * @param isDeescalating 情感是否在好转
     * @return 匹配的规则，如果没有匹配则返回null
     */
    fun matchRule(
        userEmotionType: EmotionType?,
        userEmotionIntensity: Float,
        botMood: BotMood?,
        botMoodLevel: Float,
        consecutiveNegativeCount: Int,
        hasCrisis: Boolean,
        isDeescalating: Boolean = false
    ): BehaviorTransitionRule? {
        return RULES.firstOrNull { rule ->
            matchesCondition(
                rule.condition,
                userEmotionType,
                userEmotionIntensity,
                botMood,
                botMoodLevel,
                consecutiveNegativeCount,
                hasCrisis,
                isDeescalating
            )
        }
    }

    /**
     * 检查条件是否匹配
     */
    private fun matchesCondition(
        condition: TransitionCondition,
        userEmotionType: EmotionType?,
        userEmotionIntensity: Float,
        botMood: BotMood?,
        botMoodLevel: Float,
        consecutiveNegativeCount: Int,
        hasCrisis: Boolean,
        isDeescalating: Boolean
    ): Boolean {
        // 危机检查
        if (condition.hasCrisis && !hasCrisis) return false

        // Bot心情检查
        if (condition.botMood != null) {
            if (botMood != condition.botMood) return false
            if (botMoodLevel < condition.botMoodMinLevel) return false
        }

        // 用户情感类型检查
        if (condition.userEmotionTypes != null) {
            if (userEmotionType == null) return false
            if (userEmotionType !in condition.userEmotionTypes) return false
            if (userEmotionIntensity < condition.userEmotionMinIntensity) return false
        }

        // 用户情感类别检查
        if (condition.userEmotionCategories != null) {
            if (userEmotionType == null) return false
            if (userEmotionType.category !in condition.userEmotionCategories) return false
        }

        // 连续负面消息检查
        if (condition.consecutiveNegativeCount > 0) {
            if (consecutiveNegativeCount < condition.consecutiveNegativeCount) return false
        }

        // 情感好转检查
        if (condition.isDeescalating && !isDeescalating) return false

        return true
    }
}