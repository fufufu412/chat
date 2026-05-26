package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.sub.model.DAGIterationRecord
import com.example.chat.core.agent.sub.model.ToolDAGResult

/**
 * SubAgent 批次审阅器
 *
 * 在每轮 DAG 执行后审阅结果，决定下一步动作。
 * 当前仅使用规则判断，不调用 LLM。
 *
 * finish 由 LLM 自主决定（通过调用 finish 工具），reviewer 不做任务完成度的语义判断。
 */
class SubAgentReviewer {

    companion object {
        private const val TAG = "SubAgentReviewer"
        /** 连续失败触发 Replan 的阈值 */
        private const val REPLAN_FAILURE_THRESHOLD = 2
    }

    /**
     * 审阅 DAG 执行结果
     */
    fun review(
        dagResult: ToolDAGResult,
        history: List<DAGIterationRecord>,
        iteration: Int
    ): ReviewVerdict {
        // 规则1: 全部失败 → Replan
        if (dagResult.nodeOutputs.isNotEmpty() && dagResult.nodeOutputs.values.all { it.isError }) {
            val errors = dagResult.nodeOutputs.values
                .joinToString("; ") { "${it.nodeId}: ${it.result.take(100)}" }
            Log.w(TAG, "迭代 $iteration 全部失败: $errors")
            return ReviewVerdict.Replan("本轮所有工具执行失败: $errors")
        }

        // 规则2: 连续迭代失败超阈值 → Replan
        val consecutiveFailures = countConsecutiveFailures(history)
        if (consecutiveFailures >= REPLAN_FAILURE_THRESHOLD) {
            Log.w(TAG, "连续 $consecutiveFailures 轮包含失败工具")
            return ReviewVerdict.Replan("连续 $consecutiveFailures 轮执行中有工具失败，请换用其他方式")
        }

        // 规则3: 授权/熔断错误 → Continue 带反馈
        val blockedNodes = dagResult.nodeOutputs.values.filter { output ->
            val lower = output.result.lowercase()
            output.result.contains("需要授权") || output.result.contains("已熔断") ||
                lower.contains("unauthorized") || lower.contains("forbidden")
        }
        if (blockedNodes.isNotEmpty()) {
            val feedback = blockedNodes.joinToString("; ") {
                "${it.nodeId}(${it.result.take(80)})"
            }
            return ReviewVerdict.Continue("工具受限: $feedback，请换用其他方式")
        }

        // 规则4: 部分失败 → Continue 带反馈
        val failedNodes = dagResult.nodeOutputs.values.filter { it.isError }
        if (failedNodes.isNotEmpty()) {
            val feedback = failedNodes.joinToString("; ") {
                "${it.nodeId}: ${it.result.take(100)}"
            }
            return ReviewVerdict.Continue("部分工具失败: $feedback")
        }

        // 全部成功 → Continue（让 LLM 下轮决定是否 finish）
        return ReviewVerdict.Continue("")
    }

    private fun countConsecutiveFailures(history: List<DAGIterationRecord>): Int {
        var count = 0
        for (record in history.reversed()) {
            val hasFailure = record.results.values.any { it.isError }
            if (hasFailure) count++ else break
        }
        return count
    }
}

/**
 * 审阅结论
 */
sealed class ReviewVerdict {
    /** 继续执行，feedback 为空表示无问题 */
    data class Continue(val feedback: String) : ReviewVerdict()
    /** 需要重新规划 */
    data class Replan(val reason: String) : ReviewVerdict()
}
