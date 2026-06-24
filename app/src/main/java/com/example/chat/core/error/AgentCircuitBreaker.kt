package com.example.chat.core.error

import android.util.Log
import com.example.chat.core.agent.tool.ToolErrorCategory
import com.example.chat.core.agent.tool.ToolReflector
import java.util.concurrent.ConcurrentHashMap

/**
 * 智能体熔断器 — 三层粒度。
 *
 * 旧版只按 (session, toolName) 计数，存在两个问题：
 * 1. 模型用不同参数重试同一工具（合理）会被算成"连续失败"误熔断
 * 2. 模型用完全相同参数反复重试（病态）要 3 次才触发，浪费调用
 *
 * 新版按三层独立计数：
 * - Layer 1: (session, toolName, argsHash)              阈值=2（零容忍重复）
 * - Layer 2: (session, toolName, errorCategory)         阈值=3（同类错误收敛）
 * - Layer 3: (session, toolName)                        阈值=5（兜底）
 *
 * 任一层命中阈值 → 视为该工具"该轮调用"已熔断，由 ToolExecutor 决定如何反馈给 LLM。
 *
 * 旧 API（canCallTool / recordToolFailure / recordToolSuccess）继续保留，
 * 仅在 Layer 3 维度等价工作，向后兼容。
 */
class AgentCircuitBreaker(
    /** Layer 3：工具全维度阈值（兜底） */
    private val failureThreshold: Int = 5,
    /** Layer 1：同参数指纹阈值（零容忍重复） */
    private val sameArgsThreshold: Int = 2,
    /** Layer 2：同错误类别阈值 */
    private val sameCategoryThreshold: Int = 3,
    private val cooldownMs: Long = 30_000L
) {
    enum class State { CLOSED, OPEN, HALF_OPEN }

    /** 三层熔断之一被触发时的元信息，供上层决定反思层级 */
    data class TripInfo(val layer: ToolReflector.Layer, val count: Int)

    private data class Stats(
        var state: State = State.CLOSED,
        var consecutiveFailures: Int = 0,
        var lastFailureTime: Long = 0
    )

    // Layer 3 — "$sessionId:$toolName"
    private val toolStats = ConcurrentHashMap<String, Stats>()
    // Layer 1 — "$sessionId:$toolName:$argsHash"
    private val argsStats = ConcurrentHashMap<String, Stats>()
    // Layer 2 — "$sessionId:$toolName:$category"
    private val categoryStats = ConcurrentHashMap<String, Stats>()
    // LLM 维度 — "$provider:$modelId"
    private val llmStats = ConcurrentHashMap<String, Stats>()

    private fun toolKey(sessionId: String, toolName: String) = "$sessionId:$toolName"
    private fun argsKey(sessionId: String, toolName: String, argsHash: String) = "$sessionId:$toolName:$argsHash"
    private fun categoryKey(sessionId: String, toolName: String, category: ToolErrorCategory) = "$sessionId:$toolName:${category.name}"
    private fun llmKey(provider: String, modelId: String) = "$provider:$modelId"

    // ─────────────────── 旧 API（兼容） ───────────────────

    fun canCallTool(sessionId: String, toolName: String): Boolean =
        check(toolStats, toolKey(sessionId, toolName))

    fun recordToolSuccess(sessionId: String, toolName: String) {
        recordSuccess(toolStats, toolKey(sessionId, toolName), "tool $toolName")
        // 兼容路径下成功也清理 Layer 1/2，避免旧调用方留下残留计数
        clearByPrefix(argsStats, "$sessionId:$toolName:")
        clearByPrefix(categoryStats, "$sessionId:$toolName:")
    }

    fun recordToolFailure(sessionId: String, toolName: String) =
        recordFailure(toolStats, toolKey(sessionId, toolName), "tool $toolName", failureThreshold)

    // ─────────────────── 新 API（三层粒度） ───────────────────

    /**
     * 综合判断：任一层 OPEN 即视为不可调用。
     *
     * @param argsHash null 时跳过 Layer 1 检查（参数不可哈希场景）
     */
    fun canCallToolCategorized(
        sessionId: String,
        toolName: String,
        argsHash: String?
    ): Boolean {
        if (!check(toolStats, toolKey(sessionId, toolName))) return false
        if (argsHash != null && !check(argsStats, argsKey(sessionId, toolName, argsHash))) return false
        // category 维度也参与判断
        ToolErrorCategory.values().forEach { cat ->
            if (!check(categoryStats, categoryKey(sessionId, toolName, cat))) return false
        }
        return true
    }

    /**
     * 记录一次失败到三层计数器。
     *
     * @return TripInfo 表示本次失败"刚好"触发了哪一层熔断（优先级 SAME_ARGS > SAME_ERROR > TOOL_LEVEL）；
     *         null 表示尚未触发
     */
    fun recordToolFailureCategorized(
        sessionId: String,
        toolName: String,
        argsHash: String,
        category: ToolErrorCategory
    ): TripInfo? {
        val arg = recordFailure(argsStats, argsKey(sessionId, toolName, argsHash), "args $toolName/$argsHash", sameArgsThreshold)
        val cat = recordFailure(categoryStats, categoryKey(sessionId, toolName, category), "cat $toolName/${category.name}", sameCategoryThreshold)
        val tool = recordFailure(toolStats, toolKey(sessionId, toolName), "tool $toolName", failureThreshold)

        return when {
            arg != null -> TripInfo(ToolReflector.Layer.SAME_ARGS, arg)
            cat != null -> TripInfo(ToolReflector.Layer.SAME_ERROR, cat)
            tool != null -> TripInfo(ToolReflector.Layer.TOOL_LEVEL, tool)
            else -> null
        }
    }

    /**
     * 工具成功时清理三层计数。
     */
    fun recordToolSuccessCategorized(sessionId: String, toolName: String, argsHash: String) {
        recordSuccess(toolStats, toolKey(sessionId, toolName), "tool $toolName")
        recordSuccess(argsStats, argsKey(sessionId, toolName, argsHash), "args $toolName/$argsHash")
        // 成功后清理该工具下所有 category 计数，让"换一类错误"重新计数
        clearByPrefix(categoryStats, "$sessionId:$toolName:")
    }

    // ─────────────────── LLM 维度 ───────────────────

    fun canCallLLM(provider: String, modelId: String): Boolean =
        check(llmStats, llmKey(provider, modelId))

    fun recordLLMSuccess(provider: String, modelId: String) =
        recordSuccess(llmStats, llmKey(provider, modelId), "llm $provider/$modelId")

    fun recordLLMFailure(provider: String, modelId: String) {
        recordFailure(llmStats, llmKey(provider, modelId), "llm $provider/$modelId", failureThreshold)
    }

    // ─────────────────── 查询 / 重置 ───────────────────

    fun getOpenTools(sessionId: String): Set<String> {
        val prefix = "$sessionId:"
        return toolStats.entries
            .filter { it.key.startsWith(prefix) && it.value.state == State.OPEN }
            .map { it.key.removePrefix(prefix) }.toSet()
    }

    fun resetSession(sessionId: String) {
        val prefix = "$sessionId:"
        clearByPrefix(toolStats, prefix)
        clearByPrefix(argsStats, prefix)
        clearByPrefix(categoryStats, prefix)
    }

    fun resetAll() {
        toolStats.clear()
        argsStats.clear()
        categoryStats.clear()
        llmStats.clear()
    }

    // ─────────────────── 内部 ───────────────────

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

    /**
     * @return 本次失败导致状态切到 OPEN 时返回 consecutiveFailures；
     *         否则返回 null
     */
    private fun recordFailure(
        map: ConcurrentHashMap<String, Stats>,
        key: String,
        label: String,
        threshold: Int
    ): Int? {
        val s = map.getOrPut(key) { Stats() }
        s.consecutiveFailures++
        s.lastFailureTime = System.currentTimeMillis()
        val wasOpen = s.state == State.OPEN
        if (s.consecutiveFailures >= threshold || s.state == State.HALF_OPEN) {
            s.state = State.OPEN
            if (!wasOpen) {
                Log.w(TAG, "[$label] 已熔断 (连续失败 ${s.consecutiveFailures} 次, 阈值=$threshold)")
                return s.consecutiveFailures
            }
        }
        return null
    }

    private fun clearByPrefix(map: ConcurrentHashMap<String, Stats>, prefix: String) {
        map.keys.filter { it.startsWith(prefix) }.forEach { map.remove(it) }
    }

    companion object {
        private const val TAG = "AgentCircuitBreaker"
    }
}
