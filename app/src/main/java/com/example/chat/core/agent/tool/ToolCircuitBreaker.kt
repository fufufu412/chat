package com.example.chat.core.agent.tool

import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具熔断器
 *
 * 跨 SubAgent 的全局工具级错误率感知。
 * 当某个工具的连续失败次数超过阈值时，自动熔断（OPEN），
 * 阻止后续 SubAgent 继续调用已经挂掉的工具，避免级联浪费。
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

    private val stats = ConcurrentHashMap<String, ToolStats>()

    /**
     * 检查工具是否可以调用
     *
     * @return true 可以调用，false 已熔断
     */
    fun canCall(toolName: String): Boolean {
        val s = stats[toolName] ?: return true
        return when (s.state) {
            State.CLOSED -> true
            State.OPEN -> {
                // 检查冷却时间，过了冷却期进入 HALF_OPEN
                if (System.currentTimeMillis() - s.lastFailureTime > COOLDOWN_MS) {
                    s.state = State.HALF_OPEN
                    Log.d(TAG, "工具 $toolName 进入半开状态，允许试探调用")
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
    fun recordSuccess(toolName: String) {
        val s = stats.getOrPut(toolName) { ToolStats() }
        s.totalCalls++
        s.consecutiveFailures = 0
        if (s.state == State.HALF_OPEN) {
            s.state = State.CLOSED
            Log.d(TAG, "工具 $toolName 恢复正常（CLOSED）")
        }
    }

    /**
     * 记录工具调用失败
     */
    fun recordFailure(toolName: String) {
        val s = stats.getOrPut(toolName) { ToolStats() }
        s.totalCalls++
        s.totalFailures++
        s.consecutiveFailures++
        s.lastFailureTime = System.currentTimeMillis()

        if (s.consecutiveFailures >= FAILURE_THRESHOLD) {
            s.state = State.OPEN
            Log.w(TAG, "工具 $toolName 已熔断（连续失败 ${s.consecutiveFailures} 次）")
        } else if (s.state == State.HALF_OPEN) {
            // 半开状态下失败，重新熔断
            s.state = State.OPEN
            Log.w(TAG, "工具 $toolName 半开试探失败，重新熔断")
        }
    }

    /**
     * 获取工具当前状态描述（用于编排器决策参考）
     */
    fun getStatus(toolName: String): State {
        return stats[toolName]?.state ?: State.CLOSED
    }

    /**
     * 获取所有已熔断的工具名
     */
    fun getOpenTools(): Set<String> {
        return stats.filter { it.value.state == State.OPEN }.keys
    }

    /**
     * 重置所有状态（新会话时调用）
     */
    fun resetAll() {
        stats.clear()
    }

    /**
     * 重置指定工具的状态
     */
    fun reset(toolName: String) {
        stats.remove(toolName)
    }
}
