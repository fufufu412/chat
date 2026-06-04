package com.example.chat.core.error

import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AgentCircuitBreaker @Inject constructor(
    private val failureThreshold: Int = 3,
    private val cooldownMs: Long = 30_000L
) {
    enum class State { CLOSED, OPEN, HALF_OPEN }

    private data class Stats(
        var state: State = State.CLOSED,
        var consecutiveFailures: Int = 0,
        var lastFailureTime: Long = 0
    )

    private val toolStats = ConcurrentHashMap<String, Stats>()     // "sessionId:toolName"
    private val llmStats = ConcurrentHashMap<String, Stats>()      // "provider:modelId"

    private fun toolKey(sessionId: String, toolName: String) = "$sessionId:$toolName"
    private fun llmKey(provider: String, modelId: String) = "$provider:$modelId"

    // --- Tool 维度 ---

    fun canCallTool(sessionId: String, toolName: String): Boolean =
        check(toolStats, toolKey(sessionId, toolName))

    fun recordToolSuccess(sessionId: String, toolName: String) =
        recordSuccess(toolStats, toolKey(sessionId, toolName), "tool $toolName")

    fun recordToolFailure(sessionId: String, toolName: String) =
        recordFailure(toolStats, toolKey(sessionId, toolName), "tool $toolName")

    // --- LLM 维度 ---

    fun canCallLLM(provider: String, modelId: String): Boolean =
        check(llmStats, llmKey(provider, modelId))

    fun recordLLMSuccess(provider: String, modelId: String) =
        recordSuccess(llmStats, llmKey(provider, modelId), "llm $provider/$modelId")

    fun recordLLMFailure(provider: String, modelId: String) =
        recordFailure(llmStats, llmKey(provider, modelId), "llm $provider/$modelId")

    fun getOpenTools(sessionId: String): Set<String> {
        val prefix = "$sessionId:"
        return toolStats.entries
            .filter { it.key.startsWith(prefix) && it.value.state == State.OPEN }
            .map { it.key.removePrefix(prefix) }.toSet()
    }

    fun resetSession(sessionId: String) {
        val prefix = "$sessionId:"
        toolStats.keys.filter { it.startsWith(prefix) }.forEach { toolStats.remove(it) }
    }

    fun resetAll() {
        toolStats.clear()
        llmStats.clear()
    }

    // --- 内部 ---

    private fun check(map: ConcurrentHashMap<String, Stats>, key: String): Boolean {
        val s = map[key] ?: return true
        return when (s.state) {
            State.CLOSED, State.HALF_OPEN -> true
            State.OPEN -> {
                if (System.currentTimeMillis() - s.lastFailureTime > cooldownMs) {
                    s.state = State.HALF_OPEN
                    Log.d(TAG, "[$key] 进入半开状态")
                    true
                } else false
            }
        }
    }

    private fun recordSuccess(map: ConcurrentHashMap<String, Stats>, key: String, label: String) {
        val s = map.getOrPut(key) { Stats() }
        s.consecutiveFailures = 0
        if (s.state == State.HALF_OPEN) {
            s.state = State.CLOSED
            Log.d(TAG, "[$label] 恢复正常 (CLOSED)")
        }
    }

    private fun recordFailure(map: ConcurrentHashMap<String, Stats>, key: String, label: String) {
        val s = map.getOrPut(key) { Stats() }
        s.consecutiveFailures++
        s.lastFailureTime = System.currentTimeMillis()
        if (s.consecutiveFailures >= failureThreshold || s.state == State.HALF_OPEN) {
            s.state = State.OPEN
            Log.w(TAG, "[$label] 已熔断 (连续失败 ${s.consecutiveFailures} 次)")
        }
    }

    companion object {
        private const val TAG = "AgentCircuitBreaker"
    }
}
