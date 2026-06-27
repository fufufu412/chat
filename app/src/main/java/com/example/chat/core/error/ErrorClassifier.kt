package com.example.chat.core.error

import com.example.chat.infra.llm.LLMHttpException
import com.google.gson.JsonParser
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 错误分类器 — Throwable + ErrorContext → AgentError | MediaError
 *
 * 纯函数，无状态，可测试。
 */
@Singleton
class ErrorClassifier @Inject constructor() {

    /**
     * 将原始异常分类为结构化错误。
     *
     * @param throwable 原始异常
     * @param context  调用方语境（决定 Cancelled 归属哪一层）
     * @return 永远返回非 null；未识别异常映射为 AgentError.Unknown
     */
    fun classify(throwable: Throwable, context: ErrorContext): Throwable {
        // 1) 取消异常
        if (throwable is kotlinx.coroutines.CancellationException) {
            return when (context) {
                is ErrorContext.LLM -> AgentError.LLMError.Cancelled(throwable)
                is ErrorContext.Tool -> AgentError.ToolError.Cancelled(context.toolName, throwable)
                is ErrorContext.SubAgent -> AgentError.SubAgentError.Cancelled(context.agentIndex, throwable)
                is ErrorContext.Media -> MediaError.TTS.Cancelled(throwable)
                is ErrorContext.Generic -> AgentError.Unknown(throwable)
            }
        }

        // 2) 网络层
        if (throwable is SocketTimeoutException) {
            return AgentError.LLMError.Timeout(throwable)
        }
        if (throwable is ConnectException || throwable is UnknownHostException) {
            return AgentError.LLMError.Network(throwable)
        }
        if (throwable is IOException && (
            throwable.message?.contains("timeout", ignoreCase = true) == true ||
            throwable.message?.contains("connection", ignoreCase = true) == true)) {
            return AgentError.LLMError.Network(throwable)
        }

        // 3) LLM HTTP 失败 → 解析 provider 错误码 + HTTP 状态码后精细分类
        if (throwable is LLMHttpException) {
            return classifyHttp(
                httpCode = throwable.httpCode,
                errorBody = throwable.errorBody,
                provider = throwable.provider,
                cause = throwable
            )
        }

        // 4) 权限（媒体）
        if (context is ErrorContext.Media && throwable is SecurityException) {
            return MediaError.Recording.PermissionDenied(throwable)
        }

        // 5) 兜底
        return AgentError.Unknown(throwable)
    }

    /**
     * 根据 HTTP 状态码 + 错误体解析出友好的 AgentError。
     *
     * 错误体可以是 OpenAI/Anthropic/Qwen/DeepSeek/豆包 任何兼容格式，
     * 统一提取顶层 `error.code` / `error.type` / `error.message`。
     */
    fun classifyHttp(
        httpCode: Int,
        errorBody: String,
        provider: String,
        cause: Throwable? = null
    ): AgentError {
        val (providerCode, providerMessage) = parseProviderError(errorBody)
        return when (httpCode) {
            401, 403 -> {
                // 鉴权 / 权限 / 配额 — 这两类都让用户去检查 key
                val quotaKeywords = listOf(
                    "insufficient_quota", "quota", "billing", "balance", "余额", "欠费"
                )
                val isQuota = quotaKeywords.any {
                    providerCode?.contains(it, ignoreCase = true) == true ||
                    providerMessage?.contains(it, ignoreCase = true) == true
                }
                if (isQuota) {
                    AgentError.LLMError.Auth(
                        provider = provider,
                        providerErrorCode = providerCode,
                        httpStatus = httpCode,
                        cause = cause
                    )
                } else {
                    AgentError.LLMError.Auth(
                        provider = provider,
                        providerErrorCode = providerCode,
                        httpStatus = httpCode,
                        cause = cause
                    )
                }
            }
            404 -> AgentError.LLMError.NotFound(
                provider = provider,
                providerErrorCode = providerCode,
                httpStatus = httpCode,
                cause = cause
            )
            408 -> AgentError.LLMError.Timeout(cause)
            413, 400 -> {
                // 400 可能是上下文超限 / 内容审查 / 非法参数；按关键字细分
                val body = errorBody.lowercase()
                when {
                    body.contains("context_length_exceeded") ||
                    body.contains("maximum context length") ||
                    body.contains("too many tokens") ||
                    body.contains("reduce the length") ||
                    body.contains("token limit") ||
                    body.contains("input is too long") ->
                        AgentError.LLMError.ContextLengthExceeded(
                            modelId = provider,
                            contextWindow = 0,
                            cause = cause
                        )
                    body.contains("content_filter") ||
                    body.contains("content_policy_violation") ||
                    body.contains("safety") ||
                    body.contains("敏感") ||
                    body.contains("违规") ->
                        AgentError.LLMError.ContentFiltered(
                            provider = provider,
                            providerErrorCode = providerCode,
                            httpStatus = httpCode,
                            cause = cause
                        )
                    body.contains("invalid_request") ||
                    body.contains("invalid_parameter") ||
                    body.contains("validation") ->
                        AgentError.LLMError.Server(
                            statusCode = httpCode,
                            provider = provider,
                            providerErrorCode = providerCode ?: "invalid_request",
                            cause = cause
                        )
                    else -> AgentError.LLMError.Server(
                        statusCode = httpCode,
                        provider = provider,
                        providerErrorCode = providerCode,
                        cause = cause
                    )
                }
            }
            429 -> AgentError.LLMError.RateLimit(
                retryAfterMs = null,
                cause = cause
            )
            in 500..599 -> AgentError.LLMError.Server(
                statusCode = httpCode,
                provider = provider,
                providerErrorCode = providerCode,
                cause = cause
            )
            else -> AgentError.LLMError.Server(
                statusCode = httpCode,
                provider = provider,
                providerErrorCode = providerCode,
                cause = cause
            )
        }
    }

    /**
     * 从 OpenAI 兼容错误体提取 (code, message)。失败返回 (null, null)。
     */
    private fun parseProviderError(errorBody: String): Pair<String?, String?> {
        if (errorBody.isBlank()) return null to null
        return try {
            val root = JsonParser.parseString(errorBody).asJsonObject
            val err = root.getAsJsonObject("error")
                ?: root.getAsJsonObject("error_detail")
                ?: root
            val code = err.get("code")?.asString
                ?: err.get("type")?.asString
                ?: err.get("error_code")?.asString
            val msg = err.get("message")?.asString
                ?: err.get("msg")?.asString
            code to msg
        } catch (e: Exception) {
            // 错误体不是 JSON（如 HTML 错误页）→ 截前 200 字符作为 message
            errorBody.take(200) to null
        }
    }
}
