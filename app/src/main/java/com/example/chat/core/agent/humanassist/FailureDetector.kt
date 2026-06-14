package com.example.chat.core.agent.humanassist

import android.util.Log
import com.example.chat.core.agent.infra.ObservationUtils
import com.example.chat.core.agent.model.action.ReActStep

/**
 * 失败检测器
 *
 * 检测 Agent 执行过程中的异常模式：
 * - 同一工具连续调用 ≥3 次（循环检测）
 * - 同一动作重复执行 ≥3 次
 * - UI 状态循环（交替操作但界面无实质变化）
 * - Token 消耗超过阈值
 */
object FailureDetector {

    private const val TAG = "FailureDetector"

    // 同一工具连续调用次数阈值
    private const val REPEATED_TOOL_THRESHOLD = 3
    // Token 消耗阈值
    private const val TOKEN_OVERFLOW_THRESHOLD = 100000
    // 状态循环检测：最近 N 步中状态种类 ≤2 视为卡住
    private const val STATE_LOOP_WINDOW = 6
    private const val STATE_LOOP_MAX_DISTINCT = 2

    data class DetectionResult(
        val detected: Boolean,
        val reason: AskUserReason? = null,
        val message: String = ""
    )

    /**
     * UI 状态签名：从 observation 中提取的轻量状态指纹
     */
    data class StateSignature(
        val activityName: String?,
        val observationHash: Int
    )

    private val ACTIVITY_REGEX = Regex("Activity:\\s*(\\S+)")

    // 任意连续空白字符（用于 state signature 归一化）
    private val WHITESPACE_REGEX = Regex("\\s+")

    /**
     * 从工具 observation 中提取状态签名
     *
     * 修复历史：之前直接对整串 observation 调 hashCode，UI 完全相同但
     * 文本含换行/多余空白时 hash 不同，导致 state loop 检测永久失效。
     * 现对空白归一化后再 hash，UI 内容相同时签名稳定。
     */
    fun extractSignature(observation: String?): StateSignature {
        if (observation.isNullOrBlank()) return StateSignature(null, 0)
        val activityMatch = ACTIVITY_REGEX.find(observation)
        val activity = activityMatch?.groupValues?.get(1)
        // 归一化空白：合并连续空白字符 + 去除首尾空白，再计算 hash
        val normalized = observation.replace(WHITESPACE_REGEX, " ").trim()
        return StateSignature(activity, normalized.hashCode())
    }

    /**
     * 检测是否需要人工介入
     */
    fun detect(
        steps: List<ReActStep>,
        totalTokens: Int,
        stateSignatures: List<StateSignature> = emptyList(),
        tokenOverflowAskEnabled: Boolean = true
    ): DetectionResult {
        // 检测同一工具连续调用
        val loopResult = detectToolLoop(steps)
        if (loopResult.detected) return loopResult

        // 检测 UI 状态循环（交替操作但界面无变化）
        val stateLoopResult = detectStateLoop(stateSignatures)
        if (stateLoopResult.detected) return stateLoopResult

        // 检测 Token 溢出（可通过设置关闭）
        if (tokenOverflowAskEnabled && totalTokens > TOKEN_OVERFLOW_THRESHOLD) {
            Log.w(TAG, "Token 消耗过高: $totalTokens")
            return DetectionResult(
                detected = true,
                reason = AskUserReason.TOKEN_OVERFLOW,
                message = "已消耗 $totalTokens tokens，任务可能陷入困境。请告诉我接下来应该怎么做？"
            )
        }

        return DetectionResult(detected = false)
    }

    /**
     * 检测 UI 状态循环：最近 N 步中只出现 ≤2 种状态签名，说明界面卡在循环中
     *
     * 典型模式：tap → getUITree → tap → getUITree（工具交替但状态不变）
     */
    private fun detectStateLoop(signatures: List<StateSignature>): DetectionResult {
        if (signatures.size < STATE_LOOP_WINDOW) return DetectionResult(detected = false)

        val recent = signatures.takeLast(STATE_LOOP_WINDOW)
        val distinct = recent.distinct()

        if (distinct.size <= STATE_LOOP_MAX_DISTINCT) {
            Log.w(TAG, "检测到 UI 状态循环: 最近 $STATE_LOOP_WINDOW 步仅 ${distinct.size} 种状态")
            return DetectionResult(
                detected = true,
                reason = AskUserReason.UI_UNCHANGED,
                message = "操作了多次但界面状态没有变化，可能卡住了。请查看当前屏幕并告诉我应该怎么做？"
            )
        }

        return DetectionResult(detected = false)
    }

    private fun detectToolLoop(steps: List<ReActStep>): DetectionResult {
        if (steps.size < REPEATED_TOOL_THRESHOLD) {
            return DetectionResult(detected = false)
        }

        // 检查最近 N 步是否使用了同一个工具或同一个子代理
        val recentSteps = steps.takeLast(REPEATED_TOOL_THRESHOLD)

        // 检测 ToolCall 类型的循环
        val toolNames = recentSteps.mapNotNull { step ->
            (step.action as? com.example.chat.core.agent.model.action.AgentAction.ToolCall)?.tool
        }

        if (toolNames.size == REPEATED_TOOL_THRESHOLD && toolNames.distinct().size == 1) {
            val toolName = toolNames.first()
            // 检查是否都是失败的
            val allFailed = recentSteps.all { step ->
                ObservationUtils.hasFailureSignal(step.observation)
            }

            if (allFailed) {
                Log.w(TAG, "检测到工具循环: $toolName 连续失败 $REPEATED_TOOL_THRESHOLD 次")
                return DetectionResult(
                    detected = true,
                    reason = AskUserReason.LOOP_DETECTED,
                    message = "工具「$toolName」连续执行 $REPEATED_TOOL_THRESHOLD 次都失败了。请检查当前屏幕状态并告诉我应该怎么操作？"
                )
            }

            // 即使没全部失败，重复调用也可能有问题
            val allSameArgs = recentSteps.mapNotNull { step ->
                (step.action as? com.example.chat.core.agent.model.action.AgentAction.ToolCall)?.args?.toString()
            }.distinct().size == 1

            if (allSameArgs) {
                Log.w(TAG, "检测到重复操作: $toolName 相同参数连续 $REPEATED_TOOL_THRESHOLD 次")
                return DetectionResult(
                    detected = true,
                    reason = AskUserReason.LOOP_DETECTED,
                    message = "我在重复执行同一个操作（$toolName），似乎没有效果。请告诉我应该怎么做？"
                )
            }
        }

        // 检测 SpawnAgent 类型的循环（同一个 skillId 连续执行）
        val spawnSkillIds = recentSteps.mapNotNull { step ->
            (step.action as? com.example.chat.core.agent.model.action.AgentAction.SpawnAgent)?.skillId
        }

        if (spawnSkillIds.size == REPEATED_TOOL_THRESHOLD && spawnSkillIds.distinct().size == 1) {
            val skillId = spawnSkillIds.first()
            // 检查是否都是失败的
            val allFailed = recentSteps.all { step ->
                ObservationUtils.hasFailureSignal(step.observation)
            }

            if (allFailed) {
                Log.w(TAG, "检测到子代理循环: $skillId 连续失败 $REPEATED_TOOL_THRESHOLD 次")
                return DetectionResult(
                    detected = true,
                    reason = AskUserReason.LOOP_DETECTED,
                    message = "子代理「$skillId」连续执行 $REPEATED_TOOL_THRESHOLD 次都失败了。请告诉我应该怎么做？"
                )
            }
        }

        return DetectionResult(detected = false)
    }
}
