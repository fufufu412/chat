package com.example.chat.core.emotion

/**
 * 情感分析结果
 */
data class EmotionResult(
    val emotionType: EmotionType,     // 主要情感类型
    val intensity: Float,             // 强度值 0.0-1.0
    val emotionVector: EmotionVector, // 完整情感向量
    val reasoning: String            // 分析理由
) {
    /**
     * 是否达到触发阈值
     * 当强度超过阈值时，会自动发送表情包
     */
    fun shouldTrigger(threshold: Float = 0.7f): Boolean {
        return intensity >= threshold
    }
}
