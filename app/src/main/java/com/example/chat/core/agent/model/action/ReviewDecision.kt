package com.example.chat.core.agent.model.action

/**
 * AgentReviewer 的输出
 */
sealed class ReviewDecision {
    object Continue : ReviewDecision()
    data class Retry(val reason: String) : ReviewDecision()
    data class Replan(val feedback: String) : ReviewDecision()
}
