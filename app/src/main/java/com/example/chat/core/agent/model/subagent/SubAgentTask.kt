package com.example.chat.core.agent.model.subagent

data class SubAgentTask(
    val prompt: String,
    val maxSteps: Int = 10,
    val timeoutMs: Long = 180_000,
    /** 指定使用的 skill ID，子代理将只加载该 skill 及其声明的工具 */
    val skillId: String? = null,
    /** 会话 ID，用于熔断器等按会话隔离的状态 */
    val sessionId: String,
    /** LLM 每次调用的最大输出 token 数，按 skill 复杂度分级 */
    val maxTokens: Int = 2000
)
