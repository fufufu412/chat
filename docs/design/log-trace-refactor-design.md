# 日志系统重构设计：基于 Span 的可观测性架构

> 解决问题：日志记录顺序与 Agent 系统真实执行顺序不一致
> 设计原则：日志记录与业务代码完全解耦

---

## 1. 问题根因分析

### 1.1 时序混乱的四种表现

| # | 现象 | 根因 |
|---|------|------|
| 1 | AGENT_SUMMARY 日志出现在 LLM_CALL 日志之前 | `logReActExecution()` 在 agent 完成后才批量写入，使用 `agentOutput.startedAt` 作为时间戳，比中间的 LLM 调用更早 |
| 2 | 并行子 agent 的 LLM_CALL 日志与 AGENT_STEP 日志交错 | LLM_CALL 通过拦截器实时写入，AGENT_STEP 在事后批量写入，时间戳无法正确表达包含关系 |
| 3 | Planner 的 LLM 调用与 Executor 的 LLM 调用无法区分层级 | 所有 LLM_CALL 都是扁平的，只有 `callerTag` 做文本区分，没有结构化层级 |
| 4 | 新增执行阶段需要手动修改日志代码 | `logReActExecution()` 硬编码了 AGENT_STEP/AGENT_SUMMARY 的记录逻辑，与 agent 执行流程强耦合 |

### 1.2 架构层面的根因

```
当前架构：双路径记录，互不知晓

路径A (事后批量)                          路径B (实时单条)
OrchestratorAgent.run()                  LLMCaller.callWithMessages()
       │                                       │
       ▼                                       ▼
AgentChatCoordinator                      LLMCallInterceptorChain
.logReActExecution()                           │
       │                                       ▼
       ▼                                LLMCallLoggingInterceptor
ChatLogger.saveCompleteLog()            .afterCompletion()
(AGENT_STEP × N)                              │
(AGENT_SUMMARY × 1)                           ▼
                                       ChatLogger.saveLLMCallLog()
                                       (LLM_CALL × N)

问题：两条路径写入时机不同，时间戳无法表达因果关系
```

### 1.3 为什么不能仅靠排序字段修复

即使给 `MessageLogEntity` 增加 `sortOrder` 字段并手动编排顺序：
- 每次新增执行阶段，都需要手动维护排序号
- 并行子 agent 的排序号无法在编译期确定
- 无法表达"这个 LLM_CALL 属于那个 AGENT_STEP"的包含关系
- 本质上还是在"事后修补顺序"，而非"按真实执行顺序记录"

---

## 2. 架构设计：基于 Span 的可观测性系统

### 2.1 核心概念

借鉴 OpenTelemetry Span 概念，大幅简化适配 Android 移动端：

```
Span = 一个有开始/结束的执行单元

Orchestrator (span, root)
├── Planner (span)
│   └── LLM Call (span, kind=LLM_CALL)
├── Executor Step 1 (span)
│   └── SubAgent:news (span)
│       ├── LLM Call (span, kind=LLM_CALL)
│       └── Tool:searchWeb (span, kind=TOOL_CALL)
├── Executor Step 2 (span, parallel)
│   ├── SubAgent:weather (span)
│   │   └── LLM Call (span, kind=LLM_CALL)
│   └── SubAgent:translate (span)
│       └── LLM Call (span, kind=LLM_CALL)
└── Reviewer (span)
```

每个 Span 在执行**开始时**发出 `SpanStarted` 事件，在执行**结束时**发出 `SpanEnded` 事件。
事件携带 `traceId` + `spanId` + `parentSpanId`，天然保证时序和层级关系。

### 2.2 整体架构

```
业务代码层                     基础设施层                      存储层
┌──────────────┐              ┌──────────────────┐           ┌──────────────┐
│ Orchestrator │──trace()──▶  │  AgentTracer     │           │              │
│ Planner      │──trace()──▶  │    │             │           │              │
│ SubAgent     │──trace()──▶  │    ▼             │           │              │
│ ToolExec     │──trace()──▶  │  TraceEventBus   │           │              │
└──────────────┘              │    (SharedFlow)  │           │              │
                              │    │             │           │              │
┌──────────────┐              │    ├─────────────┤           │              │
│ LLMCaller    │              │    ▼             │           │              │
│  └─拦截器链──▶│              │ TraceLogConsumer │──写入──▶  │ MessageLog   │
│    TraceIntercept│──事件──▶  │  (Span→Entity)  │           │ (Room DB)    │
│    LoggingIntercept│──关联──▶│                  │           │              │
└──────────────┘              └──────────────────┘           └──────────────┘
```

关键点：
1. **业务代码只调用 `tracer.trace("name") { ... }`**，无需手动写日志
2. **LLM 调用通过拦截器自动关联到当前 span**，无需业务代码传递
3. **TraceEventBus 是唯一的事件通道**，保证事件的串行处理和顺序性
4. **TraceLogConsumer 负责将 Span 事件转换为 MessageLogEntity**，存储层无感知

---

## 3. 详细设计

### 3.1 数据模型

#### AgentTraceSpan

```kotlin
package com.example.chat.core.agent.infra.trace

/**
 * 可观测性 Span - 一个有开始/结束的执行单元
 *
 * 每个关键执行阶段创建一个 Span：
 * - Orchestrator 执行 = 根 Span
 * - Planner/Executor/Reviewer = 子 Span
 * - LLM 调用 = 最底层 Span (kind=LLM_CALL)
 * - 工具调用 = 最底层 Span (kind=TOOL_CALL)
 */
data class AgentTraceSpan(
    val traceId: String,           // = messageId，关联到同一消息
    val spanId: String,            // UUID，唯一标识此 span
    val parentSpanId: String?,     // 父 span 的 ID，null 表示根 span
    val name: String,              // span 名称："orchestrator", "planner", "step:1"
    val kind: SpanKind,            // span 类型
    val startTimeMs: Long,         // 开始时间（创建时确定）
    var endTimeMs: Long? = null,   // 结束时间（结束时填充）
    var status: SpanStatus = SpanStatus.RUNNING,
    val attributes: MutableMap<String, Any> = mutableMapOf()  // 附加数据
)

enum class SpanKind {
    INTERNAL,     // 内部执行阶段（orchestrator, planner, executor, reviewer）
    LLM_CALL,     // LLM API 调用
    TOOL_CALL     // 工具调用
}

enum class SpanStatus {
    RUNNING,      // 执行中
    SUCCESS,      // 成功完成
    ERROR         // 失败
}
```

#### SpanContext (CoroutineContext Element)

```kotlin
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
 * 4. 并行子 agent 各自创建子 span，互不干扰
 */
data class SpanContext(
    val traceId: String,
    val currentSpanId: String
) : AbstractCoroutineContextElement(SpanContext) {
    companion object Key : CoroutineContext.Key<SpanContext>
}
```

### 3.2 事件系统

#### TraceEvent

```kotlin
package com.example.chat.core.agent.infra.trace

/**
 * 可观测性事件
 *
 * 两种事件类型：
 * - SpanStarted：span 开始执行时发出
 * - SpanEnded：span 结束执行时发出（无论成功失败）
 */
sealed class TraceEvent {
    abstract val traceId: String
    abstract val spanId: String
    abstract val timestampMs: Long

    data class SpanStarted(
        override val traceId: String,
        override val spanId: String,
        val parentSpanId: String?,
        val name: String,
        val kind: SpanKind,
        override val timestampMs: Long,
        val attributes: Map<String, Any> = emptyMap()
    ) : TraceEvent()

    data class SpanEnded(
        override val traceId: String,
        override val spanId: String,
        override val timestampMs: Long,
        val status: SpanStatus,
        val attributes: Map<String, Any> = emptyMap()
    ) : TraceEvent()
}
```

#### TraceEventBus

```kotlin
package com.example.chat.core.agent.infra.trace

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 可观测性事件总线
 *
 * 设计决策：
 * - 使用 SharedFlow 而非 Channel：支持多个消费者，事件不会丢失
 * - extraBufferCapacity=64：足够容纳单次 agent 执行的所有事件
 * - tryEmit：不挂起发送方，避免影响业务执行
 */
@Singleton
class TraceEventBus @Inject constructor() {
    private val _events = MutableSharedFlow<TraceEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<TraceEvent> = _events.asSharedFlow()

    fun emit(event: TraceEvent) {
        _events.tryEmit(event)
    }
}
```

### 3.3 AgentTracer - 核心追踪器

```kotlin
package com.example.chat.core.agent.infra.trace

import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Agent 追踪器
 *
 * 核心职责：
 * 1. 创建/结束 Span
 * 2. 通过 CoroutineContext 传播 Span 上下文
 * 3. 发出 TraceEvent 到事件总线
 *
 * 使用方式：
 * ```
 * tracer.trace("orchestrator", traceId = messageId) {
 *     // 这段代码自动被 Span 包裹
 *     // 内部的 LLM 调用通过拦截器自动关联到此 Span
 * }
 * ```
 */
@Singleton
class AgentTracer @Inject constructor(
    private val eventBus: TraceEventBus
) {
    /**
     * 创建并启动一个 span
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
        eventBus.emit(TraceEvent.SpanStarted(
            traceId = span.traceId,
            spanId = span.spanId,
            parentSpanId = span.parentSpanId,
            name = span.name,
            kind = span.kind,
            timestampMs = span.startTimeMs,
            attributes = attributes
        ))
        return span
    }

    /**
     * 结束一个 span
     */
    fun endSpan(span: AgentTraceSpan, status: SpanStatus, attributes: Map<String, Any> = emptyMap()) {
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
    }

    /**
     * 协程作用域内追踪（最常用的 API）
     *
     * 自动处理：
     * - 创建 Span 并发出 SpanStarted 事件
     * - 将 SpanContext 注入 CoroutineContext（子协程自动继承）
     * - 执行完成后发出 SpanEnded 事件
     * - 异常时标记为 ERROR 状态
     */
    suspend fun <T> trace(
        name: String,
        kind: SpanKind = SpanKind.INTERNAL,
        traceId: String? = null,
        attributes: Map<String, Any> = emptyMap(),
        block: suspend () -> T
    ): T {
        // 从 CoroutineContext 读取当前 span 上下文
        val ctx = kotlinx.coroutines.coroutineContext[SpanContext]
        val resolvedTraceId = traceId ?: ctx?.traceId ?: UUID.randomUUID().toString()
        val parentSpanId = ctx?.currentSpanId

        // 创建 span
        val span = startSpan(name, kind, parentSpanId, resolvedTraceId, attributes)

        // 将新 span 注入 CoroutineContext
        return withContext(SpanContext(
            traceId = resolvedTraceId,
            currentSpanId = span.spanId
        )) {
            try {
                val result = block()
                endSpan(span, SpanStatus.SUCCESS)
                result
            } catch (e: kotlinx.coroutines.CancellationException) {
                endSpan(span, SpanStatus.ERROR, mapOf("error" to "cancelled"))
                throw e
            } catch (e: Throwable) {
                endSpan(span, SpanStatus.ERROR, mapOf("error" to (e.message ?: "unknown")))
                throw e
            }
        }
    }
}
```

### 3.4 拦截器集成

#### AgentTraceInterceptor（新增，order=10，最先执行）

```kotlin
package com.example.chat.core.llm.interceptor.impl

import com.example.chat.core.agent.infra.trace.SpanContext
import com.example.chat.core.agent.infra.trace.AgentTracer
import com.example.chat.core.agent.infra.trace.SpanKind
import com.example.chat.core.llm.interceptor.LLMCallInterceptor
import com.example.chat.core.llm.interceptor.LLMCallRequest
import com.example.chat.core.llm.interceptor.LLMCallResponse
import kotlinx.coroutines.coroutineContext

/**
 * Agent 追踪拦截器
 *
 * 职责：
 * 1. preHandle：从 CoroutineContext 读取 SpanContext，注入到 request.attributes
 * 2. afterCompletion：结束 LLM_CALL span
 *
 * 执行顺序：order=10，确保在其他拦截器之前执行 preHandle
 */
class AgentTraceInterceptor(
    private val tracer: AgentTracer
) : LLMCallInterceptor {

    override fun getOrder() = 10

    override suspend fun preHandle(request: LLMCallRequest): Boolean {
        val spanCtx = coroutineContext[SpanContext]
        if (spanCtx != null) {
            // 注入 trace 上下文到 request，供下游拦截器使用
            request.attributes["traceId"] = spanCtx.traceId
            request.attributes["parentSpanId"] = spanCtx.currentSpanId
        }

        // 创建 LLM_CALL span 并开始追踪
        val traceId = spanCtx?.traceId ?: request.messageId ?: "unknown"
        val parentSpanId = spanCtx?.currentSpanId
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
                "maxTokens" to request.maxTokens
            )
        )
        // 将 span 存入 attributes，供 afterCompletion 使用
        request.attributes["_traceSpanId"] = span.spanId
        request.attributes["_traceTraceId"] = traceId

        return true
    }

    override suspend fun afterCompletion(
        request: LLMCallRequest,
        response: LLMCallResponse?,
        exception: Throwable?
    ) {
        val spanId = request.attributes["_traceSpanId"] as? String ?: return
        val traceId = request.attributes["_traceTraceId"] as? String ?: return

        // 构建 end attributes
        val endAttributes = mutableMapOf<String, Any>()
        if (response != null) {
            endAttributes["promptTokens"] = response.promptTokens
            endAttributes["completionTokens"] = response.completionTokens
            endAttributes["totalTokens"] = response.totalTokens
            endAttributes["durationMs"] = response.durationMs
        }
        if (exception != null) {
            endAttributes["error"] = exception.message.orEmpty()
        }

        // 找到并结束 span（通过 eventBus 间接完成）
        // 注意：这里需要一种方式通过 spanId 找到 span
        // 简化方案：直接发出 SpanEnded 事件
        tracer.endSpanById(traceId, spanId,
            status = if (exception != null) SpanStatus.ERROR else SpanStatus.SUCCESS,
            attributes = endAttributes
        )
    }
}
```

> **注意**：`endSpanById` 需要在 `AgentTracer` 中增加一个轻量级的 span 缓存：
> ```kotlin
> private val activeSpans = ConcurrentHashMap<String, AgentTraceSpan>()
>
> fun startSpan(...): AgentTraceSpan {
>     val span = AgentTraceSpan(...)
>     activeSpans[span.spanId] = span
>     eventBus.emit(TraceEvent.SpanStarted(...))
>     return span
> }
>
> fun endSpanById(traceId: String, spanId: String, status: SpanStatus, attributes: Map<String, Any>) {
>     val span = activeSpans.remove(spanId) ?: return
>     span.endTimeMs = System.currentTimeMillis()
>     span.status = status
>     span.attributes.putAll(attributes)
>     eventBus.emit(TraceEvent.SpanEnded(...))
> }
> ```
>
> `activeSpans` 使用 `ConcurrentHashMap` 保证线程安全，span 结束后立即移除，不会内存泄漏。

### 3.5 TraceLogConsumer - 事件到存储的桥接

```kotlin
package com.example.chat.infra.logging

import com.example.chat.core.agent.infra.trace.*
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.MessageLogEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 可观测性事件消费者
 *
 * 订阅 TraceEventBus 的事件，将 Span 事件转换为 MessageLogEntity 写入数据库。
 *
 * 关键设计：
 * - 单线程消费（Dispatchers.IO 单线程），保证写入顺序与事件顺序一致
 * - SpanStarted 和 SpanEnded 合并为一条完整的日志记录
 * - 使用内存缓存暂存 SpanStarted 信息，等 SpanEnded 到来时合并写入
 */
@Singleton
class TraceLogConsumer @Inject constructor(
    private val database: ChatDatabase,
    private val eventBus: TraceEventBus
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // 暂存未完成的 span 信息，key = spanId
    private val pendingSpans = mutableMapOf<String, PendingSpan>()

    private data class PendingSpan(
        val traceId: String,
        val spanId: String,
        val parentSpanId: String?,
        val name: String,
        val kind: SpanKind,
        val startTimeMs: Long,
        val startAttributes: Map<String, Any>,
        var depth: Int = 0
    )

    init {
        scope.launch {
            eventBus.events.collect { event ->
                when (event) {
                    is TraceEvent.SpanStarted -> handleSpanStarted(event)
                    is TraceEvent.SpanEnded -> handleSpanEnded(event)
                }
            }
        }
    }

    private fun handleSpanStarted(event: TraceEvent.SpanStarted) {
        // 计算深度：从父 span 的深度 + 1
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

    private fun handleSpanEnded(event: TraceEvent.SpanEnded) {
        val pending = pendingSpans.remove(event.spanId) ?: return

        // 合并 start 和 end 的 attributes
        val allAttributes = pending.startAttributes + event.attributes

        // 计算 duration
        val durationMs = event.timestampMs - pending.startTimeMs

        // 转换为 MessageLogEntity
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

        return MessageLogEntity(
            id = pending.spanId,                    // 使用 spanId 作为主键
            messageId = pending.traceId,            // traceId = messageId
            timestamp = pending.startTimeMs,         // 开始时间作为主时间戳
            roundIndex = pending.depth,              // 深度作为 roundIndex 的替代
            roundType = roundType,
            requestUrl = when (pending.kind) {
                SpanKind.LLM_CALL -> "llm://$callerTag"
                SpanKind.TOOL_CALL -> "tool://${pending.name}"
                else -> "agent://${pending.name}"
            },
            requestMethod = "SPAN",
            requestBody = null,                      // LLM 请求体由 LoggingInterceptor 单独记录
            responseBody = null,
            toolCallsJson = null,
            toolCallSummary = null,
            responseStatusCode = if (error != null) 500 else 200,
            responseSummary = buildSpanSummary(pending, ended, attributes, durationMs),
            intentType = callerTag,
            modelUsed = model,
            processingTimeMs = durationMs,
            tokensUsed = tokens,
            requestBodyHash = null,
            responseBodyHash = null,
            callerTag = callerTag,
            // 新增字段
            spanId = pending.spanId,
            parentSpanId = pending.parentSpanId,
            spanKind = pending.kind.name,
            depth = pending.depth
        )
    }

    private fun buildSpanSummary(
        pending: PendingSpan,
        ended: TraceEvent.SpanEnded,
        attributes: Map<String, Any>,
        durationMs: Long
    ): String {
        val statusText = when (ended.status) {
            SpanStatus.SUCCESS -> "✅"
            SpanStatus.ERROR -> "❌ ${attributes["error"] ?: ""}"
            SpanStatus.RUNNING -> "⏳"
        }
        return "${pending.name} $statusText ${durationMs}ms"
    }
}
```

### 3.6 LLMCallLoggingInterceptor 改造

现有 `LLMCallLoggingInterceptor` 需要适配新架构：

```kotlin
class LLMCallLoggingInterceptor(
    private val chatLogger: ChatLogger
) : LLMCallInterceptor {

    override fun getOrder() = 50  // 在 AgentTraceInterceptor(10) 之后

    override suspend fun afterCompletion(
        request: LLMCallRequest,
        response: LLMCallResponse?,
        exception: Throwable?
    ) {
        try {
            // 从 request.attributes 读取 span 信息（由 AgentTraceInterceptor 注入）
            val spanId = request.attributes["_traceSpanId"] as? String
            val parentSpanId = request.attributes["parentSpanId"] as? String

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
                // 新增：span 关联信息
                spanId = spanId,
                parentSpanId = parentSpanId
            )
        } catch (e: Exception) {
            Log.e(TAG, "记录 LLM 调用日志失败: ${e.message}", e)
        }
    }
}
```

### 3.7 数据模型变更

#### MessageLogEntity 新增字段

| 字段 | 类型 | 默认值 | 说明 |
|------|------|--------|------|
| `spanId` | String | "" | Span 唯一标识 |
| `parentSpanId` | String? | null | 父 Span ID |
| `spanKind` | String | "INTERNAL" | Span 类型 (INTERNAL, LLM_CALL, TOOL_CALL) |
| `depth` | Int | 0 | 嵌套深度，用于 UI 缩进 |

#### Room 数据库迁移

```kotlin
// ChatDatabase 中的迁移
val MIGRATION_24_25 = object : Migration(24, 25) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE message_logs ADD COLUMN spanId TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE message_logs ADD COLUMN parentSpanId TEXT")
        db.execSQL("ALTER TABLE message_logs ADD COLUMN spanKind TEXT NOT NULL DEFAULT 'INTERNAL'")
        db.execSQL("ALTER TABLE message_logs ADD COLUMN depth INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_message_logs_spanId ON message_logs(spanId)")
    }
}
```

---

## 4. 业务代码改造示例

### 4.1 AgentChatCoordinator（改造前后对比）

**改造前**：约 80 行日志代码侵入业务逻辑

```kotlin
// 改造前
suspend fun processUserMessage(...) {
    val agentOutput = generateViaAgent(...)
    val processingTimeMs = System.currentTimeMillis() - startTime

    // 80 行日志代码
    logReActExecution(agentOutput, userText, sessionId, processingTimeMs, messageId)

    // 后续处理...
}

private fun logReActExecution(agentOutput, userText, sessionId, processingTimeMs, messageId) {
    // 约 80 行专用日志代码
    if (agentOutput.steps.size <= 1) {
        chatLogger.saveCompleteLog(...)
    } else {
        for ((index, step) in agentOutput.steps.withIndex()) {
            chatLogger.saveCompleteLog(...)
        }
        chatLogger.saveCompleteLog(...)
    }
}
```

**改造后**：1 行 trace 包裹

```kotlin
// 改造后
suspend fun processUserMessage(...) {
    tracer.trace("user_message", traceId = messageId) {
        val agentOutput = generateViaAgent(...)
        // 后续处理...
    }
    // 无需手动 logReActExecution！
}
// logReActExecution 整个方法删除
```

### 4.2 OrchestratorAgent

```kotlin
// 改造后
suspend fun run(input: AgentInput, config: AgentConfig, ...): AgentOutput {
    return tracer.trace("orchestrator") {
        // Phase 1: Planning
        val plan = tracer.trace("planner") {
            planner.planBatch(...)
        }

        // Phase 2: Execution
        val executionResult = tracer.trace("executor") {
            for (tier in tiers) {
                for (step in tier) {
                    tracer.trace("step:${step.index}") {
                        executor.execute(step)
                    }
                }
            }
        }

        // Phase 3: Review
        tracer.trace("reviewer") {
            reviewer.recordExecutionOutcome(...)
        }

        agentOutput
    }
}
```

### 4.3 SubAgentSpawner

```kotlin
// 改造后
suspend fun spawn(task: SubAgentTask, ...): SubAgentResult {
    return tracer.trace("sub_agent:${task.skillId ?: "auto"}") {
        when (mode) {
            SubAgentMode.STATE_MACHINE -> statefulExecutor.run(...)
            SubAgentMode.LEGACY -> subAgent.run(...)
        }
    }
}
```

### 4.4 SubAgentStatefulExecutor 内部

```kotlin
// 改造后 - 工具执行也用 trace 包裹
private suspend fun executeSingleTool(action: SubAgentAction.ExecuteSingle): ToolResult {
    return tracer.trace("tool:${action.toolName}", kind = SpanKind.TOOL_CALL) {
        toolExecutor.execute(action.toolName, action.args)
    }
}
```

### 4.5 并行子 agent

```kotlin
// 改造后 - 并行步骤各自独立的 span
coroutineScope {
    for (step in tier) {
        async(Dispatchers.Default) {
            tracer.trace("step:${step.index}") {
                gateway.processRequest(...)
            }
        }
    }
}
```

每个 `async` 块继承父协程的 `SpanContext`，创建各自的子 span。
并行步骤中的 LLM 调用自动关联到正确的子 span，不会混乱。

---

## 5. UI 层改造

### 5.1 日志展示改造

当前 `MessageLogActivity` 按 timestamp 扁平展示日志。改造后支持层级展示：

```kotlin
// 日志排序逻辑改造
fun orderLogs(logs: List<MessageLogEntity>): List<MessageLogEntity> {
    // 1. 有 spanId 的日志：按层级排序
    val spanLogs = logs.filter { it.spanId.isNotEmpty() }
    val flatLogs = logs.filter { it.spanId.isEmpty() }

    // 2. 构建树
    val tree = buildSpanTree(spanLogs)

    // 3. DFS 遍历，保证父 span 在子 span 前面
    val orderedSpanLogs = dfsTraverse(tree)

    // 4. 无 spanId 的旧日志按 timestamp 插入
    return mergeOrdered(orderedSpanLogs, flatLogs)
}
```

### 5.2 新增树形展示模式

```
┌─ orchestrator ✅ 12,345ms
│  ├─ planner ✅ 2,100ms
│  │  └─ llm:orchestrator:planner ✅ 1,800ms [gpt-4o] [1,234 tokens]
│  ├─ step:0 ✅ 8,000ms
│  │  └─ sub_agent:news_query ✅ 7,500ms
│  │     ├─ llm:subagent:news ✅ 3,200ms [gpt-4o] [856 tokens]
│  │     └─ tool:searchWeb ✅ 4,100ms
│  ├─ step:1 ✅ 1,500ms
│  │  └─ llm:subagent:summarize ✅ 1,200ms [gpt-4o] [432 tokens]
│  └─ reviewer ✅ 245ms
└────────────────
```

---

## 6. 迁移策略（三阶段）

### Phase 1：基础设施（纯新增，零破坏）

**目标**：建立 Span 追踪基础设施，不影响现有功能

| 步骤 | 内容 | 验证 |
|------|------|------|
| 1.1 | 新增 `AgentTraceSpan`、`SpanKind`、`SpanStatus` | 编译通过 |
| 1.2 | 新增 `SpanContext`（CoroutineContext Element） | 编译通过 |
| 1.3 | 新增 `TraceEvent`、`TraceEventBus` | 编译通过 |
| 1.4 | 新增 `AgentTracer`（含 `activeSpans` 缓存） | 单元测试 |
| 1.5 | 新增 `AgentTraceInterceptor`（order=10） | 编译通过 |
| 1.6 | `MessageLogEntity` 增加 4 个字段 + 数据库迁移 | 迁移测试 |
| 1.7 | 新增 `TraceLogConsumer` | 编译通过 |
| 1.8 | Hilt DI 注册所有新组件 | 编译通过 |

**Phase 1 完成标志**：新增代码全部编译通过，数据库迁移正确，现有功能不受影响。

### Phase 2：Agent 代码改造（逐步替换）

**目标**：用 `tracer.trace()` 替换手动日志调用

| 步骤 | 内容 | 验证 |
|------|------|------|
| 2.1 | `AgentChatCoordinator.processUserMessage()` 用 `tracer.trace("user_message")` 包裹 | 日志对比：新 span 日志与旧日志一致 |
| 2.2 | `OrchestratorAgent.run()` 用 `tracer.trace()` 包裹 planner/executor/reviewer | 阶段日志出现 |
| 2.3 | `SubAgentSpawner.spawn()` 用 `tracer.trace()` 包裹 | 子 agent span 出现 |
| 2.4 | `SubAgentStatefulExecutor` 工具执行用 `tracer.trace()` 包裹 | TOOL_CALL span 出现 |
| 2.5 | 保留 `logReActExecution` 作为过渡（双写验证） | 新旧日志对比 |
| 2.6 | `LLMCallLoggingInterceptor` 适配 span 信息 | LLM_CALL 日志有 parentSpanId |

**Phase 2 完成标志**：所有关键执行阶段都有 span 追踪，新日志与旧日志数据一致。

### Phase 3：清理旧代码

**目标**：移除冗余日志代码

| 步骤 | 内容 | 验证 |
|------|------|------|
| 3.1 | 删除 `AgentChatCoordinator.logReActExecution()` 及辅助方法 | 日志功能正常 |
| 3.2 | 简化 `ChatLogger.saveCompleteLog()`（移除不再需要的参数） | 编译通过 |
| 3.3 | 删除 `ChatLogger.saveMultiRoundLog()` | 编译通过 |
| 3.4 | UI 层支持基于 span 的层级展示 | UI 测试 |
| 3.5 | 更新 `MessageLogActivity` 排序逻辑 | 日志顺序正确 |

**Phase 3 完成标志**：旧日志代码完全移除，新系统独立运行。

---

## 7. 新增文件清单

| 文件 | 包路径 | 行数估算 | 说明 |
|------|--------|----------|------|
| `AgentTraceSpan.kt` | `core/agent/infra/trace/` | ~40 | Span 数据模型 |
| `SpanContext.kt` | `core/agent/infra/trace/` | ~15 | CoroutineContext Element |
| `TraceEvent.kt` | `core/agent/infra/trace/` | ~35 | 事件定义 |
| `TraceEventBus.kt` | `core/agent/infra/trace/` | ~15 | 事件总线 |
| `AgentTracer.kt` | `core/agent/infra/trace/` | ~100 | 核心追踪器 |
| `AgentTraceInterceptor.kt` | `core/llm/interceptor/impl/` | ~80 | LLM 拦截器 |
| `TraceLogConsumer.kt` | `infra/logging/` | ~150 | 事件→存储桥接 |

**总新增代码**：约 435 行
**删除代码**：约 80 行（`logReActExecution` + 辅助方法）
**修改代码**：约 30 行（`MessageLogEntity` 字段 + `LLMCallLoggingInterceptor` 适配 + DI 注册）

---

## 8. 风险与缓解

| 风险 | 影响 | 缓解措施 |
|------|------|----------|
| `tryEmit` 缓冲区满丢失事件 | 部分日志缺失 | `extraBufferCapacity=64` 足够单次 agent 执行；可降级为 `emit`（挂起式） |
| `activeSpans` 内存泄漏 | 内存占用 | span 结束后立即移除；协程取消时也触发 `endSpan` |
| 数据库迁移失败 | 用户日志丢失 | 新增字段均有默认值，迁移是纯 ADD COLUMN，风险极低 |
| 旧版日志兼容 | UI 显示混乱 | UI 同时支持有 spanId 和无 spanId 的日志 |
| 性能开销 | agent 执行变慢 | SharedFlow + IO 协程异步处理，不阻塞业务线程；Span 创建约 1μs |

---

## 9. 与现有架构的融合点

| 现有组件 | 融合方式 |
|----------|----------|
| `LLMCallInterceptorChain` | 新增 `AgentTraceInterceptor`，order=10，最先执行 |
| `LLMCallRequest.attributes` | 承载 `traceId`、`parentSpanId`、`_traceSpanId` |
| `LLMCallLoggingInterceptor` | 适配：读取 attributes 中的 span 信息 |
| `AgentCallback` | 不变：保持现有回调机制，用于 UI 实时通知 |
| `GatewayObserver` | 可选增强：实现为 `TraceGatewayObserver`，将 Gateway 事件桥接到 TraceEventBus |
| `ChatLogger` | Phase 3 简化：移除 `saveCompleteLog`，保留 `saveLLMCallLog` |
| `MessageLogEntity` | 新增 4 个字段（spanId, parentSpanId, spanKind, depth） |
| `MessageLogDao` | 新增按 spanId 查询、按深度排序 |
| `MessageLogActivity` | 新增树形展示、层级缩进 |
