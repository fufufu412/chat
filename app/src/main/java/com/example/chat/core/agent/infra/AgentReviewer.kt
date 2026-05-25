package com.example.chat.core.agent.infra

import android.util.Log
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.model.action.ReviewDecision
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Agent 每步审查器
 *
 * 每次工具执行后评估 observation 质量，决定下一步操作：
 * - Continue: 正常继续下一步
 * - Retry: 重试当前工具（同一工具最多重试 1 次）
 * - Replan: 带反馈让 Planner 重新规划
 *
 * 第一版为规则驱动，不调 LLM。
 */
@Singleton
class AgentReviewer @Inject constructor() {

    companion object {
        private const val TAG = "AgentReviewer"
        private const val MIN_OBSERVATION_LENGTH = 5
    }

    // 跟踪当前轮次中已重试的工具，避免无限重试
    private val retriedTools = mutableSetOf<String>()

    /**
     * 每次 Agent.run() 开始时调用，重置重试记录
     */
    fun reset() {
        retriedTools.clear()
    }

    fun review(
        thought: String,
        action: AgentAction,
        observation: String,
        scratchpad: List<ReActStep>
    ): ReviewDecision {
        val toolKey = when (action) {
            is AgentAction.ToolCall -> "tool:${action.tool}"
            is AgentAction.SpawnAgent -> "spawn:${action.skillId ?: "unknown"}"
            is AgentAction.SpawnParallel -> "parallel:${action.agents.size}"
            is AgentAction.AskUser -> "ask_user"
            is AgentAction.Finish -> "finish"
        }

        // 规则 1: 错误结果
        if (observation.startsWith("错误:") || observation.startsWith("错误：")) {
            return if (toolKey !in retriedTools) {
                retriedTools.add(toolKey)
                Log.d(TAG, "Retry: $toolKey (首次失败)")
                ReviewDecision.Retry("工具执行出错，重试一次: $observation")
            } else {
                Log.d(TAG, "Replan: $toolKey (重试后仍失败)")
                ReviewDecision.Replan("工具执行失败: $observation")
            }
        }

        // 规则 2: 空结果或过短
        if (observation.isBlank() || observation.length < MIN_OBSERVATION_LENGTH) {
            Log.d(TAG, "Replan: $toolKey (返回空结果)")
            return ReviewDecision.Replan("工具返回空结果，请换用其他方式")
        }

        // 规则 3: 需要授权
        if (observation.contains("需要授权")) {
            Log.d(TAG, "Replan: $toolKey (需要授权)")
            return ReviewDecision.Replan("工具需要用户授权，请换用其他方式或直接回答")
        }

        // 规则 4: 超时
        if (observation.contains("超时")) {
            Log.d(TAG, "Replan: $toolKey (执行超时)")
            return ReviewDecision.Replan("工具执行超时，请简化请求或换用其他方式")
        }

        // 默认: 继续
        return ReviewDecision.Continue
    }
}
