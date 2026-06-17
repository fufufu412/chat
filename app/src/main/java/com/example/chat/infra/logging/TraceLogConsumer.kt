package com.example.chat.infra.logging

import android.util.Log
import com.example.chat.core.agent.infra.trace.SpanKind
import com.example.chat.core.agent.infra.trace.SpanStatus
import com.example.chat.core.agent.infra.trace.TraceEvent
import com.example.chat.core.agent.infra.trace.TraceEventBus
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.MessageLogEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 可观测性事件消费者
 *
 * 订阅 TraceEventBus 的事件，将 Span 事件转换为 MessageLogEntity 写入数据库。
 *
 * 关键设计：
 * - 在 IO 线程消费事件，不阻塞业务线程
 * - SpanStarted 时暂存 span 信息到内存
 * - SpanEnded 时合并 start + end 信息，写入完整的日志记录
 * - 合并写入保证：一条 span 只产生一条数据库记录（而非 start 一条 + end 一条）
 */
@Singleton
class TraceLogConsumer @Inject constructor(
    private val database: ChatDatabase,
    eventBus: TraceEventBus
) {
    companion object {
        private const val TAG = "TraceLogConsumer"
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /** 暂存未完成的 span 信息，key = spanId */
    private val pendingSpans = mutableMapOf<String, PendingSpan>()

    private data class PendingSpan(
        val traceId: String,
        val spanId: String,
        val parentSpanId: String?,
        val name: String,
        val kind: SpanKind,
        val startTimeMs: Long,
        val startAttributes: Map<String, Any>,
        val depth: Int
    )

    init {
        scope.launch {
            eventBus.events.collect { event ->
                try {
                    when (event) {
                        is TraceEvent.SpanStarted -> handleSpanStarted(event)
                        is TraceEvent.SpanEnded -> handleSpanEnded(event)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "处理 trace 事件失败: ${e.message}", e)
                }
            }
        }
    }

    private fun handleSpanStarted(event: TraceEvent.SpanStarted) {
        // 计算深度：从父 span 的深度 + 1，根 span 为 0
        val depth = event.parentSpanId?.let { parentId ->
            pendingSpans[parentId]?.depth?.plus(1) ?: 0
        } ?: 0

        pendingSpans[event.spanId] = PendingSpan(
            traceId = event.traceId,
            spanId = event.spanId,
            parentSpanId = event.parentSpanId,
            name = event.name,
            kind = event.kind,
            startTimeMs = event.timestampMs,
            startAttributes = event.attributes,
            depth = depth
        )
    }

    private suspend fun handleSpanEnded(event: TraceEvent.SpanEnded) {
        val pending = pendingSpans.remove(event.spanId)

        // spanId 没有在 pendingSpans 中找到：可能是 LLM_CALL span（由 AgentTraceInterceptor 创建，
        // SpanStarted 事件已通过 handleSpanStarted 暂存，但在 afterCompletion 中被 remove 了）
        // 也可能是已超时的过期 span，直接跳过
        if (pending == null) return

        // LLM_CALL 类型的 span 不由 TraceLogConsumer 写入（由 LLMCallLoggingInterceptor 直接记录，
        // 包含完整的请求/响应体），但需要清理 pendingSpans 中暂存的数据（已在 remove 时完成）
        if (pending.kind == SpanKind.LLM_CALL) return

        // TOOL_CALL 类型的 span 不写入数据库——工具调用不走 LLM 拦截器，
        // 没有 requestBody/responseBody 数据。它的参数和结果应从 LLM 响应中提取，
        // 在 LLM_CALL 日志的 toolCallsJson 字段中保存，并在 UI 工具调用 tab 中显示。
        if (pending.kind == SpanKind.TOOL_CALL) return

        // 合并 start 和 end 的 attributes
        val allAttributes = pending.startAttributes + event.attributes
        val durationMs = event.timestampMs - pending.startTimeMs

        val entity = spanToEntity(pending, event, allAttributes, durationMs)
        database.messageLogDao().insertLog(entity)
    }

    private fun spanToEntity(
        pending: PendingSpan,
        ended: TraceEvent.SpanEnded,
        attributes: Map<String, Any>,
        durationMs: Long
    ): MessageLogEntity {
        // 根据 span kind 构建 roundType
        val roundType = when (pending.kind) {
            SpanKind.INTERNAL -> "SPAN_${pending.name.uppercase().replace(":", "_")}"
            SpanKind.LLM_CALL -> "LLM_CALL"
            SpanKind.TOOL_CALL -> "TOOL_CALL"
        }

        // 从 attributes 提取信息
        val model = attributes["model"] as? String ?: ""
        val tokens = (attributes["totalTokens"] as? Number)?.toInt() ?: 0
        val callerTag = attributes["callerTag"] as? String ?: pending.name
        val error = attributes["error"] as? String
        val requestUrl = attributes["requestUrl"] as? String
            ?: when (pending.kind) {
                SpanKind.LLM_CALL -> "llm://$callerTag"
                SpanKind.TOOL_CALL -> "tool://${pending.name}"
                else -> "agent://${pending.name}"
            }

        return MessageLogEntity(
            id = pending.spanId,                    // 使用 spanId 作为主键
            messageId = pending.traceId,            // traceId = messageId
            timestamp = pending.startTimeMs,         // 开始时间作为主时间戳
            roundIndex = pending.depth,              // 深度作为 roundIndex（向后兼容）
            roundType = roundType,
            requestUrl = requestUrl,
            requestMethod = "SPAN",
            requestBody = null,                      // LLM 请求体由 LoggingInterceptor 单独记录
            responseBody = null,
            toolCallsJson = null,
            toolCallSummary = null,
            responseStatusCode = if (error != null) 500 else 200,
            responseSummary = buildSummary(pending.name, ended, durationMs),
            intentType = callerTag,
            modelUsed = model,
            processingTimeMs = durationMs,
            tokensUsed = tokens,
            requestBodyHash = null,
            responseBodyHash = null,
            callerTag = callerTag,
            // Span 追踪字段
            spanId = pending.spanId,
            parentSpanId = pending.parentSpanId,
            spanKind = pending.kind.name,
            depth = pending.depth
        )
    }

    private fun buildSummary(name: String, ended: TraceEvent.SpanEnded, durationMs: Long): String {
        val statusText = when (ended.status) {
            SpanStatus.SUCCESS -> "✅"
            SpanStatus.ERROR -> "❌"
            SpanStatus.RUNNING -> "⏳"
        }
        val errorText = ended.attributes["error"]?.let { " $it" } ?: ""
        return "$name $statusText ${durationMs}ms$errorText"
    }
}
