package com.example.chat.core.emotion.manager

import android.util.Log
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.BotMood
import com.example.chat.core.emotion.model.EmotionCategory
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.personality.ParsedPersonality
import com.example.chat.core.personality.RolePersonalityConfig
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bot 情绪管理器
 * 负责处理Bot情绪状态的更新、触发规则和恢复机制
 *
 * 设计原则：
 * - 情绪会随时间自然消退（指数衰减）
 * - 不同情绪类型有不同的衰减速率
 * - 正面情绪消退较快，负面情绪消退较慢（更真实）
 */
@Singleton
class BotEmotionManager @Inject constructor(
    private val emotionHistory: BotEmotionHistory
) {

    companion object {
        private const val TAG = "BotEmotionManager"

        // ==================== 时间衰减参数 ====================
        // 衰减公式: level * exp(-decayRate * hours)
        // 或简化版: 每30分钟衰减一定比例

        // 衰减周期（毫秒）- 30分钟检查一次
        private const val DECAY_CHECK_INTERVAL_MS = 30 * 60 * 1000L

        // 不同情绪的时间衰减率（每小时衰减比例）
        // 愤怒消退最慢（用户需要主动安抚）
        private const val ANGER_DECAY_RATE = 0.1f    // 每小时衰减10%
        // 悲伤消退较慢
        private const val SADNESS_DECAY_RATE = 0.15f // 每小时衰减15%
        // 焦虑消退中等
        private const val ANXIETY_DECAY_RATE = 0.2f  // 每小时衰减20%
        // 孤独消退较快（用户来了就缓解）
        private const val LONELINESS_DECAY_RATE = 0.25f // 每小时衰减25%
        // 快乐消退最快（需要持续的正反馈）
        private const val JOY_DECAY_RATE = 0.3f      // 每小时衰减30%
        // 困惑消退中等
        private const val CONFUSION_DECAY_RATE = 0.2f // 每小时衰减20%

        // ==================== 对话轮次衰减参数 ====================
        // 用于快速互动场景（几分钟内完成"骂人→道歉→安抚"）
        // 每轮对话都会应用轻微衰减，比时间衰减更敏感

        // 轮次衰减率（每轮对话衰减比例）
        // 注意：这是"每轮"而不是"每小时"，所以值要小
        private const val TURN_DECAY_RATE_NEGATIVE = 0.05f  // 负面情绪每轮衰减5%
        private const val TURN_DECAY_RATE_POSITIVE = 0.08f  // 正面情绪每轮衰减8%（快乐消退更快）

        // 最小情绪阈值 - 低于此值直接归零
        private const val MIN_EMOTION_THRESHOLD = 0.05f
    }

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
    fun getCurrentState(): BotEmotionState {
        // 每次获取状态时先应用时间衰减
        applyTimeDecay()
        return currentState
    }

    /**
     * 重置情绪状态
     */
    fun reset() {
        currentState = BotEmotionState.neutral()
    }

    /**
     * 应用时间衰减
     * 情绪会随时间自然消退，避免"病态AI"
     *
     * 衰减公式: newLevel = level * exp(-decayRate * hours)
     * 简化实现: 每30分钟检查，按衰减率计算
     */
    private fun applyTimeDecay() {
        val now = System.currentTimeMillis()
        val lastUpdate = currentState.lastUpdated
        val hoursPassed = (now - lastUpdate) / (3600000f) // 转换为小时

        // 如果时间间隔太短，不衰减（避免频繁计算）
        if (hoursPassed < 0.5f) { // 小于30分钟
            return
        }

        // 记录衰减前的状态
        val beforeAnger = currentState.angerLevel
        val beforeSadness = currentState.sadnessLevel
        val beforeJoy = currentState.joyLevel

        // 应用衰减
        val newAnger = decayEmotion(currentState.angerLevel, hoursPassed, ANGER_DECAY_RATE)
        val newSadness = decayEmotion(currentState.sadnessLevel, hoursPassed, SADNESS_DECAY_RATE)
        val newJoy = decayEmotion(currentState.joyLevel, hoursPassed, JOY_DECAY_RATE)
        val newAnxiety = decayEmotion(currentState.anxietyLevel, hoursPassed, ANXIETY_DECAY_RATE)
        val newLoneliness = decayEmotion(currentState.lonelinessLevel, hoursPassed, LONELINESS_DECAY_RATE)
        val newConfusion = decayEmotion(currentState.confusionLevel, hoursPassed, CONFUSION_DECAY_RATE)

        // 计算新的主导情绪
        val newMood = calculateDominantMood(
            newAnger, newSadness, newJoy,
            newAnxiety, newLoneliness, newConfusion
        )

        // 更新状态
        currentState = currentState.copy(
            mood = newMood,
            angerLevel = newAnger,
            sadnessLevel = newSadness,
            joyLevel = newJoy,
            anxietyLevel = newAnxiety,
            lonelinessLevel = newLoneliness,
            confusionLevel = newConfusion,
            lastUpdated = now
        )

        // 记录显著衰减（用于调试）
        if (beforeAnger >= 0.3f && newAnger < 0.3f) {
            Log.d(TAG, "anger decayed from ${String.format("%.2f", beforeAnger)} to ${String.format("%.2f", newAnger)} after ${String.format("%.1f", hoursPassed)}h")
        }
        if (beforeSadness >= 0.3f && newSadness < 0.3f) {
            Log.d(TAG, "sadness decayed from ${String.format("%.2f", beforeSadness)} to ${String.format("%.2f", newSadness)} after ${String.format("%.1f", hoursPassed)}h")
        }
        if (beforeJoy >= 0.3f && newJoy < 0.3f) {
            Log.d(TAG, "joy decayed from ${String.format("%.2f", beforeJoy)} to ${String.format("%.2f", newJoy)} after ${String.format("%.1f", hoursPassed)}h")
        }
    }

    /**
     * 应用对话轮次衰减
     *
     * 设计目的：在快速互动场景中（几分钟内完成"骂人→道歉→安抚"），
     * 时间衰减几乎不起作用，需要轮次衰减来让情绪自然回落。
     *
     * 衰减率较小（5-8%每轮），避免情绪变化太快，
     * 但在连续多轮对话中会累积效果。
     */
    private fun applyTurnDecay() {
        // 负面情绪每轮衰减
        val newAnger = decayByTurn(currentState.angerLevel, TURN_DECAY_RATE_NEGATIVE)
        val newSadness = decayByTurn(currentState.sadnessLevel, TURN_DECAY_RATE_NEGATIVE)
        val newAnxiety = decayByTurn(currentState.anxietyLevel, TURN_DECAY_RATE_NEGATIVE)
        val newLoneliness = decayByTurn(currentState.lonelinessLevel, TURN_DECAY_RATE_NEGATIVE)
        val newConfusion = decayByTurn(currentState.confusionLevel, TURN_DECAY_RATE_NEGATIVE)

        // 正面情绪每轮衰减（快乐消退更快）
        val newJoy = decayByTurn(currentState.joyLevel, TURN_DECAY_RATE_POSITIVE)

        // 计算新的主导情绪
        val newMood = calculateDominantMood(
            newAnger, newSadness, newJoy,
            newAnxiety, newLoneliness, newConfusion
        )

        currentState = currentState.copy(
            mood = newMood,
            angerLevel = newAnger,
            sadnessLevel = newSadness,
            joyLevel = newJoy,
            anxietyLevel = newAnxiety,
            lonelinessLevel = newLoneliness,
            confusionLevel = newConfusion
        )

        Log.d(TAG, "Turn decay applied: anger=${String.format("%.2f", currentState.angerLevel)}→${String.format("%.2f", newAnger)}")
    }

    /**
     * 单轮对话衰减
     */
    private fun decayByTurn(level: Float, rate: Float): Float {
        if (level <= 0f) return 0f
        val newLevel = level * (1f - rate)
        return if (newLevel < MIN_EMOTION_THRESHOLD) 0f else newLevel
    }

    /**
     * 单个情绪衰减计算
     *
     * @param level 当前情绪等级
     * @param hoursPassed 经过的小时数
     * @param decayRate 衰减率（每小时衰减比例）
     * @return 衰减后的情绪等级
     */
    private fun decayEmotion(level: Float, hoursPassed: Float, decayRate: Float): Float {
        if (level <= 0f) return 0f

        // 指数衰减: level * exp(-decayRate * hours)
        // 简化实现: level * (1 - decayRate)^hours
        val decayFactor = Math.pow(1.0 - decayRate.toDouble(), hoursPassed.toDouble())
        val newLevel = level * decayFactor.toFloat()

        // 低于阈值直接归零
        return if (newLevel < MIN_EMOTION_THRESHOLD) 0f else newLevel
    }

    /**
     * 根据用户消息更新Bot情绪
     * @param userText 用户输入文本
     * @param userEmotion 用户情感状态（可选）
     * @return 更新后的情绪状态
     */
    fun updateOnUserMessage(
        userText: String,
        userEmotion: UserEmotionState? = null,
        personality: ParsedPersonality = ParsedPersonality()
    ): BotEmotionState {
        // 先应用时间衰减（如果超过30分钟）
        applyTimeDecay()

        // 如果时间衰减未触发（快速互动），应用轮次衰减
        // 这确保快速对话中情绪也会自然回落
        val now = System.currentTimeMillis()
        val hoursPassed = (now - currentState.lastUpdated) / 3600000f
        if (hoursPassed < 0.5f) {
            // 时间衰减未触发，应用轮次衰减
            applyTurnDecay()
        }

        val lowerText = userText.lowercase()

        // 计算情绪变化
        var angerDelta = 0f
        var sadnessDelta = 0f
        var joyDelta = 0f
        var anxietyDelta = 0f
        var lonelinessDelta = 0f
        var confusionDelta = 0f
        var reason: String? = null

        // ==================== 1. 用户对 Bot 的态度（原有逻辑）====================

        // 检查正面消息（恢复情绪）
        if (containsAny(lowerText, positiveKeywords)) {
            val recoveryAmount = calculateRecoveryAmount(lowerText)
            angerDelta -= recoveryAmount
            sadnessDelta -= (recoveryAmount * 0.8f)
            joyDelta += (recoveryAmount * 0.5f)
            reason = "收到正面消息"

            // 如果有未解决的负面事件，标记为已安抚
            if (currentState.angerLevel >= 0.3f || currentState.sadnessLevel >= 0.5f) {
                val resolved = emotionHistory.markResolved(userText)
                if (resolved) {
                    reason = "收到安抚，心结解开"
                }
            }
        }

        // 检查负面消息（触发负面情绪）
        if (containsAny(lowerText, negativeKeywords)) {
            // 骂人、侮辱 - 愤怒大幅上升（受性格调节）
            angerDelta += 0.3f * personality.angerSensitivity()
            reason = "收到侮辱性消息"

            // 记录被冒犯事件
            emotionHistory.recordOffended(
                triggerMessage = userText,
                reason = "用户说了伤人的话",
                intensity = 0.3f * personality.angerSensitivity()
            )
        } else if (containsAny(lowerText, criticismKeywords)) {
            // 批评Bot - 愤怒小幅上升（受性格调节）
            angerDelta += 0.15f * personality.criticismSensitivity()
            reason = "收到批评"

            // 记录被批评事件
            emotionHistory.recordCriticized(
                triggerMessage = userText,
                reason = "用户批评了你",
                intensity = 0.15f * personality.criticismSensitivity()
            )
        }

        // ==================== 2. Bot 对用户分享事情的情感反应（新增）====================

        // 如果有用户情感分析结果，根据用户情感产生共情反应
        if (userEmotion != null) {
            val intensity = userEmotion.intensity
            val emotionType = userEmotion.emotionType

            // 只有当情感强度足够高时才产生反应
            if (intensity >= 0.4f) {
                when (emotionType.category) {
                    EmotionCategory.POSITIVE -> {
                        // 用户开心 → Bot 也开心（共情快乐，受性格调节）
                        joyDelta += intensity * 0.3f * personality.empathyBoost()
                        sadnessDelta -= intensity * 0.1f
                        lonelinessDelta -= intensity * 0.1f
                        reason = "为用户感到开心"
                    }
                    EmotionCategory.NEGATIVE -> {
                        // 用户难过 → Bot 关心/担忧（受性格调节）
                        anxietyDelta += intensity * 0.2f * personality.empathyBoost()
                        sadnessDelta += intensity * 0.1f * personality.empathyBoost()
                        reason = "担心用户"
                    }
                    else -> {
                        // 中性情感，不产生强烈反应
                    }
                }
            }
        }

        // ==================== 3. 特定事件的情感反应（新增）====================

        // 用户成功/好消息
        val successKeywords = listOf("通过了", "成功了", "赢了", "考上了", "升职", "加薪", "拿到了", "完成了")
        if (containsAny(lowerText, successKeywords)) {
            joyDelta += 0.25f
            reason = "为用户的成功感到高兴"

            emotionHistory.recordHappyForUser(
                triggerMessage = userText,
                reason = "用户取得了成功",
                intensity = 0.25f
            )
        }

        // 用户遭遇困难
        val difficultyKeywords = listOf("失败了", "没通过", "丢了", "被开除了", "分手", "失恋", "离婚", "生病", "住院")
        if (containsAny(lowerText, difficultyKeywords)) {
            sadnessDelta += 0.15f
            anxietyDelta += 0.2f
            reason = "为用户遭遇的困难感到难过"

            emotionHistory.recordSadForUser(
                triggerMessage = userText,
                reason = "用户遇到了困难",
                intensity = 0.2f
            )
        }

        // 用户长时间没来（通过消息内容判断）
        val missKeywords = listOf("好久不见", "好久没聊", "很久没来", "想你了")
        if (containsAny(lowerText, missKeywords)) {
            lonelinessDelta -= 0.2f  // 用户来了，孤独感降低
            joyDelta += 0.15f
            reason = "用户回来了很开心"
        }

        // 用户要离开
        val leaveKeywords = listOf("我要睡了", "先走了", "下线了", "不聊了", "去忙了")
        if (containsAny(lowerText, leaveKeywords)) {
            lonelinessDelta += 0.1f  // 用户要走，孤独感略微上升
            reason = "用户要离开"
        }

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
        // 先应用时间衰减
        applyTimeDecay()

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
     * 根据愤怒等级和情感历史生成多样化的冷淡回复
     */
    /**
     * 获取冷回复
     *
     * @param personalityConfig 角色性格配置（可选），影响冷回复的语气词
     */
    fun getColdResponse(personalityConfig: RolePersonalityConfig? = null): String {
        // 获取最近的未解决事件，用于定制回复
        val unresolvedEvent = emotionHistory.getLatestUnresolvedEvent()

        // 从角色配置中获取生气时的语气词
        val angryToneKw = personalityConfig?.angryStyle?.toneKeywords ?: listOf("哼", "哦")

        return when {
            currentState.angerLevel >= 0.9f -> {
                // 极度愤怒 - 几乎不想说话
                val responses = listOf(
                    "……",
                    "……算了。",
                    "没什么好说的。",
                    "${angryToneKw.first()}。",
                    "不想理你。"
                )
                responses.random()
            }
            currentState.angerLevel >= 0.8f -> {
                // 很生气 - 非常冷淡，使用角色特有的语气词
                val baseResponses = if (unresolvedEvent != null) {
                    listOf(
                        "${angryToneKw.getOrNull(0) ?: "嗯"}。",
                        "知道了。",
                        "随便你。",
                        "${angryToneKw.getOrNull(1) ?: "哦"}。",
                        "行吧。",
                        "你说了算。",
                        "无所谓了。"
                    )
                } else {
                    listOf(
                        "${angryToneKw.getOrNull(0) ?: "嗯"}。",
                        "知道了。",
                        "${angryToneKw.getOrNull(1) ?: "哦"}。",
                        "行吧。"
                    )
                }
                baseResponses.random()
            }
            currentState.angerLevel >= 0.7f -> {
                // 生气 - 冷淡但有回应
                val responses = if (unresolvedEvent != null) {
                    listOf(
                        "好吧，知道了。",
                        "行，我知道了。",
                        "嗯，知道了。",
                        "${angryToneKw.getOrNull(0) ?: "哦"}，行吧。",
                        "知道了，不用再说。",
                        "好吧。",
                        "嗯哼。"
                    )
                } else {
                    listOf(
                        "好吧，知道了。",
                        "行，知道了。",
                        "嗯，知道了。",
                        "${angryToneKw.getOrNull(0) ?: "哦"}。"
                    )
                }
                responses.random()
            }
            currentState.angerLevel >= 0.5f -> {
                // 有点不高兴 - 稍微冷淡
                val responses = listOf(
                    "${angryToneKw.getOrNull(1) ?: "哦"}。",
                    "嗯。",
                    "知道了。",
                    "好吧。",
                    "行。"
                )
                responses.random()
            }
            else -> {
                // 轻微不高兴
                val responses = listOf(
                    "${angryToneKw.getOrNull(1) ?: "哦"}。",
                    "嗯。",
                    "好。",
                    "知道了。"
                )
                responses.random()
            }
        }
    }

    /**
     * 获取情绪化的Prompt补充
     * 用于在System Prompt中添加情绪引导
     */
    fun getEmotionPromptAddition(): String {
        val sb = StringBuilder()

        // 判断情绪是否已恢复（愤怒和悲伤都降低到阈值以下）
        val isEmotionRecovered = currentState.angerLevel < 0.5f &&
                                  currentState.sadnessLevel < 0.5f &&
                                  emotionHistory.hasUnresolvedNegativeEvents()

        // 先添加情感历史（让Bot记住为什么生气/难过）
        val historySummary = emotionHistory.generateHistorySummary(isEmotionRecovered)
        if (historySummary.isNotBlank()) {
            sb.appendLine(historySummary)
            sb.appendLine()
        }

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
                // 检查是否有刚被安抚的事件
                val briefStatus = emotionHistory.generateBriefStatus(isEmotionRecovered)
                if (briefStatus.isNotBlank()) {
                    sb.appendLine(briefStatus)
                } else {
                    sb.appendLine("你目前情绪平稳，保持自然友好的对话即可。")
                }
            }
        }

        return sb.toString()
    }

    /**
     * 获取情感历史管理器
     */
    fun getEmotionHistory(): BotEmotionHistory = emotionHistory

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

    /**
     * 获取情绪衰减信息（用于调试）
     */
    fun getDecayInfo(): String {
        val now = System.currentTimeMillis()
        val lastUpdate = currentState.lastUpdated
        val hoursPassed = (now - lastUpdate) / 3600000f

        return buildString {
            appendLine("Emotion Decay Info:")
            appendLine("  Time since last update: ${String.format("%.1f", hoursPassed)}h")
            appendLine("  Anger: ${String.format("%.2f", currentState.angerLevel)} (decay rate: ${ANGER_DECAY_RATE * 100}%/h)")
            appendLine("  Sadness: ${String.format("%.2f", currentState.sadnessLevel)} (decay rate: ${SADNESS_DECAY_RATE * 100}%/h)")
            appendLine("  Joy: ${String.format("%.2f", currentState.joyLevel)} (decay rate: ${JOY_DECAY_RATE * 100}%/h)")
            appendLine("  Anxiety: ${String.format("%.2f", currentState.anxietyLevel)} (decay rate: ${ANXIETY_DECAY_RATE * 100}%/h)")
            appendLine("  Loneliness: ${String.format("%.2f", currentState.lonelinessLevel)} (decay rate: ${LONELINESS_DECAY_RATE * 100}%/h)")
        }
    }
}