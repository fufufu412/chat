package com.example.chat.infra.scheduler.engine

import android.util.Log
import com.example.chat.infra.scheduler.model.ScheduleEvent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 事件总线
 * 用于组件间解耦通信
 * TaskExecutor 发布 TaskExecutedEvent
 * PhotoWorker 订阅并异步处理
 */
@Singleton
class EventBus @Inject constructor() {

    private val tag = "EventBus"

    private val _events = MutableSharedFlow<ScheduleEvent>(
        extraBufferCapacity = 256,  // 增大缓冲区，避免丢失关键事件
        replay = 0,
        onBufferOverflow = BufferOverflow.SUSPEND  // 缓冲区满时挂起而非丢弃
    )
    val events = _events.asSharedFlow()

    /**
     * 发布事件
     */
    fun publish(event: ScheduleEvent) {
        Log.d(tag, "Publishing event: ${event::class.simpleName}, taskId=${event.taskId}")
        _events.tryEmit(event)
    }

    /**
     * 异步订阅（启动独立协程）
     */
    suspend fun <T : ScheduleEvent> collectEvents(
        clazz: Class<T>,
        handler: suspend (T) -> Unit
    ) {
        events.collect { event ->
            if (clazz.isInstance(event)) {
                try {
                    @Suppress("UNCHECKED_CAST")
                    handler(event as T)
                } catch (e: Exception) {
                    Log.e(tag, "Error handling event ${event::class.simpleName}", e)
                }
            }
        }
    }
}
