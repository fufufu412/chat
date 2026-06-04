package com.example.chat.core.agent.tool

import com.example.chat.core.error.AgentCircuitBreaker
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具熔断器（向后兼容 shim）
 *
 * 内部使用 AgentCircuitBreaker，保持原有 API 不变。
 * 后续可直接注入 AgentCircuitBreaker 替代此 shim。
 */
@Singleton
class ToolCircuitBreaker @Inject constructor(
    private val delegate: AgentCircuitBreaker
) {
    fun canCall(sessionId: String, toolName: String): Boolean =
        delegate.canCallTool(sessionId, toolName)

    fun recordSuccess(sessionId: String, toolName: String) =
        delegate.recordToolSuccess(sessionId, toolName)

    fun recordFailure(sessionId: String, toolName: String) =
        delegate.recordToolFailure(sessionId, toolName)

    fun getStatus(sessionId: String, toolName: String) =
        AgentCircuitBreaker.State.CLOSED  // 简化：状态查询在 v2 中移除

    fun getOpenTools(sessionId: String): Set<String> = delegate.getOpenTools(sessionId)

    fun resetSession(sessionId: String) = delegate.resetSession(sessionId)

    fun resetAll() = delegate.resetAll()
}
