package com.example.chat.core.agent.infra.trace

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Span 上下文 - 作为 CoroutineContext Element 随协程自动传播
 *
 * 工作原理：
 * 1. OrchestratorAgent.run() 创建根 Span，注入 CoroutineContext
 * 2. 子协程（sub-agent、tool execution）自动继承 SpanContext
 * 3. LLM 拦截器从 CoroutineContext 读取，自动关联到正确的 span
 * 4. 并行子 agent 各自创建子 span，互不干扰（协程隔离）
 *
 * 使用示例：
 * ```
 * withContext(SpanContext(traceId = "msg_123", currentSpanId = "span_abc")) {
 *     // 这里的所有子协程和 LLM 调用都会自动关联到 span_abc
 *     tracer.trace("step:1") {
 *         // 子 span，parentSpanId = "span_abc"
 *     }
 * }
 * ```
 */
data class SpanContext(
    /** 关联到同一消息，= messageId */
    val traceId: String,
    /** 当前正在执行的 span 的 ID */
    val currentSpanId: String
) : AbstractCoroutineContextElement(SpanContext) {
    companion object Key : CoroutineContext.Key<SpanContext>
}
