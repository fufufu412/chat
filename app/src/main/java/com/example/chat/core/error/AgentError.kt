package com.example.chat.core.error

sealed class AgentError(
    open val cause: Throwable? = null,
    open val occurredAt: Long = System.currentTimeMillis()
) {
    sealed class LLMError(cause: Throwable? = null) : AgentError(cause) {
        class Network(cause: Throwable? = null) : LLMError(cause), Retryable
        data class RateLimit(val retryAfterMs: Long? = null, override val cause: Throwable? = null) : LLMError(cause), Retryable
        class Auth(cause: Throwable? = null) : LLMError(cause)
        data class Server(val statusCode: Int? = null, override val cause: Throwable? = null) : LLMError(cause), Retryable
        class Empty(cause: Throwable? = null) : LLMError(cause), Retryable
        class Timeout(cause: Throwable? = null) : LLMError(cause), Retryable
        class Cancelled(cause: Throwable? = null) : LLMError(cause)
    }

    sealed class ToolError(cause: Throwable? = null) : AgentError(cause) {
        data class NotFound(val toolName: String, override val cause: Throwable? = null) : ToolError(cause)
        data class Permission(val toolName: String, val operation: String, override val cause: Throwable? = null) : ToolError(cause)
        data class CircuitOpen(val toolName: String, override val cause: Throwable? = null) : ToolError(cause)
        data class Timeout(val toolName: String, override val cause: Throwable? = null) : ToolError(cause), Retryable
        data class Execution(val toolName: String, override val cause: Throwable? = null) : ToolError(cause), Retryable
        data class Cancelled(val toolName: String, override val cause: Throwable? = null) : ToolError(cause)
    }

    sealed class SubAgentError(cause: Throwable? = null) : AgentError(cause) {
        class Budget(cause: Throwable? = null) : SubAgentError(cause)
        data class Stuck(val agentIndex: Int, override val cause: Throwable? = null) : SubAgentError(cause)
        data class Escalation(val agentIndex: Int, override val cause: Throwable? = null) : SubAgentError(cause)
        data class LLMUnavailable(val agentIndex: Int, override val cause: Throwable? = null) : SubAgentError(cause)
        data class Cancelled(val agentIndex: Int, override val cause: Throwable? = null) : SubAgentError(cause)
    }

    sealed class ChatError(cause: Throwable? = null) : AgentError(cause) {
        class NoActiveRole(cause: Throwable? = null) : ChatError(cause)
        data class SessionExpired(val sessionId: String, override val cause: Throwable? = null) : ChatError(cause)
    }

    class Unknown(cause: Throwable? = null) : AgentError(cause)
}

// 占位 - Task 2 替换
sealed interface Retryable
