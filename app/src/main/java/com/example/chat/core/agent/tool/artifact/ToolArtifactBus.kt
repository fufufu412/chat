package com.example.chat.core.agent.tool.artifact

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具 artifact 事件总线（单例，跨模块共享）。
 *
 * 借鉴 Spring ApplicationEventPublisher：拦截器 [ToolInterceptor] 产生的 [ToolArtifact]
 * 通过此总线发布，UI 层（ChatViewModel 等）订阅后分发到具体界面组件。
 *
 * replay=0 + extraBufferCapacity=64 与现有 [com.example.chat.core.chat.AgentChatCoordinator]
 * 里的 tokenTick Flow 保持一致风格，确保高并发工具调用下不丢事件。
 */
@Singleton
class ToolArtifactBus @Inject constructor() {
    private val _events = MutableSharedFlow<ToolArtifact>(
        replay = 0,
        extraBufferCapacity = 64
    )
    val events: SharedFlow<ToolArtifact> = _events.asSharedFlow()

    /** 由拦截器调用：发布 artifact。订阅方在 coroutine scope 内收集。 */
    suspend fun publish(artifact: ToolArtifact) {
        _events.emit(artifact)
    }

    /**
     * 同步非阻塞发布（用于非协程上下文，事件进入缓冲区等待订阅方消费）。
     */
    fun tryPublish(artifact: ToolArtifact): Boolean {
        return _events.tryEmit(artifact)
    }
}