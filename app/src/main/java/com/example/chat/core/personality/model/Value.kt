package com.example.chat.core.personality.model

/**
 * 价值观
 *
 * 定义角色看重的原则和信念
 * 影响角色的判断和建议方向
 */
data class Value(
    /**
     * 价值观名称
     * 例如："诚实"、"自由"、"成长"
     */
    val name: String,

    /**
     * 价值观描述
     * 解释为什么这个价值观重要
     */
    val description: String,

    /**
     * 优先级 (越小越重要)
     */
    val priority: Int = 100
)
