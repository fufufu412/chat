package com.example.chat.core.agent.model

data class AgentConfig(
    val globalMaxSteps: Int = 5,
    val thoughtTimeoutMs: Long = 15_000,
    val actionTimeoutMs: Long = 30_000,
    val enableFastPath: Boolean = true,
    val fastPathConfidenceThreshold: Float = 0.8f
)
