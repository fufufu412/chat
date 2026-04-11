package com.example.chat.core.emotion

/**
 * 情感类型枚举
 * 用于 AI 回复文本的情感分析
 */
enum class EmotionType {
    JOY,        // 开心、快乐
    SADNESS,    // 伤心、悲伤
    ANGER,      // 生气、愤怒
    SURPRISE,   // 惊讶、震惊
    FEAR,       // 害怕、恐惧
    DISGUST,    // 厌恶、嫌弃
    LOVE,       // 爱、喜欢
    NEUTRAL     // 中性
}

/**
 * 情感向量
 * 每个情感维度对应一个 0.0-1.0 的强度值
 */
data class EmotionVector(
    val emotions: Map<EmotionType, Float>  // 情感类型 -> 强度值
) {
    /**
     * 获取最高强度的情感类型
     */
    fun getDominantEmotion(): EmotionType {
        return emotions.maxByOrNull { it.value }?.key ?: EmotionType.NEUTRAL
    }

    /**
     * 获取最高强度的情感值
     */
    fun getDominantIntensity(): Float {
        return emotions.values.maxOrNull() ?: 0f
    }
}
