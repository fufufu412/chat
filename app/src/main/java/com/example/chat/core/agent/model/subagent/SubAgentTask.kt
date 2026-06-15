package com.example.chat.core.agent.model.subagent

import com.example.chat.core.agent.model.config.AgentConfig

data class SubAgentTask(
    val prompt: String,
    val maxSteps: Int = AgentConfig.DEFAULT_SUB_AGENT_MAX_STEPS,
    val timeoutMs: Long = 180_000,
    /** 指定使用的 skill ID，子代理将只加载该 skill 及其声明的工具 */
    val skillId: String? = null,
    /** 会话 ID，用于熔断器等按会话隔离的状态 */
    val sessionId: String,
    /** 上下文窗口 Token 预算（消息历史累积上限，达到后触发压缩） */
    val contextBudget: Int = 100_000,
    /** 单次 LLM 调用最大输出 Token */
    val maxOutputTokens: Int = 4096,
    /** 消息 ID，用于关联日志到具体消息 */
    val messageId: String? = null
)
