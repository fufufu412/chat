package com.example.chat.core.agent.model

/**
 * 动态终止策略
 *
 * 替代固定步数上限，通过置信度评估和原地踏步检测实现智能终止。
 */
data class TerminationPolicy(
    val maxSteps: Int = 25,
    val minSteps: Int = 2,
    val finishConfidenceThreshold: Float = 0.92f,
    val stalledStepLimit: Int = 2
)

/**
 * 终止检测器
 *
 * 跟踪编排器循环状态，判断是否应提前终止。
 */
class TerminationDetector(private val policy: TerminationPolicy) {

    private val recentActions = mutableListOf<String>()

    /**
     * 记录一步动作的摘要（用于原地踏步检测）
     */
    fun recordAction(actionSummary: String) {
        recentActions.add(actionSummary)
    }

    /**
     * 检查是否应终止循环
     *
     * @param stepIndex 当前步数
     * @param confidence LLM 在 Thought 中附带的完成置信度（0-1），null 表示未提供
     * @return 终止原因，null 表示不应终止
     */
    fun shouldTerminate(stepIndex: Int, confidence: Float?): TerminateReason? {
        // 未达到最小步数，不终止
        if (stepIndex < policy.minSteps) return null

        // 置信度达标
        if (confidence != null && confidence >= policy.finishConfidenceThreshold) {
            return TerminateReason.ConfidenceReached(confidence)
        }

        // 原地踏步检测：连续 N 步动作完全相同
        if (recentActions.size >= policy.stalledStepLimit) {
            val tail = recentActions.takeLast(policy.stalledStepLimit)
            if (tail.distinct().size == 1) {
                return TerminateReason.Stalled(tail.first())
            }
        }

        // 达到最大步数
        if (stepIndex >= policy.maxSteps) {
            return TerminateReason.MaxStepsReached
        }

        return null
    }

    fun reset() {
        recentActions.clear()
    }
}

sealed class TerminateReason {
    data class ConfidenceReached(val confidence: Float) : TerminateReason()
    data class Stalled(val repeatedAction: String) : TerminateReason()
    object MaxStepsReached : TerminateReason()
}
