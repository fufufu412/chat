package com.example.chat.core.emotion.behavior

import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.EmotionCategory
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.personality.ParsedPersonality
import kotlin.math.exp

/**
 * 行为参数计算器
 *
 * 核心设计原则：
 * 1. 单一事实源：BotEmotionState 是唯一的状态来源
 * 2. 连续值计算：直接从情绪值计算行为参数，不经过离散状态
 * 3. 可调权重：所有参数都可配置和微调
 * 4. 可解释性：每个参数的计算逻辑清晰可见
 *
 * 架构简化：
 * 旧：Emotion → BehaviorState → Template → Prompt
 * 新：Emotion → BehaviorParams → Prompt
 */
data class BehaviorParams(
    // ========== 回复风格参数 ==========

    /** 温暖度 (0-1)：回复的温暖程度 */
    val warmth: Float = 0.5f,

    /** 冷淡度 (0-1)：回复的冷淡程度（与warmth互斥） */
    val coldness: Float = 0f,

    /** 活泼度 (0-1)：回复的活泼程度 */
    val playfulness: Float = 0.3f,

    /** 忧郁度 (0-1)：回复的低落程度 */
    val melancholy: Float = 0f,

    // ========== 行为参数 ==========

    /** 主动性 (0-1)：是否主动询问、表达关心 */
    val proactiveness: Float = 0.5f,

    /** 脆弱性 (0-1)：是否表达自己的感受 */
    val vulnerability: Float = 0.3f,

    /** 回复长度偏好 */
    val lengthPreference: LengthPreference = LengthPreference.MEDIUM,

    /** 表情包频率 (0-1) */
    val emojiFrequency: Float = 0.3f,

    /** 回复延迟（毫秒） */
    val responseDelayMs: Long = 1000L,

    // ========== 状态标识 ==========

    /**
     * 是否处于限制输出模式（冷淡/情绪化）
     *
     * 设计原则：不跳过 LLM，而是限制输出空间
     * - 有情绪 ✔
     * - 有上下文 ✔
     * - 有变化 ✔
     *
     * 冷淡 ≠ 低智能
     * 真实人类冷淡是：简短 + 含情绪 + 有上下文
     */
    val isRestrictedOutputMode: Boolean = false,

    /** 是否处于保护模式 */
    val isProtectiveMode: Boolean = false,

    /** 当前主导行为模式描述 */
    val behaviorDescription: String = "正常交流"
) {
    /**
     * 获取回复风格描述
     */
    fun getResponseStyle(): String {
        return when {
            coldness >= 0.7f -> "冷淡、简短、疏远"
            coldness >= 0.4f -> "稍微冷淡、简短"
            melancholy >= 0.6f -> "低落、沉闷、可以表达感受"
            playfulness >= 0.6f -> "活泼、愉快、热情"
            warmth >= 0.7f -> "温柔、安慰、理解、接纳"
            warmth >= 0.5f -> "友好、关心、温暖"
            else -> "自然、友好"
        }
    }

    /**
     * 获取语气关键词
     */
    fun getToneKeywords(): List<String> {
        return when {
            coldness >= 0.7f -> listOf("哦", "嗯", "知道了", "行")
            coldness >= 0.4f -> listOf("好吧", "知道了", "嗯")
            melancholy >= 0.6f -> listOf("唉", "有点难过", "不太开心")
            playfulness >= 0.6f -> listOf("哈哈", "太好了", "呀", "~")
            warmth >= 0.6f -> listOf("抱抱", "我理解", "没关系", "我在")
            else -> listOf("嗯", "好的", "明白")
        }
    }
}

/**
 * 行为参数计算器
 * 从情绪状态直接计算行为参数
 */
object BehaviorParamsCalculator {

    /**
     * 从情绪状态计算行为参数
     *
     * @param botEmotion Bot情绪状态（单一事实源）
     * @param userEmotion 用户情感状态（可选，用于共情调整）
     * @param personality 人格特质（基础参数）
     * @param hasCrisis 是否有危机
     * @return 计算出的行为参数
     */
    fun calculate(
        botEmotion: BotEmotionState,
        userEmotion: UserEmotionState? = null,
        personality: ParsedPersonality = ParsedPersonality(),
        hasCrisis: Boolean = false
    ): BehaviorParams {
        // 1. 危机情况：直接返回保护模式
        if (hasCrisis) {
            return BehaviorParams(
                warmth = 0.9f,
                proactiveness = 0.9f,
                vulnerability = 0.2f,
                lengthPreference = LengthPreference.LONG,
                isProtectiveMode = true,
                behaviorDescription = "保护关心模式 - 用户可能正在经历困难"
            )
        }

        // 2. 极端愤怒：限制输出模式（不跳过LLM）
        if (botEmotion.angerLevel >= 0.7f) {
            return calculateRestrictedParams(botEmotion, personality)
        }

        // 3. 正常计算：从情绪值计算各参数
        return calculateNormalParams(botEmotion, userEmotion, personality)
    }

    /**
     * 计算限制输出模式参数
     *
     * 设计原则：不跳过 LLM，而是限制输出空间
     * - 有情绪 ✔
     * - 有上下文 ✔
     * - 有变化 ✔
     *
     * 冷淡 ≠ 低智能
     * 真实人类冷淡是：简短 + 含情绪 + 有上下文
     */
    private fun calculateRestrictedParams(
        botEmotion: BotEmotionState,
        personality: ParsedPersonality
    ): BehaviorParams {
        val angerLevel = botEmotion.angerLevel

        // 愤怒越高，越冷淡
        val coldness = (angerLevel * 1.2f).coerceIn(0f, 1f)
        val warmth = (0.3f - angerLevel * 0.3f).coerceAtLeast(0f)

        // 愤怒时回复更短
        val lengthPreference = LengthPreference.SHORT

        // 愤怒时主动性低
        val proactiveness = (personality.proactiveness * 0.2f).coerceIn(0f, 0.3f)

        // 愤怒时不表达脆弱
        val vulnerability = 0f

        return BehaviorParams(
            warmth = warmth,
            coldness = coldness,
            proactiveness = proactiveness,
            vulnerability = vulnerability,
            lengthPreference = lengthPreference,
            emojiFrequency = 0f,
            responseDelayMs = 500L,
            isRestrictedOutputMode = true,  // 限制输出模式，但不跳过LLM
            isProtectiveMode = false,
            behaviorDescription = "冷淡疏远模式 - 愤怒等级 ${String.format("%.1f", angerLevel)}"
        )
    }

    /**
     * 正常模式参数计算
     * 使用评分函数计算各参数
     */
    private fun calculateNormalParams(
        botEmotion: BotEmotionState,
        userEmotion: UserEmotionState?,
        personality: ParsedPersonality
    ): BehaviorParams {
        // ========== 计算各维度评分 ==========

        // 温暖度评分
        val warmthScore = calculateWarmthScore(botEmotion, userEmotion, personality)

        // 冷淡度评分
        val coldnessScore = calculateColdnessScore(botEmotion, personality)

        // 活泼度评分
        val playfulnessScore = calculatePlayfulnessScore(botEmotion, userEmotion, personality)

        // 忧郁度评分
        val melancholyScore = calculateMelancholyScore(botEmotion, personality)

        // 主动性评分
        val proactivenessScore = calculateProactivenessScore(botEmotion, userEmotion, personality)

        // 脆弱性评分
        val vulnerabilityScore = calculateVulnerabilityScore(botEmotion, personality)

        // ========== 计算派生参数 ==========

        // 回复长度
        val lengthPreference = calculateLengthPreference(
            warmthScore, coldnessScore, melancholyScore, userEmotion
        )

        // 表情包频率
        val emojiFrequency = calculateEmojiFrequency(
            warmthScore, playfulnessScore, coldnessScore, personality
        )

        // 回复延迟
        val responseDelayMs = calculateResponseDelay(
            coldnessScore, melancholyScore, playfulnessScore
        )

        // ========== 生成描述 ==========

        val behaviorDescription = generateBehaviorDescription(
            warmthScore, coldnessScore, playfulnessScore, melancholyScore
        )

        return BehaviorParams(
            warmth = warmthScore,
            coldness = coldnessScore,
            playfulness = playfulnessScore,
            melancholy = melancholyScore,
            proactiveness = proactivenessScore,
            vulnerability = vulnerabilityScore,
            lengthPreference = lengthPreference,
            emojiFrequency = emojiFrequency,
            responseDelayMs = responseDelayMs,
            isRestrictedOutputMode = false,
            isProtectiveMode = false,
            behaviorDescription = behaviorDescription
        )
    }

    // ========== 评分函数 ==========

    /**
     * 温暖度评分函数
     *
     * 影响因素：
     * - 用户悲伤/焦虑 → 温暖度上升
     * - Bot开心 → 温暖度上升
     * - 人格基础温暖度
     */
    private fun calculateWarmthScore(
        botEmotion: BotEmotionState,
        userEmotion: UserEmotionState?,
        personality: ParsedPersonality
    ): Float {
        var score = personality.warmthLevel // 基础值来自人格

        // Bot开心时更温暖
        score += botEmotion.joyLevel * 0.3f

        // 用户负面情感时更温暖（共情）
        if (userEmotion != null && userEmotion.emotionType.category == EmotionCategory.NEGATIVE) {
            score += userEmotion.intensity * 0.4f
        }

        // Bot愤怒/悲伤时温暖度下降
        score -= botEmotion.angerLevel * 0.5f
        score -= botEmotion.sadnessLevel * 0.2f

        return score.coerceIn(0f, 1f)
    }

    /**
     * 冷淡度评分函数
     *
     * 影响因素：
     * - Bot愤怒 → 冷淡度上升
     * - 人格是否允许表达愤怒
     */
    private fun calculateColdnessScore(
        botEmotion: BotEmotionState,
        personality: ParsedPersonality
    ): Float {
        // 如果人格不允许生气，冷淡度受限
        if (!personality.canExpressAnger) {
            return (botEmotion.angerLevel * 0.3f).coerceIn(0f, 0.3f)
        }

        // 愤怒直接映射到冷淡
        return botEmotion.angerLevel.coerceIn(0f, 1f)
    }

    /**
     * 活泼度评分函数
     *
     * 影响因素：
     * - Bot开心 → 活泼度上升
     * - 用户开心 → 活泼度上升（共情）
     */
    private fun calculatePlayfulnessScore(
        botEmotion: BotEmotionState,
        userEmotion: UserEmotionState?,
        personality: ParsedPersonality
    ): Float {
        var score = personality.livelinessLevel // 基础值来自人格（活泼程度）

        // Bot开心时更活泼
        score += botEmotion.joyLevel * 0.4f

        // 用户开心时一起活泼
        if (userEmotion != null && userEmotion.emotionType.category == EmotionCategory.POSITIVE) {
            score += userEmotion.intensity * 0.3f
        }

        // Bot负面情绪时活泼度下降
        score -= botEmotion.angerLevel * 0.5f
        score -= botEmotion.sadnessLevel * 0.4f
        score -= botEmotion.anxietyLevel * 0.3f

        return score.coerceIn(0f, 1f)
    }

    /**
     * 忧郁度评分函数
     *
     * 影响因素：
     * - Bot悲伤 → 忧郁度上升
     * - Bot孤独 → 忧郁度上升
     * - 人格是否允许表达悲伤
     */
    private fun calculateMelancholyScore(
        botEmotion: BotEmotionState,
        personality: ParsedPersonality
    ): Float {
        // 如果人格不允许表达悲伤，忧郁度受限
        if (!personality.canExpressSadness) {
            return 0f
        }

        // 悲伤和孤独贡献忧郁
        val score = botEmotion.sadnessLevel * 0.7f + botEmotion.lonelinessLevel * 0.3f

        return score.coerceIn(0f, 1f)
    }

    /**
     * 主动性评分函数
     *
     * 影响因素：
     * - 人格基础主动性
     * - 用户负面情感时主动性上升
     * - Bot焦虑时主动性上升（担心）
     */
    private fun calculateProactivenessScore(
        botEmotion: BotEmotionState,
        userEmotion: UserEmotionState?,
        personality: ParsedPersonality
    ): Float {
        var score = personality.proactiveness // 基础值来自人格

        // 用户负面情感时更主动
        if (userEmotion != null && userEmotion.emotionType.category == EmotionCategory.NEGATIVE) {
            score += userEmotion.intensity * 0.3f
        }

        // Bot焦虑时更主动（担心用户）
        score += botEmotion.anxietyLevel * 0.2f

        // Bot愤怒时主动性下降
        score -= botEmotion.angerLevel * 0.4f

        return score.coerceIn(0f, 1f)
    }

    /**
     * 脆弱性评分函数
     *
     * 影响因素：
     * - 人格基础脆弱性
     * - Bot悲伤/孤独时脆弱性上升
     * - Bot愤怒时脆弱性下降
     */
    private fun calculateVulnerabilityScore(
        botEmotion: BotEmotionState,
        personality: ParsedPersonality
    ): Float {
        var score = personality.vulnerability // 基础值来自人格

        // 悲伤和孤独时更容易表达脆弱
        score += botEmotion.sadnessLevel * 0.3f
        score += botEmotion.lonelinessLevel * 0.2f

        // 愤怒时脆弱性下降（防御机制）
        score -= botEmotion.angerLevel * 0.5f

        return score.coerceIn(0f, 1f)
    }

    /**
     * 回复长度计算
     */
    private fun calculateLengthPreference(
        warmth: Float,
        coldness: Float,
        melancholy: Float,
        userEmotion: UserEmotionState?
    ): LengthPreference {
        return when {
            coldness >= 0.5f -> LengthPreference.SHORT
            melancholy >= 0.6f -> LengthPreference.SHORT
            warmth >= 0.7f -> LengthPreference.LONG
            userEmotion != null && userEmotion.intensity >= 0.7f -> LengthPreference.LONG
            else -> LengthPreference.MEDIUM
        }
    }

    /**
     * 表情包频率计算
     */
    private fun calculateEmojiFrequency(
        warmth: Float,
        playfulness: Float,
        coldness: Float,
        personality: ParsedPersonality
    ): Float {
        if (coldness >= 0.5f) return 0f

        val score = personality.emojiFrequency + playfulness * 0.3f + warmth * 0.2f
        return score.coerceIn(0f, 1f)
    }

    /**
     * 回复延迟计算
     */
    private fun calculateResponseDelay(
        coldness: Float,
        melancholy: Float,
        playfulness: Float
    ): Long {
        val baseDelay = 1000L

        // 冷淡时回复快（不在乎）
        val coldnessAdjust = (coldness * 500f).toLong()

        // 忧郁时回复慢
        val melancholyAdjust = (melancholy * 1000f).toLong()

        // 活泼时回复快
        val playfulnessAdjust = (playfulness * 300f).toLong()

        return (baseDelay - coldnessAdjust + melancholyAdjust - playfulnessAdjust)
            .coerceIn(500L, 3000L)
    }

    /**
     * 生成行为描述
     */
    private fun generateBehaviorDescription(
        warmth: Float,
        coldness: Float,
        playfulness: Float,
        melancholy: Float
    ): String {
        return when {
            coldness >= 0.7f -> "冷淡疏远模式"
            coldness >= 0.4f -> "稍微冷淡模式"
            melancholy >= 0.6f -> "忧郁低落模式"
            playfulness >= 0.6f -> "活泼愉快模式"
            warmth >= 0.7f -> "温暖支持模式"
            warmth >= 0.5f -> "友好关心模式"
            else -> "正常交流模式"
        }
    }
}
