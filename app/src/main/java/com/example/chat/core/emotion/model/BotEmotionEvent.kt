package com.example.chat.core.emotion.model

/**
 * Bot情感事件记录
 * 记录每次显著情感变化的原因和上下文
 */
data class BotEmotionEvent(
    /**
     * 事件类型
     */
    val eventType: EmotionEventType,

    /**
     * 触发情绪
     */
    val mood: BotMood,

    /**
     * 情绪强度
     */
    val intensity: Float,

    /**
     * 触发原因描述
     */
    val reason: String,

    /**
     * 触发时的用户消息（摘要）
     */
    val triggerMessage: String,

    /**
     * 事件发生时间
     */
    val timestamp: Long = System.currentTimeMillis(),

    /**
     * 是否已被安抚/恢复
     */
    val isResolved: Boolean = false,

    /**
     * 安抚时的用户消息（如果有）
     */
    val resolveMessage: String? = null,

    /**
     * 安抚时间
     */
    val resolveTimestamp: Long? = null
) {
    /**
     * 获取事件的简要描述
     */
    fun getBriefDescription(): String {
        return when (eventType) {
            EmotionEventType.OFFENDED -> "你被冒犯了（$reason）"
            EmotionEventType.Criticized -> "你被批评了（$reason）"
            EmotionEventType.HURT -> "你感到受伤（$reason）"
            EmotionEventType.WORRIED -> "你担心用户（$reason）"
            EmotionEventType.SAD_FOR_USER -> "你为用户感到难过（$reason）"
            EmotionEventType.HAPPY_FOR_USER -> "你为用户感到开心（$reason）"
            EmotionEventType.LONELY -> "你感到孤独（$reason）"
            EmotionEventType.MISSING_USER -> "你想念用户了"
            EmotionEventType.RECONCILED -> "你被安抚了（$resolveMessage）"
        }
    }

    /**
     * 获取完整描述（用于Prompt）
     */
    fun getFullDescription(): String {
        val base = getBriefDescription()
        val timeStr = formatTimeAgo(timestamp)

        return if (isResolved) {
            "$base, 后来用户说「$resolveMessage」安抚了你 ($timeStr 前发生)"
        } else {
            "$base ($timeStr 前发生, 尚未被安抚)"
        }
    }

    /**
     * 格式化时间差
     */
    private fun formatTimeAgo(timestamp: Long): String {
        val diffMs = System.currentTimeMillis() - timestamp
        val diffMinutes = diffMs / 60000
        val diffHours = diffMinutes / 60
        val diffDays = diffHours / 24

        return when {
            diffDays > 0 -> "${diffDays}天"
            diffHours > 0 -> "${diffHours}小时"
            diffMinutes > 0 -> "${diffMinutes}分钟"
            else -> "刚刚"
        }
    }
}

/**
 * 情感事件类型
 */
enum class EmotionEventType {
    /**
     * 被冒犯/侮辱
     */
    OFFENDED,

    /**
     * 被批评
     */
    Criticized,

    /**
     * 感到受伤
     */
    HURT,

    /**
     * 担心用户
     */
    WORRIED,

    /**
     * 为用户感到难过
     */
    SAD_FOR_USER,

    /**
     * 为用户感到开心
     */
    HAPPY_FOR_USER,

    /**
     * 感到孤独
     */
    LONELY,

    /**
     * 想念用户
     */
    MISSING_USER,

    /**
     * 被安抚/和解
     */
    RECONCILED
}