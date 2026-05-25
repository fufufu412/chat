package com.example.chat.core.agent.model.action

/**
 * ReAct 循环中的单步记录
 */
data class ReActStep(
    val index: Int,
    val thought: String,
    val action: AgentAction?,
    val observation: String?,
    val durationMs: Long
)
