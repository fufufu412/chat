package com.example.chat.core.agent.sub.statemachine

import android.util.Log
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.subagent.SubAgentTask

/**
 * 预算和超时控制器
 *
 * 负责 Token 预算和执行超时的检查与控制
 *
 * 特性：
 * - Token 预算检查
 * - 执行超时检查
 * - 迭代次数检查
 * - 预警机制（达到阈值时发出警告）
 *
 * 使用方式：
 * ```kotlin
 * val controller = BudgetController(maxTokens, timeoutMs, maxIterations)
 *
 * // 检查预算状态
 * val status = controller.checkBudget(context)
 *
 * // 检查超时
 * val isTimedOut = controller.checkTimeout(context)
 *
 * // 检查是否应该终止
 * val reason = controller.shouldTerminate(context)
 * ```
 */
class BudgetController(
    /** Token 预算上限 */
    private val tokenBudget: Int = DEFAULT_TOKEN_BUDGET,

    /** 超时时间（毫秒） */
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,

    /** 最大迭代次数 */
    private val maxIterations: Int = DEFAULT_MAX_ITERATIONS,

    /** 预警阈值百分比（如 80 表示 80% 时发出警告） */
    private val warningThresholdPercent: Int = DEFAULT_WARNING_THRESHOLD,

    /** 严重警告阈值百分比 */
    private val criticalThresholdPercent: Int = DEFAULT_CRITICAL_THRESHOLD
) {
    companion object {
        private const val TAG = "BudgetController"

        /** 默认 Token 预算（100K，匹配主流 LLM 上下文窗口） */
        const val DEFAULT_TOKEN_BUDGET = 100_000

        /** 默认超时时间（毫秒） */
        const val DEFAULT_TIMEOUT_MS = 60_000L  // 60 秒

        /** 默认最大迭代次数 */
        const val DEFAULT_MAX_ITERATIONS = AgentConfig.DEFAULT_SUB_AGENT_MAX_STEPS

        /** 默认预警阈值 */
        const val DEFAULT_WARNING_THRESHOLD = 80

        /** 默认严重警告阈值 */
        const val DEFAULT_CRITICAL_THRESHOLD = 95
    }

    /**
     * 检查预算状态
     *
     * @param context 执行上下文
     * @return 预算状态
     */
    fun checkBudget(context: SubAgentContext): BudgetStatus {
        val usagePercent = context.tokenUsagePercent()

        return when {
            context.tokensUsed >= tokenBudget -> BudgetStatus.EXHAUSTED
            usagePercent >= criticalThresholdPercent -> BudgetStatus.CRITICAL
            usagePercent >= warningThresholdPercent -> BudgetStatus.WARNING
            else -> BudgetStatus.NORMAL
        }
    }

    /**
     * 检查预算状态（简化版）
     *
     * @param tokensUsed 已消耗 token
     * @return 预算状态
     */
    fun checkBudget(tokensUsed: Int): BudgetStatus {
        val usagePercent = if (tokenBudget > 0) {
            tokensUsed.toFloat() / tokenBudget * 100
        } else {
            0f
        }

        return when {
            tokensUsed >= tokenBudget -> BudgetStatus.EXHAUSTED
            usagePercent >= criticalThresholdPercent -> BudgetStatus.CRITICAL
            usagePercent >= warningThresholdPercent -> BudgetStatus.WARNING
            else -> BudgetStatus.NORMAL
        }
    }

    /**
     * 检查是否超时（基于有效执行时间，扣除暂停时长）
     *
     * @param context 执行上下文
     * @param currentTime 当前时间（毫秒），默认使用系统时间
     * @return 是否超时
     */
    fun checkTimeout(context: SubAgentContext, currentTime: Long = System.currentTimeMillis()): Boolean {
        return context.isTimedOut()
    }

    /**
     * 检查是否超时（简化版）
     *
     * @param startTime 开始时间（毫秒）
     * @param currentTime 当前时间（毫秒）
     * @return 是否超时
     */
    fun checkTimeout(startTime: Long, currentTime: Long = System.currentTimeMillis()): Boolean {
        return (currentTime - startTime) > timeoutMs
    }

    /**
     * 检查是否达到最大迭代次数
     *
     * @param context 执行上下文
     * @return 是否达到最大迭代次数
     *
     * 边界检查：iteration >= maxIterations
     * 例如：maxIterations = 10 时
     * - iteration = 9: 返回 false（第 10 次迭代进行中）
     * - iteration = 10: 返回 true（已完成 10 次迭代）
     */
    fun checkMaxIterations(context: SubAgentContext): Boolean {
        return context.isMaxIterationsReached()
    }

    /**
     * 检查是否达到最大迭代次数（简化版）
     *
     * @param iteration 当前迭代数（0-based）
     * @return 是否达到最大迭代次数
     */
    fun checkMaxIterations(iteration: Int): Boolean {
        return iteration >= maxIterations
    }

    /**
     * 检查是否应该终止任务
     *
     * @param context 执行上下文
     * @return 终止原因，如果不应该终止则返回 null
     */
    fun shouldTerminate(context: SubAgentContext): TerminationReason? {
        return when {
            checkMaxIterations(context) -> TerminationReason.MAX_ITERATIONS
            checkTimeout(context) -> TerminationReason.TIMEOUT
            else -> null
        }
    }

    /**
     * 获取预算警告
     *
     * @param context 执行上下文
     * @return 预算警告信息，如果无警告则返回 null
     */
    fun getBudgetWarning(context: SubAgentContext): BudgetWarning? {
        val status = checkBudget(context)
        val usagePercent = context.tokenUsagePercent()

        return when (status) {
            BudgetStatus.EXHAUSTED -> BudgetWarning(
                status = status,
                message = "Token 预算已耗尽: ${context.tokensUsed}/$tokenBudget",
                usagePercent = usagePercent,
                remainingTokens = 0
            )
            BudgetStatus.CRITICAL -> BudgetWarning(
                status = status,
                message = "Token 预算严重不足: ${context.tokensUsed}/$tokenBudget (${String.format("%.1f", usagePercent)}%)",
                usagePercent = usagePercent,
                remainingTokens = tokenBudget - context.tokensUsed
            )
            BudgetStatus.WARNING -> BudgetWarning(
                status = status,
                message = "Token 预算接近上限: ${context.tokensUsed}/$tokenBudget (${String.format("%.1f", usagePercent)}%)",
                usagePercent = usagePercent,
                remainingTokens = tokenBudget - context.tokensUsed
            )
            BudgetStatus.NORMAL -> null
        }
    }

    /**
     * 获取剩余时间（毫秒）
     *
     * @param context 执行上下文
     * @return 剩余时间，如果已超时则返回 0
     */
    fun getRemainingTimeMs(context: SubAgentContext): Long {
        val elapsed = context.elapsedMs()
        val remaining = timeoutMs - elapsed
        return if (remaining > 0) remaining else 0
    }

    /**
     * 获取剩余 Token 数量
     *
     * @param context 执行上下文
     * @return 剩余 Token 数量
     */
    fun getRemainingTokens(context: SubAgentContext): Int {
        val remaining = tokenBudget - context.tokensUsed
        return if (remaining > 0) remaining else 0
    }

    /**
     * 获取执行进度摘要
     *
     * @param context 执行上下文
     * @return 进度摘要字符串
     */
    fun getProgressSummary(context: SubAgentContext): String {
        val tokenStatus = checkBudget(context)
        val remainingTime = getRemainingTimeMs(context)

        return buildString {
            appendLine("=== 执行进度 ===")
            appendLine("迭代: ${context.iteration}/$maxIterations")
            appendLine("Token: ${context.tokensUsed}/$tokenBudget (${String.format("%.1f", context.tokenUsagePercent())}%)")
            appendLine("剩余时间: ${remainingTime / 1000}s")
            appendLine("预算状态: $tokenStatus")
        }
    }

    /**
     * 验证任务配置是否合理
     *
     * @param task 任务配置
     * @return 验证结果
     */
    fun validateTaskConfig(task: SubAgentTask): ValidationResult {
        val errors = mutableListOf<String>()

        if (task.maxSteps <= 0) {
            errors.add("maxSteps 必须大于 0，当前值: ${task.maxSteps}")
        } else if (task.maxSteps > 100) {
            errors.add("maxSteps 过大，建议不超过 100，当前值: ${task.maxSteps}")
        }

        if (task.contextBudget <= 0) {
            errors.add("contextBudget 必须大于 0，当前值: ${task.contextBudget}")
        } else if (task.contextBudget > 500_000) {
            errors.add("contextBudget 过大，建议不超过 500000，当前值: ${task.contextBudget}")
        }

        return if (errors.isEmpty()) {
            ValidationResult.Valid
        } else {
            ValidationResult.Invalid(errors)
        }
    }

    /**
     * 记录预算检查日志
     */
    fun logBudgetCheck(context: SubAgentContext) {
        val status = checkBudget(context)
        val warning = getBudgetWarning(context)

        Log.d(TAG, "预算检查: 状态=$status, Token=${context.tokensUsed}/$tokenBudget, 迭代=${context.iteration}/$maxIterations")

        warning?.let {
            if (it.status == BudgetStatus.CRITICAL || it.status == BudgetStatus.EXHAUSTED) {
                Log.w(TAG, it.message)
            } else {
                Log.i(TAG, it.message)
            }
        }
    }
}

/**
 * 预算状态
 */
enum class BudgetStatus {
    /** 正常 */
    NORMAL,

    /** 警告（接近上限） */
    WARNING,

    /** 严重警告（即将耗尽） */
    CRITICAL,

    /** 已耗尽 */
    EXHAUSTED;

    fun isOk(): Boolean = this == NORMAL
    fun isWarning(): Boolean = this == WARNING || this == CRITICAL
    fun isExhausted(): Boolean = this == EXHAUSTED
}

/**
 * 预算警告信息
 */
data class BudgetWarning(
    /** 预算状态 */
    val status: BudgetStatus,

    /** 警告消息 */
    val message: String,

    /** 使用百分比 */
    val usagePercent: Float,

    /** 剩余 Token */
    val remainingTokens: Int
)

/**
 * 验证结果
 */
sealed class ValidationResult {
    object Valid : ValidationResult()
    data class Invalid(val errors: List<String>) : ValidationResult()

    fun isValid(): Boolean = this is Valid
}

/**
 * 预算控制器构建器
 */
class BudgetControllerBuilder {
    private var tokenBudget: Int = BudgetController.DEFAULT_TOKEN_BUDGET
    private var timeoutMs: Long = BudgetController.DEFAULT_TIMEOUT_MS
    private var maxIterations: Int = BudgetController.DEFAULT_MAX_ITERATIONS
    private var warningThresholdPercent: Int = BudgetController.DEFAULT_WARNING_THRESHOLD
    private var criticalThresholdPercent: Int = BudgetController.DEFAULT_CRITICAL_THRESHOLD

    fun tokenBudget(budget: Int) = apply { tokenBudget = budget }
    fun timeoutMs(timeout: Long) = apply { timeoutMs = timeout }
    fun maxIterations(max: Int) = apply { maxIterations = max }
    fun warningThresholdPercent(threshold: Int) = apply { warningThresholdPercent = threshold }
    fun criticalThresholdPercent(threshold: Int) = apply { criticalThresholdPercent = threshold }

    fun build(): BudgetController {
        return BudgetController(
            tokenBudget = tokenBudget,
            timeoutMs = timeoutMs,
            maxIterations = maxIterations,
            warningThresholdPercent = warningThresholdPercent,
            criticalThresholdPercent = criticalThresholdPercent
        )
    }

    /**
     * 从 SubAgentTask 构建预算控制器
     */
    fun fromTask(task: SubAgentTask): BudgetControllerBuilder {
        return apply {
            tokenBudget = task.contextBudget
            maxIterations = task.maxSteps
        }
    }
}