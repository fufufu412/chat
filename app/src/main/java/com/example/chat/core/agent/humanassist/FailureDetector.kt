package com.example.chat.core.agent.humanassist

import android.util.Log
import com.example.chat.core.agent.context.ToolCallRecord
import com.example.chat.core.agent.infra.ObservationUtils

/**
 * 失败检测器（Planner-First 架构精简版）
 *
 * 检测 LLM 循环中的异常模式：
 * - 同一工具连续调用 ≥3 次（循环检测）
 * - UI 状态循环（交替操作但界面无实质变化）
 *
 * 旧版 SpawnAgent 循环检测已随 sub/ 删除而移除。
 */
object FailureDetector {

    private const val TAG = "FailureDetector"
    private const val REPEATED_TOOL_THRESHOLD = 3
    private const val STATE_LOOP_WINDOW = 6
    private const val STATE_LOOP_MAX_DISTINCT = 2

    data class DetectionResult(
        val detected: Boolean,
        val reason: AskUserReason? = null,
        val message: String = ""
    )

    data class StateSignature(
        val activityName: String?,
        val observationHash: Int
    )

    private val ACTIVITY_REGEX = Regex("Activity:\\s*(\\S+)")
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun extractSignature(observation: String?): StateSignature {
        if (observation.isNullOrBlank()) return StateSignature(null, 0)
        val activityMatch = ACTIVITY_REGEX.find(observation)
        val activity = activityMatch?.groupValues?.get(1)
        val normalized = observation.replace(WHITESPACE_REGEX, " ").trim()
        return StateSignature(activity, normalized.hashCode())
    }

    fun detect(
        records: List<ToolCallRecord>,
        stateSignatures: List<StateSignature> = emptyList()
    ): DetectionResult {
        val loopResult = detectToolLoop(records)
        if (loopResult.detected) return loopResult
        val stateLoopResult = detectStateLoop(stateSignatures)
        if (stateLoopResult.detected) return stateLoopResult
        return DetectionResult(detected = false)
    }

    private fun detectStateLoop(signatures: List<StateSignature>): DetectionResult {
        if (signatures.size < STATE_LOOP_WINDOW) return DetectionResult(detected = false)
        val recent = signatures.takeLast(STATE_LOOP_WINDOW)
        val distinct = recent.distinct()
        if (distinct.size <= STATE_LOOP_MAX_DISTINCT) {
            Log.w(TAG, "UI state loop: $STATE_LOOP_WINDOW steps only ${distinct.size} states")
            return DetectionResult(
                detected = true, reason = AskUserReason.UI_UNCHANGED,
                message = "操作了多次但界面状态没有变化，可能卡住了。请查看当前屏幕并告诉我应该怎么做？"
            )
        }
        return DetectionResult(detected = false)
    }

    private fun detectToolLoop(records: List<ToolCallRecord>): DetectionResult {
        if (records.size < REPEATED_TOOL_THRESHOLD) return DetectionResult(detected = false)

        val recent = records.takeLast(REPEATED_TOOL_THRESHOLD)
        val toolNames = recent.map { it.toolName }

        if (toolNames.distinct().size == 1) {
            val toolName = toolNames.first()
            val allFailed = recent.all { ObservationUtils.hasFailureSignal(it.observation) }
            if (allFailed) {
                Log.w(TAG, "Tool loop: $toolName failed $REPEATED_TOOL_THRESHOLD times")
                return DetectionResult(
                    detected = true, reason = AskUserReason.LOOP_DETECTED,
                    message = "工具「$toolName」连续执行 $REPEATED_TOOL_THRESHOLD 次都失败了。请检查当前屏幕状态并告诉我应该怎么操作？"
                )
            }
            // 同参数重复：只有"同参数 + 所有调用都没拿到有效进展"才算病态
            // 否则幂等查询（如 getLocation 多次确认）和空参数工具会被误判
            val allSameArgs = recent.map { it.toolArgs.toString() }.distinct().size == 1
            val noneSucceeded = recent.none { it.success }
            if (allSameArgs && noneSucceeded) {
                Log.w(TAG, "Repeated action: $toolName same args $REPEATED_TOOL_THRESHOLD times without progress")
                return DetectionResult(
                    detected = true, reason = AskUserReason.LOOP_DETECTED,
                    message = "我在重复执行同一个操作($toolName)，似乎没有效果。请告诉我应该怎么做？"
                )
            }
        }

        return DetectionResult(detected = false)
    }
}
