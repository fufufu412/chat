package com.example.chat.core.agent.protocol

/**
 * 统一响应体
 */
data class AgentResponse(
    val success: Boolean,
    val results: List<AgentResultEntry>,
    val error: String? = null
)

data class AgentResultEntry(
    val agentId: String?,
    val skillId: String,
    val summary: String,
    val output: Map<String, Any?> = emptyMap(),
    val metadata: Map<String, Any?> = emptyMap(),
    val status: ResultStatus
)

enum class ResultStatus {
    SUCCESS, FAILED, TIMEOUT
}
