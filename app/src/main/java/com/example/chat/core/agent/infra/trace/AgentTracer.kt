package com.example.chat.core.agent.infra.trace

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Agent 追踪器 - 核心可观测性组件
 *
 * 职责：
 * 1. 创建/结束 Span，发出 TraceEvent
 * 2. 通过 CoroutineContext 传播 SpanContext
 * 3. 维护活跃 Span 缓存（供拦截器结束 LLM_CALL span）
 *
 * 使用方式：
 * ```
 * // 最常用：trace 包裹执行块
 * tracer.trace("orchestrator", traceId = messageId) {
 *     // 这段代码自动被 Span 包裹
 *     // 内部的 LLM 调用通过拦截器自动关联到此 Span
 *     val result = doWork()
 *     result
 * }
 *
 * // 手动 start/end（用于拦截器等无法用 trace 包裹的场景）
 * val span = tracer.startSpan("llm:planner", SpanKind.LLM_CALL, parentSpanId, traceId)
 * // ... 执行 LLM 调用 ...
 * tracer.endSpan(span, SpanStatus.SUCCESS, mapOf("tokens" to 1234))
 * ```
 */
@Singleton
class AgentTracer @Inject constructor(
    private val eventBus: TraceEventBus
) {
    companion object {
        private const val TAG = "AgentTracer"
    }

    /** 活跃 Span 缓存，key = spanId。用于拦截器通过 spanId 结束 span。 */
    private val activeSpans = ConcurrentHashMap<String, AgentTraceSpan>()

    /**
     * 创建并启动一个 span
     *
     * 发出 SpanStarted 事件，将 span 加入活跃缓存。
     *
     * @return 创建的 span（调用方持有引用，用于后续 endSpan）
     */
    fun startSpan(
        name: String,
        kind: SpanKind,
        parentSpanId: String?,
        traceId: String,
        attributes: Map<String, Any> = emptyMap()
    ): AgentTraceSpan {
        val span = AgentTraceSpan(
            traceId = traceId,
            spanId = UUID.randomUUID().toString(),
            parentSpanId = parentSpanId,
            name = name,
            kind = kind,
            startTimeMs = System.currentTimeMillis(),
            attributes = attributes.toMutableMap()
        )
        activeSpans[span.spanId] = span
        eventBus.emit(TraceEvent.SpanStarted(
            traceId = span.traceId,
            spanId = span.spanId,
            parentSpanId = span.parentSpanId,
            name = span.name,
            kind = span.kind,
            timestampMs = span.startTimeMs,
            attributes = attributes
        ))
        Log.d(TAG, "▶ span started: ${span.name} [${span.spanId.take(8)}] parent=${span.parentSpanId?.take(8) ?: "root"}")
        return span
    }

    /**
     * 结束一个 span
     *
     * 发出 SpanEnded 事件，从活跃缓存中移除。
     *
     * @param span 要结束的 span（由 startSpan 返回）
     * @param status 执行结果状态
     * @param attributes 额外属性（duration、tokens、error 等，合并到 span.attributes）
     */
    fun endSpan(span: AgentTraceSpan, status: SpanStatus, attributes: Map<String, Any> = emptyMap()) {
        span.endTimeMs = System.currentTimeMillis()
        span.status = status
        span.attributes.putAll(attributes)
        activeSpans.remove(span.spanId)
        eventBus.emit(TraceEvent.SpanEnded(
            traceId = span.traceId,
            spanId = span.spanId,
            timestampMs = span.endTimeMs!!,
            status = status,
            attributes = span.attributes.toMap()
        ))
        val durationMs = span.endTimeMs!! - span.startTimeMs
        Log.d(TAG, "◀ span ended: ${span.name} [${span.spanId.take(8)}] $status ${durationMs}ms")
    }

    /**
     * 通过 spanId 结束一个活跃 span（供拦截器使用）
     *
     * 拦截器在 preHandle 中创建 span，在 afterCompletion 中通过 spanId 结束。
     * 由于 afterCompletion 无法持有 span 引用，需要通过 ID 查找。
     *
     * @return true 表示找到并结束，false 表示 span 已不存在
     */
    fun endSpanById(traceId: String, spanId: String, status: SpanStatus, attributes: Map<String, Any> = emptyMap()): Boolean {
        val span = activeSpans.remove(spanId)
        if (span == null) {
            Log.w(TAG, "span not found for endSpanById: ${spanId.take(8)}")
            return false
        }
        span.endTimeMs = System.currentTimeMillis()
        span.status = status
        span.attributes.putAll(attributes)
        eventBus.emit(TraceEvent.SpanEnded(
            traceId = span.traceId,
            spanId = span.spanId,
            timestampMs = span.endTimeMs!!,
            status = status,
            attributes = span.attributes.toMap()
        ))
        val durationMs = span.endTimeMs!! - span.startTimeMs
        Log.d(TAG, "◀ span ended (by id): ${span.name} [${span.spanId.take(8)}] $status ${durationMs}ms")
        return true
    }

    /**
     * 协程作用域内追踪（最常用的 API）
     *
     * 自动处理：
     * - 创建 Span 并发出 SpanStarted 事件
     * - 将 SpanContext 注入 CoroutineContext（子协程自动继承）
     * - 执行完成后发出 SpanEnded 事件
     * - 异常时标记为 ERROR 状态
     * - CancellationException 正确传播
     *
     * @param name span 名称，如 "orchestrator", "planner", "step:1"
     * @param kind span 类型，默认 INTERNAL
     * @param traceId 显式指定 traceId（= messageId），null 时从 CoroutineContext 读取
     * @param attributes span 创建时的附加属性
     * @param block 被追踪的执行块
     */
    suspend fun <T> trace(
        name: String,
        kind: SpanKind = SpanKind.INTERNAL,
        traceId: String? = null,
        attributes: Map<String, Any> = emptyMap(),
        block: suspend () -> T
    ): T {
        // 从 CoroutineContext 读取当前 span 上下文
        val ctx = currentCoroutineContext()[SpanContext]
        val resolvedTraceId = traceId ?: ctx?.traceId ?: UUID.randomUUID().toString()
        val parentSpanId = ctx?.currentSpanId

        // 创建 span
        val span = startSpan(name, kind, parentSpanId, resolvedTraceId, attributes)

        // 将新 span 注入 CoroutineContext，子协程自动继承
        return withContext(SpanContext(
            traceId = resolvedTraceId,
            currentSpanId = span.spanId
        )) {
            try {
                val result = block()
                endSpan(span, SpanStatus.SUCCESS)
                result
            } catch (e: CancellationException) {
                endSpan(span, SpanStatus.ERROR, mapOf("error" to "cancelled"))
                throw e
            } catch (e: Throwable) {
                endSpan(span, SpanStatus.ERROR, mapOf("error" to (e.message ?: e.javaClass.simpleName)))
                throw e
            }
        }
    }

    /**
     * 获取当前活跃 span 数量（用于诊断）
     */
    fun activeSpanCount(): Int = activeSpans.size
}
