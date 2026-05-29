package com.example.chat.core.agent.orchestrator

import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.config.TerminateReason
import com.example.chat.core.agent.model.config.TerminationDetector
import com.example.chat.core.agent.model.config.TerminationPolicy

/**
 * 动态终止检测组件
 *
 * 从 OrchestratorAgent 主循环中提取，负责：
 * - 记录每步动作摘要和执行结果
 * - 判断是否应提前终止（置信度/原地踏步/最大步数）
 * - 生成终止原因文案
 */
class TerminationChecker(policy: TerminationPolicy) {

    private val detector = TerminationDetector(policy)

    /**
     * 记录当前动作（用于原地踏步和多样性评估）
     */
    fun recordAction(action: AgentAction) {
        detector.recordAction(buildActionSummary(action))
    }

    /**
     * 记录执行结果
     */
    fun recordOutcome(hasObservation: Boolean, isSuccess: Boolean) {
        detector.recordOutcome(
            TerminationDetector.StepOutcome(
                hasObservation = hasObservation,
                isSuccess = isSuccess
            )
        )
    }

    /**
     * 检查是否应终止
     *
     * @return 终止原因，null 表示不应终止
     */
    fun checkTermination(stepIndex: Int, confidence: Float?): TerminateReason? {
        return detector.shouldTerminate(stepIndex, confidence)
    }

    /**
     * 格式化终止原因为可读文案
     */
    fun formatReason(reason: TerminateReason): String {
        return when (reason) {
            is TerminateReason.ConfidenceReached ->
                "置信度达标(${reason.confidence})"
            is TerminateReason.Stalled ->
                "检测到原地踏步: ${reason.repeatedAction}"
            TerminateReason.MaxStepsReached ->
                "已达最大步数"
        }
    }

    companion object {
        fun buildActionSummary(action: AgentAction): String {
            return when (action) {
                is AgentAction.SpawnAgent -> "spawn:${action.skillId ?: "unknown"}:${action.prompt.hashCode()}"
                is AgentAction.SpawnParallel -> "parallel:${action.agents.size}"
                is AgentAction.AskUser -> "ask_user:${action.question.take(30)}"
                is AgentAction.Finish -> "finish"
                is AgentAction.ToolCall -> "tool:${action.tool}"
            }
        }
    }
}
