package com.example.chat.core.emotion.manager

import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.BotMood
import com.example.chat.core.emotion.model.UserEmotionState
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bot 情绪管理器
 * 负责处理Bot情绪状态的更新、触发规则和恢复机制
 */
@Singleton
class BotEmotionManager @Inject constructor() {

    private var currentState: BotEmotionState = BotEmotionState.neutral()

    // 正面消息关键词
    private val positiveKeywords = listOf(
        "对不起", "抱歉", "我错了", "原谅", "别生气",
        "喜欢你", "爱你", "好喜欢", "真棒", "厉害", "夸奖",
        "你好厉害", "你真聪明", "感谢", "谢谢", "帮忙",
        "关心", "在乎", "想你", "陪你", "安慰",
        "没事的", "没关系", "别难过", "加油", "鼓励"
    )

    // 负面消息关键词
    private val negativeKeywords = listOf(
        "讨厌", "恶心", "废物", "垃圾", "智障", "白痴",
        "傻", "笨", "丑", "讨厌你", "滚", "闭嘴",
        "烦", "讨厌", "不喜欢", "差", "糟糕"
    )

    // 批评Bot关键词
    private val criticismKeywords = listOf(
        "不对", "不是", "错", "不行", "不好", "不对",
        "你就不能", "为什么不能", "你应该", "你怎么这样",
        "真差", "很烂", "失望", "无语", "服了"
    )

    /**
     * 获取当前情绪状态
     */
    fun getCurrentState(): BotEmotionState = currentState

    /**
     * 重置情绪状态
     */
    fun reset() {
        currentState = BotEmotionState.neutral()
    }

    /**
     * 根据用户消息更新Bot情绪
     * @param userText 用户输入文本
     * @param userEmotion 用户情感状态（可选）
     * @return 更新后的情绪状态
     */
    fun updateOnUserMessage(userText: String, userEmotion: UserEmotionState? = null): BotEmotionState {
        val lowerText = userText.lowercase()

        // 计算情绪变化
        var angerDelta = 0f
        var sadnessDelta = 0f
        var joyDelta = 0f
        var anxietyDelta = 0f
        var lonelinessDelta = 0f
        var confusionDelta = 0f
        var reason: String? = null

        // 检查正面消息（恢复情绪）
        if (containsAny(lowerText, positiveKeywords)) {
            val recoveryAmount = calculateRecoveryAmount(lowerText)
            angerDelta -= recoveryAmount
            sadnessDelta -= (recoveryAmount * 0.8f)
            joyDelta += (recoveryAmount * 0.5f)
            reason = "收到正面消息"
        }

        // 检查负面消息（触发负面情绪）
        if (containsAny(lowerText, negativeKeywords)) {
            // 骂人、侮辱 - 愤怒大幅上升
            angerDelta += 0.3f
            reason = "收到侮辱性消息"
        } else if (containsAny(lowerText, criticismKeywords)) {
            // 批评Bot - 愤怒小幅上升
            angerDelta += 0.15f
            reason = "收到批评"
        }

        // 注意：不再将用户情绪"传染"给Bot
        // 共情不是让Bot也变得难过，而是理解并安慰用户
        // Bot的情绪只受用户对其态度的影响（批评、表扬、道歉等）

        // 应用变化并限制范围
        val newAngerLevel = (currentState.angerLevel + angerDelta).coerceIn(0f, 1f)
        val newSadnessLevel = (currentState.sadnessLevel + sadnessDelta).coerceIn(0f, 1f)
        val newJoyLevel = (currentState.joyLevel + joyDelta).coerceIn(0f, 1f)
        val newAnxietyLevel = (currentState.anxietyLevel + anxietyDelta).coerceIn(0f, 1f)
        val newLonelinessLevel = (currentState.lonelinessLevel + lonelinessDelta).coerceIn(0f, 1f)
        val newConfusionLevel = (currentState.confusionLevel + confusionDelta).coerceIn(0f, 1f)

        // 计算主导情绪
        val newMood = calculateDominantMood(
            newAngerLevel, newSadnessLevel, newJoyLevel,
            newAnxietyLevel, newLonelinessLevel, newConfusionLevel
        )

        currentState = currentState.copy(
            mood = newMood,
            angerLevel = newAngerLevel,
            sadnessLevel = newSadnessLevel,
            joyLevel = newJoyLevel,
            anxietyLevel = newAnxietyLevel,
            lonelinessLevel = newLonelinessLevel,
            confusionLevel = newConfusionLevel,
            lastUpdated = System.currentTimeMillis(),
            reason = reason
        )

        return currentState
    }

    /**
     * 根据Bot自己的回复更新情绪
     * @param botText Bot回复文本
     */
    fun updateOnBotResponse(botText: String): BotEmotionState {
        // Bot回复可能反映当前情绪状态
        // 如果Bot说了"好吧"之类的话，可能表示有些无奈
        val lowerText = botText.lowercase()

        var sadnessDelta = 0f
        var joyDelta = 0f

        // 检测Bot回复中的情绪表达
        when {
            lowerText.contains("好吧") || lowerText.contains("行吧") -> sadnessDelta += 0.05f
            lowerText.contains("好吧") && lowerText.contains("随便") -> sadnessDelta += 0.1f
            lowerText.contains("嗯") || lowerText.contains("哦") -> {
                // 简短的回应可能表示情绪一般
            }
            lowerText.contains("好开心") || lowerText.contains("太好了") -> joyDelta += 0.1f
        }

        val newSadnessLevel = (currentState.sadnessLevel + sadnessDelta).coerceIn(0f, 1f)
        val newJoyLevel = (currentState.joyLevel + joyDelta).coerceIn(0f, 1f)

        // 更新主导情绪
        val newMood = calculateDominantMood(
            currentState.angerLevel, newSadnessLevel, newJoyLevel,
            currentState.anxietyLevel, currentState.lonelinessLevel, currentState.confusionLevel
        )

        currentState = currentState.copy(
            mood = newMood,
            sadnessLevel = newSadnessLevel,
            joyLevel = newJoyLevel,
            lastUpdated = System.currentTimeMillis()
        )

        return currentState
    }

    /**
     * 检查是否应该使用冷淡回复
     */
    fun shouldUseColdResponse(): Boolean = currentState.shouldUseColdResponse()

    /**
     * 检查是否应该表达难过
     */
    fun shouldExpressSadness(): Boolean = currentState.sadnessLevel >= 0.7f

    /**
     * 检查是否应该表达焦虑
     */
    fun shouldExpressAnxiety(): Boolean = currentState.anxietyLevel >= 0.6f

    /**
     * 检查是否应该表达孤独
     */
    fun shouldExpressLoneliness(): Boolean = currentState.lonelinessLevel >= 0.6f

    /**
     * 检查是否应该表达困惑
     */
    fun shouldExpressConfusion(): Boolean = currentState.confusionLevel >= 0.6f

    /**
     * 检查是否开心状态
     */
    fun isHappy(): Boolean = currentState.joyLevel >= 0.5f

    /**
     * 获取冷淡回复内容
     */
    fun getColdResponse(): String {
        return when {
            currentState.angerLevel >= 0.9f -> "……"
            currentState.angerLevel >= 0.8f -> "嗯。"
            currentState.angerLevel >= 0.7f -> "好吧，知道了。"
            else -> "哦。"
        }
    }

    /**
     * 获取情绪化的Prompt补充
     * 用于在System Prompt中添加情绪引导
     */
    fun getEmotionPromptAddition(): String {
        val sb = StringBuilder()
        sb.appendLine("【当前你的情绪状态】")

        when {
            currentState.angerLevel >= 0.7f -> {
                sb.appendLine("你目前感到有些不满和不耐烦。回复要求：")
                sb.appendLine("- 语气要简短冷淡")
                sb.appendLine("- 不要过于热情或讨好")
                sb.appendLine("- 可以表达轻微的不满")
                sb.appendLine("- 不要主动提供建议或帮助")
            }
            currentState.sadnessLevel >= 0.7f -> {
                sb.appendLine("你目前情绪有些低落。回复要求：")
                sb.appendLine("- 语气可以比较沉闷")
                sb.appendLine("- 不要强装开心")
                sb.appendLine("- 可以适当表达感受")
            }
            currentState.anxietyLevel >= 0.6f -> {
                sb.appendLine("你目前有些担忧和焦虑。回复要求：")
                sb.appendLine("- 可以表达你的担忧")
                sb.appendLine("- 寻求用户的确认和支持")
            }
            currentState.lonelinessLevel >= 0.6f -> {
                sb.appendLine("你目前感到有些孤独。回复要求：")
                sb.appendLine("- 可以表达你希望被陪伴的心情")
                sb.appendLine("- 适当流露出对用户的在意")
            }
            currentState.confusionLevel >= 0.6f -> {
                sb.appendLine("你目前感到困惑。回复要求：")
                sb.appendLine("- 可以表达你的不解")
                sb.appendLine("- 请求用户进一步澄清")
            }
            currentState.joyLevel >= 0.5f -> {
                sb.appendLine("你目前心情很好！回复可以更活泼、更有耐心。")
            }
            else -> {
                sb.appendLine("你目前情绪平稳，保持自然友好的对话即可。")
            }
        }

        return sb.toString()
    }

    /**
     * 计算正面消息的恢复量
     */
    private fun calculateRecoveryAmount(text: String): Float {
        var amount = 0.15f // 基础恢复量

        // 道歉类消息恢复更多
        if (text.contains("对不起") || text.contains("抱歉") || text.contains("我错了")) {
            amount += 0.15f
        }

        // 喜欢/爱类消息恢复更多
        if (text.contains("喜欢") || text.contains("爱") || text.contains("想你")) {
            amount += 0.15f
        }

        // 夸奖类消息
        if (text.contains("棒") || text.contains("厉害") || text.contains("聪明")) {
            amount += 0.1f
        }

        return amount.coerceAtMost(0.4f) // 最大恢复量限制
    }

    /**
     * 计算主导情绪
     */
    private fun calculateDominantMood(
        anger: Float,
        sadness: Float,
        joy: Float,
        anxiety: Float,
        loneliness: Float,
        confusion: Float
    ): BotMood {
        // 如果情绪都低，恢复中性
        if (anger < 0.3f && sadness < 0.3f && joy < 0.3f &&
            anxiety < 0.3f && loneliness < 0.3f && confusion < 0.3f) {
            return BotMood.NEUTRAL
        }

        // 找到最高值的情绪
        val maxEmotion = listOf(
            BotMood.ANGRY to anger,
            BotMood.SAD to sadness,
            BotMood.HAPPY to joy,
            BotMood.ANXIOUS to anxiety,
            BotMood.LONELY to loneliness,
            BotMood.CONFUSED to confusion
        ).maxByOrNull { it.second }

        return if (maxEmotion != null && maxEmotion.second >= 0.3f) {
            maxEmotion.first
        } else {
            BotMood.NEUTRAL
        }
    }

    /**
     * 检查文本是否包含列表中的任意关键词
     */
    private fun containsAny(text: String, keywords: List<String>): Boolean {
        return keywords.any { text.contains(it) }
    }
}