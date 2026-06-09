package com.example.chat.core.error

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

        // 3) 权限（媒体）
        if (context is ErrorContext.Media && throwable is SecurityException) {
            return MediaError.Recording.PermissionDenied(throwable)
        }

        // 4) 兜底
        return AgentError.Unknown(throwable)
    }
}
