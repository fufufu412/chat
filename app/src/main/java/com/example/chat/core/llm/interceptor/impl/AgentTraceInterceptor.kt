package com.example.chat.core.llm.interceptor.impl

import android.util.Log
import com.example.chat.core.agent.infra.trace.AgentTracer
import com.example.chat.core.agent.infra.trace.SpanContext
import com.example.chat.core.agent.infra.trace.SpanKind
import com.example.chat.core.agent.infra.trace.SpanStatus
import com.example.chat.core.llm.interceptor.LLMCallInterceptor
import com.example.chat.core.llm.interceptor.LLMCallRequest
import com.example.chat.core.llm.interceptor.LLMCallResponse
import kotlinx.coroutines.currentCoroutineContext

/**
 * Agent 追踪拦截器
 *
 * 在 LLM 调用拦截器链中最先执行（order=10），负责：
 * 1. preHandle：从 CoroutineContext 读取 SpanContext，注入到 request.attributes
 *    同时创建 LLM_CALL span 开始追踪
 * 2. afterCompletion：结束 LLM_CALL span，记录执行结果
 *
 * 下游拦截器（LLMCallLoggingInterceptor order=50）可通过 request.attributes
 * 读取 traceId 和 parentSpanId，实现日志与 span 的关联。
 *
 * 执行顺序：
 * - preHandle: AgentTraceInterceptor(10) → LoggingInterceptor(50) → TokenInterceptor(100) → ErrorInterceptor(200)
 * - afterCompletion: ErrorInterceptor(200) → TokenInterceptor(100) → LoggingInterceptor(50) → AgentTraceInterceptor(10)
 */
class AgentTraceInterceptor(
    private val tracer: AgentTracer
) : LLMCallInterceptor {

    companion object {
        private const val TAG = "AgentTraceInterceptor"

        // request.attributes 中存储的 key
        const val ATTR_TRACE_ID = "traceId"
        const val ATTR_PARENT_SPAN_ID = "parentSpanId"
        const val ATTR_TRACE_SPAN_ID = "_traceSpanId"
        const val ATTR_TRACE_TRACE_ID = "_traceTraceId"
    }

    override fun getOrder() = 10

    override suspend fun preHandle(request: LLMCallRequest): Boolean {
        try {
            // 从 CoroutineContext 读取当前 span 上下文
            val spanCtx = currentCoroutineContext()[SpanContext]
            val traceId = spanCtx?.traceId ?: request.messageId ?: "unknown"
            val parentSpanId = spanCtx?.currentSpanId

            // 注入 trace 上下文到 request.attributes，供下游拦截器使用
            request.attributes[ATTR_TRACE_ID] = traceId
            request.attributes[ATTR_PARENT_SPAN_ID] = parentSpanId ?: ""

            // 创建 LLM_CALL span 并开始追踪
            val span = tracer.startSpan(
                name = "llm:${request.callerTag}",
                kind = SpanKind.LLM_CALL,
                parentSpanId = parentSpanId,
                traceId = traceId,
                attributes = mapOf(
                    "callerTag" to request.callerTag,
                    "model" to request.model,
                    "messageCount" to request.messageCount,
                    "toolCount" to request.toolCount,
                    "maxTokens" to request.maxTokens,
                    "requestUrl" to (request.requestUrl ?: "")
                )
            )

            // 将 span 信息存入 attributes，供 afterCompletion 使用
            request.attributes[ATTR_TRACE_SPAN_ID] = span.spanId
            request.attributes[ATTR_TRACE_TRACE_ID] = traceId

            Log.d(TAG, "LLM span started: ${request.callerTag} [${span.spanId.take(8)}] model=${request.model}")
        } catch (e: Exception) {
            Log.e(TAG, "preHandle 异常: ${e.message}", e)
        }
        return true
    }

    override suspend fun afterCompletion(
        request: LLMCallRequest,
        response: LLMCallResponse?,
        exception: Throwable?
    ) {
        try {
            val spanId = request.attributes[ATTR_TRACE_SPAN_ID] as? String ?: return
            val traceId = request.attributes[ATTR_TRACE_TRACE_ID] as? String ?: return

            // 构建 end attributes
            val endAttributes = mutableMapOf<String, Any>()
            if (response != null) {
                endAttributes["promptTokens"] = response.promptTokens
                endAttributes["completionTokens"] = response.completionTokens
                endAttributes["totalTokens"] = response.totalTokens
                endAttributes["durationMs"] = response.durationMs
                endAttributes["statusCode"] = response.statusCode
            }
            if (exception != null) {
                endAttributes["error"] = exception.message.orEmpty()
            }

            // 通过 spanId 结束 span
            val status = if (exception != null) SpanStatus.ERROR else SpanStatus.SUCCESS
            tracer.endSpanById(traceId, spanId, status, endAttributes)
        } catch (e: Exception) {
            Log.e(TAG, "afterCompletion 异常: ${e.message}", e)
        }
    }
}
