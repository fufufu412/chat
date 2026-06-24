package com.example.chat.core.agent.tool

import com.example.chat.core.error.AgentCircuitBreaker
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具熔断器（薄封装）
 *
 * 内部委托 [AgentCircuitBreaker]，对 ToolExecutor 暴露三层粒度 API：
 * - [canCall] / [recordSuccess] / [recordFailure]：旧的工具名粒度（Layer 3 兼容路径）
 * - [canCallCategorized] / [recordSuccessCategorized] / [recordFailureCategorized]：
 *   参数指纹 + 错误类别的细粒度入口
 */
@Singleton
class ToolCircuitBreaker @Inject constructor(
    private val delegate: AgentCircuitBreaker
) {
    // ── 旧 API（兼容） ──
    fun canCall(sessionId: String, toolName: String): Boolean =
        delegate.canCallTool(sessionId, toolName)

    fun recordSuccess(sessionId: String, toolName: String) =
        delegate.recordToolSuccess(sessionId, toolName)

    fun recordFailure(sessionId: String, toolName: String) =
        delegate.recordToolFailure(sessionId, toolName)

    fun getStatus(sessionId: String, toolName: String) =
        AgentCircuitBreaker.State.CLOSED  // 状态查询保留为 CLOSED（兼容旧调用）

    fun getOpenTools(sessionId: String): Set<String> = delegate.getOpenTools(sessionId)

    fun resetSession(sessionId: String) = delegate.resetSession(sessionId)

    fun resetAll() = delegate.resetAll()

    // ── 新 API（三层粒度） ──

    /**
     * 综合检查：任一层 OPEN 即不可调用。
     *
     * @param argsHash 为 null 时跳过 Layer 1
     */
    fun canCallCategorized(sessionId: String, toolName: String, argsHash: String?): Boolean =
        delegate.canCallToolCategorized(sessionId, toolName, argsHash)

    /**
     * 记录失败到三层计数器。
     *
     * @return 本次失败"刚好"触发的熔断层；null 表示尚未触发
     */
    fun recordFailureCategorized(
        sessionId: String,
        toolName: String,
        argsHash: String,
        category: ToolErrorCategory
    ): AgentCircuitBreaker.TripInfo? =
        delegate.recordToolFailureCategorized(sessionId, toolName, argsHash, category)

    fun recordSuccessCategorized(sessionId: String, toolName: String, argsHash: String) =
        delegate.recordToolSuccessCategorized(sessionId, toolName, argsHash)
}
