package com.example.chat.core.emotion.behavior

import android.util.Log
import com.example.chat.core.emotion.manager.BotEmotionHistory
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.personality.ParsedPersonality
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * 行为状态管理器（简化版）
 *
 * 核心职责：
 * 1. 管理行为参数（单一事实源：BotEmotionState）
 * 2. 提供非对称阻尼机制（模拟真实情绪变化）
 * 3. 协调冷淡回复逻辑
 *
 * 架构简化：
 * - 不再使用离散的 BehaviorState
 * - 直接从情绪计算连续的行为参数
 * - 非对称阻尼：负面触发快，恢复慢
 *
 * 情绪变化原则（与人类一致）：
 * - 被骂 → 立刻生气（跳变，快）
 * - 被安抚 → 慢慢恢复（渐变，慢）
 */
@Singleton
class BehaviorStateMachine @Inject constructor() {

    companion object {
        private const val TAG = "BehaviorStateMachine"

        // 参数变化的最小间隔（毫秒）
        private const val MIN_UPDATE_INTERVAL_MS = 3000L

        // 非对称平滑系数
        // 情绪激活（负面触发）：快
        private const val ACTIVATION_FACTOR = 0.7f
        // 情绪恢复（正面安抚）：慢
        private const val RECOVERY_FACTOR = 0.25f

        // 判断是否为"激活"的阈值（参数增加）
        private const val ACTIVATION_THRESHOLD = 0.05f
    }

    /**
     * 当前行为参数
     */
    private var currentParams: BehaviorParams = BehaviorParams()

    /**
     * 上次更新时间
     */
    private var lastUpdateTime: Long = System.currentTimeMillis()

    /**
     * 当前人格特质
     */
    private var personality: ParsedPersonality = ParsedPersonality()

    /**
     * 设置人格特质
     */
    fun setPersonality(personality: ParsedPersonality) {
        this.personality = personality
        Log.d(TAG, "personality updated: ${personality.personalityType}, warmth=${personality.warmthLevel}")
    }

    /**
     * 获取当前人格特质
     */
    fun getPersonality(): ParsedPersonality = personality

    /**
     * 更新行为参数
     *
     * @param botEmotion Bot情绪状态（单一事实源）
     * @param userEmotion 用户情感状态
     * @param hasCrisis 是否有危机
     * @return 更新后的行为参数
     */
    fun updateParams(
        botEmotion: BotEmotionState,
        userEmotion: UserEmotionState? = null,
        hasCrisis: Boolean = false
    ): BehaviorParams {
        val now = System.currentTimeMillis()
        val timeSinceLastUpdate = now - lastUpdateTime

        // 计算新的行为参数
        val newParams = BehaviorParamsCalculator.calculate(
            botEmotion = botEmotion,
            userEmotion = userEmotion,
            personality = personality,
            hasCrisis = hasCrisis
        )

        // 应用平滑处理（防止参数突变）
        currentParams = if (timeSinceLastUpdate < MIN_UPDATE_INTERVAL_MS) {
            smoothParams(currentParams, newParams)
        } else {
            newParams
        }

        lastUpdateTime = now

        Log.d(TAG, "params updated: warmth=${String.format("%.2f", currentParams.warmth)}, " +
                "coldness=${String.format("%.2f", currentParams.coldness)}, " +
                "desc=${currentParams.behaviorDescription}")

        return currentParams
    }

    /**
     * 获取当前行为参数
     */
    fun getCurrentParams(): BehaviorParams = currentParams

    /**
     * 检查是否应该使用冷淡回复
     * @deprecated 使用 isRestrictedOutputMode 替代，不再跳过LLM
     */
    @Deprecated("Use isRestrictedOutputMode instead")
    fun shouldUseColdResponse(): Boolean = currentParams.isRestrictedOutputMode

    /**
     * 检查是否处于限制输出模式
     */
    fun isRestrictedOutputMode(): Boolean = currentParams.isRestrictedOutputMode

    /**
     * 平滑参数变化（非对称阻尼，性格化）
     *
     * 核心原则：
     * - 负面触发（coldness/melancholy 增加）：快，模拟真实情绪反应
     * - 情绪恢复（coldness/melancholy 减少）：慢，需要持续安抚
     * - 正面情绪（warmth/playfulness）：正常平滑
     * - 阻尼参数根据性格动态调整（敏感型激活快恢复慢，沉稳型激活慢恢复快）
     */
    private fun smoothParams(old: BehaviorParams, new: BehaviorParams): BehaviorParams {
        val activationFactor = personality.behaviorActivationFactor()
        val recoveryFactor = personality.behaviorRecoveryFactor()

        return BehaviorParams(
            warmth = smoothValueAsymmetric(
                old.warmth, new.warmth,
                isNegativeParam = false,
                activationFactor = activationFactor,
                recoveryFactor = recoveryFactor
            ),
            coldness = smoothValueAsymmetric(
                old.coldness, new.coldness,
                isNegativeParam = true,  // 冷淡是负面参数，增加要快
                activationFactor = activationFactor,
                recoveryFactor = recoveryFactor
            ),
            playfulness = smoothValueAsymmetric(
                old.playfulness, new.playfulness,
                isNegativeParam = false,
                activationFactor = activationFactor,
                recoveryFactor = recoveryFactor
            ),
            melancholy = smoothValueAsymmetric(
                old.melancholy, new.melancholy,
                isNegativeParam = true,  // 忧郁是负面参数，增加要快
                activationFactor = activationFactor,
                recoveryFactor = recoveryFactor
            ),
            proactiveness = smoothValueAsymmetric(
                old.proactiveness, new.proactiveness,
                isNegativeParam = false,
                activationFactor = activationFactor,
                recoveryFactor = recoveryFactor
            ),
            vulnerability = smoothValueAsymmetric(
                old.vulnerability, new.vulnerability,
                isNegativeParam = false,
                activationFactor = activationFactor,
                recoveryFactor = recoveryFactor
            ),
            lengthPreference = new.lengthPreference, // 离散值不平滑
            emojiFrequency = smoothValueAsymmetric(
                old.emojiFrequency, new.emojiFrequency,
                isNegativeParam = false,
                activationFactor = activationFactor,
                recoveryFactor = recoveryFactor
            ),
            responseDelayMs = new.responseDelayMs,
            isRestrictedOutputMode = new.isRestrictedOutputMode,
            isProtectiveMode = new.isProtectiveMode,
            behaviorDescription = new.behaviorDescription
        )
    }

    /**
     * 非对称平滑单个值（性格化版本）
     *
     * @param old 当前值
     * @param new 目标值
     * @param isNegativeParam 是否为负面参数（如 coldness, melancholy）
     * @param activationFactor 性格相关的激活因子
     * @param recoveryFactor 性格相关的恢复因子
     * @return 平滑后的值
     */
    private fun smoothValueAsymmetric(
        old: Float, new: Float,
        isNegativeParam: Boolean,
        activationFactor: Float = ACTIVATION_FACTOR,
        recoveryFactor: Float = RECOVERY_FACTOR
    ): Float {
        val delta = new - old

        // 变化太小，直接返回
        if (abs(delta) < 0.01f) return new

        val factor = when {
            isNegativeParam -> {
                // 负面参数（coldness, melancholy）
                if (delta > 0) {
                    // 增加（被触发）：快
                    ACTIVATION_FACTOR
                } else {
                    // 减少（恢复）：慢
                    RECOVERY_FACTOR
                }
            }
            else -> {
                // 正面参数（warmth, playfulness）
                if (delta > 0) {
                    // 增加：正常偏快
                    ACTIVATION_FACTOR * 0.8f
                } else {
                    // 减少：正常偏慢
                    RECOVERY_FACTOR * 1.2f
                }
            }
        }

        return old + delta * factor
    }

    /**
     * 平滑单个值（对称版本，已废弃）
     * @deprecated 使用 smoothValueAsymmetric 替代
     */
    @Deprecated("Use smoothValueAsymmetric instead")
    private fun smoothValue(old: Float, new: Float): Float {
        return old + (new - old) * RECOVERY_FACTOR
    }

    /**
     * 重置为默认状态
     */
    fun reset() {
        currentParams = BehaviorParams()
        lastUpdateTime = System.currentTimeMillis()
    }

    // ========== 兼容旧接口 ==========

    /**
     * 获取当前行为状态（兼容旧代码）
     * @deprecated 使用 getCurrentParams() 替代
     */
    @Deprecated("Use getCurrentParams() instead", ReplaceWith("getCurrentParams()"))
    fun getCurrentState(): BotBehaviorState {
        return when {
            currentParams.isProtectiveMode -> BotBehaviorState.PROTECTIVE
            currentParams.coldness >= 0.7f -> BotBehaviorState.COLD_DISTANT
            currentParams.melancholy >= 0.6f -> BotBehaviorState.MELANCHOLY
            currentParams.playfulness >= 0.6f -> BotBehaviorState.PLAYFUL
            currentParams.warmth >= 0.7f -> BotBehaviorState.WARM_SUPPORTIVE
            else -> BotBehaviorState.NORMAL
        }
    }

    /**
     * 获取当前行为模板（兼容旧代码）
     * @deprecated 使用 getCurrentParams() 替代
     */
    @Deprecated("Use getCurrentParams() instead", ReplaceWith("getCurrentParams()"))
    fun getCurrentTemplate(): BehaviorTemplate {
        return BehaviorTemplate.generate(getCurrentState(), personality)
    }
}
