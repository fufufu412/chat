package com.example.chat.core.agent.model.action

/**
 * ReAct 循环中的单步记录
 */
data class ReActStep(
    val index: Int,
    val thought: String,
    val action: AgentAction?,
    val observation: String?,
    val durationMs: Long,
    /** 该步骤开始执行的绝对时间戳（毫秒），用于日志排序 */
    val startedAt: Long = 0L
)
