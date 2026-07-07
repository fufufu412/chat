package com.example.chat.core.protocol.mcpapps.metrics

import java.util.concurrent.ConcurrentHashMap

/**
 * 渲染性能指标收集器（对标 Web Vitals）
 *
 * 记录从 WebView 创建到首帧可见的各阶段耗时：
 * - createStart → poolAcquireDone: 预热池获取耗时
 * - poolAcquireDone → htmlWrapDone: HTML 包装耗时
 * - loadUrlStart → pageCommitVisible: 加载到可见耗时
 * - pageCommitVisible → jsRafReady: JS 渲染耗时
 * - createStart → skeletonFaded: 总渲染耗时
 */
class RenderMetricsCollector {

    /**
     * 单个 WebView 的渲染指标
     */
    data class RenderMetrics(
        val webViewId: String,
        val serverId: String,
        val createStart: Long = 0,
        val poolAcquireDone: Long = 0,
        val htmlWrapDone: Long = 0,
        val loadUrlStart: Long = 0,
        val pageCommitVisible: Long = 0,
        val jsRafReady: Long = 0,
        val sdkInitialized: Long = 0,
        val skeletonFaded: Long = 0,
        // P2-1: destroy 阶段埋点
        val destroyStart: Long = 0,
        val destroyDone: Long = 0,
        // P2-2: 8s 超时兜底触发次数（0 或 1 即可，多次=异常）
        var visualReadyTimeoutCount: Int = 0,
        // 阶段 7.1: tool call 端到端耗时（每次 tools/call）
        var toolCallCount: Int = 0,
        var toolCallTotalMs: Long = 0,
        // 阶段 7.1: 按 method 分桶的 bridge 消息计数
        val bridgeMessageByMethod: Map<String, Int> = emptyMap(),
        // 阶段 7.1: capability 生命周期计数
        var capabilityIssuedCount: Int = 0,
        var capabilityRevokedCount: Int = 0,
    ) {
        val poolAcquireMs: Long get() = if (poolAcquireDone > 0) poolAcquireDone - createStart else -1
        val htmlWrapMs: Long get() = if (htmlWrapDone > 0 && poolAcquireDone > 0) htmlWrapDone - poolAcquireDone else -1
        val loadToVisibleMs: Long get() = if (pageCommitVisible > 0 && loadUrlStart > 0) pageCommitVisible - loadUrlStart else -1
        val jsRenderMs: Long get() = if (jsRafReady > 0 && pageCommitVisible > 0) jsRafReady - pageCommitVisible else -1
        val totalRenderMs: Long get() = if (skeletonFaded > 0) skeletonFaded - createStart else -1
        val destroyMs: Long get() = if (destroyDone > 0 && destroyStart > 0) destroyDone - destroyStart else -1
        val toolCallAvgMs: Long get() = if (toolCallCount > 0) toolCallTotalMs / toolCallCount else -1

        fun toMap(): Map<String, Any> = mapOf(
            "pool_acquire_ms" to poolAcquireMs,
            "html_wrap_ms" to htmlWrapMs,
            "load_to_visible_ms" to loadToVisibleMs,
            "js_render_ms" to jsRenderMs,
            "total_render_ms" to totalRenderMs,
            "destroy_ms" to destroyMs,
            "visual_ready_timeout_count" to visualReadyTimeoutCount,
            "tool_call_count" to toolCallCount,
            "tool_call_total_ms" to toolCallTotalMs,
            "tool_call_avg_ms" to toolCallAvgMs,
            "bridge_message_by_method" to bridgeMessageByMethod,
            "capability_issued_count" to capabilityIssuedCount,
            "capability_revoked_count" to capabilityRevokedCount,
            "server_id" to serverId,
        )
    }

    private val metrics = ConcurrentHashMap<String, RenderMetrics>()

    /**
     * 记录或更新指定 WebView 的指标
     * @param webViewId WebView 唯一标识
     * @param serverId MCP server ID
     * @param update 更新函数（首次调用时 existing 为 null）
     */
    fun record(webViewId: String, serverId: String, update: (RenderMetrics) -> RenderMetrics) {
        metrics.compute(webViewId) { _, existing ->
            update(existing ?: RenderMetrics(webViewId = webViewId, serverId = serverId))
        }
    }

    // ============ 阶段 7.1: 便捷埋点方法 ============

    /**
     * 记录一次 tools/call 端到端耗时
     * @param durationMs 完整耗时（含 capability 校验 + invokeTool + 响应序列化）
     */
    fun recordToolCall(webViewId: String, serverId: String, durationMs: Long) {
        record(webViewId, serverId) {
            it.copy(
                toolCallCount = it.toolCallCount + 1,
                toolCallTotalMs = it.toolCallTotalMs + durationMs,
            )
        }
    }

    /**
     * 记录一次 bridge 消息（按 method 分桶）
     * @param method JSON-RPC method 名（如 "tools/call" / "ui/initialize"）
     */
    fun recordBridgeMessage(webViewId: String, serverId: String, method: String) {
        record(webViewId, serverId) { m ->
            val next = m.bridgeMessageByMethod.toMutableMap()
            next[method] = (next[method] ?: 0) + 1
            m.copy(bridgeMessageByMethod = next)
        }
    }

    /** 记录 capability 颁发（setupWebView 时调用） */
    fun recordCapabilityIssued(webViewId: String, serverId: String) {
        record(webViewId, serverId) { it.copy(capabilityIssuedCount = it.capabilityIssuedCount + 1) }
    }

    /** 记录 capability revoke（destroyWebView 时调用） */
    fun recordCapabilityRevoked(webViewId: String, serverId: String) {
        record(webViewId, serverId) { it.copy(capabilityRevokedCount = it.capabilityRevokedCount + 1) }
    }

    /**
     * 获取指定 WebView 的指标
     */
    fun get(webViewId: String): RenderMetrics? = metrics[webViewId]

    /**
     * 获取所有 WebView 的指标
     */
    fun getAll(): List<RenderMetrics> = metrics.values.toList()

    /**
     * 移除指定 WebView 的指标
     */
    fun remove(webViewId: String) {
        metrics.remove(webViewId)
    }

    /**
     * 清空所有指标
     */
    fun clear() {
        metrics.clear()
    }
}
