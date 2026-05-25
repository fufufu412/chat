package com.example.chat.core.agent.model.subagent

import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.response.ResponseToolCall

data class SubAgentResult(
    val summary: String,
    val output: Map<String, Any?> = emptyMap(),
    val toolCalls: List<ResponseToolCall> = emptyList(),
    val steps: List<ReActStep> = emptyList(),
    val tokensUsed: Int = 0,
    val success: Boolean = true,
    val agentIndex: Int? = null
)
