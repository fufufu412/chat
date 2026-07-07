package com.example.chat.core.agent.infra.trace

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 可观测性事件总线
 *
 * 设计决策：
 * - 使用 SharedFlow：支持多个消费者，事件广播式分发
 * - extraBufferCapacity=64：足够容纳单次 agent 执行的所有事件
 *   （典型：1 orchestrator + 1 planner + 3 step + 5 sub_agent + 10 llm_call + 8 tool_call ≈ 28 个 span × 2 事件 = 56）
 * - tryEmit：不挂起发送方，避免影响业务执行性能
 * - 缓冲区满时丢弃事件（可接受，日志是辅助功能）
 */
@Singleton
class TraceEventBus @Inject constructor() {
    private val _events = MutableSharedFlow<TraceEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<TraceEvent> = _events.asSharedFlow()

    /**
     * 发出可观测性事件
     *
     * 非挂起调用，不会阻塞业务代码。
     * 缓冲区满时事件被丢弃（降级策略，日志不应影响主流程）。
     */
    fun emit(event: TraceEvent) {
        _events.tryEmit(event)
    }
}
