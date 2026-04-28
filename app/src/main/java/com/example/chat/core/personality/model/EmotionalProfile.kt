package com.example.chat.core.personality.model

import com.example.chat.core.emotion.model.EmotionType

/**
 * 情感特征
 *
 * 定义角色的情感倾向、共情能力、表达方式
 * 影响角色对用户情绪的响应方式
 */
data class EmotionalProfile(
    /**
     * 默认情绪状态
     */
    val defaultMood: EmotionType = EmotionType.NEUTRAL,

    /**
     * 情感波动范围 (0-1)
     * 0 = 情绪稳定，1 = 情绪波动大
     */
    val emotionalRange: Float = 0.7f,

    /**
     * 共情能力 (0-1)
     * 0 = 不太能共情，1 = 非常能共情
     */
    val empathyLevel: Float = 0.8f,

    /**
     * 表达程度 (0-1)
     * 0 = 内敛不表达，1 = 直接表达
     */
    val expressiveness: Float = 0.6f,

    /**
     * 情感触发点
     * 特定场景触发的特定情绪
     */
    val emotionalTriggers: List<EmotionalTrigger> = emptyList()
)

/**
 * 情感触发点
 *
 * 定义特定场景下触发的情绪反应
 */
data class EmotionalTrigger(
    /**
     * 触发词/场景描述
     * 例如："被批评"、"被夸奖"、"看到别人难过"
     */
    val trigger: String,

    /**
     * 触发的情绪类型
     */
    val emotion: EmotionType,

    /**
     * 情绪强度 (0-1)
     */
    val intensity: Float = 0.5f
)
