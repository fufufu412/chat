package com.example.chat.core.error

class ExponentialBackoff(
    maxAttempts: Int = 3
) : RetryPolicy {

    private val maxAttempts: Int = maxAttempts
    private val baseMs: Long = 500L
    private val maxMs: Long = 8_000L
    private val jitterRatio: Double = 0.2

    override suspend fun nextDelayMs(attempt: Int, error: AgentError, elapsedMs: Long): Long? {
        if (attempt >= maxAttempts) return null
        if (error !is Retryable) return null

        // 服务器下发的 retryAfterMs 视为硬性指示，不应用本地 maxMs 封顶；
        // 其余分支用本地指数退避并以 maxMs 封顶。
        val backoff = when (error) {
            is AgentError.LLMError.RateLimit -> error.retryAfterMs
                ?: ((baseMs shl (attempt - 1)).coerceAtMost(maxMs))
            is AgentError.LLMError.Server    -> (baseMs shl (attempt - 1)).coerceAtMost(maxMs)
            is AgentError.LLMError.Network   -> baseMs.coerceAtMost(maxMs)
            is AgentError.LLMError.Timeout   -> baseMs.coerceAtMost(maxMs)
            is AgentError.LLMError.Empty     -> (baseMs shl (attempt - 1)).coerceAtMost(maxMs)
            is AgentError.ToolError.Timeout  -> baseMs.coerceAtMost(maxMs)
            is AgentError.ToolError.Execution -> (baseMs shl (attempt - 1)).coerceAtMost(maxMs)
            else -> return null
        }
        if (jitterRatio == 0.0) return backoff
        val jitter = (backoff * jitterRatio * (Math.random() * 2 - 1)).toLong()
        return backoff + jitter
    }
}
