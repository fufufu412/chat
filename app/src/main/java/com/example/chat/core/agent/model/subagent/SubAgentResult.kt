package com.example.chat.core.agent.model.subagent

import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.sub.statemachine.SubAgentTermination
import com.example.chat.core.response.ResponseToolCall

/**
 * 子代理执行结果
 *
 * 字段演进历史：
 * - v1：仅 success: Boolean
 * - v2：+ termination 枚举分类
 * - v3（当前）：+ partialOutputs / failure / completionRatio，承载「部分成功」语义
 *
 * 「部分成功」语义说明：
 * success=false 不再意味着「工作全丢」。本结构同时携带：
 * - [partialOutputs] 失败前已产出的可复用资产（跨 replan 缓存）
 * - [failure]       失败的结构化描述（分类 + 修复建议）
 * - [completionRatio] 完成度（steps 中成功步骤比例）
 *
 * 调用方契约：
 * - success=true 时 failure=null, partialOutputs 可以为空但若有则都是成功产出
 * - success=false 时 failure 必填；partialOutputs 可能为空（确实啥也没做）也可能非空（部分产出可救）
 * - completionRatio ∈ [0.0, 1.0]
 */
data class SubAgentResult(
    val summary: String,
    val output: Map<String, Any?> = emptyMap(),
    val toolCalls: List<ResponseToolCall> = emptyList(),
    val steps: List<ReActStep> = emptyList(),
    val tokensUsed: Int = 0,
    val success: Boolean = true,
    val agentIndex: Int? = null,
    /** 终止分类，null 表示旧代码路径（向后兼容） */
    val termination: SubAgentTermination? = null,
    // ===== v3 新增字段 =====
    /**
     * 部分产出：失败时仍可复用的资产
     *
     * - success=true：可包含所有成功产出的快照
     * - success=false：包含失败前已成功的产出，reusable=true 的会在 replan 时注入 Planner prompt
     */
    val partialOutputs: List<PartialOutput> = emptyList(),
    /**
     * 失败详情：仅 success=false 时非空
     */
    val failure: SubAgentFailure? = null,
    /**
     * 完成度（0.0~1.0）：steps 中成功步骤占总步骤的比例
     * - 1.0 = 全部步骤成功
     * - 0.0 = 一个步骤都没成功
     * 计算公式：successfulSteps / totalSteps，successfulSteps = observation 非错误的步骤数
     */
    val completionRatio: Float = 1.0f
) {
    init {
        require(completionRatio in 0.0f..1.0f) {
            "completionRatio 必须在 [0.0, 1.0]，实际=$completionRatio"
        }
    }

    /**
     * 是否值得救（用于编排器快速决策）
     *
     * 满足任一条件即认为「部分产出可复用」：
     * - 已完成度 ≥ 30%
     * - 存在可复用的 partialOutputs
     */
    val isRecoverable: Boolean
        get() = completionRatio >= RECOVERABLE_RATIO_THRESHOLD ||
            partialOutputs.any { it.reusable }

    /**
     * 是否有值得在 replan 中注入的资产
     */
    val hasUsableAssets: Boolean
        get() = partialOutputs.any { it.reusable }

    companion object {
        /** 完成度阈值：低于此值认为「确实没救」，replan 也无法复用 */
        const val RECOVERABLE_RATIO_THRESHOLD = 0.3f
    }
}
