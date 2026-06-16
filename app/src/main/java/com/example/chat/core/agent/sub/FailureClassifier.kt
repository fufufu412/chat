package com.example.chat.core.agent.sub

import com.example.chat.core.agent.infra.ObservationUtils
import com.example.chat.core.agent.model.subagent.SubAgentFailure
import com.example.chat.core.error.AgentError
import com.example.chat.core.error.ErrorClassifier
import com.example.chat.core.error.ErrorContext

/**
 * 纯函数失败分类器 —— Throwable + 上下文 → SubAgentFailure
 *
 * 设计目标：
 * - 不调用 LLM（避免分类本身消耗 token）
 * - 不依赖 IO（可单测、可并行调用）
 * - 输出包含「给 Planner 看的修复建议」—— 由分类逻辑直接生成模板字符串
 *
 * 与 core.error.ErrorClassifier 的关系：
 * - core.error.ErrorClassifier 负责 Throwable → AgentError 的基础分类
 * - 本类负责 AgentError → SubAgentFailure 的「业务路由」（含 replanHint）
 *
 * 分类路由规则（按优先级）：
 * ```
 * 工具超时 / 网络错误       → TRANSIENT    自动重试
 * 熔断（CircuitBreaker）    → RECOVERABLE 等待冷却或换用
 * 权限被拒 / 资源不存在    → PERMANENT   立即 ask_user
 * 其他可重试执行错误         → RECOVERABLE 注入资产清单的 replan
 * 子代理级 STUCK             → RECOVERABLE 注入资产清单的 replan
 * 崩溃/未知                  → UNKNOWN     默认 replan
 * ```
 */
class FailureClassifier(
    private val coreClassifier: ErrorClassifier = ErrorClassifier()
) {

    /**
     * 分类工具执行失败
     *
     * @param toolName        失败的工具名
     * @param failedAtIteration 失败发生的迭代（0-based）
     * @param throwable       原始异常（如果有）
     * @param resultText      工具返回的 result 文本（用于回填 rawError）
     */
    fun classifyToolFailure(
        toolName: String,
        failedAtIteration: Int,
        throwable: Throwable?,
        resultText: String?
    ): SubAgentFailure {
        val effectiveThrowable = throwable
            ?: RuntimeException(resultText?.take(200) ?: "未知工具错误")
        val agentError = coreClassifier.classify(effectiveThrowable, ErrorContext.Tool(toolName))
        val rawError = resultText?.take(500) ?: effectiveThrowable.message?.take(500).orEmpty()

        return when (agentError) {
            is AgentError.ToolError.Timeout,
            is AgentError.ToolError.Execution -> SubAgentFailure(
                failedAtIteration = failedAtIteration,
                toolName = toolName,
                category = SubAgentFailure.Category.TRANSIENT,
                rawError = rawError,
                agentError = agentError,
                replanHint = "工具 $toolName 执行超时/异常。" +
                    "建议：1) 先按 TRANSIENT 自动重试一次；2) 若仍失败，拆分任务为更小的子调用",
                retriable = true
            )
            is AgentError.ToolError.CircuitOpen -> SubAgentFailure(
                failedAtIteration = failedAtIteration,
                toolName = toolName,
                category = SubAgentFailure.Category.RECOVERABLE,
                rawError = rawError,
                agentError = agentError,
                replanHint = "工具 $toolName 已熔断（连续失败被自动熔断器拦截）。" +
                    "建议：等待冷却或换用其他工具达成同样目的",
                retriable = true
            )
            is AgentError.ToolError.Permission -> SubAgentFailure(
                failedAtIteration = failedAtIteration,
                toolName = toolName,
                category = SubAgentFailure.Category.PERMANENT,
                rawError = rawError,
                agentError = agentError,
                replanHint = "工具 $toolName 权限被拒。" +
                    "建议：先调用 ask_user 申请权限，或换用其他不需要该权限的工具",
                retriable = false
            )
            is AgentError.ToolError.NotFound -> SubAgentFailure(
                failedAtIteration = failedAtIteration,
                toolName = toolName,
                category = SubAgentFailure.Category.PERMANENT,
                rawError = rawError,
                agentError = agentError,
                replanHint = "工具 $toolName 不存在或目标资源已失效。" +
                    "建议：检查工具名拼写；如目标资源缺失则需 ask_user 重新提供",
                retriable = false
            )
            is AgentError.ToolError.Cancelled -> SubAgentFailure(
                failedAtIteration = failedAtIteration,
                toolName = toolName,
                category = SubAgentFailure.Category.UNKNOWN,
                rawError = "工具执行被取消",
                agentError = agentError,
                replanHint = "工具 $toolName 被取消（用户主动停止或上下文超时）",
                retriable = false
            )
            else -> SubAgentFailure(
                failedAtIteration = failedAtIteration,
                toolName = toolName,
                category = SubAgentFailure.Category.RECOVERABLE,
                rawError = rawError,
                agentError = agentError as? AgentError,
                replanHint = "工具 $toolName 返回了非预期结果。" +
                    "建议：检查参数格式与数据；考虑拆分任务或换用其他工具",
                retriable = false
            )
        }
    }

    /**
     * 分类子代理级「卡死」失败
     *
     * @param agentIndex         失败子代理索引（并行场景下）
     * @param failedAtIteration  失败时的迭代
     * @param recentObservations 最近 N 步的 observation 列表（用于判断卡死模式）
     */
    fun classifySubAgentStuck(
        agentIndex: Int?,
        failedAtIteration: Int,
        recentObservations: List<String>
    ): SubAgentFailure {
        // 连续 3 步都是错误 → 大概率调用方式错误（参数/工具名/数据格式）
        val consecutiveErrors = recentObservations.takeLast(3)
            .count { ObservationUtils.isErrorObservation(it) }

        return when {
            consecutiveErrors >= 3 -> SubAgentFailure(
                failedAtIteration = failedAtIteration,
                toolName = null,
                category = SubAgentFailure.Category.RECOVERABLE,
                rawError = recentObservations.lastOrNull()?.take(500) ?: "无 observation",
                agentError = null,
                replanHint = "子代理连续 $consecutiveErrors 步出错，" +
                    "很可能是工具选择或参数错误。建议：1) 改变工具组合；" +
                    "2) 拆分为更小的子任务；3) 换用其他 skill"
            )
            // 有过有效进展但中途卡死 → 可能是状态机死循环
            recentObservations.any { !ObservationUtils.isErrorObservation(it) } -> SubAgentFailure(
                failedAtIteration = failedAtIteration,
                toolName = null,
                category = SubAgentFailure.Category.RECOVERABLE,
                rawError = recentObservations.lastOrNull()?.take(500) ?: "无 observation",
                agentError = null,
                replanHint = "子代理在已有进展后卡死，可能陷入重复尝试。" +
                    "建议：直接基于已完成的产出继续，避开卡死路径"
            )
            // 完全没进展 → 可能是 skill 选错
            else -> SubAgentFailure(
                failedAtIteration = failedAtIteration,
                toolName = null,
                category = SubAgentFailure.Category.UNKNOWN,
                rawError = recentObservations.lastOrNull()?.take(500) ?: "无 observation",
                agentError = null,
                replanHint = "子代理未产生任何有效进展。" +
                    "建议：1) 换用其他 skill；2) 重新拆解用户问题"
            )
        }
    }
}
