package com.example.chat.core.agent.model.config

data class AgentConfig(
    val globalMaxSteps: Int = DEFAULT_GLOBAL_MAX_STEPS,
    val thoughtTimeoutMs: Long = 15_000,
    val enableFastPath: Boolean = true,
    val fastPathConfidenceThreshold: Float = 0.8f,
    val subAgentMaxSteps: Int = DEFAULT_SUB_AGENT_MAX_STEPS,
    val subAgentTimeoutMs: Long = 180_000,
    val terminationPolicy: TerminationPolicy = TerminationPolicy(),
    /** 上下文压缩的字符预算，超过时触发更高级别压缩 */
    val contextCharBudget: Int = 12000,
    /**
     * P0-2: 上下文压缩的 token 预算（与 MessageHistoryManager / ContextWindowGuard 对齐）。
     * 推荐使用此字段替代 contextCharBudget。默认 3000 token ≈ 12000 字符。
     */
    val contextTokenBudget: Int = 3000,
    /** SubAgent 上下文窗口 Token 预算上限（实际值取此值和模型上下文窗口的较小值，由 resolveContextBudget() 动态计算） */
    val subAgentContextWindowBudget: Int = 100_000,
    /** SubAgent 单次 LLM 调用最大输出 Token */
    val subAgentMaxOutputTokens: Int = 10000,
    /** DAG 执行器最大并发数（同时运行的 SubAgent 数量上限，避免资源耗尽） */
    val dagMaxConcurrency: Int = 5,
    /** 是否启用数据流 DAG 执行器（true=DataflowDAGExecutor, false=旧版 DAGExecutor） */
    val enableDataflowDAG: Boolean = true,
    /**
     * P0-3: 编排器整体超时（毫秒）。
     * 超过后走 reviewer.fallbackOnMaxSteps 同款兜底路径，避免 UI 无限转。
     * 默认 10 分钟 = 600_000ms。
     */
    val orchestratorTimeoutMs: Long = 600_000,
    /**
     * P1: 编排器最大 replan 次数。
     * 超过后不再重新规划，直接返回当前已收集的结果。
     * 默认 2 次（与原硬编码值一致）。
     */
    val maxReplanCount: Int = DEFAULT_MAX_REPLAN_COUNT
) {
    companion object {
        /** 编排器全局最大步数默认值 */
        const val DEFAULT_GLOBAL_MAX_STEPS = 25
        /** 子 Agent 最大步数默认值 */
        const val DEFAULT_SUB_AGENT_MAX_STEPS = 20
        /** 编排器默认超时（毫秒） */
        const val DEFAULT_ORCHESTRATOR_TIMEOUT_MS = 600_000L
        /** 编排器默认最大 replan 次数 */
        const val DEFAULT_MAX_REPLAN_COUNT = 2
    }
}
