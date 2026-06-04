package com.example.chat.core.error

sealed class AgentError(
    open val cause: Throwable? = null,
    open val occurredAt: Long = System.currentTimeMillis()
) {
    sealed class LLMError(cause: Throwable? = null) : AgentError(cause) {
        class Network(cause: Throwable? = null) : LLMError(cause), Retryable
        class RateLimit(val retryAfterMs: Long? = null, cause: Throwable? = null) : LLMError(cause), Retryable
        class Auth(cause: Throwable? = null) : LLMError(cause)
        class Server(val statusCode: Int? = null, cause: Throwable? = null) : LLMError(cause), Retryable
        class Empty(cause: Throwable? = null) : LLMError(cause), Retryable
        class Timeout(cause: Throwable? = null) : LLMError(cause), Retryable
        class Cancelled(cause: Throwable? = null) : LLMError(cause)
    }

    sealed class ToolError(cause: Throwable? = null) : AgentError(cause) {
        class NotFound(val toolName: String, cause: Throwable? = null) : ToolError(cause)
        class Permission(val toolName: String, val operation: String, cause: Throwable? = null) : ToolError(cause)
        class CircuitOpen(val toolName: String, cause: Throwable? = null) : ToolError(cause)
        class Timeout(val toolName: String, cause: Throwable? = null) : ToolError(cause), Retryable
        class Execution(val toolName: String, cause: Throwable? = null) : ToolError(cause), Retryable
        class Cancelled(val toolName: String, cause: Throwable? = null) : ToolError(cause)
    }

    sealed class SubAgentError(cause: Throwable? = null) : AgentError(cause) {
        class Budget(cause: Throwable? = null) : SubAgentError(cause)
        class Stuck(val agentIndex: Int, cause: Throwable? = null) : SubAgentError(cause)
        class Escalation(val agentIndex: Int, cause: Throwable? = null) : SubAgentError(cause)
        class LLMUnavailable(val agentIndex: Int, cause: Throwable? = null) : SubAgentError(cause)
        class Cancelled(val agentIndex: Int, cause: Throwable? = null) : SubAgentError(cause)
    }

    sealed class ChatError(cause: Throwable? = null) : AgentError(cause) {
        class NoActiveRole(cause: Throwable? = null) : ChatError(cause)
        class SessionExpired(val sessionId: String, cause: Throwable? = null) : ChatError(cause)
    }

    class Unknown(cause: Throwable? = null) : AgentError(cause)
}

// 占位 - Task 2 替换
sealed interface Retryable
