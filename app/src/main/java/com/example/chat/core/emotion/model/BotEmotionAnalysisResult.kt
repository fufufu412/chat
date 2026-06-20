package com.example.chat.core.emotion.model

/**
 * LLM分析Bot情绪变化的结果
 *
 * 由 LLMBotEmotionAnalyzer 产出，传递给 BotEmotionManager 更新Bot情绪状态。
 * 所有 delta 范围 [-0.3, 0.3]，正值表示增强，负值表示减弱。
 */
data class BotEmotionAnalysisResult(
    /** 愤怒变化量 */
    val angerDelta: Float,
    /** 悲伤变化量 */
    val sadnessDelta: Float,
    /** 开心变化量 */
    val joyDelta: Float,
    /** 焦虑变化量 */
    val anxietyDelta: Float,
    /** 孤独变化量 */
    val lonelinessDelta: Float,
    /** 困惑变化量 */
    val confusionDelta: Float,
    /** LLM推断的情绪变化原因（用于角色内心独白和日志） */
    val reason: String,
    /** 触发的事件类型，用于记录到BotEmotionHistory */
    val eventType: EmotionEventType?,
    /** 是否标记之前的负面事件为已解决（用户在安抚/道歉时为true） */
    val shouldResolvePrevious: Boolean,
    /** 推断置信度 (0.0-1.0) */
    val confidence: Float
)
