package com.example.chat.core.agent.model.subagent

import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.role.ModelContextWindowMap

data class SubAgentTask(
    val prompt: String,
    val maxSteps: Int = AgentConfig.DEFAULT_SUB_AGENT_MAX_STEPS,
    val timeoutMs: Long = 180_000,
    /** 指定使用的 skill ID，子代理将只加载该 skill 及其声明的工具 */
    val skillId: String? = null,
    /** 会话 ID，用于熔断器等按会话隔离的状态 */
    val sessionId: String,
    /** 上下文窗口 Token 预算上限（实际值取 contextBudget 和模型上下文窗口的较小值） */
    val contextBudget: Int = 100_000,
    /** 单次 LLM 调用最大输出 Token（与 AgentConfig.subAgentMaxOutputTokens 对齐） */
    val maxOutputTokens: Int = 10000,
    /** 消息 ID，用于关联日志到具体消息 */
    val messageId: String? = null,
    /** 当前模型 ID，用于动态解析上下文预算 */
    val modelId: String? = null,
    /** 当前 provider，用于动态解析上下文预算 */
    val provider: String? = null
) {
    /** 解析实际上下文预算：取 contextBudget 和模型上下文窗口的较小值 */
    fun resolveContextBudget(): Int {
        val modelWindow = if (modelId != null && provider != null) {
            ModelContextWindowMap.getContextWindow(modelId, provider)
        } else {
            contextBudget
        }
        return minOf(contextBudget, modelWindow)
    }
}
