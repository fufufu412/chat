package com.example.chat.core.agent.context

/**
 * 上下文压缩预算计算器（纯工具，无状态）。
 *
 * 设计目标：
 * - 把"何时触发压缩"和"压缩到多小"两个决策完全参数化，绑定到当前模型的最大上下文窗口
 * - 阈值基于**可用上下文**（窗口 - 输出预留 - 系统预留），而非直接乘以窗口
 *
 * 参考 Hermes 上下文压缩方案：
 * - Agent 层 50% 阈值（可配）+ 压缩后保留 20%（可配）
 * - 摘要预算：内容 token × 0.2，最小 2000，最大 min(contextWindow × 0.05, 12000)
 */
object ContextBudgetCalculator {

    /**
     * 计算当前应使用的压缩阈值（prompt token 上限）。
     *
     * @param contextWindow 模型最大上下文窗口 token 数
     * @param thresholdRatio 阈值比例（0~1），例如 0.5 表示 50%
     * @param outputReserve 输出 token 预留（通常 = LLMCaller.ORCHESTRATOR_MAX_TOKENS）
     * @param systemPromptReserve 系统提示预留（通常 = ContextWindowGuard.SYSTEM_PROMPT_RESERVE_TOKENS）
     * @return 触发压缩的 prompt token 上限
     */
    fun thresholdTokens(
        contextWindow: Int,
        thresholdRatio: Double,
        outputReserve: Int,
        systemPromptReserve: Int
    ): Int {
        val usable = maxOf(0, contextWindow - outputReserve - systemPromptReserve)
        val ratio = thresholdRatio.coerceIn(0.0, 1.0)
        return (usable * ratio).toInt()
    }

    /**
     * 压缩后尾部保留预算。
     *
     * @param thresholdTokens 触发压缩的 prompt token 上限（由 [thresholdTokens] 计算）
     * @param targetRatio 压缩目标比例（0~1），例如 0.2 表示保留 20%
     * @return 尾部应保留的 token 预算
     */
    fun tailBudgetTokens(thresholdTokens: Int, targetRatio: Double): Int {
        val ratio = targetRatio.coerceIn(0.1, 0.8)
        return (thresholdTokens * ratio).toInt()
    }

    /**
     * 摘要最大 token。
     *
     * 取值规则（参照 Hermes）：
     * - 下限：max(contentTokens × 0.2, 2_000)
     * - 上限：min(contextWindow × 0.05, 12_000)
     *
     * @param contextWindow 模型最大上下文窗口 token 数
     * @param contentTokens 待摘要的中间记录 token 数
     */
    fun summaryBudgetTokens(contextWindow: Int, contentTokens: Int): Int {
        val maxByWindow = (contextWindow * 0.05).toInt()
        val minByContent = maxOf(2_000, (contentTokens * 0.2).toInt())
        return minByContent.coerceAtMost(minOf(maxByWindow, 12_000))
    }
}
