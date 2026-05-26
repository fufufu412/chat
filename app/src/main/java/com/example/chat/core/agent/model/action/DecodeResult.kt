package com.example.chat.core.agent.model.action

/**
 * 协议解码完整结果
 *
 * decodeToResult() 返回的不仅是动作，还包含推理过程和置信度。
 * 消费方（Planner）直接用此结果构造 PlanResult，无需分支。
 */
data class DecodeResult(
    val action: AgentAction,
    val thought: String = "",
    val confidence: Float? = null
)
