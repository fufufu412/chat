package com.example.chat.core.agent.model

data class AgentConfig(
    val globalMaxSteps: Int = 25,
    val thoughtTimeoutMs: Long = 15_000,
    val enableFastPath: Boolean = true,
    val fastPathConfidenceThreshold: Float = 0.8f,
    val subAgentMaxSteps: Int = 10,
    val subAgentTimeoutMs: Long = 180_000,
    val terminationPolicy: TerminationPolicy = TerminationPolicy()
)
