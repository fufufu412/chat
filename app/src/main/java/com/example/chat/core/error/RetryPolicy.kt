package com.example.chat.core.error

interface RetryPolicy {
    /**
     * @return null 表示不再重试；非 null 表示重试前等待毫秒数
     */
    suspend fun nextDelayMs(attempt: Int, error: AgentError, elapsedMs: Long): Long?
}
