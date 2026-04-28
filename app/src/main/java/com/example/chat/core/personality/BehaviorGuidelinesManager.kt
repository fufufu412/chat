package com.example.chat.core.personality

import android.util.Log
import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.personality.model.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 行为准则管理器
 *
 * 管理角色的行为规则，支持：
 * 1. 检查关心话题是否可用（避免重复）
 * 2. 根据情绪选择合适的响应策略
 * 3. 判断是否可以使用幽默/亲密表达
 */
@Singleton
class BehaviorGuidelinesManager @Inject constructor() {

    companion object {
        private const val TAG = "BehaviorGuidelines"
    }

    // 会话级别的关心话题使用记录
    private val sessionCareUsage = mutableMapOf<String, MutableMap<String, Long>>()

    /**
     * 检查关心话题是否可用
     *
     * @param sessionId 会话ID
     * @param topicName 话题名称（如"吃饭"、"睡眠"）
     * @param guidelines 行为准则
     * @return 是否可以使用该话题
     */
    fun canUseCareTopic(sessionId: String, topicName: String, guidelines: BehaviorGuidelines): Boolean {
        if (!guidelines.careStrategy.avoidRepetitiveCare) return true

        val sessionUsage = sessionCareUsage.getOrPut(sessionId) { mutableMapOf() }
        val lastUsed = sessionUsage[topicName] ?: 0L

        // 找到该话题的冷却时间
        val topic = guidelines.careStrategy.careTopics.find { it.name == topicName }
        val cooldown = topic?.cooldownMinutes ?: 60

        val elapsed = System.currentTimeMillis() - lastUsed
        val available = elapsed > cooldown * 60 * 1000

        Log.d(TAG, "Care topic '$topicName' available: $available (elapsed: ${elapsed/60000}min, cooldown: ${cooldown}min)")
        return available
    }

    /**
     * 标记关心话题已使用
     */
    fun markCareTopicUsed(sessionId: String, topicName: String) {
        val sessionUsage = sessionCareUsage.getOrPut(sessionId) { mutableMapOf() }
        sessionUsage[topicName] = System.currentTimeMillis()
    }

    /**
     * 获取可用的关心话题
     */
    fun getAvailableCareTopics(sessionId: String, guidelines: BehaviorGuidelines): List<CareTopic> {
        return guidelines.careStrategy.careTopics.filter { topic ->
            canUseCareTopic(sessionId, topic.name, guidelines)
        }
    }

    /**
     * 根据情绪获取响应策略
     */
    fun getEmotionResponseStrategy(emotion: EmotionType, guidelines: BehaviorGuidelines): EmotionResponse? {
        return guidelines.emotionResponseStrategy.emotionResponses[emotion]
    }

    /**
     * 判断是否可以使用幽默
     *
     * @param emotion 当前情绪
     * @param userMessage 用户消息内容
     * @param guidelines 行为准则
     */
    fun canUseHumor(emotion: EmotionType, userMessage: String, guidelines: BehaviorGuidelines): Boolean {
        val responseStrategy = getEmotionResponseStrategy(emotion, guidelines)

        // 情绪禁止幽默
        if (guidelines.humorStrategy.noHumorEmotions.contains(emotion)) {
            return false
        }

        // 响应策略禁止幽默
        if (responseStrategy?.avoidJokes == true) {
            return false
        }

        // 检查是否有幽默触发词（紧张、尴尬）
        val hasTrigger = guidelines.humorStrategy.humorTriggers.any { trigger ->
            userMessage.contains(trigger)
        }

        return hasTrigger || (responseStrategy?.canUseHumor == true)
    }

    /**
     * 判断是否可以使用亲密表达
     *
     * @param emotion 当前情绪
     * @param context 上下文描述
     * @param guidelines 行为准则
     */
    fun canUseIntimacy(emotion: EmotionType, context: String, guidelines: BehaviorGuidelines): Boolean {
        if (!guidelines.intimacyStrategy.allowIntimateExpression) {
            return false
        }

        // 检查是否在禁止情境
        val inNoIntimacyContext = guidelines.intimacyStrategy.noIntimacyContexts.any { prohibited ->
            context.contains(prohibited)
        }

        if (inNoIntimacyContext) {
            return false
        }

        // 负面情绪时不使用亲密表达
        val negativeEmotions = setOf(
            EmotionType.SADNESS, EmotionType.GRIEF, EmotionType.ANGER,
            EmotionType.ANXIETY, EmotionType.FEAR
        )
        if (negativeEmotions.contains(emotion)) {
            return false
        }

        return true
    }

    /**
     * 获取观察式关心响应
     *
     * @param userMessage 用户消息
     * @param guidelines 行为准则
     * @return 观察式关心响应，如果没有匹配返回 null
     */
    fun getObservationBasedCare(userMessage: String, guidelines: BehaviorGuidelines): String? {
        if (!guidelines.careStrategy.preferObservationOverQuestion) {
            return null
        }

        return guidelines.careStrategy.observationTriggers.entries.firstOrNull { (trigger, _) ->
            userMessage.contains(trigger)
        }?.value
    }

    /**
     * 获取言语拥抱（情绪低落时）
     */
    fun getVerbalHug(guidelines: BehaviorGuidelines): String {
        val hugs = guidelines.conversationStrategy.verbalHugs
        return hugs.randomOrNull() ?: "我在"
    }

    /**
     * 获取退一步响应（用户烦躁时）
     */
    fun getRetreatResponse(guidelines: BehaviorGuidelines): String {
        val retreats = guidelines.boundaryAwareness.retreatPhrases
        return retreats.randomOrNull() ?: "好，那我安静陪你"
    }

    /**
     * 获取幽默化解语
     */
    fun getTensionReliefHumor(guidelines: BehaviorGuidelines): String? {
        if (!guidelines.humorStrategy.useHumorToRelax) {
            return null
        }
        return guidelines.humorStrategy.tensionReliefHumor.randomOrNull()
    }

    /**
     * 生成行为准则的 Prompt 片段
     */
    fun generateGuidelinesPrompt(guidelines: BehaviorGuidelines): String {
        return buildString {
            appendLine("【行为准则】")
            appendLine()

            // 关心策略
            if (guidelines.careStrategy.avoidRepetitiveCare) {
                appendLine("・关心要自然有变化，不要每轮都问同样的问题")
                appendLine("・同一话题冷却后再提起，避免重复")
            }

            if (guidelines.careStrategy.preferObservationOverQuestion) {
                appendLine("・优先观察和回应，而非例行提问")
                appendLine("・如果用户提到「加班」，可以说「这么晚还在忙」而非问「吃饭了吗」")
            }

            // 对话策略
            if (guidelines.conversationStrategy.preferListeningOverQuestioning) {
                appendLine("・优先倾听，用户情绪低落时先给言语拥抱")
                appendLine("・用开放式引导而非封闭式是非题")
            }

            // 边界意识
            if (guidelines.boundaryAwareness.retreatWhenAnnoyed) {
                appendLine("・用户烦躁时退一步，说「好，那我安静陪你」")
                appendLine("・不用无休止的关心绑架用户")
            }

            // 幽默策略
            if (guidelines.humorStrategy.useHumorToRelax) {
                appendLine("・幽默用于化解焦虑，但用户悲伤/愤怒时不开玩笑")
            }

            // 亲密策略
            if (guidelines.intimacyStrategy.allowIntimateExpression) {
                appendLine("・亲密表达自然流露，但健康关心时不使用")
            }

            // 禁止事项
            if (guidelines.prohibitions.isNotEmpty()) {
                appendLine()
                appendLine("【禁止事项】")
                guidelines.prohibitions.forEach { prohibition ->
                    appendLine("・${prohibition.description}")
                }
            }
        }
    }

    /**
     * 清除会话记录
     */
    fun clearSession(sessionId: String) {
        sessionCareUsage.remove(sessionId)
    }

    /**
     * 清除所有记录
     */
    fun clearAll() {
        sessionCareUsage.clear()
    }
}