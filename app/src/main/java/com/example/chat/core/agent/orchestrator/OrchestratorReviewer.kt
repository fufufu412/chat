package com.example.chat.core.agent.orchestrator

import android.util.Log
import com.example.chat.core.agent.infra.ObservationUtils
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.PlanResult
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.model.config.AgentConfig
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OrchestratorReviewer @Inject constructor() {
    companion object {
        private const val TAG = "OrchestratorReviewer"
        const val MAX_FAILED_FINISH_INTERCEPTS = 1
        /** 单个 observation 截断上限字符数，防止 token 过量消耗 */
        private const val MAX_OBSERVATION_CHARS = 2000
    }

    sealed class Decision {
        data class Finish(val answer: String) : Decision()
        data class Continue(val observation: String) : Decision()
        data class Terminate(val reason: String, val answer: String) : Decision()
    }

    fun reviewBeforeExecution(
        stepIndex: Int,
        planResult: PlanResult,
        terminationChecker: TerminationChecker,
        scratchpad: List<ReActStep>,
        finishInterceptCount: Int
    ): Decision {
        val action = planResult.action
        terminationChecker.recordAction(action)

        val terminateReason = terminationChecker.checkTermination(stepIndex, planResult.confidence)
        if (terminateReason != null && action !is AgentAction.Finish) {
            val reason = terminationChecker.formatReason(terminateReason)
            Log.w(TAG, "review.terminate step=$stepIndex reason=$reason action=${action::class.simpleName}")
            return Decision.Terminate(reason, planResult.thought)
        }

        if (action is AgentAction.Finish) {
            if (shouldInterceptFailedFinish(stepIndex, scratchpad, finishInterceptCount)) {
                Log.w(TAG, "review.intercept_finish_after_failure step=$stepIndex interceptCount=$finishInterceptCount")
                return Decision.Continue("系统拦截：子代理刚刚失败，不允许直接结束。请分析失败原因，尝试替代方案或清楚说明原因后再结束。")
            }
            Log.d(TAG, "review.finish step=$stepIndex confidence=${planResult.confidence}")
            return Decision.Finish(action.answer)
        }

        Log.d(TAG, "review.continue step=$stepIndex action=${action::class.simpleName} confidence=${planResult.confidence}")
        return Decision.Continue("")
    }

    fun recordExecutionOutcome(
        terminationChecker: TerminationChecker,
        result: OrchestratorExecutor.ExecutionResult
    ) {
        terminationChecker.recordOutcome(
            hasObservation = result.observation.isNotBlank(),
            isSuccess = result.success
        )
        Log.d(TAG, "review.record_outcome success=${result.success} hasObservation=${result.observation.isNotBlank()}")
    }

    fun fallbackOnMaxSteps(steps: List<ReActStep>): String {
        // 合并所有有 observation 的步骤结果，并对每个 observation 截断
        // 避免多步骤执行时前面的结果丢失，同时防止单个 observation 过长导致 token 过量
        val allObservations = steps.mapNotNull { step ->
            step.observation?.takeIf { it.isNotBlank() }
                ?.let { ObservationUtils.stripInternalLabels(it) }
                ?.take(MAX_OBSERVATION_CHARS)
        }
        if (allObservations.isNotEmpty()) {
            return allObservations.joinToString("\n\n")
        }
        // 兜底：返回最后步骤的 thought
        return steps.lastOrNull()?.thought ?: "抱歉，处理时间过长"
    }

    private fun shouldInterceptFailedFinish(
        stepIndex: Int,
        scratchpad: List<ReActStep>,
        finishInterceptCount: Int
    ): Boolean {
        if (stepIndex <= 1 || finishInterceptCount >= MAX_FAILED_FINISH_INTERCEPTS) return false
        val lastStep = scratchpad.lastOrNull() ?: return false
        val lastWasAgentAction = lastStep.action is AgentAction.SpawnAgent || lastStep.action is AgentAction.SpawnParallel
        val lastFailed = ObservationUtils.hasFailureSignal(lastStep.observation) || lastStep.observation?.contains("failed", ignoreCase = true) == true
        return lastWasAgentAction && lastFailed
    }

}
