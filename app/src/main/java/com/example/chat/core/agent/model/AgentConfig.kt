package com.example.chat.core.agent.model

data class AgentConfig(
    val globalMaxSteps: Int = 25,
    val thoughtTimeoutMs: Long = 15_000,
    val enableFastPath: Boolean = true,
    val fastPathConfidenceThreshold: Float = 0.8f
)
