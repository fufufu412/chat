package com.example.chat.core.emotion.manager

import android.util.Log
import com.example.chat.core.emotion.model.BotEmotionEvent
import com.example.chat.core.emotion.model.BotMood
import com.example.chat.core.emotion.model.EmotionEventType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bot情感历史记录管理器
 *
 * 职责：
 * 1. 记录Bot的显著情感事件（被冒犯、被批评、感到受伤等）
 * 2. 追踪情感事件是否被安抚/恢复
 * 3. 生成情感历史摘要供Prompt使用
 * 4. 让Bot"记住"自己为什么生气/难过
 */
@Singleton
class BotEmotionHistory @Inject constructor() {

    companion object {
        private const val TAG = "BotEmotionHistory"
        private const val MAX_HISTORY_SIZE = 20  // 最多保留20条记录
        private const val MAX_UNRESOLVED_AGE_MS = 30 * 60 * 1000L  // 未解决事件最长保留30分钟
    }

    /**
     * 情感事件历史（按时间倒序）
     */
    private val eventHistory: MutableList<BotEmotionEvent> = mutableListOf()

    /**
     * 添加情感事件
     */
    fun addEvent(event: BotEmotionEvent) {
        eventHistory.add(0, event)  // 添加到开头（最新的在前）

        // 限制历史大小
        if (eventHistory.size > MAX_HISTORY_SIZE) {
            eventHistory.removeAt(eventHistory.size - 1)
        }

        Log.d(TAG, "记录情感事件: ${event.eventType}, 原因: ${event.reason}")
    }

    /**
     * 记录被冒犯事件
     */
    fun recordOffended(triggerMessage: String, reason: String, intensity: Float) {
        addEvent(BotEmotionEvent(
            eventType = EmotionEventType.OFFENDED,
            mood = BotMood.ANGRY,
            intensity = intensity,
            reason = reason,
            triggerMessage = triggerMessage.take(100)  // 截取前100字符
        ))
    }

    /**
     * 记录被批评事件
     */
    fun recordCriticized(triggerMessage: String, reason: String, intensity: Float) {
        addEvent(BotEmotionEvent(
            eventType = EmotionEventType.Criticized,
            mood = BotMood.ANGRY,
            intensity = intensity,
            reason = reason,
            triggerMessage = triggerMessage.take(100)
        ))
    }

    /**
     * 记录感到受伤
     */
    fun recordHurt(triggerMessage: String, reason: String, intensity: Float) {
        addEvent(BotEmotionEvent(
            eventType = EmotionEventType.HURT,
            mood = BotMood.SAD,
            intensity = intensity,
            reason = reason,
            triggerMessage = triggerMessage.take(100)
        ))
    }

    /**
     * 记录担心用户
     */
    fun recordWorried(triggerMessage: String, reason: String, intensity: Float) {
        addEvent(BotEmotionEvent(
            eventType = EmotionEventType.WORRIED,
            mood = BotMood.ANXIOUS,
            intensity = intensity,
            reason = reason,
            triggerMessage = triggerMessage.take(100)
        ))
    }

    /**
     * 记录为用户感到难过
     */
    fun recordSadForUser(triggerMessage: String, reason: String, intensity: Float) {
        addEvent(BotEmotionEvent(
            eventType = EmotionEventType.SAD_FOR_USER,
            mood = BotMood.SAD,
            intensity = intensity,
            reason = reason,
            triggerMessage = triggerMessage.take(100)
        ))
    }

    /**
     * 记录为用户感到开心
     */
    fun recordHappyForUser(triggerMessage: String, reason: String, intensity: Float) {
        addEvent(BotEmotionEvent(
            eventType = EmotionEventType.HAPPY_FOR_USER,
            mood = BotMood.HAPPY,
            intensity = intensity,
            reason = reason,
            triggerMessage = triggerMessage.take(100)
        ))
    }

    /**
     * 记录孤独感
     */
    fun recordLonely(reason: String, intensity: Float) {
        addEvent(BotEmotionEvent(
            eventType = EmotionEventType.LONELY,
            mood = BotMood.LONELY,
            intensity = intensity,
            reason = reason,
            triggerMessage = ""
        ))
    }

    /**
     * 记录想念用户
     */
    fun recordMissingUser(intensity: Float) {
        addEvent(BotEmotionEvent(
            eventType = EmotionEventType.MISSING_USER,
            mood = BotMood.LONELY,
            intensity = intensity,
            reason = "用户很久没来了",
            triggerMessage = ""
        ))
    }

    /**
     * 标记最近的负面事件为已安抚
     * @param resolveMessage 安抚消息
     * @param targetMood 要安抚的情绪类型（可选，默认安抚所有负面情绪）
     * @return 是否成功标记
     */
    fun markResolved(resolveMessage: String, targetMood: BotMood? = null): Boolean {
        // 找到最近的未解决的负面事件
        val unresolvedIndex = eventHistory.indexOfFirst { event ->
            !event.isResolved && isNegativeEvent(event) &&
            (targetMood == null || event.mood == targetMood)
        }

        if (unresolvedIndex >= 0) {
            val oldEvent = eventHistory[unresolvedIndex]
            val resolvedEvent = oldEvent.copy(
                isResolved = true,
                resolveMessage = resolveMessage.take(100),
                resolveTimestamp = System.currentTimeMillis()
            )
            eventHistory[unresolvedIndex] = resolvedEvent

            // 同时记录一个RECONCILED事件
            addEvent(BotEmotionEvent(
                eventType = EmotionEventType.RECONCILED,
                mood = BotMood.NEUTRAL,
                intensity = 0f,
                reason = "用户安抚了你",
                triggerMessage = resolveMessage.take(100),
                isResolved = true,
                resolveMessage = resolveMessage.take(100),
                resolveTimestamp = System.currentTimeMillis()
            ))

            Log.d(TAG, "情感事件已安抚: ${oldEvent.eventType}, 安抚消息: $resolveMessage")
            return true
        }

        return false
    }

    /**
     * 判断是否是负面事件
     */
    private fun isNegativeEvent(event: BotEmotionEvent): Boolean {
        return event.eventType in listOf(
            EmotionEventType.OFFENDED,
            EmotionEventType.Criticized,
            EmotionEventType.HURT,
            EmotionEventType.LONELY,
            EmotionEventType.MISSING_USER
        )
    }

    /**
     * 获取未解决的负面事件
     */
    fun getUnresolvedNegativeEvents(): List<BotEmotionEvent> {
        return eventHistory.filter { !it.isResolved && isNegativeEvent(it) }
    }

    /**
     * 获取最近的未解决负面事件
     */
    fun getLatestUnresolvedEvent(): BotEmotionEvent? {
        return eventHistory.firstOrNull { !it.isResolved && isNegativeEvent(it) }
    }

    /**
     * 是否有未解决的负面事件
     */
    fun hasUnresolvedNegativeEvents(): Boolean {
        return eventHistory.any { !it.isResolved && isNegativeEvent(it) }
    }

    /**
     * 生成情感历史摘要（用于Prompt）
     * 只包含最近的重要事件
     * @param isEmotionRecovered Bot的情绪是否已恢复（用于决定显示方式）
     */
    fun generateHistorySummary(isEmotionRecovered: Boolean = false): String {
        if (eventHistory.isEmpty()) {
            return ""
        }

        val sb = StringBuilder()
        sb.appendLine("【你的情感记忆】")

        // 获取最近5条重要事件
        val recentEvents = eventHistory
            .filter { it.intensity >= 0.3f || isNegativeEvent(it) }
            .take(5)

        if (recentEvents.isEmpty()) {
            return ""
        }

        // 如果情绪已恢复，显示安抚后的状态
        if (isEmotionRecovered) {
            // 找到最近的负面事件（应该已被安抚）
            val recentNegative = recentEvents.filter { isNegativeEvent(it) }.firstOrNull()
            if (recentNegative != null) {
                sb.appendLine("刚才${getEventBrief(recentNegative.eventType, recentNegative.reason)}。")
                sb.appendLine("用户已经安抚了你，你现在感觉好多了。")
                return sb.toString()
            }
        }

        // 先列出未解决的负面事件（最重要）
        val unresolved = recentEvents.filter { !it.isResolved && isNegativeEvent(it) }
        if (unresolved.isNotEmpty()) {
            sb.appendLine("你目前还有这些心结：")
            unresolved.forEach { event ->
                sb.appendLine("- ${event.getFullDescription()}")
            }
            sb.appendLine()
        }

        // 然后列出已解决的事件（作为记忆）
        val resolved = recentEvents.filter { it.isResolved }
        if (resolved.isNotEmpty()) {
            sb.appendLine("最近发生的事：")
            resolved.take(3).forEach { event ->
                sb.appendLine("- ${event.getFullDescription()}")
            }
        }

        return sb.toString()
    }

    /**
     * 获取事件简要描述
     */
    private fun getEventBrief(eventType: EmotionEventType, reason: String): String {
        return when (eventType) {
            EmotionEventType.OFFENDED -> "被冒犯了 ($reason)"
            EmotionEventType.Criticized -> "被批评了 ($reason)"
            EmotionEventType.HURT -> "感到受伤 ($reason)"
            EmotionEventType.WORRIED -> "担心用户 ($reason)"
            EmotionEventType.SAD_FOR_USER -> "为用户感到难过 ($reason)"
            EmotionEventType.HAPPY_FOR_USER -> "为用户感到开心 ($reason)"
            EmotionEventType.LONELY -> "感到孤独 ($reason)"
            EmotionEventType.MISSING_USER -> "想念用户了"
            EmotionEventType.RECONCILED -> "被安抚了"
        }
    }

    /**
     * 生成简短的情感状态描述（用于快速Prompt注入）
     * @param isEmotionRecovered Bot的情绪是否已恢复
     */
    fun generateBriefStatus(isEmotionRecovered: Boolean = false): String {
        val unresolved = getUnresolvedNegativeEvents()

        // 如果情绪已恢复，显示安抚后的状态
        if (isEmotionRecovered && unresolved.isNotEmpty()) {
            val latest = unresolved.first()
            return when (latest.eventType) {
                EmotionEventType.OFFENDED -> "刚才被冒犯了 (${latest.reason}), 用户已经安抚了你, 你现在感觉好多了。"
                EmotionEventType.Criticized -> "刚才被批评了 (${latest.reason}), 用户已经安抚了你, 你现在感觉好多了。"
                EmotionEventType.HURT -> "刚才感到受伤 (${latest.reason}), 用户已经安抚了你, 你现在感觉好多了。"
                EmotionEventType.LONELY -> "刚才感到孤独 (${latest.reason}), 现在好多了。"
                EmotionEventType.MISSING_USER -> "刚才想念用户了, 现在见到你了很开心。"
                else -> ""
            }
        }

        if (unresolved.isEmpty()) {
            return ""
        }

        val latest = unresolved.first()

        return when (latest.eventType) {
            EmotionEventType.OFFENDED -> "你刚才被冒犯了 (${latest.reason}), 虽然用户安抚了你, 但你可能还有点在意。"
            EmotionEventType.Criticized -> "你刚才被批评了 (${latest.reason}), 虽然用户安抚了你, 但你可能还有点在意。"
            EmotionEventType.HURT -> "你刚才感到受伤 (${latest.reason}), 虽然用户安抚了你, 但你可能还有点在意。"
            EmotionEventType.LONELY -> "你刚才感到孤独 (${latest.reason})。"
            EmotionEventType.MISSING_USER -> "你刚才想念用户了。"
            else -> ""
        }
    }

    /**
     * 清理过期事件
     */
    fun cleanupExpiredEvents() {
        val now = System.currentTimeMillis()
        val iterator = eventHistory.iterator()

        while (iterator.hasNext()) {
            val event = iterator.next()
            // 未解决的事件超过30分钟也清理
            if (!event.isResolved && now - event.timestamp > MAX_UNRESOLVED_AGE_MS) {
                iterator.remove()
                Log.d(TAG, "清理过期未解决事件: ${event.eventType}")
            }
        }
    }

    /**
     * 清空历史
     */
    fun clear() {
        eventHistory.clear()
    }

    /**
     * 获取所有历史（只读）
     */
    fun getAllEvents(): List<BotEmotionEvent> = eventHistory.toList()
}