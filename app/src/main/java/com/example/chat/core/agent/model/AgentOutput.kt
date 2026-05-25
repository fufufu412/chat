package com.example.chat.core.agent.model

import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.response.ResponseToolCall

data class AgentOutput(
    val finalAnswer: String,
    val toolCalls: List<ResponseToolCall> = emptyList(),
    val steps: List<ReActStep> = emptyList(),
    val totalTokensUsed: Int = 0
)
