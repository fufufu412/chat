package com.example.chat.core.agent.model.action

import com.example.chat.core.agent.protocol.AgentRequest

/**
 * Planner 的输出
 */
data class PlanResult(
    val thought: String,
    val action: AgentAction?,
    val tokensUsed: Int,
    val confidence: Float? = null,
    /** tool call 模式下直接提供 AgentRequest，跳过 actionToRequest 转换 */
    val request: AgentRequest? = null
)
