package com.example.chat.core.agent.tool

import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具熔断器
 *
 * 按会话隔离的工具级错误率感知。
 * 当某个工具在某个会话中连续失败次数超过阈值时，自动熔断（OPEN），
 * 阻止该会话后续 SubAgent 继续调用已经挂掉的工具，避免级联浪费。
 * 不同会话之间互不影响。
 *
 * 状态流转：CLOSED → OPEN → HALF_OPEN → CLOSED/OPEN
 */
@Singleton
class ToolCircuitBreaker @Inject constructor() {

    companion object {
        private const val TAG = "ToolCircuitBreaker"
        // 连续失败次数达到此值时熔断
        private const val FAILURE_THRESHOLD = 3
        // 熔断后的冷却时间（ms），过后进入 HALF_OPEN 允许试探
        private const val COOLDOWN_MS = 30_000L
    }

    enum class State { CLOSED, OPEN, HALF_OPEN }

    private data class ToolStats(
        var state: State = State.CLOSED,
        var consecutiveFailures: Int = 0,
        var lastFailureTime: Long = 0,
        var totalCalls: Int = 0,
        var totalFailures: Int = 0
    )

    // key = "sessionId:toolName"
    private val stats = ConcurrentHashMap<String, ToolStats>()

    private fun key(sessionId: String, toolName: String) = "$sessionId:$toolName"

    /**
     * 检查工具是否可以调用
     *
     * @return true 可以调用，false 已熔断
     */
    fun canCall(sessionId: String, toolName: String): Boolean {
        val s = stats[key(sessionId, toolName)] ?: return true
        return when (s.state) {
            State.CLOSED -> true
            State.OPEN -> {
                if (System.currentTimeMillis() - s.lastFailureTime > COOLDOWN_MS) {
                    s.state = State.HALF_OPEN
                    Log.d(TAG, "[$sessionId] 工具 $toolName 进入半开状态，允许试探调用")
                    true
                } else {
                    false
                }
            }
            State.HALF_OPEN -> true
        }
    }

    /**
     * 记录工具调用成功
     */
    fun recordSuccess(sessionId: String, toolName: String) {
        val k = key(sessionId, toolName)
        val s = stats.getOrPut(k) { ToolStats() }
        s.totalCalls++
        s.consecutiveFailures = 0
        if (s.state == State.HALF_OPEN) {
            s.state = State.CLOSED
            Log.d(TAG, "[$sessionId] 工具 $toolName 恢复正常（CLOSED）")
        }
    }

    /**
     * 记录工具调用失败
     */
    fun recordFailure(sessionId: String, toolName: String) {
        val k = key(sessionId, toolName)
        val s = stats.getOrPut(k) { ToolStats() }
        s.totalCalls++
        s.totalFailures++
        s.consecutiveFailures++
        s.lastFailureTime = System.currentTimeMillis()

        if (s.consecutiveFailures >= FAILURE_THRESHOLD) {
            s.state = State.OPEN
            Log.w(TAG, "[$sessionId] 工具 $toolName 已熔断（连续失败 ${s.consecutiveFailures} 次）")
        } else if (s.state == State.HALF_OPEN) {
            s.state = State.OPEN
            Log.w(TAG, "[$sessionId] 工具 $toolName 半开试探失败，重新熔断")
        }
    }

    /**
     * 获取工具当前状态
     */
    fun getStatus(sessionId: String, toolName: String): State {
        return stats[key(sessionId, toolName)]?.state ?: State.CLOSED
    }

    /**
     * 获取指定会话所有已熔断的工具名
     */
    fun getOpenTools(sessionId: String): Set<String> {
        val prefix = "$sessionId:"
        return stats.entries
            .filter { it.key.startsWith(prefix) && it.value.state == State.OPEN }
            .map { it.key.removePrefix(prefix) }
            .toSet()
    }

    /**
     * 重置指定会话的所有状态（会话结束时调用）
     */
    fun resetSession(sessionId: String) {
        val prefix = "$sessionId:"
        stats.keys.filter { it.startsWith(prefix) }.forEach { stats.remove(it) }
    }

    /**
     * 重置所有状态
     */
    fun resetAll() {
        stats.clear()
    }
}
