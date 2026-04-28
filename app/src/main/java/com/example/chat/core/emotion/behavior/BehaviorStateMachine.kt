package com.example.chat.core.emotion.behavior

import android.util.Log
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.BotMood
import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.emotion.model.UserEmotionState
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 行为状态机
 *
 * 核心职责：
 * 1. 根据用户情感和Bot情绪决定当前行为状态
 * 2. 管理状态转换
 * 3. 提供当前状态的行为模板
 */
@Singleton
class BehaviorStateMachine @Inject constructor() {

    companion object {
        private const val TAG = "BehaviorStateMachine"
    }

    /**
     * 当前行为状态
     */
    private var currentState: BotBehaviorState = BotBehaviorState.NORMAL

    /**
     * 上一次状态转换的原因
     */
    private var lastTransitionReason: String = ""

    /**
     * 状态持续时间（消息数）
     */
    private var stateDuration: Int = 0

    /**
     * 根据情感状态更新行为状态
     *
     * @param userEmotionState 用户情感状态
     * @param botEmotionState Bot情绪状态
     * @param consecutiveNegativeCount 连续负面消息数
     * @param hasCrisis 是否有危机
     * @return 新的行为状态
     */
    fun updateState(
        userEmotionState: UserEmotionState?,
        botEmotionState: BotEmotionState?,
        consecutiveNegativeCount: Int = 0,
        hasCrisis: Boolean = false
    ): BotBehaviorState {
        val previousState = currentState

        // 获取情感参数
        val userEmotionType = userEmotionState?.emotionType
        val userEmotionIntensity = userEmotionState?.intensity ?: 0f
        val botMood = determineBotMood(botEmotionState)
        val botMoodLevel = determineBotMoodLevel(botEmotionState)
        val isDeescalating = userEmotionState?.trend?.name == "DEESCALATING"

        // 匹配转换规则
        val matchedRule = BehaviorTransitionRules.matchRule(
            userEmotionType = userEmotionType,
            userEmotionIntensity = userEmotionIntensity,
            botMood = botMood,
            botMoodLevel = botMoodLevel,
            consecutiveNegativeCount = consecutiveNegativeCount,
            hasCrisis = hasCrisis,
            isDeescalating = isDeescalating
        )

        // 应用转换
        if (matchedRule != null) {
            currentState = matchedRule.targetState
            lastTransitionReason = matchedRule.description
            stateDuration = 0

            if (previousState != currentState) {
                Log.d(TAG, "状态转换: $previousState -> $currentState (${matchedRule.description})")
            }
        } else {
            // 没有匹配规则，保持当前状态
            stateDuration++
        }

        return currentState
    }

    /**
     * 获取当前行为状态
     */
    fun getCurrentState(): BotBehaviorState = currentState

    /**
     * 获取当前行为模板
     */
    fun getCurrentTemplate(): BehaviorTemplate {
        return BehaviorTemplate.get(currentState)
    }

    /**
     * 获取状态转换原因
     */
    fun getLastTransitionReason(): String = lastTransitionReason

    /**
     * 重置为正常状态
     */
    fun reset() {
        currentState = BotBehaviorState.NORMAL
        lastTransitionReason = ""
        stateDuration = 0
    }

    /**
     * 确定Bot的主导心情
     */
    private fun determineBotMood(botEmotionState: BotEmotionState?): BotMood? {
        if (botEmotionState == null) return null

        return when {
            botEmotionState.angerLevel >= 0.5f -> BotMood.ANGRY
            botEmotionState.sadnessLevel >= 0.5f -> BotMood.SAD
            botEmotionState.lonelinessLevel >= 0.5f -> BotMood.LONELY
            botEmotionState.anxietyLevel >= 0.5f -> BotMood.ANXIOUS
            botEmotionState.joyLevel >= 0.5f -> BotMood.HAPPY
            else -> BotMood.NEUTRAL
        }
    }

    /**
     * 确定Bot心情强度
     */
    private fun determineBotMoodLevel(botEmotionState: BotEmotionState?): Float {
        if (botEmotionState == null) return 0f

        return maxOf(
            botEmotionState.angerLevel,
            botEmotionState.sadnessLevel,
            botEmotionState.lonelinessLevel,
            botEmotionState.anxietyLevel,
            botEmotionState.joyLevel
        )
    }
}