package com.example.chat.core.agent.react

import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.memory.model.MemoryFragment

/**
 * 瞬时上下文 — 本轮 user message 才有的临时信号。
 *
 * 对应 Hermes prompt assembly 的 ephemeral 层，通过 [EphemeralLayerInjector]
 * 注入到 user message 内容前，不进入 system prompt 缓存。
 *
 * 设计原则：
 * - 每轮重建，不参与 system prompt 缓存 fingerprint
 * - 子任务委托时清空（防止子任务看到父轮次的临时信号）
 * - 利用 LLM 的 recency bias → 放在 user message 最前面
 *
 * @param userEmotionState 用户即时情绪（仅强度 >= 0.5 时注入）
 * @param userEmotionHistory 用户情绪历史（用于趋势异常检测）
 * @param crisisDetected 危机标志（触发保护模式约束）
 * @param kgEnhancedContext 知识图谱当轮检索结果（longTermSummary）
 * @param conversationFocus 对话焦点（上一轮 bot 回复 + 当前用户回复）
 * @param taskRelevantMemories 任务相关记忆（向量检索结果）
 */
data class EphemeralContext(
    val userEmotionState: UserEmotionState? = null,
    val userEmotionHistory: UserEmotionHistory? = null,
    val crisisDetected: Boolean = false,
    val kgEnhancedContext: String? = null,
    val conversationFocus: ConversationFocus? = null,
    val taskRelevantMemories: List<MemoryFragment> = emptyList()
)

/**
 * 对话焦点：上一轮 bot 说了什么 + 用户当前回应。
 *
 * 用于在 ephemeral 层告诉 LLM「对方在接你的话」，防止长对话中
 * 误把用户回应当作新话题。由 AgentChatCoordinator 从
 * SlidingWindowMemory.getRecentMessages 中提取。
 */
data class ConversationFocus(
    val previousBotMessage: String?,
    val currentUserReply: String
)
