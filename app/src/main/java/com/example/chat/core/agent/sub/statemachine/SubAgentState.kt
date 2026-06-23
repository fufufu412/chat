package com.example.chat.core.agent.sub.statemachine

import com.example.chat.core.agent.sub.model.ToolNodeOutput
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.protocol.APIMessage

/**
 * SubAgent 状态定义
 *
 * 状态机遵循以下生命周期：
 * CREATED → PLANNING → EXECUTING → REVIEWING → (循环或终止)
 *
 * 终止状态：TERMINATED, FAILED
 */
enum class SubAgentState {
    /**
     * 初始状态：任务已创建但未开始执行
     * 入口：任务创建
     * 出口：Start 事件 → PLANNING
     */
    CREATED,

    /**
     * 规划状态：正在调用 LLM 获取下一步决策
     * 入口：Start, Continue, RestoreFromCheckpoint
     * 出口：LLMCallComplete → EXECUTING
     *       LLMCallFailed → FAILED
     *       Timeout → FAILED
     */
    PLANNING,

    /**
     * 执行状态：正在执行工具（单工具或 DAG）
     * 入口：LLMCallComplete
     * 出口：ToolExecutionComplete → REVIEWING
     *       ToolExecutionFailed → REVIEWING
     */
    EXECUTING,

    /**
     * 审阅状态：审阅执行结果，决定下一步动作
     * 入口：ToolExecutionComplete, ToolExecutionFailed
     * 出口：Continue → PLANNING
     *       Replan → CHECKPOINTED
     *       Finish → TERMINATED
     *       Escalate → TERMINATED
     */
    REVIEWING,

    /**
     * 检查点状态：已保存检查点，准备恢复或终止
     * 入口：Replan
     * 出口：RestoreFromCheckpoint → RECOVERING
     *       Fail → FAILED
     */
    CHECKPOINTED,

    /**
     * 恢复状态：从检查点恢复中
     * 入口：RestoreFromCheckpoint
     * 出口：CheckpointRestored → PLANNING
     *       RecoveryFailed → FAILED
     */
    RECOVERING,

    /**
     * 等待用户输入状态（可选，用于交互式任务）
     * 入口：AskUser 事件
     * 出口：UserResponse → PLANNING
     *       Cancel → TERMINATED
     */
    WAITING_USER,

    /**
     * 失败状态：任务失败，不可恢复
     * 入口：LLMCallFailed, RecoveryFailed, Fail
     * 出口：最终清理 → TERMINATED
     */
    FAILED,

    /**
     * 终止状态：任务结束（成功或失败）
     * 入口：Finish, Cancel, MaxIterationsReached, BudgetExhausted, Timeout, FAILED
     * 出口：无（最终状态）
     */
    TERMINATED;

    /**
     * 判断是否为终止状态
     */
    fun isTerminal(): Boolean = this == TERMINATED || this == FAILED

    /**
     * 判断是否可接受新事件
     */
    fun canAcceptEvent(): Boolean = !isTerminal()
}

/**
 * 状态机事件
 *
 * 触发状态转换的事件类型
 */
sealed class SubAgentEvent {
    // === 生命周期事件 ===

    /** 开始执行任务 */
    object Start : SubAgentEvent()

    /** 用户取消任务 */
    object Cancel : SubAgentEvent()

    /** 任务正常完成 */
    object Complete : SubAgentEvent()

    // === LLM 调用事件 ===

    /** 开始调用 LLM */
    object LLMCallStart : SubAgentEvent()

    /** LLM 调用成功返回 */
    data class LLMCallComplete(
        val toolCalls: List<Any>?,
        val content: String?,
        val tokensUsed: Int
    ) : SubAgentEvent()

    /** LLM 调用失败 */
    data class LLMCallFailed(
        val error: Throwable,
        val isRetryable: Boolean = false
    ) : SubAgentEvent()

    // === 工具执行事件 ===

    /** 开始执行工具 */
    data class ToolExecutionStart(
        val tools: List<String>
    ) : SubAgentEvent()

    /** 工具执行完成 */
    data class ToolExecutionComplete(
        val results: Map<String, ToolNodeOutput>,
        val allSuccess: Boolean
    ) : SubAgentEvent()

    /** 工具执行失败 */
    data class ToolExecutionFailed(
        val error: Throwable,
        val partialResults: Map<String, ToolNodeOutput> = emptyMap()
    ) : SubAgentEvent()

    // === 审阅事件 ===

    /** 审阅完成 */
    data class ReviewComplete(
        val verdict: ReviewDecision
    ) : SubAgentEvent()

    // === 检查点事件 ===

    /** 保存检查点 */
    object SaveCheckpoint : SubAgentEvent()

    /** 从检查点恢复 */
    data class RestoreFromCheckpoint(
        val checkpointId: String
    ) : SubAgentEvent()

    /** 检查点保存成功 */
    data class CheckpointSaved(
        val checkpoint: SubAgentCheckpoint
    ) : SubAgentEvent()

    /** 检查点恢复成功 */
    data class CheckpointRestored(
        val checkpoint: SubAgentCheckpoint
    ) : SubAgentEvent()

    // === 恢复事件 ===

    /** 重试当前操作 */
    object Retry : SubAgentEvent()

    /** 恢复失败 */
    data class RecoveryFailed(
        val error: Throwable
    ) : SubAgentEvent()

    // === 终止事件 ===

    /** 任务失败 */
    data class Fail(
        val error: Throwable,
        val reason: String? = null
    ) : SubAgentEvent()

    /** 达到最大迭代数 */
    data class MaxIterationsReached(
        val iterations: Int
    ) : SubAgentEvent()

    /** Token 预算耗尽 */
    data class BudgetExhausted(
        val usedTokens: Int,
        val budgetLimit: Int
    ) : SubAgentEvent()

    /** 执行超时 */
    data class Timeout(
        val elapsedMs: Long,
        val timeoutMs: Long
    ) : SubAgentEvent()

    /** 用户回复（WAITING_USER → PLANNING） */
    data class UserResponse(
        val response: String
    ) : SubAgentEvent()
}

/**
 * 审阅决策
 *
 * 审阅器根据执行结果做出的决策
 */
sealed class ReviewDecision {
    /**
     * 继续执行
     * @param feedback 反馈信息，为空表示无问题
     */
    data class Continue(val feedback: String = "") : ReviewDecision()

    /**
     * 需要重新规划
     * @param reason 重新规划的原因
     */
    data class Replan(val reason: String) : ReviewDecision()

    /**
     * 直接完成任务
     * @param answer 最终答案
     */
    data class Finish(val answer: String) : ReviewDecision()

    /**
     * 上报给上层（Orchestrator）
     * 用于需要人工干预或更高级别决策的情况
     * @param reason 上报原因
     */
    data class Escalate(val reason: String) : ReviewDecision()
}

/**
 * 任务终止原因
 */
enum class TerminationReason {
    /** 正常完成（通过 Finish） */
    FINISHED,

    /** 达到迭代上限 */
    MAX_ITERATIONS,

    /** Token 预算耗尽 */
    BUDGET_EXHAUSTED,

    /** 执行超时 */
    TIMEOUT,

    /** 用户取消 */
    CANCELLED,

    /** 错误终止 */
    ERROR,

    /** 上报终止 */
    ESCALATED,

    /** 等待用户输入（AskUser 超时或配额耗尽，需要外部恢复） */
    WAITING_USER
}

/**
 * SubAgent 终止分类（面向 orchestrator 的语义分类）
 *
 * 与 TerminationReason 的区别：
 * - TerminationReason 描述"为什么停了"（内部原因）
 * - SubAgentTermination 描述"结果怎么样"（外部语义）
 */
enum class SubAgentTermination {
    /** 任务成功完成 */
    SUCCEEDED,
    /** 在推进中但步数/预算用尽，值得继续 */
    NEEDS_MORE_STEPS,
    /** 陷入循环或连续失败，继续无意义 */
    STUCK,
    /** 发生不可恢复错误 */
    FAILED,
    /** 等待用户输入（AskUser 超时或配额耗尽），需要外部恢复后继续 */
    WAITING_USER
}

/**
 * 检查点数据
 *
 * 用于保存任务执行状态，支持从失败点恢复
 */
data class SubAgentCheckpoint(
    /** 唯一标识 */
    val checkpointId: String,

    /** 关联的任务 ID */
    val taskId: String,

    /** 当前迭代数 */
    val iteration: Int,

    /** 保存时的状态 */
    val state: SubAgentState,

    /** 完整消息历史 */
    val messageHistory: List<APIMessage>,

    /** 工具执行结果 */
    val toolResults: Map<String, ToolNodeOutput>,

    /** 已消耗 token */
    val tokensUsed: Int,

    /** 创建时间戳 */
    val createdAt: Long,

    /** 扩展元数据 */
    val metadata: Map<String, Any?> = emptyMap()
) {
    /**
     * 转换为 JSON 字符串（用于持久化）
     */
    fun toJson(): String {
        // 简化实现，实际应使用 Gson
        return buildString {
            append("{")
            append("\"checkpointId\":\"$checkpointId\",")
            append("\"taskId\":\"$taskId\",")
            append("\"iteration\":$iteration,")
            append("\"state\":\"$state\",")
            append("\"tokensUsed\":$tokensUsed,")
            append("\"createdAt\":$createdAt")
            append("}")
        }
    }
}

/**
 * 执行上下文
 *
 * 包含任务执行的完整上下文信息
 */
data class SubAgentContext(
    /** 任务 ID */
    val taskId: String,

    /** 技能 ID */
    val skillId: String?,

    /** 会话 ID */
    val sessionId: String,

    /** 最大迭代数 */
    val maxIterations: Int,

    /** Token 预算 */
    val maxTokens: Int,

    /** 超时时间（毫秒） */
    val timeoutMs: Long,

    /** 开始时间 */
    val startTime: Long,

    /** 当前状态 */
    val currentState: SubAgentState,

    /**
     * 当前迭代数（0-based）
     *
     * 语义：表示"已完成的完整迭代数"
     * - iteration = 0: 第 1 次迭代进行中
     * - iteration = 1: 第 1 次迭代完成，第 2 次迭代进行中
     * - iteration = N: 第 N 次迭代完成，第 N+1 次迭代进行中
     *
     * 边界检查：iteration >= maxIterations 表示已达上限
     * 例如：maxIterations = 10 时，允许 iteration = 0..9（共 10 次迭代）
     */
    val iteration: Int,

    /** 已消耗 token */
    val tokensUsed: Int,

    /** 检查点列表 */
    val checkpoints: List<SubAgentCheckpoint> = emptyList(),

    /** 错误列表 */
    val errors: List<ExecutionError> = emptyList(),

    /**
     * 暂停开始时间（毫秒），null 表示未暂停
     *
     * v4 新增：AskUser 等待用户输入时暂停超时计时，
     * 避免用户思考时间被算入执行超时
     */
    val pausedAtMs: Long? = null,

    /**
     * 累计暂停时长（毫秒）
     *
     * 每次从暂停恢复时累加 (当前时间 - pausedAtMs)
     */
    val totalPausedMs: Long = 0L
) {
    /**
     * 检查是否超出 Token 预算
     */
    fun isBudgetExhausted(): Boolean = tokensUsed >= maxTokens

    /**
     * 计算有效执行耗时（扣除暂停时长）
     * 这是超时判断的唯一依据
     */
    fun effectiveElapsedMs(currentTime: Long = System.currentTimeMillis()): Long {
        val rawElapsed = currentTime - startTime
        val currentPause = if (pausedAtMs != null) currentTime - pausedAtMs else 0L
        return rawElapsed - totalPausedMs - currentPause
    }

    /**
     * 检查是否超时（基于有效执行时间，扣除暂停时长）
     */
    fun isTimedOut(currentTime: Long = System.currentTimeMillis()): Boolean {
        return effectiveElapsedMs(currentTime) > timeoutMs
    }

    /**
     * 检查是否达到最大迭代数
     *
     * 边界检查：iteration >= maxIterations
     * 例如：maxIterations = 10 时
     * - iteration = 9: 返回 false（第 10 次迭代进行中，未达上限）
     * - iteration = 10: 返回 true（已完成 10 次迭代，达到上限）
     */
    fun isMaxIterationsReached(): Boolean = iteration >= maxIterations

    /**
     * 检查是否应该终止
     *
     * 注意：不再检查 isBudgetExhausted()。
     * 累计 API token 消耗不应导致终止 — 上下文大小由 MessageHistoryManager 负责压缩管理。
     * 真正的执行边界由迭代次数和超时控制。
     */
    fun shouldTerminate(currentTime: Long = System.currentTimeMillis()): TerminationReason? {
        return when {
            isMaxIterationsReached() -> TerminationReason.MAX_ITERATIONS
            isTimedOut(currentTime) -> TerminationReason.TIMEOUT
            else -> null
        }
    }

    /**
     * 计算已用时间（毫秒，含暂停，用于日志展示）
     */
    fun elapsedMs(currentTime: Long = System.currentTimeMillis()): Long {
        return currentTime - startTime
    }

    /**
     * 计算 Token 使用百分比
     */
    fun tokenUsagePercent(): Float {
        return if (maxTokens > 0) tokensUsed.toFloat() / maxTokens * 100 else 0f
    }

    /** 是否已暂停 */
    val isPaused: Boolean get() = pausedAtMs != null

    /**
     * 进入暂停状态（AskUser 等待用户输入时调用）
     */
    fun enterPause(): SubAgentContext = copy(pausedAtMs = System.currentTimeMillis())

    /**
     * 退出暂停状态（AskUser 收到用户回复或超时时调用）
     */
    fun exitPause(): SubAgentContext {
        if (pausedAtMs == null) return this
        val pauseDuration = System.currentTimeMillis() - pausedAtMs
        return copy(
            pausedAtMs = null,
            totalPausedMs = totalPausedMs + pauseDuration
        )
    }
}

/**
 * 执行错误记录
 */
data class ExecutionError(
    /** 错误发生时间 */
    val timestamp: Long,

    /** 错误发生的状态 */
    val state: SubAgentState,

    /** 错误信息 */
    val message: String,

    /** 错误堆栈（可选） */
    val stackTrace: String? = null,

    /** 是否可恢复 */
    val isRecoverable: Boolean = false
)

/**
 * 最终结果
 *
 * 任务执行的最终输出
 */
data class SubAgentFinalResult(
    /** 是否成功 */
    val success: Boolean,

    /** 摘要 */
    val summary: String,

    /** 结构化输出 */
    val output: Map<String, Any?>,

    /** 工具调用列表 */
    val toolCalls: List<ResponseToolCall>,

    /** ReAct 步骤列表 */
    val steps: List<ReActStep>,

    /** 已消耗 token */
    val tokensUsed: Int,

    /** 迭代次数 */
    val iterations: Int,

    /** 执行时长（毫秒） */
    val durationMs: Long,

    /** Agent 索引 */
    val agentIndex: Int? = null,

    /** 终止原因 */
    val terminationReason: TerminationReason? = null,

    /** 最后检查点 */
    val lastCheckpoint: SubAgentCheckpoint? = null,

    /** 错误列表 */
    val errors: List<ExecutionError> = emptyList()
) {
    /**
     * 生成简要报告
     */
    fun toBriefReport(): String {
        return buildString {
            appendLine("=== SubAgent 执行报告 ===")
            appendLine("成功: $success")
            appendLine("迭代: $iterations")
            appendLine("Token: $tokensUsed")
            appendLine("耗时: ${durationMs}ms")
            terminationReason?.let { appendLine("终止原因: $it") }
            if (!success && errors.isNotEmpty()) {
                appendLine("错误数: ${errors.size}")
                errors.firstOrNull()?.let { appendLine("首个错误: ${it.message}") }
            }
        }
    }
}
