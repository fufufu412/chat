package com.example.chat.core.agent.model

import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.response.ResponseToolCall

data class AgentOutput(
    val finalAnswer: String,
    val toolCalls: List<ResponseToolCall> = emptyList(),
    val steps: List<ReActStep> = emptyList(),
    val totalTokensUsed: Int = 0,
    /** Planner 阶段消耗的 token 数 */
    val plannerTokensUsed: Int = 0,
    /** Executor 阶段消耗的 token 数 */
    val executorTokensUsed: Int = 0,
    /** 编排器上下文占用 token（本轮 Planner 各次调用 promptTokens 峰值），用于上下文窗口占用率 */
    val contextPromptTokens: Int = 0,
    /** 是否为快速路径（fast_finish）*/
    val isFastPath: Boolean = false,
    /** 用户的原始问题，用于润色器上下文 */
    val question: String? = null,
    /** Agent 执行开始时间戳（毫秒），用于日志排序 */
    val startedAt: Long = 0L
)
