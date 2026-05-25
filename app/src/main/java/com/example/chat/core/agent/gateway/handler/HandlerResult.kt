package com.example.chat.core.agent.gateway.handler

import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.protocol.AgentResponse

/**
 * Handler 统一返回类型
 *
 * 包含 AgentResponse（协议层结果）和原始 SubAgentResult 列表（供续接缓存等使用）
 */
data class HandlerResult(
    val response: AgentResponse,
    val rawSubAgentResults: List<SubAgentResult> = emptyList()
)
