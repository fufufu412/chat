package com.example.chat.core.emotion.model

import com.example.chat.core.emotion.strategy.RegulationStrategy

/**
 * 情感分析结果（区分成功、超时、错误）
 */
sealed class EmotionResult {
    abstract val emotionVector: EmotionVector
    abstract val trend: EmotionTrend

    /**
     * 成功分析
     */
    data class Success(
        override val emotionVector: EmotionVector,
        override val trend: EmotionTrend = EmotionTrend.STABLE,
        val cause: EmotionCause? = null,
        val recommendedStrategies: List<RegulationStrategy> = emptyList(),
        val needsImmediateResponse: Boolean = false,
        val rawAnalysis: String? = null
    ) : EmotionResult() {

        /**
         * 获取主导情感类型（兼容旧接口）
         */
        val emotionType: EmotionType
            get() = emotionVector.getDominantEmotion()

        /**
         * 获取情感强度（兼容旧接口）
         */
        val intensity: Float
            get() = emotionVector.getDominantIntensity()

        /**
         * 获取情感标签（兼容旧接口）
         */
        fun getEmotionLabel(): String = emotionType.chineseName

        /**
         * 获取情感强度描述
         */
        fun getIntensityDescription(): String {
            return when {
                intensity < 0.2f -> "非常轻微"
                intensity < 0.4f -> "轻微"
                intensity < 0.6f -> "中等"
                intensity < 0.8f -> "较强烈"
                else -> "非常强烈"
            }
        }

        /**
         * 是否达到触发阈值
         */
        fun shouldTrigger(threshold: Float = 0.6f): Boolean {
            return emotionVector.shouldTrigger(threshold)
        }

        /**
         * 是否需要特别的情感响应
         */
        fun needsEmotionalResponse(): Boolean {
            return needsImmediateResponse || (intensity >= 0.5f && emotionType != EmotionType.NEUTRAL)
        }

        /**
         * 获取完整的情感描述（用于日志）
         */
        fun getFullDescription(): String {
            return buildString {
                appendLine("情感: ${emotionVector.getMixedEmotionDescription()}")
                appendLine("主导: ${getEmotionLabel()} (${getIntensityDescription()})")
                if (trend != EmotionTrend.STABLE) {
                    appendLine("趋势: $trend")
                }
                cause?.let {
                    appendLine("原因: ${it.cause} (${it.causeType})")
                }
                if (recommendedStrategies.isNotEmpty()) {
                    appendLine("策略: ${recommendedStrategies.joinToString { it.chineseName }}")
                }
            }
        }
    }

    /**
     * 超时降级
     */
    data class Timeout(
        override val emotionVector: EmotionVector = EmotionVector.neutral(),
        override val trend: EmotionTrend = EmotionTrend.STABLE,
        val timeoutMs: Long
    ) : EmotionResult()

    /**
     * 错误降级
     */
    data class Error(
        override val emotionVector: EmotionVector = EmotionVector.neutral(),
        override val trend: EmotionTrend = EmotionTrend.STABLE,
        val errorMessage: String
    ) : EmotionResult()

    companion object {
        /**
         * 创建一个默认的中性情感结果
         */
        fun neutral(): EmotionResult = Success(
            emotionVector = EmotionVector.neutral()
        )

        /**
         * 从单一情感创建（兼容旧接口）
         */
        fun fromSingle(emotion: EmotionType, intensity: Float): EmotionResult = Success(
            emotionVector = EmotionVector.fromSingle(emotion, intensity),
            recommendedStrategies = RegulationStrategy.getRecommendedStrategies(emotion)
        )
    }
}
