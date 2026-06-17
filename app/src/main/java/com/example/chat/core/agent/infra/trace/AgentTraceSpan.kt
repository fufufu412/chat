package com.example.chat.core.agent.infra.trace

/**
 * 可观测性 Span - 一个有开始/结束的执行单元
 *
 * 每个关键执行阶段创建一个 Span：
 * - Orchestrator 执行 = 根 Span
 * - Planner/Executor/Reviewer = 子 Span
 * - LLM 调用 = 最底层 Span (kind=LLM_CALL)
 * - 工具调用 = 最底层 Span (kind=TOOL_CALL)
 *
 * Span 通过 TraceEventBus 发出事件，由 TraceLogConsumer 转换为数据库记录。
 * 时序和层级通过 spanId/parentSpanId 保证，不再依赖事后批量写入。
 */
data class AgentTraceSpan(
    /** 关联到同一消息，= messageId */
    val traceId: String,
    /** UUID，唯一标识此 span */
    val spanId: String,
    /** 父 span 的 ID，null 表示根 span */
    val parentSpanId: String?,
    /** span 名称："orchestrator", "planner", "step:1", "llm:planner" */
    val name: String,
    /** span 类型 */
    val kind: SpanKind,
    /** 开始时间（创建时确定，毫秒） */
    val startTimeMs: Long,
    /** 结束时间（结束时填充，毫秒） */
    var endTimeMs: Long? = null,
    /** 执行状态 */
    var status: SpanStatus = SpanStatus.RUNNING,
    /** 附加数据（model, tokens, tool name, error 等） */
    val attributes: MutableMap<String, Any> = mutableMapOf()
)

/**
 * Span 类型
 */
enum class SpanKind {
    /** 内部执行阶段（orchestrator, planner, executor, reviewer, sub_agent） */
    INTERNAL,
    /** LLM API 调用 */
    LLM_CALL,
    /** 工具调用 */
    TOOL_CALL
}

/**
 * Span 执行状态
 */
enum class SpanStatus {
    /** 执行中 */
    RUNNING,
    /** 成功完成 */
    SUCCESS,
    /** 失败 */
    ERROR
}
