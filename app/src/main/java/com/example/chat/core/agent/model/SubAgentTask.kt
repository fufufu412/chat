package com.example.chat.core.agent.model

data class SubAgentTask(
    val prompt: String,
    val maxSteps: Int = 10,
    val timeoutMs: Long = 180_000,
    /** 指定使用的 skill ID，子代理将只加载该 skill 及其声明的工具 */
    val skillId: String? = null,
    /** 会话 ID，用于熔断器等按会话隔离的状态 */
    val sessionId: String = "default"
)
