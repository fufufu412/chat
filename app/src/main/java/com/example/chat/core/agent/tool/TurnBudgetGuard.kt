package com.example.chat.core.agent.tool

import android.util.Log
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.core.agent.infra.ObservationEnricher
import com.example.chat.core.agent.infra.ObservationParser
import com.example.chat.core.agent.tool.artifact.ToolArtifact
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 单轮 tool message 字符预算兜底（Hermes enforce_turn_budget 对齐）。
 *
 * 问题背景：
 *  - [ObservationEnricher] 在单条结果出口处按 heavyMaxChars（默认 2000）判断是否协议化；
 *    但模型可能在一轮内并发发起 N 个 tool_call，每个都不超 2000 chars，合计远超阈值
 *  - 单条阈值无法防御"小结果 × 大量"的累积场景
 *
 * 解决方案：
 *  - 在 [ToolParallelExecutor] 出口处 / [ReactRunner] 调 [enforceTurnBudget]
 *  - 累计本轮所有 [ToolParallelExecutor.ToolExecution] 的 text 长度
 *  - 若超 [AgentConfigLoader.effectiveTurnBudgetChars]：
 *     1. 跳过多模态 / 错误 / 已协议化的结果
 *     2. 按 text 长度倒序
 *     3. 把超出项强制再走一次 [ObservationEnricher.enrich]（落盘协议化）
 *
 * 设计原则：
 *  - 纯计算 + 状态变更最小（只修改 list 中 element 的 result 字段，不增删）
 *  - 复用 [ObservationEnricher] 的现有富化路径，不重复实现落盘
 *  - 调用方负责传 contextWindow（不同模型窗口不同）
 *
 * 参考：F:\gitHub\hermes-agent\tools\tool_result_storage.py:181-232 enforce_turn_budget
 */
@Singleton
class TurnBudgetGuard @Inject constructor(
    private val observationEnricher: ObservationEnricher,
    private val config: AgentConfigLoader
) {
    companion object {
        private const val TAG = "TurnBudgetGuard"
    }

    /**
     * 对当轮 tool execution 强制走整轮预算检查。
     *
     * @param executions 当轮所有 tool execution（按原始顺序）
     * @param contextWindow 当前模型最大上下文窗口（tokens）
     * @return 修改后的 executions（按原顺序；超预算项的 result 已被强制富化）
     */
    fun enforceTurnBudget(
        executions: List<ToolParallelExecutor.ToolExecution>,
        contextWindow: Int
    ): List<ToolParallelExecutor.ToolExecution> {
        if (executions.isEmpty() || contextWindow <= 0) return executions

        val budget = config.effectiveTurnBudgetChars(contextWindow)
        if (budget <= 0) return executions

        // 只对 ToolResult 类型做检查；BuiltinIntercepted 由 BuiltinToolHandler 单独处理
        val toolResults = executions.mapIndexedNotNull { idx, e ->
            val r = e.result
            if (r is ToolDispatcher.DispatchResult.ToolResult) Triple(idx, e, r) else null
        }
        if (toolResults.isEmpty()) return executions

        val totalChars = toolResults.sumOf { (_, _, r) -> r.result.text.length }
        if (totalChars <= budget) {
            Log.d(TAG, "within budget: total=$totalChars budget=$budget (no action)")
            return executions
        }

        Log.w(TAG, "turn budget exceeded: total=$totalChars budget=$budget overflow=${totalChars - budget} items=${toolResults.size}")

        // 收集可富化候选（已协议化 / 多模态 / 错误 跳过）
        data class Candidate(val idx: Int, val exec: ToolParallelExecutor.ToolExecution, val res: ToolDispatcher.DispatchResult.ToolResult, val size: Int)

        val candidates = toolResults.mapNotNull { (idx, exec, r) ->
            val text = r.result.text
            when {
                r.result.isError -> null
                r.result.outputArtifact is ToolArtifact.ImageArtifact -> null
                ObservationParser.looksStructured(text) -> null  // 已协议化
                text.isBlank() -> null
                else -> Candidate(idx, exec, r, text.length)
            }
        }.sortedByDescending { it.size }

        var remaining = totalChars
        var offloaded = 0
        // 复制一份 executions 准备修改
        val modified = executions.toMutableList()
        for (c in candidates) {
            if (remaining <= budget) break
            val beforeLen = c.res.result.text.length
            // 强制走一次 enrich；ObservationEnricher 内部已做
            // isError / looksStructured / 多模态 守卫，这里 text 已知是 raw 的
            val enriched = observationEnricher.enrich(
                toolName = c.res.toolName,
                skillId = c.res.skillId,
                result = c.res.result
            )
            val afterLen = enriched.text.length
            // 只有当 enrich 实际生效（text 缩短）时才更新
            if (afterLen < beforeLen) {
                modified[c.idx] = c.exec.copy(
                    result = c.res.copy(result = enriched)
                )
                remaining = remaining - beforeLen + afterLen
                offloaded++
                Log.d(TAG, "offloaded tool=${c.res.toolName} before=$beforeLen after=$afterLen remaining=$remaining")
            }
        }

        if (offloaded > 0) {
            Log.i(TAG, "turn budget enforced: offloaded=$offloaded items, total=$totalChars→$remaining chars, budget=$budget")
        }
        return modified
    }
}
