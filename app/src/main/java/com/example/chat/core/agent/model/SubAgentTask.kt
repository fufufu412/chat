package com.example.chat.core.agent.model

data class SubAgentTask(
    val prompt: String,
    val toolScope: ToolScope,
    val maxSteps: Int = 10,
    val timeoutMs: Long = 180_000
)
