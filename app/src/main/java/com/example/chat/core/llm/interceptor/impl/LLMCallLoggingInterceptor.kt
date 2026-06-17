package com.example.chat.core.llm.interceptor.impl

import android.util.Log
import com.example.chat.core.llm.interceptor.LLMCallInterceptor
import com.example.chat.core.llm.interceptor.LLMCallRequest
import com.example.chat.core.llm.interceptor.LLMCallResponse
import com.example.chat.infra.logging.ChatLogger

/**
 * LLM 调用日志拦截器
 *
 * 在底层记录完整的 LLM 请求体和响应体，用于调试和审计。
 *
 * 执行顺序：
 * - order=50 确保在 TokenTrackingInterceptor(100) 之前执行 preHandle
 * - 在 afterCompletion 阶段记录日志（无论成功失败都执行）
 */
class LLMCallLoggingInterceptor(
    private val chatLogger: ChatLogger
) : LLMCallInterceptor {

    companion object {
        private const val TAG = "LLMCallLoggingInterceptor"
    }

    override fun getOrder(): Int = 50

    override suspend fun afterCompletion(
        request: LLMCallRequest,
        response: LLMCallResponse?,
        exception: Throwable?
    ) {
        try {
            // 从 request.attributes 读取 span 信息（由 AgentTraceInterceptor 注入）
            val spanId = request.attributes[AgentTraceInterceptor.ATTR_TRACE_SPAN_ID] as? String
            val parentSpanId = (request.attributes[AgentTraceInterceptor.ATTR_PARENT_SPAN_ID] as? String)
                ?.takeIf { it.isNotEmpty() }

            // 使用 request.startTimeMs 作为时间戳，确保日志按真实调用时间排序
            // 使用 request.logRoundIndex 作为轮次序号，确保同一消息内多次 LLM 调用可排序
            chatLogger.saveLLMCallLog(
                messageId = request.messageId,
                callerTag = request.callerTag,
                requestUrl = request.requestUrl ?: "",
                requestMethod = request.requestMethod,
                requestBody = request.rawRequestBody,
                responseStatusCode = response?.statusCode ?: (if (exception != null) 500 else 0),
                responseBody = response?.rawResponseBody,
                modelUsed = request.model,
                processingTimeMs = response?.durationMs ?: 0,
                tokensUsed = response?.totalTokens ?: 0,
                success = response?.success ?: false,
                errorMessage = exception?.message,
                timestamp = request.startTimeMs,
                roundIndex = request.logRoundIndex,
                spanId = spanId,
                parentSpanId = parentSpanId
            )
        } catch (e: Exception) {
            Log.e(TAG, "记录 LLM 调用日志失败: ${e.message}", e)
        }
    }
}
