package com.example.chat.core.agent.model

import com.example.chat.core.response.ResponseToolCall

data class SubAgentResult(
    val summary: String,
    val toolCalls: List<ResponseToolCall> = emptyList(),
    val steps: List<ReActStep> = emptyList(),
    val tokensUsed: Int = 0,
    val success: Boolean = true,
    val agentIndex: Int? = null
)
