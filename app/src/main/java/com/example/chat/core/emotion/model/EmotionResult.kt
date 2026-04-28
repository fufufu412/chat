package com.example.chat.core.emotion.model

import com.example.chat.core.emotion.strategy.RegulationStrategy

/**
 * 增强版情感分析结果
 * 支持多标签情感检测、原因分析和调节策略
 */
data class EmotionResult(
    // 多标签情感向量 - 同时记录多个情感强度
    val emotionVector: EmotionVector,

    // 情感趋势 - 情感正在升级还是缓解
    val trend: EmotionTrend = EmotionTrend.STABLE,

    // 情感原因分析（归因）
    val cause: EmotionCause? = null,

    // 推荐的情感调节策略
    val recommendedStrategies: List<RegulationStrategy> = emptyList(),

    // 是否需要立即的情感响应
    val needsImmediateResponse: Boolean = false,

    // 原始分析文本（用于调试）
    val rawAnalysis: String? = null
) {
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
     * 强度 >= 0.6 时触发情感响应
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

    companion object {
        /**
         * 创建一个默认的中性情感结果
         */
        fun neutral(): EmotionResult {
            return EmotionResult(
                emotionVector = EmotionVector.neutral()
            )
        }

        /**
         * 从单一情感创建（兼容旧接口）
         */
        fun fromSingle(emotion: EmotionType, intensity: Float): EmotionResult {
            return EmotionResult(
                emotionVector = EmotionVector.fromSingle(emotion, intensity),
                recommendedStrategies = RegulationStrategy.getRecommendedStrategies(emotion)
            )
        }
    }
}
