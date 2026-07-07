package com.example.chat.core.agent.infra.trace

/**
 * 可观测性事件
 *
 * 两种事件类型：
 * - SpanStarted：span 开始执行时发出，携带 span 创建信息
 * - SpanEnded：span 结束执行时发出（无论成功失败），携带结果信息
 *
 * 事件通过 TraceEventBus 分发，由 TraceLogConsumer 消费并写入数据库。
 * 事件发出时机与执行时机一致，天然保证时序正确。
 */
sealed class TraceEvent {
    /** 关联到同一消息，= messageId */
    abstract val traceId: String
    /** 本 span 的唯一 ID */
    abstract val spanId: String
    /** 事件时间戳（毫秒） */
    abstract val timestampMs: Long

    /**
     * Span 开始事件
     *
     * 在 tracer.trace() { block } 进入 block 之前发出。
     * 携带 span 的创建信息，用于构建执行树。
     */
    data class SpanStarted(
        override val traceId: String,
        override val spanId: String,
        val parentSpanId: String?,
        val name: String,
        val kind: SpanKind,
        override val timestampMs: Long,
        val attributes: Map<String, Any> = emptyMap()
    ) : TraceEvent()

    /**
     * Span 结束事件
     *
     * 在 tracer.trace() { block } 退出 block 之后发出。
     * 携带执行结果信息（duration、tokens、error 等）。
     */
    data class SpanEnded(
        override val traceId: String,
        override val spanId: String,
        override val timestampMs: Long,
        val status: SpanStatus,
        val attributes: Map<String, Any> = emptyMap()
    ) : TraceEvent()
}
