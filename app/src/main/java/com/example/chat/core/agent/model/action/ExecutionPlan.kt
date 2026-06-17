package com.example.chat.core.agent.model.action

/**
 * 执行计划：包含多个待执行的步骤
 *
 * 由 Planner 一次性生成，Executor 按顺序执行。
 */
data class ExecutionPlan(
    /** 计划的步骤列表 */
    val steps: List<PlannedStep>,
    /** 整体思考过程 */
    val thought: String,
    /** 计划的置信度 */
    val confidence: Float? = null,
    /** Planner LLM 调用消耗的 token 数（prompt + completion 总和） */
    val tokensUsed: Int = 0,
    /** Planner LLM 调用的输入 token 数（promptTokens），用于上下文窗口占用率计算 */
    val promptTokens: Int = 0,
    /** 是否为快速路径（简单聊天问题直接回答，跳过 Executor） */
    val isFastPath: Boolean = false
) {
    /** 是否为空计划 */
    fun isEmpty(): Boolean = steps.isEmpty()

    /** 是否只有一个 Finish 步骤 */
    fun isDirectFinish(): Boolean = steps.size == 1 && steps.first().action is AgentAction.Finish
}

/**
 * 计划中的单个步骤
 */
data class PlannedStep(
    /** 步骤索引（从 1 开始） */
    val stepIndex: Int,
    /** 要执行的动作 */
    val action: AgentAction,
    /** 该步骤的说明/目的 */
    val description: String,
    /** 预期结果描述（可选） */
    val expectedOutcome: String? = null,
    /** 依赖的前置步骤索引列表（用于并行执行时的依赖管理） */
    val dependsOn: List<Int> = emptyList()
) {
    /** 是否为终止步骤 */
    fun isTerminal(): Boolean = action is AgentAction.Finish
}

/**
 * 步骤执行结果
 */
data class StepExecutionResult(
    /** 对应的计划步骤 */
    val plannedStep: PlannedStep,
    /** 执行后的观察结果 */
    val observation: String,
    /** 是否执行成功 */
    val success: Boolean,
    /** 执行耗时（毫秒） */
    val durationMs: Long,
    /** 消耗的 token 数 */
    val tokensUsed: Int = 0
)
