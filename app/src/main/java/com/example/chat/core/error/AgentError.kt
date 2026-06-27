package com.example.chat.core.error

sealed class AgentError(
    cause: Throwable? = null,
    open val occurredAt: Long = System.currentTimeMillis()
) : RuntimeException(cause) {
    sealed class LLMError(cause: Throwable? = null) : AgentError(cause) {
        class Network(cause: Throwable? = null) : LLMError(cause), Retryable
        data class RateLimit(val retryAfterMs: Long? = null, override val cause: Throwable? = null) : LLMError(cause), Retryable
        /**
         * 鉴权 / 配额类错误。
         * - [provider] Provider 名（openai / anthropic / doubao ...）
         * - [providerErrorCode] 远端错误码（invalid_api_key / insufficient_quota ...）
         * - [httpStatus] HTTP 状态码（401 / 403 / 429 ...）
         */
        data class Auth(
            val provider: String = "",
            val providerErrorCode: String? = null,
            val httpStatus: Int? = null,
            override val cause: Throwable? = null
        ) : LLMError(cause)
        /**
         * 服务端错误。
         * - [provider] Provider 名
         * - [providerErrorCode] 远端错误码（server_error / overloaded ...）
         * - [httpStatus] HTTP 状态码（500 / 502 / 503 / 504 ...）
         */
        data class Server(
            val statusCode: Int? = null,
            val provider: String = "",
            val providerErrorCode: String? = null,
            override val cause: Throwable? = null
        ) : LLMError(cause), Retryable
        /** 业务侧拦截（内容审查 / 安全策略），单独分类以便提示用户改写 */
        data class ContentFiltered(
            val provider: String = "",
            val providerErrorCode: String? = null,
            val httpStatus: Int? = null,
            override val cause: Throwable? = null
        ) : LLMError(cause)
        /** 模型 / 资源不存在 */
        data class NotFound(
            val provider: String = "",
            val providerErrorCode: String? = null,
            val httpStatus: Int? = null,
            override val cause: Throwable? = null
        ) : LLMError(cause)
        class Empty(cause: Throwable? = null) : LLMError(cause), Retryable
        class Timeout(cause: Throwable? = null) : LLMError(cause), Retryable
        class Cancelled(cause: Throwable? = null) : LLMError(cause)
        /** 上下文长度超限（非 Retryable — 需要裁剪后重试，不是简单重试） */
        data class ContextLengthExceeded(
            val modelId: String,
            val contextWindow: Int,
            override val cause: Throwable? = null
        ) : LLMError(cause)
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
