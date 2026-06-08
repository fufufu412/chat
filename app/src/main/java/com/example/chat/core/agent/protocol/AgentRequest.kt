package com.example.chat.core.agent.protocol

/**
 * 协议无关的统一请求体，Gateway 唯一接收的数据结构
 *
 * 所有协议实现（Markdown/ToolCall/...）的 decode() 输出统一为此结构，
 * Gateway 层不关心原始协议格式。
 */
data class AgentRequest(
    val protocolVersion: String,
    val thought: String?,
    val confidence: Float?,
    val action: RequestAction
)

/**
 * 请求动作密封类
 */
sealed class RequestAction {
    data class SpawnAgent(
        val skillId: String,
        val prompt: String,
        val maxSteps: Int = 10
    ) : RequestAction()

    data class SpawnParallel(
        val agents: List<AgentSpec>
    ) : RequestAction()

    data class Finish(
        val answer: String,
        val question: String? = null  // 用户的原始问题，用于润色器上下文
    ) : RequestAction()

    data class AskUser(
        val question: String,
        val options: List<String>? = null,
        val context: String? = null
    ) : RequestAction()
}

/**
 * 并行/DAG 模式下的单个 Agent 规格
 */
data class AgentSpec(
    val id: String? = null,
    val skillId: String,
    val prompt: String,
    val maxSteps: Int = 10,
    val dependsOn: List<String> = emptyList()
)
