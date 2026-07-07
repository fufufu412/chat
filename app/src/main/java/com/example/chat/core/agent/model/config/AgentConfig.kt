package com.example.chat.core.agent.model.config

/**
 * ReAct 主循环配置。
 *
 * 演进历史：
 * - 旧版（Planner-First 双层）有 subAgentMaxSteps / subAgentTimeoutMs / subAgentContextWindowBudget /
 *   subAgentMaxOutputTokens / dagMaxConcurrency / enableDataflowDAG / orchestratorTimeoutMs /
 *   thoughtTimeoutMs / enableFastPath / fastPathConfidenceThreshold / contextCharBudget 等
 *   与双层编排器配套的字段。
 * - 当前架构：单层 ReAct 循环（[com.example.chat.core.agent.react.ReactRunner]），不再有
 *   sub-agent 包装。旧字段已删除。
 *
 * 运行时实际生效字段：
 * - [terminationPolicy]：终止策略（maxSteps / minSteps / stalledStepLimit / 复合置信度等）
 * - [maxReplanCount]：失败检测触发 ask_user 兜底的最大次数
 *
 * 其他配置（maxIterations / plannerTimeoutMs 等）从 [com.example.chat.infra.storage.PreferencesStorage]
 * 按调用方实时读取，不再走 AgentConfig 入口。
 */
data class AgentConfig(
    val terminationPolicy: TerminationPolicy = TerminationPolicy(),
    /**
     * 失败检测触发人工协助的最大次数。
     * 超过后不再 ask_user，直接返回失败提示。
     */
    val maxReplanCount: Int = DEFAULT_MAX_REPLAN_COUNT
) {
    companion object {
        /** 编排器默认最大 replan 次数（与原硬编码值一致） */
        const val DEFAULT_MAX_REPLAN_COUNT = 2
    }
}
