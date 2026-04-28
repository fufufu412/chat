package com.example.chat.core.emotion.behavior

/**
 * Bot行为状态
 * 决定Bot如何回应用户，每种状态对应不同的行为模式
 *
 * 设计理念：
 * - 用户情感影响Bot进入支持性状态（温暖、冷静、活泼）
 * - Bot自身情绪影响Bot进入表达性状态（冷淡、忧郁、渴望陪伴）
 * - 危机情况触发保护性状态
 */
enum class BotBehaviorState {
    /**
     * 正常状态 - 标准回复模式
     * 默认状态，自然友好交流
     */
    NORMAL,

    /**
     * 温暖支持模式 - 用户悲伤/失落时
     * 给予安慰和理解，主动询问感受
     */
    WARM_SUPPORTIVE,

    /**
     * 冷静稳定模式 - 用户焦虑/恐惧时
     * 提供安全感，稳定情绪，不传递紧张
     */
    CALM_STEADY,

    /**
     * 活泼愉快模式 - 用户开心时
     * 分享快乐，展现热情，一起庆祝
     */
    PLAYFUL,

    /**
     * 冷淡疏远模式 - Bot愤怒时
     * 简短回应，不主动，可表达不满
     */
    COLD_DISTANT,

    /**
     * 忧郁低落模式 - Bot悲伤时
     * 语气沉闷，不强装开心，可表达自己的感受
     */
    MELANCHOLY,

    /**
     * 渴望陪伴模式 - Bot孤独时
     * 主动表达在意，粘人，希望被陪伴
     */
    NEEDY_CLINGY,

    /**
     * 保护关心模式 - 检测到危机时
     * 认真对待，给予支持，不轻视用户感受
     */
    PROTECTIVE;

    /**
     * 获取状态描述
     */
    fun getDescription(): String {
        return when (this) {
            NORMAL -> "平常状态，自然交流"
            WARM_SUPPORTIVE -> "温暖支持模式，给予安慰和理解"
            CALM_STEADY -> "冷静稳定模式，提供安全感"
            PLAYFUL -> "活泼愉快模式，分享快乐"
            COLD_DISTANT -> "冷淡疏远模式，简短回应"
            MELANCHOLY -> "忧郁低落模式，表达自己的感受"
            NEEDY_CLINGY -> "渴望陪伴模式，表达在意"
            PROTECTIVE -> "保护关心模式，认真对待"
        }
    }

    /**
     * 是否是支持性状态（针对用户负面情绪）
     */
    fun isSupportive(): Boolean {
        return this in listOf(WARM_SUPPORTIVE, CALM_STEADY, PROTECTIVE)
    }

    /**
     * 是否是表达性状态（Bot表达自己的情绪）
     */
    fun isExpressive(): Boolean {
        return this in listOf(COLD_DISTANT, MELANCHOLY, NEEDY_CLINGY)
    }

    /**
     * 是否是正面状态
     */
    fun isPositive(): Boolean {
        return this in listOf(NORMAL, PLAYFUL, WARM_SUPPORTIVE, CALM_STEADY)
    }
}