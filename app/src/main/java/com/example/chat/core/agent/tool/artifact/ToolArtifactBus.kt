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

    /**
     * 已通过拦截器链实时发布的 MCP App 工具名集合。
     *
     * 用于 [McpAppInterceptor] 写入、[BotResponseProcessor.handleMCPAppToolCalls] 读取去重，
     * 避免同一次工具调用产生两个 MCP_APP 卡片（一条来自拦截器链实时推送，
     * 一条来自后处理扫描 toolCalls 列表）。
     */
    val emittedMcpAppTools = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 由拦截器调用：发布 artifact。订阅方在 coroutine scope 内收集。 */
    suspend fun publish(artifact: ToolArtifact) {
        // MCP App 拦截器发布时同步记录工具名，供后处理去重
        if (artifact is ToolArtifact.McpAppArtifact) {
            emittedMcpAppTools.add(artifact.toolName)
        }
        _events.emit(artifact)
    }

    /**
     * 同步非阻塞发布（用于非协程上下文，事件进入缓冲区等待订阅方消费）。
     */
    fun tryPublish(artifact: ToolArtifact): Boolean {
        if (artifact is ToolArtifact.McpAppArtifact) {
            emittedMcpAppTools.add(artifact.toolName)
        }
        return _events.tryEmit(artifact)
    }
}