package com.example.chat.core.personality.model

/**
 * 小习惯/怪癖
 *
 * 定义角色的独特行为习惯
 * 让角色更加生动有趣
 */
data class Quirk(
    /**
     * 触发条件
     * 例如："别人犯傻时"、"被夸奖时"
     */
    val trigger: String,

    /**
     * 行为表现
     * 例如："忍不住吐槽"、"会害羞"
     */
    val behavior: String,

    /**
     * 出现频率 (0-1)
     * 0 = 偶尔出现，1 = 总是出现
     */
    val frequency: Float = 0.5f
)
