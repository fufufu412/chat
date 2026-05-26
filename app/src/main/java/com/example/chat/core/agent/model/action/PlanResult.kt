package com.example.chat.core.agent.model.action

/**
 * ReAct 规划结果
 *
 * 统一承载协议解码后的动作，消费方不再需要根据协议模式分支。
 * - Markdown 模式：OrchestratorOutputParser 解析后直接产出 AgentAction
 * - ToolCall 模式：解码 tool_calls 后转换为 AgentAction
 */
data class PlanResult(
    val action: AgentAction,        // 统一动作（不再可选，fallback 使用 Finish）
    val thought: String,
    val tokensUsed: Int,
    val confidence: Float? = null
)
