package com.example.chat.core.agent.model.config

/**
 * 动态终止策略
 *
 * 替代固定步数上限，通过置信度评估和原地踏步检测实现智能终止。
 *
 * 默认值来自 [com.example.chat.core.agent.config.AgentConfigLoader]（assets/config/agent_config.json）。
 * 构造时仍可显式覆盖（用于单元测试 / 灰度配置）。
 */
data class TerminationPolicy(
    val maxSteps: Int = 25,
    val minSteps: Int = 2,
    val finishConfidenceThreshold: Float = 0.92f,
    val stalledStepLimit: Int = 2,
    /** 复合置信度中 LLM 自报分数的权重 */
    val llmWeight: Float = 0.4f,
    /** 复合置信度中任务进展分数的权重 */
    val progressWeight: Float = 0.35f,
    /** 复合置信度中动作多样性分数的权重 */
    val diversityWeight: Float = 0.25f,
    /** 动作多样性评估的滑动窗口大小 */
    val diversityWindow: Int = 5
) {
    companion object {
        /**
         * 从 [com.example.chat.core.agent.config.AgentConfigLoader] 构建默认 [TerminationPolicy]。
         */
        fun fromConfig(
            loader: com.example.chat.core.agent.config.AgentConfigLoader
        ): TerminationPolicy = TerminationPolicy(
            maxSteps = loader.react.maxSteps,
            minSteps = loader.react.minSteps,
            stalledStepLimit = loader.react.stalledStepLimit,
            finishConfidenceThreshold = loader.react.finishConfidenceThreshold
        )
    }
}

/**
 * 终止检测器
 *
 * 跟踪编排器循环状态，通过复合行为评估判断是否应提前终止。
 * 不再单纯依赖 LLM 自报置信度，而是综合执行结果和动作多样性。
 */
class TerminationDetector(private val policy: TerminationPolicy) {

    /** action 记录：summary + 是否成功 */
    private data class ActionRecord(val summary: String, val success: Boolean)

    private val recentActions = mutableListOf<ActionRecord>()
    private val stepOutcomes = mutableListOf<StepOutcome>()
    /** 上一步子 agent 是否执行失败（用于置信度惩罚） */
    private var lastStepFailed = false

    /**
     * 单步执行结果
     */
    data class StepOutcome(
        val hasObservation: Boolean,  // 是否有执行结果
        val isSuccess: Boolean        // 结果是否成功（非错误）
    )

    /**
     * 记录一步动作的摘要（用于原地踏步检测和多样性评估）。
     *
     * @param actionSummary 建议带上参数指纹（如 `toolName:argsHash`），
     *                      让"同名不同参"的合理调用不被误判为重复
     * @param success 该动作是否成功；stalled 检测只计连续失败的相同动作，
     *                成功的重复（幂等查询/再读确认）不视为卡住
     */
    fun recordAction(actionSummary: String, success: Boolean = true) {
        recentActions.add(ActionRecord(actionSummary, success))
    }

    /**
     * 记录一步的执行结果（用于任务进展评估）
     */
    fun recordOutcome(outcome: StepOutcome) {
        stepOutcomes.add(outcome)
        lastStepFailed = outcome.hasObservation && !outcome.isSuccess
    }

    /**
     * 检查是否应终止循环
     *
     * @param stepIndex 当前步数
     * @param llmConfidence LLM 在 Thought 中附带的完成置信度（0-1），null 表示未提供
     * @return 终止原因，null 表示不应终止
     */
    fun shouldTerminate(stepIndex: Int, llmConfidence: Float?): TerminateReason? {
        // 未达到最小步数，不终止
        if (stepIndex < policy.minSteps) return null

        // 复合置信度评估
        val composite = computeCompositeConfidence(llmConfidence)
        if (composite >= policy.finishConfidenceThreshold) {
            return TerminateReason.ConfidenceReached(composite)
        }

        // 原地踏步检测：连续 N 步动作完全相同 **且全部失败**
        // 成功的相同动作视为合理重复（幂等查询、确认读取等），不计入 stalled
        if (recentActions.size >= policy.stalledStepLimit) {
            val tail = recentActions.takeLast(policy.stalledStepLimit)
            val sameSummary = tail.map { it.summary }.distinct().size == 1
            val allFailed = tail.all { !it.success }
            if (sameSummary && allFailed) {
                return TerminateReason.Stalled(tail.first().summary)
            }
        }

        // 达到最大步数
        if (stepIndex >= policy.maxSteps) {
            return TerminateReason.MaxStepsReached
        }

        return null
    }

    /**
     * 计算复合置信度
     *
     * 综合三个信号：
     * - LLM 自报置信度（权重 0.4）
     * - 任务进展分数：有结果步骤中成功的比例（权重 0.35）
     * - 动作多样性分数：最近 N 步中不重复动作的比例（权重 0.25）
     */
    private fun computeCompositeConfidence(llmConfidence: Float?): Float {
        val llmScore = llmConfidence ?: 0f

        // 任务进展：有结果的步骤中成功的比例
        val progressScore = if (stepOutcomes.isEmpty()) 0f else {
            val withResult = stepOutcomes.filter { it.hasObservation }
            if (withResult.isEmpty()) 0f
            else withResult.count { it.isSuccess }.toFloat() / withResult.size
        }

        // 动作多样性：最近 N 步中不重复动作的比例（重复越多 = 越可能卡住）
        val window = recentActions.takeLast(policy.diversityWindow).map { it.summary }
        val diversityScore = if (window.isEmpty()) 0f
        else window.distinct().size.toFloat() / window.size

        return (policy.llmWeight * llmScore + policy.progressWeight * progressScore + policy.diversityWeight * diversityScore)
            .let { raw ->
                // 上一步子 agent 失败时，大幅降低置信度，阻止弱模型跳过重规划直接终止
                if (lastStepFailed) (raw - 0.3f) else raw
            }
            .coerceIn(0f, 1f)
    }

    fun reset() {
        recentActions.clear()
        stepOutcomes.clear()
        lastStepFailed = false
    }
}

sealed class TerminateReason {
    data class ConfidenceReached(val confidence: Float) : TerminateReason()
    data class Stalled(val repeatedAction: String) : TerminateReason()
    object MaxStepsReached : TerminateReason()
}
