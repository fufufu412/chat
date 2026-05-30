package com.example.chat.core.agent.model.config

data class AgentConfig(
    val globalMaxSteps: Int = 25,
    val thoughtTimeoutMs: Long = 15_000,
    val enableFastPath: Boolean = true,
    val fastPathConfidenceThreshold: Float = 0.8f,
    val subAgentMaxSteps: Int = 20,
    val subAgentTimeoutMs: Long = 180_000,
    val terminationPolicy: TerminationPolicy = TerminationPolicy(),
    /** 上下文压缩的字符预算，超过时触发更高级别压缩 */
    val contextCharBudget: Int = 12000,
    /** SubAgent 上下文窗口 Token 预算（消息历史累积上限，达到后触发压缩） */
    val subAgentContextWindowBudget: Int = 100_000,
    /** SubAgent 单次 LLM 调用最大输出 Token */
    val subAgentMaxOutputTokens: Int = 4096
)
